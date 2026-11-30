package dev.shingwong08.mioterminal.session

import dev.shingwong08.mioterminal.pty.PtyProcess
import dev.shingwong08.mioterminal.terminal.TerminalEmulator
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** How many of the program's last output bytes the diagnostics report shows. */
private const val RAW_TAIL_SIZE = 600

/** A program that has not called execve() after this long is reported as stuck. */
private const val STARTUP_TIMEOUT_MS = 5000L

/** After the program exits, how long the reader may keep draining its last output. */
private const val READER_DRAIN_MS = 1000L
private const val READ_BUFFER_BYTES = 16 * 1024

/** After a hang-up, how long a program may take to exit before it is killed. */
private const val HANG_UP_GRACE_SECONDS = 3L
private const val EXIT_POLL_MS = 100L

/** Exit code given to a session whose program could not be started at all. */
private const val START_FAILED_EXIT_CODE = -255
private const val INITIAL_COLUMNS = 80
private const val INITIAL_ROWS = 24

private const val ESC = 0x1B
private const val CARRIAGE_RETURN = 0x0D
private const val LINE_FEED = 0x0A
private const val DELETE = 0x7F
private const val FIRST_PRINTABLE = 0x20
private const val BYTE_MASK = 0xFF

/**
 * A program running on a pseudo-terminal, plus the emulator showing its output.
 *
 * Threads: a reader feeds the PTY output into [emulator] while holding its monitor, a waiter
 * reports the exit, and a single writer thread sends input so the UI never blocks on the PTY.
 * Because the reader blocks while the emulator is busy, a fast producer (e.g. logcat) is slowed
 * down by the kernel's PTY buffer instead of filling memory.
 *
 * Parameters:
 *     Mandatory:
 *         - id (Int): Unique within the process; used in thread names.
 *         - kind (Kind): What the session runs.
 *         - serial (String?): adb serial for [Kind.ADB_SHELL] and [Kind.LOGCAT]; null otherwise.
 *         - defaultTitle (String): The tab title until the program sets one.
 *         - argv (Array<String>): The program and its arguments.
 *         - cwd (String): The working directory.
 *         - env (Array<String>): The environment, as "NAME=value" strings.
 *         - scrollbackRows (Int): How many rows of history the emulator keeps.
 *         - notices (Notices): The localized lines the session writes into its own screen.
 *         - callback (Callback): Told about output, title changes, the end and the bell.
 */
class TerminalSession(
    val id: Int,
    val kind: Kind,
    val serial: String?,
    private val defaultTitle: String,
    private val argv: Array<String>,
    private val cwd: String,
    private val env: Array<String>,
    scrollbackRows: Int,
    private val notices: Notices,
    private val callback: Callback,
) : TerminalEmulator.Client {

    enum class Kind { LOCAL_SHELL, ADB_SHELL, LOGCAT }

    /** Events of a session; called from the session's own threads. */
    interface Callback {
        fun onScreenChanged(session: TerminalSession)
        fun onTitleChanged(session: TerminalSession)
        fun onSessionFinished(session: TerminalSession)
        fun onBell(session: TerminalSession)
    }

    /** Localized lines the session writes into its own screen. */
    interface Notices {
        fun exited(code: Int): String
        fun killed(signal: Int): String
        fun startFailed(reason: String): String
        fun startupFailed(stage: Int, errno: Int): String
        fun startupStuck(stage: Int): String
        fun pressAnyKey(): String
    }

    val emulator = TerminalEmulator(INITIAL_COLUMNS, INITIAL_ROWS, scrollbackRows, this)

    @Volatile
    var exitCode: Int? = null
        private set
    val isRunning: Boolean get() = process != null && exitCode == null

    /** The title the program set (OSC 0/2), or the default title. */
    val title: String
        get() = synchronized(emulator) { emulator.title }.ifBlank { defaultTitle }

    @Volatile
    private var process: PtyProcess? = null
    private val writer: ExecutorService = Executors.newSingleThreadExecutor { task ->
        Thread(task, "pty-writer-$id").apply { isDaemon = true }
    }

    /** Last start-up step the child reported (see Pty.stageName). */
    @Volatile
    var startupStage = 0
        private set

    /** Null while the program is still starting. */
    @Volatile
    var startup: PtyProcess.Startup? = null
        private set

    // Diagnostics: the last bytes the program wrote, before the emulator interpreted them.
    private val rawTail = ByteArray(RAW_TAIL_SIZE)
    private var rawLength = 0
    private var rawStart = 0

    @Volatile
    var bytesRead = 0L
        private set

    /** The program's process id, or -1 before it started. */
    val pid: Int get() = process?.pid ?: -1

    /**
     * Starts the program and the threads that serve it. A program that cannot be started
     * finishes the session at once, with the reason on its screen.
     *
     * Parameters:
     *     Mandatory:
     *         - cols (Int): Terminal width in character columns.
     *         - rows (Int): Terminal height in character rows.
     * Raises:
     *     IllegalStateException: When the session was started already.
     */
    fun start(cols: Int, rows: Int) {
        check(process == null) { "already started" }
        synchronized(emulator) { emulator.resize(cols, rows) }
        val started = try {
            PtyProcess.start(argv[0], argv, cwd, env, rows, cols)
        } catch (error: IOException) {
            exitCode = START_FAILED_EXIT_CODE
            synchronized(emulator) { emulator.appendText(notices.startFailed(error.message ?: error.toString())) }
            callback.onScreenChanged(this)
            callback.onSessionFinished(this)
            return
        }
        process = started
        thread(name = "pty-startup-$id", isDaemon = true) { watchStartup(started) }
        thread(name = "pty-watchdog-$id", isDaemon = true) { reportStuckStartup() }
        val reader = thread(name = "pty-reader-$id", isDaemon = true) { readLoop(started) }
        thread(name = "pty-waiter-$id", isDaemon = true) { waitForExit(started, reader) }
    }

    /**
     * Follows the child's start-up steps and writes a start-up failure into the screen.
     *
     * Parameters:
     *     Mandatory:
     *         - started (PtyProcess): The process being started.
     */
    private fun watchStartup(started: PtyProcess) {
        val result = started.awaitStartup { stage -> startupStage = stage }
        startup = result
        if (result is PtyProcess.Startup.Failed) {
            synchronized(emulator) { emulator.appendText(notices.startupFailed(result.stage, result.errno)) }
            callback.onScreenChanged(this)
        }
    }

    /** Writes a notice into the screen when the program has not started after a while. */
    private fun reportStuckStartup() {
        Thread.sleep(STARTUP_TIMEOUT_MS)
        if (startup == null && exitCode == null) {
            synchronized(emulator) { emulator.appendText(notices.startupStuck(startupStage)) }
            callback.onScreenChanged(this)
        }
    }

    /**
     * Waits for the program to exit, then writes its exit code into the screen and finishes
     * the session.
     *
     * Parameters:
     *     Mandatory:
     *         - started (PtyProcess): The running process.
     *         - reader (Thread): The thread reading the program's output.
     */
    private fun waitForExit(started: PtyProcess, reader: Thread) {
        val code = started.waitFor()
        // Let the reader drain what the program printed last. A background process that
        // still holds the terminal open must not keep the session from finishing.
        reader.join(READER_DRAIN_MS)
        exitCode = code
        synchronized(emulator) {
            emulator.appendText(if (code >= 0) notices.exited(code) else notices.killed(-code))
            emulator.appendText(notices.pressAnyKey())
        }
        callback.onScreenChanged(this)
        callback.onSessionFinished(this)
        if (!reader.isAlive) started.close()
        writer.shutdown()
    }

    /**
     * Feeds the program's output into the emulator until the terminal closes.
     *
     * Parameters:
     *     Mandatory:
     *         - started (PtyProcess): The running process.
     */
    private fun readLoop(started: PtyProcess) {
        val buffer = ByteArray(READ_BUFFER_BYTES)
        while (true) {
            val count = try {
                started.input.read(buffer)
            } catch (_: IOException) {
                -1 // EIO once every slave descriptor is closed
            }
            if (count <= 0) break
            synchronized(emulator) {
                recordRaw(buffer, count)
                emulator.append(buffer, 0, count)
            }
            callback.onScreenChanged(this)
        }
    }

    /**
     * Keeps the last [RAW_TAIL_SIZE] output bytes for the diagnostics report.
     *
     * Parameters:
     *     Mandatory:
     *         - data (ByteArray): Bytes just read from the program.
     *         - count (Int): How many of them are valid.
     */
    private fun recordRaw(data: ByteArray, count: Int) {
        bytesRead += count
        val from = (count - RAW_TAIL_SIZE).coerceAtLeast(0)
        for (index in from until count) {
            rawTail[(rawStart + rawLength) % RAW_TAIL_SIZE] = data[index]
            if (rawLength < RAW_TAIL_SIZE) rawLength++ else rawStart = (rawStart + 1) % RAW_TAIL_SIZE
        }
    }

    /**
     * The last program output with control characters made visible.
     * Example: ESC [ 3 1 m -> "\e[31m"
     *
     * Returns:
     *     String: Up to the last 600 bytes; line feeds also start a new line.
     */
    fun rawTailEscaped(): String = synchronized(emulator) {
        val text = StringBuilder()
        for (index in 0 until rawLength) {
            val value = rawTail[(rawStart + index) % RAW_TAIL_SIZE].toInt() and BYTE_MASK
            when {
                value == ESC -> text.append("\\e")
                value == CARRIAGE_RETURN -> text.append("\\r")
                value == LINE_FEED -> text.append("\\n\n")
                value < FIRST_PRINTABLE || value == DELETE -> text.append("\\x%02x".format(value))
                else -> text.append(value.toChar())
            }
        }
        text.toString()
    }

    /**
     * Sends input to the program, on the writer thread. Safe from any thread; input after the
     * program exited is dropped.
     *
     * Parameters:
     *     Mandatory:
     *         - data (ByteArray): The bytes to send.
     */
    fun write(data: ByteArray) {
        val running = process ?: return
        if (exitCode != null || writer.isShutdown) return
        try {
            writer.execute {
                try {
                    running.output.write(data)
                } catch (_: IOException) {
                    // The program closed its terminal.
                }
            }
        } catch (_: RejectedExecutionException) {
            // The writer shut down in the meantime: the program has exited.
        }
    }

    /**
     * Sends text to the program, encoded as UTF-8.
     *
     * Parameters:
     *     Mandatory:
     *         - text (String): The text to send.
     */
    fun write(text: String) = write(text.toByteArray(Charsets.UTF_8))

    /**
     * Resizes the emulator and tells the program about the new size.
     *
     * Parameters:
     *     Mandatory:
     *         - cols (Int): New width in character columns.
     *         - rows (Int): New height in character rows.
     *         - widthPx (Int): New width in pixels.
     *         - heightPx (Int): New height in pixels.
     */
    fun resize(cols: Int, rows: Int, widthPx: Int, heightPx: Int) {
        synchronized(emulator) { emulator.resize(cols, rows) }
        if (exitCode == null) process?.resize(rows, cols, widthPx, heightPx)
        callback.onScreenChanged(this)
    }

    /** Hangs up the program; kills it if it is still running a few seconds later. */
    fun finish() {
        val running = process ?: return
        if (exitCode != null) return
        running.hangUp()
        thread(name = "pty-killer-$id", isDaemon = true) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(HANG_UP_GRACE_SECONDS)
            while (exitCode == null && System.nanoTime() < deadline) Thread.sleep(EXIT_POLL_MS)
            if (exitCode == null) running.kill()
        }
    }

    // TerminalEmulator.Client: called by the reader thread inside emulator.append().

    /**
     * Sends the emulator's answers (e.g. to a cursor position query) to the program.
     *
     * Parameters:
     *     Mandatory:
     *         - data (ByteArray): The answer.
     */
    override fun writeToProgram(data: ByteArray) = write(data)

    /**
     * The program set a new title.
     *
     * Parameters:
     *     Mandatory:
     *         - title (String): The new title (read it again through [title]).
     */
    override fun onTitleChanged(title: String) = callback.onTitleChanged(this)

    /** The program rang the bell (BEL). */
    override fun onBell() = callback.onBell(this)
}
