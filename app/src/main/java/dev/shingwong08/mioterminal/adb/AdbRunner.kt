package dev.shingwong08.mioterminal.adb

import dev.shingwong08.mioterminal.core.AppPaths
import dev.shingwong08.mioterminal.core.ProcessEnv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private const val DEFAULT_TIMEOUT_MS = 15_000L
private const val READ_BUFFER_CHARS = 4096

/** How long to wait for the reader thread after adb exits, for the last of its output. */
private const val READER_JOIN_MS = 500L

/** Exit code reported when adb could not start or was killed for taking too long. */
private const val NO_EXIT_CODE = -1

/**
 * Runs non-interactive adb commands through the launcher (which starts the server if needed).
 *
 * Parameters:
 *     Mandatory:
 *         - paths (AppPaths): Where the launcher and the home folder are.
 *         - status (AdbBinary.Status): Which adb the launcher runs, and how.
 */
class AdbRunner(private val paths: AppPaths, private val status: AdbBinary.Status) {
    class Result(val exitCode: Int, val output: String) {
        val ok: Boolean get() = exitCode == 0
    }

    /**
     * Runs one adb command and collects everything it prints (stdout and stderr together).
     *
     * Parameters:
     *     Mandatory:
     *         - args (vararg String): The adb arguments, e.g. "connect", "127.0.0.1:37123".
     *     Optional:
     *         - timeoutMs (Long): How long the command may run before it is killed.
     *     Default:
     *         - timeoutMs: 15000
     * Returns:
     *     Result: The exit code (-1 when adb could not start or timed out) and the trimmed
     *     output (the error message when it could not start).
     */
    suspend fun run(vararg args: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): Result = withContext(Dispatchers.IO) {
        val builder = ProcessBuilder(listOf(paths.launcher.path) + args).redirectErrorStream(true).directory(paths.home)
        builder.environment().putAll(ProcessEnv.build(paths, status.path, status.linkerMode))
        val process = try {
            builder.start()
        } catch (error: IOException) {
            return@withContext Result(NO_EXIT_CODE, error.message ?: error.toString())
        }
        // Read on a separate thread: a command that prints more than the pipe buffer would
        // otherwise block forever while we wait for it to exit.
        val output = StringBuilder()
        val reader = thread(name = "adb-output", isDaemon = true) {
            try {
                process.inputStream.bufferedReader().use { stream ->
                    val buffer = CharArray(READ_BUFFER_CHARS)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        synchronized(output) { output.append(buffer, 0, count) }
                    }
                }
            } catch (_: IOException) {
                // The process was killed; keep what was read so far.
            }
        }
        val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!finished) process.destroyForcibly()
        reader.join(READER_JOIN_MS)
        Result(if (finished) process.exitValue() else NO_EXIT_CODE, synchronized(output) { output.toString() }.trim())
    }
}
