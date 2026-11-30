package dev.shingwong08.mioterminal.pty

import android.os.ParcelFileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

private const val END_OF_FILE = -1

// Order of the numbers createSession() returns.
private const val RESULT_MASTER_FD = 0
private const val RESULT_PID = 1
private const val RESULT_STARTUP_FD = 2

/**
 * A process running on a pseudo-terminal; [input] and [output] are the terminal's master side.
 *
 * Parameters:
 *     Mandatory:
 *         - pid (Int): The process id of the program.
 *         - master (ParcelFileDescriptor): The master side of the pseudo-terminal.
 *         - startup (ParcelFileDescriptor): The pipe the child reports its start-up steps on.
 */
class PtyProcess private constructor(
    val pid: Int,
    private val master: ParcelFileDescriptor,
    private val startup: ParcelFileDescriptor,
) {
    val input = FileInputStream(master.fileDescriptor)
    val output = FileOutputStream(master.fileDescriptor)

    sealed interface Startup {
        /** execve() succeeded: the program is running. */
        data object Started : Startup

        /** The child reported an error at [stage]. */
        data class Failed(val stage: Int, val errno: Int) : Startup

        /** The pipe closed without a result (the child died during start-up). */
        data class Lost(val stage: Int) : Startup
    }

    /**
     * Blocks until the program started or failed to, reading the child's start-up pipe.
     *
     * Parameters:
     *     Mandatory:
     *         - onStage ((Int) -> Unit): Called with every step the child reports (1 - 9).
     * Returns:
     *     Startup: Started when execve() succeeded, Failed with the step and errno the child
     *     reported, or Lost when the pipe closed before execve().
     */
    fun awaitStartup(onStage: (Int) -> Unit): Startup {
        var stage = 0
        ParcelFileDescriptor.AutoCloseInputStream(startup).use { stream ->
            while (true) {
                when (val value = readByte(stream)) {
                    END_OF_FILE -> return if (stage == Pty.STAGE_EXEC) Startup.Started else Startup.Lost(stage)
                    Pty.STAGE_EXEC_FAILED -> return Startup.Failed(stage, readByte(stream))
                    else -> {
                        stage = value
                        onStage(value)
                    }
                }
            }
        }
    }

    /**
     * Reads one byte of the start-up pipe.
     *
     * Parameters:
     *     Mandatory:
     *         - stream (ParcelFileDescriptor.AutoCloseInputStream): The pipe.
     * Returns:
     *     Int: The byte (0 - 255), or -1 at the end of the pipe or on a read error.
     */
    private fun readByte(stream: ParcelFileDescriptor.AutoCloseInputStream): Int = try {
        stream.read()
    } catch (_: IOException) {
        END_OF_FILE
    }

    /**
     * Tells the program its terminal changed size.
     *
     * Parameters:
     *     Mandatory:
     *         - rows (Int): New height in character rows.
     *         - cols (Int): New width in character columns.
     *         - widthPx (Int): New width in pixels.
     *         - heightPx (Int): New height in pixels.
     */
    fun resize(rows: Int, cols: Int, widthPx: Int, heightPx: Int) {
        Pty.setWindowSize(master.fd, rows, cols, widthPx, heightPx)
    }

    /**
     * Blocks until the program exits.
     *
     * Returns:
     *     Int: Its exit code, or minus the signal number when a signal killed it.
     */
    fun waitFor(): Int = Pty.waitFor(pid)

    /** Hangs up the terminal (SIGHUP to the program's process group), like closing a window. */
    fun hangUp() = Pty.signalGroup(pid, Pty.SIGHUP)

    /** Kills the program's process group (SIGKILL), for a program that ignores the hang-up. */
    fun kill() = Pty.signalGroup(pid, Pty.SIGKILL)

    /** Closes the master side. Call once the reader has finished. */
    fun close() {
        try {
            master.close()
        } catch (_: IOException) {
            // Already closed.
        }
    }

    companion object {
        /**
         * Starts a program on a new pseudo-terminal.
         *
         * Parameters:
         *     Mandatory:
         *         - executable (String): The file to run.
         *         - argv (Array<String>): The arguments, including argv[0].
         *         - cwd (String): The working directory of the program.
         *         - env (Array<String>): The environment, as "NAME=value" strings.
         *         - rows (Int): Terminal height in character rows.
         *         - cols (Int): Terminal width in character columns.
         * Returns:
         *     PtyProcess: The running process; call awaitStartup() to learn whether execve()
         *     worked.
         * Raises:
         *     IOException: When the pseudo-terminal or the process cannot be created.
         */
        @Throws(IOException::class)
        fun start(
            executable: String,
            argv: Array<String>,
            cwd: String,
            env: Array<String>,
            rows: Int,
            cols: Int,
        ): PtyProcess {
            val result = Pty.createSession(executable, argv, cwd, env, rows, cols)
            return PtyProcess(
                result[RESULT_PID],
                ParcelFileDescriptor.adoptFd(result[RESULT_MASTER_FD]),
                ParcelFileDescriptor.adoptFd(result[RESULT_STARTUP_FD]),
            )
        }
    }
}
