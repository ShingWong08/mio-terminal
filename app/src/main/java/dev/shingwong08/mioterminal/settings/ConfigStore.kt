package dev.shingwong08.mioterminal.settings

import android.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException

/**
 * Owns the configuration file (`~/.config/mio-terminal/terminal.conf`). The file is the single
 * source of truth: the settings screen edits it line by line, and edits made with other tools
 * are picked up by [reloadIfChanged].
 *
 * Parameters:
 *     Mandatory:
 *         - file (File): The configuration file. It is created with the documented defaults when
 *           it does not exist, and upgraded once when an older version wrote it.
 */
class ConfigStore(private val file: File) {
    private val mutableConfig: MutableStateFlow<TerminalConfig>

    /** The parsed configuration; updated whenever the file changes. */
    val config: StateFlow<TerminalConfig>

    /** lastModified() of the file when it was last read or written. */
    private var loadedStamp = -1L

    init {
        try {
            if (!file.exists()) {
                file.parentFile?.mkdirs()
                write(ConfigFile.template())
            } else {
                // One-time upgrade of files written by older versions (new defaults, removed keys).
                val current = file.readText()
                val migrated = ConfigFile.migrate(current)
                if (migrated != current) write(migrated)
            }
        } catch (_: IOException) {
            // Unreadable or unwritable: the defaults are used and the next write tries again.
        }
        mutableConfig = MutableStateFlow(load())
        config = mutableConfig.asStateFlow()
    }

    /**
     * The file's text as it is now.
     *
     * Returns:
     *     String: The text, or the default template when the file cannot be read.
     */
    @Synchronized
    fun text(): String = try {
        file.readText()
    } catch (_: IOException) {
        ConfigFile.template()
    }

    /**
     * Reads and parses the file.
     *
     * Returns:
     *     TerminalConfig: The parsed values; unknown or invalid lines keep their defaults.
     */
    @Synchronized
    private fun load(): TerminalConfig {
        val result = ConfigFile.parse(text())
        loadedStamp = file.lastModified()
        return result.config
    }

    /** Re-reads the file if something else changed it. Cheap: one stat() when unchanged. */
    fun reloadIfChanged() {
        if (file.lastModified() != loadedStamp) mutableConfig.value = load()
    }

    /**
     * Sets one option, editing its line in place so the rest of the file stays as it was.
     *
     * Parameters:
     *     Mandatory:
     *         - key (String): The option, e.g. "font_size".
     *         - value (String?): The new value as it is written in the file, or null to remove
     *           the line (the default then applies).
     */
    @Synchronized
    fun set(key: String, value: String?) {
        val current = text()
        val updated = ConfigFile.setValue(current, key, value)
        if (updated != current) saveText(updated) // a Slider may report the same value twice
    }

    /**
     * Replaces every line of an option that may appear several times (extra_keys).
     *
     * Parameters:
     *     Mandatory:
     *         - key (String): The option.
     *         - values (List<String>): One value per line, in order.
     */
    @Synchronized
    fun setLines(key: String, values: List<String>) {
        val current = text()
        val updated = ConfigFile.setLines(current, key, values)
        if (updated != current) saveText(updated)
    }

    /**
     * Saves a whole new text as the file and applies it (the config editor's Save).
     *
     * Parameters:
     *     Mandatory:
     *         - input (String): The new text.
     * Returns:
     *     List<String>: The parser's warnings (unknown options, invalid values); empty if none.
     */
    @Synchronized
    fun saveText(input: String): List<String> {
        // Without the marker the next start would treat the file as version 1 and migrate it.
        val text = if (input.contains(ConfigFile.VERSION_MARKER)) input else ConfigFile.VERSION_MARKER + "\n" + input
        try {
            write(text)
        } catch (_: IOException) {
            // The values still apply until the app restarts.
        }
        val result = ConfigFile.parse(text)
        mutableConfig.value = result.config
        return result.warnings
    }

    /** Puts every option back to its default (rewrites the documented template). */
    fun reset() {
        saveText(ConfigFile.template())
    }

    /**
     * Writes the file atomically: a reader sees the old text or the new one, never half of it.
     *
     * Parameters:
     *     Mandatory:
     *         - text (String): The whole file.
     * Raises:
     *     IOException: When the file cannot be written.
     */
    private fun write(text: String) {
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(text.toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (error: IOException) {
            atomic.failWrite(stream)
            throw error
        }
        loadedStamp = file.lastModified()
    }
}
