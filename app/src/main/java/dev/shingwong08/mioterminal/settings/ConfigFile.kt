package dev.shingwong08.mioterminal.settings

import dev.shingwong08.mioterminal.settings.TerminalConfig.Bell
import dev.shingwong08.mioterminal.settings.TerminalConfig.CursorShape
import dev.shingwong08.mioterminal.settings.TerminalConfig.Edge
import dev.shingwong08.mioterminal.settings.TerminalConfig.UiColors
import java.util.Locale

private const val COMMENT = "#"
private const val MIN_LINE_SPACING = 0.7f
private const val MAX_LINE_SPACING = 2f
private const val MIN_SCROLLBACK = 100
private const val MAX_SCROLLBACK = 100_000
private const val ANSI_COLOR_COUNT = 16
private const val COLOR_KEY_PREFIX = "color"
private const val OPAQUE = 0xFF000000.toInt()
private const val RGB_MASK = 0xFFFFFF
private const val HEX = 16

// Defaults of the version 2 migration (the defaults the user chose for the redesign).
private const val V2_WINDOW_PADDING = 12

// Example values shown in the template for the single-color overrides (the Default theme's).
private const val EXAMPLE_FOREGROUND = 0xD7DAE0
private const val EXAMPLE_BACKGROUND = 0x16181D
private const val EXAMPLE_CURSOR = 0x7CC4FF
private const val EXAMPLE_SELECTION = 0x3E4451

/**
 * The kitty.conf-like text format: one `key value` per line, `#` starts a comment, a key that
 * appears twice takes the last value (`extra_keys` adds one key row per line).
 *
 * The settings screen edits this text line by line ([setValue], [setLines]), so comments and
 * ordering the user wrote by hand survive.
 */
object ConfigFile {
    data class Result(val config: TerminalConfig, val warnings: List<String>)

    /** Written into every file; files without it come from version 1 and get [migrate]d. */
    const val VERSION_MARKER = "# mio-terminal-config 2"

    private val KNOWN_KEYS = setOf(
        "theme", "foreground", "background", "cursor", "selection_background",
        "bold_is_bright", "ui_colors", "font_family", "font_size", "line_spacing",
        "ui_font_family", "ui_font_scale", "cursor_shape",
        "cursor_blink", "tab_bar_edge", "window_padding_width", "show_extra_keys", "extra_keys",
        "scrollback_lines", "copy_on_select", "bell", "haptic_feedback", "keep_screen_on",
        "confirm_exit", "auto_connect", "auto_pair",
    ) + (0 until ANSI_COLOR_COUNT).map { eachIndex -> "$COLOR_KEY_PREFIX$eachIndex" }

    /**
     * Reads a configuration file. Unknown options and invalid values are reported and skipped;
     * the defaults stay for them.
     *
     * Parameters:
     *     Mandatory:
     *         - text (String): The whole file.
     * Returns:
     *     Result: The configuration, and one warning per bad line, e.g.
     *     "line 4: invalid value for font_size: abc".
     */
    fun parse(text: String): Result {
        var config = TerminalConfig()
        val warnings = ArrayList<String>()
        val palette = HashMap<Int, Int>()
        val keyRows = ArrayList<String>()
        text.lineSequence().forEachIndexed { lineIndex, eachLine ->
            val line = eachLine.trim()
            if (line.isEmpty() || line.startsWith(COMMENT)) return@forEachIndexed
            val key = keyOf(line) ?: return@forEachIndexed
            val value = line.substring(key.length).trim()
            fun invalid() {
                warnings += "line ${lineIndex + 1}: invalid value for $key: $value"
            }
            when (key) {
                "theme" -> {
                    val id = value.lowercase(Locale.ROOT)
                    if (Themes.ids().contains(id)) config = config.copy(theme = id) else invalid()
                }
                "foreground" -> parseColor(value)?.let { color -> config = config.copy(foreground = color) } ?: invalid()
                "background" -> parseColor(value)?.let { color -> config = config.copy(background = color) } ?: invalid()
                "cursor" -> parseColor(value)?.let { color -> config = config.copy(cursor = color) } ?: invalid()
                "selection_background" -> parseColor(value)?.let { color -> config = config.copy(selection = color) } ?: invalid()
                "bold_is_bright" -> parseBool(value)?.let { flag -> config = config.copy(boldIsBright = flag) } ?: invalid()
                "ui_colors" -> UiColors.entries.firstOrNull { eachMode -> eachMode.id == value }
                    ?.let { mode -> config = config.copy(uiColors = mode) } ?: invalid()
                "font_family" -> if (value.isNotEmpty()) config = config.copy(fontFamily = value) else invalid()
                "font_size" -> value.toFloatOrNull()
                    ?.takeIf { size -> size in TerminalConfig.MIN_FONT_SIZE..TerminalConfig.MAX_FONT_SIZE }
                    ?.let { size -> config = config.copy(fontSize = size) } ?: invalid()
                "line_spacing" -> value.toFloatOrNull()?.takeIf { spacing -> spacing in MIN_LINE_SPACING..MAX_LINE_SPACING }
                    ?.let { spacing -> config = config.copy(lineSpacing = spacing) } ?: invalid()
                "ui_font_family" -> if (value.isNotEmpty()) config = config.copy(uiFontFamily = value) else invalid()
                "ui_font_scale" -> value.toFloatOrNull()
                    ?.takeIf { scale -> scale in TerminalConfig.MIN_UI_SCALE..TerminalConfig.MAX_UI_SCALE }
                    ?.let { scale -> config = config.copy(uiFontScale = scale) } ?: invalid()
                "cursor_shape" -> CursorShape.entries.firstOrNull { eachShape -> eachShape.id == value }
                    ?.let { shape -> config = config.copy(cursorShape = shape) } ?: invalid()
                "cursor_blink" -> parseBool(value)?.let { flag -> config = config.copy(cursorBlink = flag) } ?: invalid()
                "tab_bar_edge" -> Edge.entries.firstOrNull { eachEdge -> eachEdge.id == value }
                    ?.let { edge -> config = config.copy(tabBarEdge = edge) } ?: invalid()
                "window_padding_width" -> value.toIntOrNull()?.takeIf { padding -> padding in 0..TerminalConfig.MAX_PADDING }
                    ?.let { padding -> config = config.copy(windowPadding = padding) } ?: invalid()
                "show_extra_keys" -> parseBool(value)?.let { flag -> config = config.copy(showExtraKeys = flag) } ?: invalid()
                "extra_keys" -> if (keyRows.size < KeyLayout.MAX_ROWS) keyRows += value
                "scrollback_lines" -> value.toIntOrNull()?.takeIf { lines -> lines in MIN_SCROLLBACK..MAX_SCROLLBACK }
                    ?.let { lines -> config = config.copy(scrollbackLines = lines) } ?: invalid()
                "copy_on_select" -> parseBool(value)?.let { flag -> config = config.copy(copyOnSelect = flag) } ?: invalid()
                "bell" -> Bell.entries.firstOrNull { eachBell -> eachBell.id == value }
                    ?.let { bell -> config = config.copy(bell = bell) } ?: invalid()
                "haptic_feedback" -> parseBool(value)?.let { flag -> config = config.copy(hapticFeedback = flag) } ?: invalid()
                "keep_screen_on" -> parseBool(value)?.let { flag -> config = config.copy(keepScreenOn = flag) } ?: invalid()
                "confirm_exit" -> parseBool(value)?.let { flag -> config = config.copy(confirmExit = flag) } ?: invalid()
                "auto_connect" -> parseBool(value)?.let { flag -> config = config.copy(autoConnect = flag) } ?: invalid()
                "auto_pair" -> parseBool(value)?.let { flag -> config = config.copy(autoPair = flag) } ?: invalid()
                else -> {
                    val colorNumber = colorIndex(key)
                    if (colorNumber != null) {
                        parseColor(value)?.let { color -> palette[colorNumber] = color } ?: invalid()
                    } else {
                        warnings += "line ${lineIndex + 1}: unknown option $key"
                    }
                }
            }
        }
        if (keyRows.isNotEmpty()) config = config.copy(extraKeys = keyRows)
        if (palette.isNotEmpty()) config = config.copy(palette = palette)
        return Result(config, warnings)
    }

    /**
     * Upgrades a version-1 file: keeps the user's values, applies the new defaults of
     * version 2 (beam cursor, 12 px padding on all sides, no extra keys row, silent bell,
     * no haptics, no exit confirmation, no connection on launch), drops background_opacity
     * (wallpaper show-through flickered on Android) and rewrites the documented layout.
     *
     * Parameters:
     *     Mandatory:
     *         - text (String): The whole file.
     * Returns:
     *     String: The upgraded file; files that already carry [VERSION_MARKER] come back
     *     unchanged, so running it twice changes nothing.
     */
    fun migrate(text: String): String {
        if (text.contains(VERSION_MARKER)) return text
        val old = parse(text).config
        return render(
            old.copy(
                cursorShape = CursorShape.BEAM,
                windowPadding = V2_WINDOW_PADDING,
                showExtraKeys = false,
                bell = Bell.NONE,
                hapticFeedback = false,
                confirmExit = false,
                autoConnect = false,
                autoPair = false,
            ),
        )
    }

    /**
     * Sets (or removes) a single-valued option, editing the text in place. An active line is
     * replaced; otherwise a commented example line ("# cursor #ffffff") becomes the active one;
     * otherwise the line is added at the end.
     *
     * Parameters:
     *     Mandatory:
     *         - text (String): The whole file.
     *         - key (String): The option.
     *         - value (String?): The new value, or null to remove the active line.
     * Returns:
     *     String: The edited file; everything else stays as it was.
     */
    fun setValue(text: String, key: String, value: String?): String {
        val lines = text.lines().toMutableList()
        val active = lines.indexOfLast { eachLine -> keyOf(eachLine.trim()) == key && !eachLine.trim().startsWith(COMMENT) }
        when {
            value == null -> if (active >= 0) lines.removeAt(active)
            active >= 0 -> lines[active] = "$key $value"
            else -> {
                val commented = lines.indexOfFirst { eachLine -> commentedKey(eachLine) == key }
                if (commented >= 0) lines[commented] = "$key $value" else appendLine(lines, "$key $value")
            }
        }
        return lines.joinToString("\n")
    }

    /**
     * Replaces every line of a multi-valued option (extra_keys) with new values, where the
     * first of the old lines was.
     *
     * Parameters:
     *     Mandatory:
     *         - text (String): The whole file.
     *         - key (String): The option.
     *         - values (List<String>): One value per line, in order.
     * Returns:
     *     String: The edited file.
     */
    fun setLines(text: String, key: String, values: List<String>): String {
        val lines = text.lines().toMutableList()
        var insertAt = -1
        var index = 0
        while (index < lines.size) {
            val line = lines[index].trim()
            if (!line.startsWith(COMMENT) && keyOf(line) == key) {
                if (insertAt < 0) insertAt = index
                lines.removeAt(index)
            } else {
                index++
            }
        }
        val newLines = values.map { eachValue -> "$key $eachValue" }
        if (insertAt >= 0) lines.addAll(insertAt, newLines) else newLines.forEach { eachLine -> appendLine(lines, eachLine) }
        return lines.joinToString("\n")
    }

    /**
     * Adds a line at the end of the file, before the empty line a final newline leaves.
     *
     * Parameters:
     *     Mandatory:
     *         - lines (MutableList<String>): The file's lines; changed in place.
     *         - line (String): The line to add.
     */
    private fun appendLine(lines: MutableList<String>, line: String) {
        if (lines.isNotEmpty() && lines.last().isEmpty()) lines.add(lines.size - 1, line) else lines.add(line)
    }

    /**
     * The option name of a line: its first word, in lowercase.
     *
     * Parameters:
     *     Mandatory:
     *         - line (String): A trimmed line.
     * Returns:
     *     String?: The name, or null for an empty line.
     */
    private fun keyOf(line: String): String? {
        if (line.isEmpty()) return null
        val end = line.indexOfFirst { eachChar -> eachChar == ' ' || eachChar == '\t' }
        return (if (end < 0) line else line.substring(0, end)).lowercase(Locale.ROOT)
    }

    /**
     * The option a commented example line shows.
     * Example: "# font_size 13" -> "font_size"
     *
     * Parameters:
     *     Mandatory:
     *         - line (String): A line of the file.
     * Returns:
     *     String?: The option, or null when the line is not a comment showing a known option
     *     with a value.
     */
    private fun commentedKey(line: String): String? {
        val trimmed = line.trim()
        if (!trimmed.startsWith(COMMENT)) return null
        val body = trimmed.trimStart('#').trim()
        val key = keyOf(body) ?: return null
        return key.takeIf { body.length > key.length && KNOWN_KEYS.contains(key) }
    }

    /**
     * Reads a color.
     * Example: "#abc" -> 0xFFAABBCC, "112233" -> 0xFF112233
     *
     * Parameters:
     *     Mandatory:
     *         - value (String): "#rgb", "#rrggbb", or the same without "#".
     * Returns:
     *     Int?: The opaque ARGB color, or null when the text is not a color.
     */
    fun parseColor(value: String): Int? {
        val hex = value.removePrefix("#")
        val full = when (hex.length) {
            3 -> hex.map { eachDigit -> "$eachDigit$eachDigit" }.joinToString("")
            6 -> hex
            else -> return null
        }
        return full.toIntOrNull(HEX)?.let { rgb -> OPAQUE or rgb }
    }

    /**
     * Writes a color the way the file stores it.
     *
     * Parameters:
     *     Mandatory:
     *         - argb (Int): The color; its alpha is ignored.
     * Returns:
     *     String: "#rrggbb" in lowercase.
     */
    fun formatColor(argb: Int): String = "#%06x".format(argb and RGB_MASK)

    /**
     * Reads a yes/no value.
     *
     * Parameters:
     *     Mandatory:
     *         - value (String): yes/true/on/1 or no/false/off/0, in any case.
     * Returns:
     *     Boolean?: The value, or null when the text is neither.
     */
    private fun parseBool(value: String): Boolean? = when (value.lowercase(Locale.ROOT)) {
        "yes", "true", "on", "1" -> true
        "no", "false", "off", "0" -> false
        else -> null
    }

    /**
     * Writes a yes/no value the way the file stores it.
     *
     * Parameters:
     *     Mandatory:
     *         - flag (Boolean): The value.
     * Returns:
     *     String: "yes" or "no".
     */
    fun formatBool(flag: Boolean): String = if (flag) "yes" else "no"

    /**
     * The ANSI color number of a "colorN" option.
     *
     * Parameters:
     *     Mandatory:
     *         - key (String): An option name.
     * Returns:
     *     Int?: 0 - 15 for color0 - color15, null for any other option.
     */
    private fun colorIndex(key: String): Int? =
        key.removePrefix(COLOR_KEY_PREFIX).takeIf { key.startsWith(COLOR_KEY_PREFIX) }
            ?.toIntOrNull()
            ?.takeIf { number -> number in 0 until ANSI_COLOR_COUNT }

    /**
     * The file written on first launch: every option with its default, explained.
     *
     * Returns:
     *     String: The documented file of the default configuration.
     */
    fun template(): String = render(TerminalConfig())

    /**
     * The documented file holding the values of a configuration: every option with a comment,
     * color overrides that are not set shown as commented examples.
     *
     * Parameters:
     *     Mandatory:
     *         - config (TerminalConfig): The values to write.
     * Returns:
     *     String: The whole file, starting with [VERSION_MARKER].
     */
    fun render(config: TerminalConfig): String {
        val themes = Themes.ids().joinToString(", ")
        fun override(key: String, value: Int?, example: Int) =
            if (value != null) "$key ${formatColor(value)}" else "# $key ${formatColor(example)}"
        return buildString {
            appendLine("# Mio Terminal configuration (kitty.conf style).")
            appendLine(VERSION_MARKER)
            appendLine("# One \"key value\" per line; # starts a comment. Edit this file from any shell")
            appendLine("# or in Settings: changes apply when you return to the terminal.")
            appendLine()
            appendLine("## Colors")
            appendLine("# Themes: $themes")
            appendLine("theme ${config.theme}")
            appendLine("# Override single colors of the theme (#rrggbb):")
            appendLine(override("foreground", config.foreground, EXAMPLE_FOREGROUND))
            appendLine(override("background", config.background, EXAMPLE_BACKGROUND))
            appendLine(override("cursor", config.cursor, EXAMPLE_CURSOR))
            appendLine(override("selection_background", config.selection, EXAMPLE_SELECTION))
            appendLine("# color0 ... color15: the 16 ANSI colors, e.g. color1 #e06c75")
            for (eachIndex in 0 until ANSI_COLOR_COUNT) {
                config.palette[eachIndex]?.let { color -> appendLine("$COLOR_KEY_PREFIX$eachIndex ${formatColor(color)}") }
            }
            appendLine("bold_is_bright ${formatBool(config.boldIsBright)}")
            appendLine("# App colors around the terminal: terminal (follow the theme) or material (Material You)")
            appendLine("ui_colors ${config.uiColors.id}")
            appendLine()
            appendLine("## Fonts")
            appendLine("# ${Fonts.SYSTEM_MONO} (default), or the file name of a font imported in Settings")
            appendLine("font_family ${config.fontFamily}")
            appendLine("font_size ${formatNumber(config.fontSize)}")
            appendLine("line_spacing ${formatNumber(config.lineSpacing)}")
            appendLine("# Font of tabs, menus, settings and dialogs: ${Fonts.UI_DEFAULT} (the system font),")
            appendLine("# ${Fonts.UI_TERMINAL} (same as font_family), or the file name of a font imported in Settings")
            appendLine("ui_font_family ${config.uiFontFamily}")
            appendLine(
                "# Size of that text, relative to Android's font size " +
                    "(${formatNumber(TerminalConfig.MIN_UI_SCALE)} - ${formatNumber(TerminalConfig.MAX_UI_SCALE)})",
            )
            appendLine("ui_font_scale ${formatNumber(config.uiFontScale)}")
            appendLine()
            appendLine("## Cursor")
            appendLine("# block, beam or underline")
            appendLine("cursor_shape ${config.cursorShape.id}")
            appendLine("# Blinking stops after 15 s without typing, to save power")
            appendLine("cursor_blink ${formatBool(config.cursorBlink)}")
            appendLine()
            appendLine("## Layout")
            appendLine("# top or bottom")
            appendLine("tab_bar_edge ${config.tabBarEdge.id}")
            appendLine("# Pixels around the text, on all four sides (0 - ${TerminalConfig.MAX_PADDING})")
            appendLine("window_padding_width ${config.windowPadding}")
            appendLine("show_extra_keys ${formatBool(config.showExtraKeys)}")
            appendLine("# One line per row (up to ${KeyLayout.MAX_ROWS}). Keys: ${KeyLayout.TOKEN_HELP}")
            appendLine("# Anything else is typed as text; \"quoted text\" can hold spaces and \\n \\t \\e escapes.")
            config.extraKeys.forEach { eachRow -> appendLine("extra_keys $eachRow") }
            appendLine()
            appendLine("## Behavior")
            appendLine("# Lines of history per tab (applies to new tabs)")
            appendLine("scrollback_lines ${config.scrollbackLines}")
            appendLine("copy_on_select ${formatBool(config.copyOnSelect)}")
            appendLine("# none, vibrate or visual")
            appendLine("bell ${config.bell.id}")
            appendLine("haptic_feedback ${formatBool(config.hapticFeedback)}")
            appendLine("keep_screen_on ${formatBool(config.keepScreenOn)}")
            appendLine("confirm_exit ${formatBool(config.confirmExit)}")
            appendLine()
            appendLine("## Connection")
            appendLine("# Connect adb over Wireless debugging when the app starts")
            appendLine("auto_connect ${formatBool(config.autoConnect)}")
            appendLine("# When a connection finds no pairing, start the notification pairing helper by itself")
            appendLine("auto_pair ${formatBool(config.autoPair)}")
        }
    }

    /**
     * Writes a number the way the file stores it: whole numbers without decimals, others with
     * at most two, always with "." (whatever the phone's language).
     * Example: 13f -> "13", 1.25f -> "1.25", 0.8f -> "0.8"
     *
     * Parameters:
     *     Mandatory:
     *         - number (Float): The number.
     * Returns:
     *     String: The number as text.
     */
    fun formatNumber(number: Float): String =
        if (number == number.toInt().toFloat()) {
            number.toInt().toString()
        } else {
            "%.2f".format(Locale.ROOT, number).trimEnd('0').trimEnd('.')
        }
}
