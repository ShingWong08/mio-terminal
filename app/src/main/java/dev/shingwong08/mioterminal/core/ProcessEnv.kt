package dev.shingwong08.mioterminal.core

/** Used when the app's own environment has no PATH (it normally has one). */
private const val FALLBACK_SYSTEM_PATH =
    "/product/bin:/apex/com.android.runtime/bin:/system/bin:/system/xbin:/vendor/bin"
private const val TERMINAL_TYPE = "xterm-256color"
private const val LOCALE = "en_US.UTF-8"
private const val SYSTEM_SHELL = "/system/bin/sh"

/** Environment for every process the app starts: shells, adb, and the adb launcher. */
object ProcessEnv {
    /**
     * Builds the environment: the app's own variables plus the terminal, home and adb ones.
     *
     * Parameters:
     *     Mandatory:
     *         - paths (AppPaths): Where the app keeps its files (bin, home, tmp, the adb socket).
     *         - adbPath (String?): The adb the launcher should run (MIO_ADB), or null when there
     *           is none yet. See app/src/main/cpp/adbexec.c.
     *         - linkerMode (Boolean): true to run adb through /system/bin/linker64, false to run
     *           it directly (MIO_ADB_MODE).
     * Returns:
     *     Map<String, String>: Variable names to values, in a stable order.
     */
    fun build(paths: AppPaths, adbPath: String?, linkerMode: Boolean): Map<String, String> {
        val environment = LinkedHashMap<String, String>(System.getenv())
        val systemPath = System.getenv("PATH") ?: FALLBACK_SYSTEM_PATH
        environment["PATH"] = "${paths.binDir.path}:$systemPath"
        environment["HOME"] = paths.home.path
        environment["TMPDIR"] = paths.tmp.path
        environment["TERM"] = TERMINAL_TYPE
        environment["COLORTERM"] = "truecolor"
        environment["LANG"] = LOCALE
        environment["SHELL"] = SYSTEM_SHELL
        environment["ENV"] = paths.shellRc.path
        environment["ADB_SERVER_SOCKET"] = "localfilesystem:${paths.serverSocket.path}"
        if (adbPath != null) environment["MIO_ADB"] = adbPath
        environment["MIO_ADB_MODE"] = if (linkerMode) "linker" else "direct"
        return environment
    }

    /**
     * Turns the environment into the "NAME=value" strings execve() expects.
     *
     * Parameters:
     *     Mandatory:
     *         - environment (Map<String, String>): As returned by [build].
     * Returns:
     *     Array<String>: One "NAME=value" string per variable.
     */
    fun toArray(environment: Map<String, String>): Array<String> =
        environment.map { (eachName, eachValue) -> "$eachName=$eachValue" }.toTypedArray()
}
