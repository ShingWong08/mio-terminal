package dev.shingwong08.mioterminal.pty

/**
 * JNI entry points of libpty.so (app/src/main/cpp/pty.c). The function names must stay as they
 * are: the C side is found by "Java_dev_shingwong08_mioterminal_pty_Pty_<name>".
 */
object Pty {
    init {
        System.loadLibrary("pty")
    }

    const val SIGHUP = 1
    const val SIGKILL = 9

    /** Start-up steps of the child, as reported on startupFd (see pty.c). */
    const val STAGE_EXEC = 9
    const val STAGE_EXEC_FAILED = 255

    /**
     * Starts a program on a new pseudo-terminal.
     *
     * Parameters:
     *     Mandatory:
     *         - command (String): The file to execute.
     *         - argv (Array<String>): The arguments, including argv[0].
     *         - cwd (String): The working directory of the program.
     *         - env (Array<String>): The environment, as "NAME=value" strings.
     *         - rows (Int): Terminal height in character rows.
     *         - cols (Int): Terminal width in character columns.
     * Returns:
     *     IntArray: [masterFd, pid, startupFd]. startupFd yields one byte per start-up step and
     *     reaches end-of-file when execve() succeeded.
     * Raises:
     *     IOException: When the pseudo-terminal or the process cannot be created.
     */
    @JvmStatic
    external fun createSession(
        command: String,
        argv: Array<String>,
        cwd: String,
        env: Array<String>,
        rows: Int,
        cols: Int,
    ): IntArray

    /**
     * Tells the program its terminal changed size (TIOCSWINSZ, which sends it SIGWINCH).
     *
     * Parameters:
     *     Mandatory:
     *         - fd (Int): The master side of the pseudo-terminal.
     *         - rows (Int): New height in character rows.
     *         - cols (Int): New width in character columns.
     *         - widthPx (Int): New width in pixels.
     *         - heightPx (Int): New height in pixels.
     */
    @JvmStatic
    external fun setWindowSize(fd: Int, rows: Int, cols: Int, widthPx: Int, heightPx: Int)

    /**
     * Blocks until a process exits.
     *
     * Parameters:
     *     Mandatory:
     *         - pid (Int): The process to wait for.
     * Returns:
     *     Int: Its exit code, or minus the signal number when a signal killed it.
     */
    @JvmStatic
    external fun waitFor(pid: Int): Int

    /**
     * Sends a signal to the process group a process leads (the program and its children).
     *
     * Parameters:
     *     Mandatory:
     *         - pid (Int): The leader of the group.
     *         - signal (Int): The signal, e.g. [SIGHUP].
     */
    @JvmStatic
    external fun signalGroup(pid: Int, signal: Int)

    /**
     * Describes a start-up step for the diagnostics report and start-up error messages.
     *
     * Parameters:
     *     Mandatory:
     *         - stage (Int): The step the child reported (0 - 9).
     * Returns:
     *     String: What the child had done at that step, e.g. "terminal opened".
     */
    fun stageName(stage: Int): String = when (stage) {
        0 -> "not forked yet"
        1 -> "forked"
        2 -> "signals reset"
        3 -> "new session"
        4 -> "terminal opened"
        5 -> "controlling terminal set"
        6 -> "stdin/stdout/stderr connected"
        7 -> "other file descriptors closed"
        8 -> "working directory set"
        9 -> "execve called"
        else -> "step $stage"
    }
}
