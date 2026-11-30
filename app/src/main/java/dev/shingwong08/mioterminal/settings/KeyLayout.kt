package dev.shingwong08.mioterminal.settings

import dev.shingwong08.mioterminal.terminal.KeyEncoder

private const val MAX_KEYS_PER_ROW = 12
private const val FUNCTION_KEY_COUNT = 12

/** A macro's label is cut to this many characters (the last one becomes "…"). */
private const val MAX_LABEL_LENGTH = 8
private const val QUOTE = '"'
private const val BACKSLASH = '\\'

/**
 * The extra keys row, described as text: one string per row, keys separated by spaces.
 * Named keys (ESC, CTRL, UP, F1, PASTE ...) do what they say; anything else is typed as text,
 * and "quoted text" may contain spaces and the escapes \n \r \t \e \" \\ (macros).
 */
object KeyLayout {
    sealed interface Key {
        val label: String
    }

    data class Press(override val label: String, val key: KeyEncoder.Key, val repeats: Boolean) : Key
    data class Type(override val label: String, val text: String) : Key
    data class Modifier(override val label: String, val modifier: Int) : Key
    data class Command(override val label: String, val command: Cmd) : Key

    enum class Cmd { PASTE, KEYBOARD, MENU }

    const val MAX_ROWS = 3

    val DEFAULT_ROWS = listOf("ESC / - HOME UP END PGUP", "TAB CTRL ALT LEFT DOWN RIGHT PGDN")

    const val TOKEN_HELP = "ESC TAB CTRL ALT UP DOWN LEFT RIGHT HOME END PGUP PGDN INS DEL BKSP ENTER SPACE F1-F12 PASTE KEYBOARD MENU"

    private val NAMED: Map<String, Key> = buildMap {
        fun press(token: String, label: String, key: KeyEncoder.Key, repeats: Boolean = false) =
            put(token, Press(label, key, repeats))
        press("ESC", "ESC", KeyEncoder.Key.ESCAPE)
        press("TAB", "TAB", KeyEncoder.Key.TAB)
        press("UP", "↑", KeyEncoder.Key.UP, repeats = true)
        press("DOWN", "↓", KeyEncoder.Key.DOWN, repeats = true)
        press("LEFT", "←", KeyEncoder.Key.LEFT, repeats = true)
        press("RIGHT", "→", KeyEncoder.Key.RIGHT, repeats = true)
        press("HOME", "HOME", KeyEncoder.Key.HOME)
        press("END", "END", KeyEncoder.Key.END)
        press("PGUP", "PGUP", KeyEncoder.Key.PAGE_UP, repeats = true)
        press("PGDN", "PGDN", KeyEncoder.Key.PAGE_DOWN, repeats = true)
        press("INS", "INS", KeyEncoder.Key.INSERT)
        press("DEL", "DEL", KeyEncoder.Key.DELETE, repeats = true)
        press("BKSP", "⌫", KeyEncoder.Key.BACKSPACE, repeats = true)
        press("ENTER", "⏎", KeyEncoder.Key.ENTER)
        for (eachNumber in 1..FUNCTION_KEY_COUNT) press("F$eachNumber", "F$eachNumber", KeyEncoder.Key.valueOf("F$eachNumber"))
        put("SPACE", Type("␣", " "))
        put("CTRL", Modifier("CTRL", KeyEncoder.CTRL))
        put("ALT", Modifier("ALT", KeyEncoder.ALT))
        put("PASTE", Command("PASTE", Cmd.PASTE))
        put("KEYBOARD", Command("⌨", Cmd.KEYBOARD))
        put("MENU", Command("☰", Cmd.MENU))
    }

    /**
     * Turns the extra_keys lines of the config into keys.
     * Example: ["ESC \"ls -la\\n\" UP"] -> [[Press(ESC), Type("ls -la", "ls -la\r"), Press(UP)]]
     *
     * Parameters:
     *     Mandatory:
     *         - rows (List<String>): One string per row.
     * Returns:
     *     List<List<Key>>: At most 3 rows of at most 12 keys; empty rows are left out.
     */
    fun parse(rows: List<String>): List<List<Key>> =
        rows.take(MAX_ROWS)
            .map { eachRow -> tokenize(eachRow).take(MAX_KEYS_PER_ROW).map(::key) }
            .filter { eachRow -> eachRow.isNotEmpty() }

    /**
     * Turns one token into a key: a "quoted macro", a named key, or text to type.
     *
     * Parameters:
     *     Mandatory:
     *         - token (String): One token of a row, as split by [tokenize].
     * Returns:
     *     Key: The key; names are matched without regard to case.
     */
    private fun key(token: String): Key {
        if (token.length >= 2 && token.startsWith(QUOTE) && token.endsWith(QUOTE)) {
            val text = unescape(token.substring(1, token.length - 1))
            return Type(macroLabel(text), text)
        }
        return NAMED[token.uppercase()] ?: Type(token, token)
    }

    /**
     * A short label for a macro: its visible text, without control characters.
     * Example: "git status\r" -> "git sta…"
     *
     * Parameters:
     *     Mandatory:
     *         - text (String): What the macro types.
     * Returns:
     *     String: At most 8 characters; "⏎" when nothing visible is left.
     */
    private fun macroLabel(text: String): String {
        val visible = text.filter { eachChar -> eachChar >= ' ' }.trim()
        return when {
            visible.isEmpty() -> "⏎"
            visible.length > MAX_LABEL_LENGTH -> visible.take(MAX_LABEL_LENGTH - 1) + "…"
            else -> visible
        }
    }

    /**
     * Splits a row on spaces, keeping "quoted strings" (with \" escapes) together.
     * Example: "ESC \"a b\" UP" -> ["ESC", "\"a b\"", "UP"]
     *
     * Parameters:
     *     Mandatory:
     *         - row (String): One extra_keys line.
     * Returns:
     *     List<String>: The tokens; quoted ones keep their quotes and escapes.
     */
    fun tokenize(row: String): List<String> {
        val tokens = ArrayList<String>()
        val current = StringBuilder()
        var quoted = false
        var index = 0
        while (index < row.length) {
            val char = row[index]
            when {
                quoted && char == BACKSLASH && index + 1 < row.length -> {
                    current.append(char).append(row[index + 1])
                    index++
                }
                char == QUOTE -> {
                    current.append(char)
                    quoted = !quoted
                }
                char.isWhitespace() && !quoted -> if (current.isNotEmpty()) {
                    tokens += current.toString()
                    current.setLength(0)
                }
                else -> current.append(char)
            }
            index++
        }
        if (current.isNotEmpty()) tokens += current.toString()
        return tokens
    }

    /**
     * Resolves the escapes of a macro.
     *
     * Parameters:
     *     Mandatory:
     *         - text (String): The text between the quotes.
     * Returns:
     *     String: The text to type. \n and \r both give a carriage return, because Enter in a
     *     terminal is a carriage return; \t is a tab, \e is ESC, any other \x gives x.
     */
    private fun unescape(text: String): String {
        val result = StringBuilder()
        var index = 0
        while (index < text.length) {
            val char = text[index]
            if (char == BACKSLASH && index + 1 < text.length) {
                when (val next = text[index + 1]) {
                    'n' -> result.append('\r') // Enter in a terminal is carriage return
                    'r' -> result.append('\r')
                    't' -> result.append('\t')
                    'e' -> result.append('\u001b')
                    else -> result.append(next)
                }
                index += 2
            } else {
                result.append(char)
                index++
            }
        }
        return result.toString()
    }
}
