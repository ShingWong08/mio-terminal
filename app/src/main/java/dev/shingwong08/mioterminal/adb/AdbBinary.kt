package dev.shingwong08.mioterminal.adb

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.annotation.WorkerThread
import dev.shingwong08.mioterminal.binary.ElfInspector
import dev.shingwong08.mioterminal.core.AppPaths
import dev.shingwong08.mioterminal.core.ProcessEnv
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** `adb version` prints a few lines at once; anything slower than this has hung. */
private const val VERSION_TIMEOUT_SECONDS = 10L
private const val COPY_BUFFER_BYTES = 64 * 1024

/** r-x for the owner only: the app runs the file, nobody else may touch it. */
private const val ADB_FILE_MODE = "500"
private const val OCTAL = 8
private const val DEFAULT_RC_ASSET = "default-mkshrc"
private const val VERSION_PREFIX = "Version "

/**
 * Decides which adb the app runs and how.
 *
 * The preferred adb is `filesDir/adb/adb` (updatable), loaded through the system linker. If the
 * system refuses that, the copy bundled in the APK (`nativeLibraryDir/libadb.so`) is executed
 * directly instead.
 *
 * Parameters:
 *     Mandatory:
 *         - context (Context): Gives access to the APK's assets (the default .mkshrc).
 *         - paths (AppPaths): Where the adb files, the launcher link and the home folder live.
 */
class AdbBinary(private val context: Context, private val paths: AppPaths) {
    enum class Mode { LINKER, DIRECT }

    data class Status(
        /** The adb that runs, or null if none works. */
        val path: String?,
        val mode: Mode,
        /** e.g. "37.0.0-android-17.0.0_r1", or null if unknown. */
        val version: String?,
        /** Why loading `filesDir/adb/adb` through the linker failed, if it did. */
        val linkerError: String?,
    ) {
        val linkerMode: Boolean get() = mode == Mode.LINKER
    }

    /** What `adb version` answered: the version when it worked, and the raw output. */
    private class Probe(val version: String?, val output: String)

    /**
     * Gets adb ready: creates the folders, links `bin/adb` to the launcher, writes the default
     * .mkshrc, installs the bundled adb on first start, then finds an adb that works.
     *
     * Returns:
     *     Status: The adb to run and how. Its path is null when neither the installed nor the
     *     bundled adb works; linkerError says why the linker way failed.
     */
    @WorkerThread
    fun prepare(): Status {
        paths.ensureDirs()
        linkLauncher()
        writeDefaultShellRc()

        var linkerError: String? = null
        if (!paths.adb.exists() && paths.bundledAdb.exists()) {
            try {
                installBundled()
            } catch (error: IOException) {
                linkerError = "install: ${error.message}"
            }
        }
        if (paths.adb.exists()) {
            val probe = probe(paths.adb, Mode.LINKER)
            if (probe.version != null) return Status(paths.adb.path, Mode.LINKER, probe.version, null)
            linkerError = probe.output.ifBlank { "no output" }
        }
        if (paths.bundledAdb.exists()) {
            val probe = probe(paths.bundledAdb, Mode.DIRECT)
            if (probe.version != null) {
                return Status(paths.bundledAdb.path, Mode.DIRECT, probe.version, linkerError)
            }
        }
        return Status(null, Mode.LINKER, null, linkerError ?: "no adb in the APK and none installed")
    }

    /**
     * Points `filesDir/bin/adb` at the launcher. Redone on every start because nativeLibraryDir
     * changes when the app is updated.
     */
    private fun linkLauncher() {
        val link = paths.adbLink
        try {
            if (link.exists() || isSymlink(link)) link.delete()
            Os.symlink(paths.launcher.path, link.path)
        } catch (_: ErrnoException) {
            // Without the link, `adb` typed in a shell is not found; everything else still works.
        }
    }

    /**
     * Tells whether a path is a symbolic link, including one whose target is gone (for which
     * File.exists() is false).
     *
     * Parameters:
     *     Mandatory:
     *         - file (File): The path to check.
     * Returns:
     *     Boolean: true for a symbolic link; false for anything else or when it does not exist.
     */
    private fun isSymlink(file: File): Boolean = try {
        OsConstants.S_ISLNK(Os.lstat(file.path).st_mode)
    } catch (_: ErrnoException) {
        false
    }

    /**
     * Writes the default .mkshrc, or replaces an untouched default of version 0.1.0. A file the
     * user edited is never overwritten.
     */
    private fun writeDefaultShellRc() {
        val current = if (paths.shellRc.exists()) runCatching { paths.shellRc.readText() }.getOrNull() else null
        if (current != null && current.trim() != DEFAULT_RC_V1) return
        runCatching {
            val text = context.assets.open(DEFAULT_RC_ASSET).use { stream -> stream.readBytes().decodeToString() }
            paths.shellRc.writeText(text)
        }
    }

    /**
     * Copies the APK's adb to `filesDir/adb/adb`, after checking that it is an AArch64 PIE that
     * fits the page size. The copy is written next to the target and renamed, so a half-written
     * file never takes its place.
     *
     * Raises:
     *     IOException: When the copy fails, the file is not a usable adb, or it cannot be made
     *     executable.
     */
    @Throws(IOException::class)
    private fun installBundled() {
        paths.adbNew.delete()
        paths.bundledAdb.inputStream().use { input ->
            paths.adbNew.outputStream().use { output -> input.copyTo(output, COPY_BUFFER_BYTES) }
        }
        val elf = ElfInspector.check(readHead(paths.adbNew), Os.sysconf(OsConstants._SC_PAGESIZE))
        if (!elf.ok) {
            paths.adbNew.delete()
            throw IOException("bundled adb rejected: ${elf.problem}")
        }
        try {
            Os.chmod(paths.adbNew.path, ADB_FILE_MODE.toInt(OCTAL))
            Os.rename(paths.adbNew.path, paths.adb.path)
        } catch (error: ErrnoException) {
            paths.adbNew.delete()
            throw IOException(error)
        }
    }

    /**
     * Reads the start of a file, enough for ElfInspector to see the ELF and program headers.
     *
     * Parameters:
     *     Mandatory:
     *         - file (File): The file to read.
     * Returns:
     *     ByteArray: Up to ElfInspector.HEADER_BYTES bytes; fewer when the file is shorter.
     */
    private fun readHead(file: File): ByteArray = file.inputStream().use { input ->
        val buffer = ByteArray(ElfInspector.HEADER_BYTES)
        var filled = 0
        while (filled < buffer.size) {
            val count = input.read(buffer, filled, buffer.size - filled)
            if (count < 0) break
            filled += count
        }
        buffer.copyOf(filled)
    }

    /**
     * Runs `adb version` the way the launcher would, to find out whether this adb works.
     *
     * Parameters:
     *     Mandatory:
     *         - adb (File): The adb to try.
     *         - mode (Mode): LINKER to load it through /system/bin/linker64, DIRECT to execute it.
     * Returns:
     *     Probe: version is set when adb answered like adb ("unknown" if no version line was
     *     found), null otherwise; output holds what it printed or why it could not start.
     */
    private fun probe(adb: File, mode: Mode): Probe {
        val command = if (mode == Mode.LINKER) listOf(LINKER, adb.path, "version") else listOf(adb.path, "version")
        return try {
            val builder = ProcessBuilder(command).redirectErrorStream(true).directory(paths.home)
            builder.environment().putAll(ProcessEnv.build(paths, adb.path, mode == Mode.LINKER))
            val process = builder.start()
            // `adb version` prints a few lines, far below the pipe buffer, so waiting first is safe.
            if (!process.waitFor(VERSION_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                return Probe(null, "timed out")
            }
            val output = process.inputStream.bufferedReader().readText()
            val works = process.exitValue() == 0 && output.contains("Android Debug Bridge")
            Probe(if (works) parseVersion(output) ?: "unknown" else null, output.trim())
        } catch (error: IOException) {
            Probe(null, error.message ?: error.toString())
        }
    }

    companion object {
        const val LINKER = "/system/bin/linker64"

        /** The .mkshrc written by version 0.1.0, replaced by assets/default-mkshrc if unchanged. */
        private const val DEFAULT_RC_V1 =
            "# Mio Terminal: read by every interactive shell (\$ENV). Edit freely.\n" +
                "[ -r /system/etc/mkshrc ] && . /system/etc/mkshrc"

        /**
         * Finds the version in the output of `adb version`.
         * Example: "Version 37.0.0-android-17.0.0_r1" -> "37.0.0-android-17.0.0_r1"
         *
         * Parameters:
         *     Mandatory:
         *         - output (String): Everything `adb version` printed.
         * Returns:
         *     String?: The version, or null when there is no "Version " line.
         */
        fun parseVersion(output: String): String? =
            output.lineSequence()
                .map { eachLine -> eachLine.trim() }
                .firstOrNull { eachLine -> eachLine.startsWith(VERSION_PREFIX) }
                ?.removePrefix(VERSION_PREFIX)
                ?.trim()
    }
}
