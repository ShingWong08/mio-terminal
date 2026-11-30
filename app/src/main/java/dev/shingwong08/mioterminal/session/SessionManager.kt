package dev.shingwong08.mioterminal.session

import android.content.Context
import dev.shingwong08.mioterminal.R
import dev.shingwong08.mioterminal.adb.AdbBinary
import dev.shingwong08.mioterminal.core.AppPaths
import dev.shingwong08.mioterminal.core.ProcessEnv
import dev.shingwong08.mioterminal.pty.Pty
import dev.shingwong08.mioterminal.service.SessionService
import dev.shingwong08.mioterminal.session.TerminalSession.Kind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Interactive because stdin is a terminal; it reads $ENV (filesDir/home/.mkshrc). */
private const val LOCAL_SHELL = "/system/bin/sh"

/**
 * The terminal sessions (tabs) of this process. Sessions outlive activities; SessionService keeps
 * the process alive while any exist.
 *
 * Parameters:
 *     Mandatory:
 *         - context (Context): For strings and for starting SessionService.
 *         - paths (AppPaths): Where the launcher and the home folder are.
 *         - scrollbackRows (() -> Int): History rows for new sessions (from the configuration).
 */
class SessionManager(
    private val context: Context,
    private val paths: AppPaths,
    private val scrollbackRows: () -> Int,
) : TerminalSession.Callback {
    private val mutableSessions = MutableStateFlow<List<TerminalSession>>(emptyList())
    val sessions: StateFlow<List<TerminalSession>> = mutableSessions.asStateFlow()

    /** Receives session events; set by the visible terminal screen. */
    @Volatile
    var listener: TerminalSession.Callback? = null

    private var nextId = 1

    private val notices = object : TerminalSession.Notices {
        override fun exited(code: Int) = noticeLine(context.getString(R.string.session_exited, code))
        override fun killed(signal: Int) = noticeLine(context.getString(R.string.session_killed, signal))
        override fun startFailed(reason: String) = noticeLine(context.getString(R.string.session_start_failed, reason))
        override fun startupFailed(stage: Int, errno: Int) =
            noticeLine(context.getString(R.string.session_startup_failed, stage, Pty.stageName(stage), errno))

        override fun startupStuck(stage: Int) =
            noticeLine(context.getString(R.string.session_startup_stuck, stage, Pty.stageName(stage)))

        override fun pressAnyKey() = context.getString(R.string.session_press_any_key) + "\r\n"

        /**
         * Puts a notice on a line of its own, after whatever the program printed.
         *
         * Parameters:
         *     Mandatory:
         *         - text (String): The notice.
         * Returns:
         *     String: The notice between two CR LF pairs.
         */
        private fun noticeLine(text: String) = "\r\n$text\r\n"
    }

    /**
     * Opens a tab with the device's own shell (/system/bin/sh, the app's permissions).
     *
     * Parameters:
     *     Mandatory:
     *         - adb (AdbBinary.Status): Which adb `adb` typed in the shell runs.
     *         - cols (Int): Terminal width in character columns.
     *         - rows (Int): Terminal height in character rows.
     *     Optional:
     *         - replacing (TerminalSession?): A finished tab to replace in place.
     *     Default:
     *         - replacing: null (a new tab at the end)
     * Returns:
     *     TerminalSession: The new, started session.
     */
    fun createLocalShell(adb: AdbBinary.Status, cols: Int, rows: Int, replacing: TerminalSession? = null): TerminalSession =
        create(
            Kind.LOCAL_SHELL, null, context.getString(R.string.title_local_shell),
            arrayOf(LOCAL_SHELL), adb, cols, rows, replacing,
        )

    /**
     * Opens a tab with `adb shell` on the connected device (shell user permissions).
     *
     * Parameters:
     *     Mandatory:
     *         - adb (AdbBinary.Status): Which adb to run.
     *         - serial (String): The connected device.
     *         - cols (Int): Terminal width in character columns.
     *         - rows (Int): Terminal height in character rows.
     *     Optional:
     *         - replacing (TerminalSession?): A finished tab to replace in place.
     *     Default:
     *         - replacing: null (a new tab at the end)
     * Returns:
     *     TerminalSession: The new, started session.
     */
    fun createAdbShell(adb: AdbBinary.Status, serial: String, cols: Int, rows: Int, replacing: TerminalSession? = null): TerminalSession =
        create(
            Kind.ADB_SHELL, serial, context.getString(R.string.title_adb_shell),
            arrayOf(paths.launcher.path, "-s", serial, "shell"), adb, cols, rows, replacing,
        )

    /**
     * Opens a tab with `adb logcat` (colored) on the connected device.
     *
     * Parameters:
     *     Mandatory:
     *         - adb (AdbBinary.Status): Which adb to run.
     *         - serial (String): The connected device.
     *         - cols (Int): Terminal width in character columns.
     *         - rows (Int): Terminal height in character rows.
     *     Optional:
     *         - replacing (TerminalSession?): A finished tab to replace in place.
     *     Default:
     *         - replacing: null (a new tab at the end)
     * Returns:
     *     TerminalSession: The new, started session.
     */
    fun createLogcat(adb: AdbBinary.Status, serial: String, cols: Int, rows: Int, replacing: TerminalSession? = null): TerminalSession =
        create(
            Kind.LOGCAT, serial, context.getString(R.string.title_logcat),
            arrayOf(paths.launcher.path, "-s", serial, "logcat", "-v", "color"), adb, cols, rows, replacing,
        )

    /**
     * Creates and starts a session, adds it to [sessions] and keeps the process alive.
     *
     * Parameters:
     *     Mandatory:
     *         - kind (Kind): What the session runs.
     *         - serial (String?): The adb serial, or null for a local shell.
     *         - title (String): The tab title until the program sets one.
     *         - argv (Array<String>): The program and its arguments.
     *         - adb (AdbBinary.Status): Which adb the environment points to.
     *         - cols (Int): Terminal width in character columns.
     *         - rows (Int): Terminal height in character rows.
     *         - replacing (TerminalSession?): A session to replace in place (it is finished), or
     *           null to add a new tab.
     * Returns:
     *     TerminalSession: The new, started session.
     */
    private fun create(
        kind: Kind,
        serial: String?,
        title: String,
        argv: Array<String>,
        adb: AdbBinary.Status,
        cols: Int,
        rows: Int,
        replacing: TerminalSession?,
    ): TerminalSession {
        val environment = ProcessEnv.build(paths, adb.path, adb.linkerMode)
        val session = TerminalSession(
            id = nextId++,
            kind = kind,
            serial = serial,
            defaultTitle = title,
            argv = argv,
            cwd = paths.home.path,
            env = ProcessEnv.toArray(environment),
            scrollbackRows = scrollbackRows(),
            notices = notices,
            callback = this,
        )
        mutableSessions.update { current ->
            if (replacing != null && replacing in current) {
                current.map { eachSession -> if (eachSession === replacing) session else eachSession }
            } else {
                current + session
            }
        }
        replacing?.finish()
        SessionService.ensureRunning(context)
        session.start(cols, rows)
        return session
    }

    /**
     * Closes a tab: ends its program and removes it from [sessions].
     *
     * Parameters:
     *     Mandatory:
     *         - session (TerminalSession): The session to close.
     */
    fun remove(session: TerminalSession) {
        session.finish()
        mutableSessions.update { current -> current - session }
    }

    /** Closes every tab ("Exit"). */
    fun finishAll() {
        val all = mutableSessions.value
        mutableSessions.value = emptyList()
        all.forEach { eachSession -> eachSession.finish() }
    }

    // TerminalSession.Callback: passed on to the visible screen, if there is one.

    override fun onScreenChanged(session: TerminalSession) {
        listener?.onScreenChanged(session)
    }

    override fun onTitleChanged(session: TerminalSession) {
        listener?.onTitleChanged(session)
    }

    override fun onSessionFinished(session: TerminalSession) {
        listener?.onSessionFinished(session)
    }

    override fun onBell(session: TerminalSession) {
        listener?.onBell(session)
    }
}
