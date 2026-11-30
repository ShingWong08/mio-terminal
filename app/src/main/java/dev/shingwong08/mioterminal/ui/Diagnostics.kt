package dev.shingwong08.mioterminal.ui

import android.os.Build
import android.os.Process
import android.system.Os
import dev.shingwong08.mioterminal.adb.AdbBinary
import dev.shingwong08.mioterminal.pty.Pty
import dev.shingwong08.mioterminal.session.TerminalSession
import java.io.File

/** Children deeper than this are not listed (a shell running a pipeline is deep enough). */
private const val MAX_TREE_DEPTH = 3

/** At most this many file descriptors are listed per process. */
private const val MAX_FDS = 12

/** /proc/PID/stat has at least state, ppid, pgrp, session, tty_nr and tpgid after "(comm)". */
private const val MIN_STAT_FIELDS = 6
private const val LAST_STARTUP_STAGE = 9
private val STATUS_KEYS = listOf("State:", "SigPnd:", "ShdPnd:", "SigBlk:", "SigIgn:", "SigCgt:")

/**
 * A plain-text report about a session's process tree, for debugging on a real device.
 * Never throws: every probe that fails is reported as text instead.
 */
object Diagnostics {
    /**
     * Builds the report shown by "Diagnostics" in the menu.
     *
     * Parameters:
     *     Mandatory:
     *         - session (TerminalSession): The session to describe.
     *         - adb (AdbBinary.Status?): How adb runs, or null before it was set up.
     *         - crashLog (File): The last crash, appended when it exists.
     * Returns:
     *     String: Device, adb, terminal and session state, the process tree with its /proc
     *     details, and the program's last output.
     */
    fun report(session: TerminalSession, adb: AdbBinary.Status?, crashLog: File): String {
        val text = StringBuilder()
        try {
            text.appendReport(session, adb)
        } catch (error: Throwable) {
            text.appendLine().appendLine("diagnostics failed: ${error.stackTraceToString()}")
        }
        if (crashLog.exists()) {
            text.appendLine().appendLine("last crash:").append(read(crashLog.path))
        }
        return text.toString()
    }

    /**
     * Appends everything but the crash log.
     *
     * Parameters:
     *     Mandatory:
     *         - session (TerminalSession): The session to describe.
     *         - adb (AdbBinary.Status?): How adb runs.
     */
    private fun StringBuilder.appendReport(session: TerminalSession, adb: AdbBinary.Status?) {
        appendLine(
            "device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} " +
                "(API ${Build.VERSION.SDK_INT}), kernel ${System.getProperty("os.version")}",
        )
        appendLine("adb: mode=${adb?.mode} version=${adb?.version} path=${adb?.path}")
        adb?.linkerError?.let { error -> appendLine("adb linker error: $error") }
        appendLine("app: ${describeStat(Process.myPid())}")
        val emulator = session.emulator
        synchronized(emulator) {
            appendLine(
                "terminal: ${emulator.cols}x${emulator.rows} cursor=${emulator.cursorX},${emulator.cursorY} " +
                    "alt=${emulator.isAltScreen} history=${emulator.scrollbackRows}",
            )
        }
        appendLine("session: pid=${session.pid} running=${session.isRunning} exit=${session.exitCode} bytesRead=${session.bytesRead}")
        appendLine(
            "start-up: step ${session.startupStage}/$LAST_STARTUP_STAGE (${Pty.stageName(session.startupStage)}), " +
                "result=${session.startup ?: "still starting"}",
        )
        if (session.pid > 0) describeTree(session.pid, 0, children(session.pid, ownProcesses()))
        appendLine()
        appendLine("last output:")
        appendLine(session.rawTailEscaped())
    }

    /**
     * Appends a process and, below it, its children.
     *
     * Parameters:
     *     Mandatory:
     *         - pid (Int): The process.
     *         - depth (Int): 0 for the session's program; children are indented.
     *         - childPids (List<Int>): Its children.
     */
    private fun StringBuilder.describeTree(pid: Int, depth: Int, childPids: List<Int>) {
        val indent = "  ".repeat(depth)
        appendLine("$indent[$pid] ${cmdline(pid)}")
        appendLine("$indent  stat: ${describeStat(pid)}")
        appendLine("$indent  wchan: ${read("/proc/$pid/wchan")}")
        appendLine("$indent  syscall: ${read("/proc/$pid/syscall").trim()}")
        val status = read("/proc/$pid/status").lineSequence()
            .filter { eachLine -> STATUS_KEYS.any { eachKey -> eachLine.startsWith(eachKey) } }
            .joinToString(" | ") { eachLine -> eachLine.replace('\t', ' ') }
        appendLine("$indent  $status")
        appendLine("$indent  fds: ${fds(pid)}")
        if (depth < MAX_TREE_DEPTH) {
            val all = ownProcesses()
            for (eachChild in childPids) describeTree(eachChild, depth + 1, children(eachChild, all))
        }
    }

    /**
     * The fields after "(comm)" in /proc/PID/stat: state, ppid, pgrp, session, tty_nr, tpgid, ...
     * The command name can hold spaces and ")", so the fields start after the last ") ".
     *
     * Parameters:
     *     Mandatory:
     *         - pid (Int): The process.
     * Returns:
     *     List<String>?: The fields, or null when the file cannot be read or parsed.
     */
    private fun statFields(pid: Int): List<String>? {
        val stat = read("/proc/$pid/stat")
        if (stat.isEmpty() || !stat[0].isDigit()) return null
        val end = stat.lastIndexOf(") ")
        if (end < 0) return null
        return stat.substring(end + 2).trim().split(' ').takeIf { fields -> fields.size >= MIN_STAT_FIELDS }
    }

    /**
     * Parameters:
     *     Mandatory:
     *         - pid (Int): The process.
     * Returns:
     *     String: "state=S ppid=... pgrp=... session=... tty=... tpgid=...", or the raw text
     *     (or the error) when it cannot be parsed.
     */
    private fun describeStat(pid: Int): String {
        val fields = statFields(pid) ?: return read("/proc/$pid/stat").ifBlank { "unreadable" }
        return "state=${fields[0]} ppid=${fields[1]} pgrp=${fields[2]} session=${fields[3]} tty=${fields[4]} tpgid=${fields[5]}"
    }

    /**
     * Returns:
     *     Map<Int, Int>: pid to ppid of every process whose stat this app can read.
     */
    private fun ownProcesses(): Map<Int, Int> =
        File("/proc").list().orEmpty()
            .mapNotNull { eachName -> eachName.toIntOrNull() }
            .mapNotNull { eachPid -> statFields(eachPid)?.getOrNull(1)?.toIntOrNull()?.let { parent -> eachPid to parent } }
            .toMap()

    /**
     * Parameters:
     *     Mandatory:
     *         - pid (Int): A process.
     *         - all (Map<Int, Int>): pid to ppid, from [ownProcesses].
     * Returns:
     *     List<Int>: Its children, in pid order.
     */
    private fun children(pid: Int, all: Map<Int, Int>): List<Int> =
        all.filterValues { parent -> parent == pid }.keys.sorted()

    /**
     * Parameters:
     *     Mandatory:
     *         - pid (Int): A process.
     * Returns:
     *     String: Its command line, or its name when the command line is empty.
     */
    private fun cmdline(pid: Int): String =
        read("/proc/$pid/cmdline").replace('\u0000', ' ').trim().ifBlank { read("/proc/$pid/comm").trim() }

    /**
     * Parameters:
     *     Mandatory:
     *         - pid (Int): A process.
     * Returns:
     *     String: Its first 12 file descriptors and what they point to, e.g. "0=/dev/pts/0, ...".
     */
    private fun fds(pid: Int): String {
        val dir = File("/proc/$pid/fd")
        return dir.list().orEmpty()
            .mapNotNull { eachName -> eachName.toIntOrNull() }
            .sorted()
            .take(MAX_FDS)
            .joinToString(", ") { eachFd ->
                val target = try {
                    Os.readlink("/proc/$pid/fd/$eachFd")
                } catch (_: Exception) {
                    "?"
                }
                "$eachFd=$target"
            }
    }

    /**
     * Parameters:
     *     Mandatory:
     *         - path (String): A file, usually under /proc.
     * Returns:
     *     String: Its text, or "<Error: message>" when it cannot be read.
     */
    private fun read(path: String): String = try {
        File(path).readText()
    } catch (error: Exception) {
        "<${error.javaClass.simpleName}: ${error.message}>"
    }
}
