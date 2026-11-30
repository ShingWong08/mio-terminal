package dev.shingwong08.mioterminal.core

import android.content.Context
import java.io.File

/**
 * Where the app keeps its runtime files (docs/DESIGN.md section 4).
 *
 * Parameters:
 *     Mandatory:
 *         - context (Context): Any context of the app; it gives filesDir, cacheDir and the
 *           native library directory.
 */
class AppPaths(context: Context) {
    // /data/user/0/<pkg> is usually a symlink to /data/data/<pkg>. Using the real path keeps the
    // shell's $PWD and $HOME identical, so the prompt can show ~.
    val files: File = runCatching { context.filesDir.canonicalFile }.getOrDefault(context.filesDir)

    val adbDir = File(files, "adb")
    val adb = File(adbDir, "adb")
    val adbNew = File(adbDir, "adb.new")
    val adbBackup = File(adbDir, "adb.bak")
    val adbInfo = File(adbDir, "adb.json")

    /** First entry of the terminals' PATH; holds the `adb` link to the launcher. */
    val binDir = File(files, "bin")
    val adbLink = File(binDir, "adb")

    val home = File(files, "home")
    val shellRc = File(home, ".mkshrc")

    /** kitty.conf-style settings, editable from the shell as ~/.config/mio-terminal/terminal.conf. */
    val configFile = File(home, ".config/mio-terminal/terminal.conf")
    val tmp = File(context.cacheDir, "tmp")

    /** Unix socket of the adb server; inside filesDir, so only this app's uid can connect. */
    val serverSocket = File(files, "adb.sock")

    /** Stack trace of the last crash, shown in the diagnostics report. */
    val crashLog = File(files, "last-crash.txt")

    val nativeLibDir = File(context.applicationInfo.nativeLibraryDir)
    val launcher = File(nativeLibDir, "libadbexec.so")
    val bundledAdb = File(nativeLibDir, "libadb.so")

    /**
     * Creates the folders the app writes into. Folders that already exist are left alone.
     */
    fun ensureDirs() {
        for (eachDir in listOf(adbDir, binDir, home, File(home, ".android"), tmp)) {
            eachDir.mkdirs()
        }
    }
}
