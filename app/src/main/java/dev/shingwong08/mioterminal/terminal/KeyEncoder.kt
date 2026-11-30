package dev.shingwong08.mioterminal.terminal

private const val ESC = "\u001b"
private const val DELETE_CHARACTER = "\u007f"

// Control codes Ctrl gives for the symbols around the letters (as xterm does).
private const val CONTROL_NUL = 0
private const val CONTROL_ESCAPE = 27
private const val CONTROL_FILE_SEPARATOR = 28
private const val CONTROL_GROUP_SEPARATOR = 29
private const val CONTROL_RECORD_SEPARATOR = 30
private const val CONTROL_UNIT_SEPARATOR = 31
private const val CONTROL_DELETE = 127

/** Encodes keys into the byte sequences xterm sends. Independent of android.view.KeyEvent. */
object KeyEncoder {
    const val SHIFT = 1
    const val ALT = 2
    const val CTRL = 4

    enum class Key {
        UP, DOWN, RIGHT, LEFT, HOME, END, PAGE_UP, PAGE_DOWN, INSERT, DELETE,
        F1, F2, F3, F4, F5, F6, F7, F8, F9, F10, F11, F12,
        TAB, ENTER, BACKSPACE, ESCAPE,
    }

    /**
     * The bytes a key sends, as xterm sends them.
     * Example: (UP, 0, false) -> "ESC[A", (UP, CTRL, false) -> "ESC[1;5A", (F5, 0, false) -> "ESC[15~"
     *
     * Parameters:
     *     Mandatory:
     *         - key (Key): The key.
     *         - mods (Int): [SHIFT], [ALT] and [CTRL] combined with `or` (0 for none).
     *         - appCursorKeys (Boolean): The program asked for application cursor keys (DECCKM),
     *           so unmodified arrows send "ESC O A" instead of "ESC [ A".
     * Returns:
     *     String: The sequence to send to the program.
     */
    fun encode(key: Key, mods: Int, appCursorKeys: Boolean): String {
        // xterm modifier parameter: 1 + shift(1) + alt(2) + ctrl(4).
        val modifier = 1 + (if (mods and SHIFT != 0) 1 else 0) + (if (mods and ALT != 0) 2 else 0) +
            (if (mods and CTRL != 0) 4 else 0)
        fun cursor(finalChar: Char) = when {
            modifier > 1 -> "$ESC[1;$modifier$finalChar"
            appCursorKeys -> "${ESC}O$finalChar"
            else -> "$ESC[$finalChar"
        }
        fun tilde(number: Int) = if (modifier > 1) "$ESC[$number;$modifier~" else "$ESC[$number~"
        fun singleShift3(finalChar: Char) = if (modifier > 1) "$ESC[1;$modifier$finalChar" else "${ESC}O$finalChar"
        val altPrefix = if (mods and ALT != 0) ESC else ""
        return when (key) {
            Key.UP -> cursor('A')
            Key.DOWN -> cursor('B')
            Key.RIGHT -> cursor('C')
            Key.LEFT -> cursor('D')
            Key.HOME -> cursor('H')
            Key.END -> cursor('F')
            Key.INSERT -> tilde(2)
            Key.DELETE -> tilde(3)
            Key.PAGE_UP -> tilde(5)
            Key.PAGE_DOWN -> tilde(6)
            Key.F1 -> singleShift3('P')
            Key.F2 -> singleShift3('Q')
            Key.F3 -> singleShift3('R')
            Key.F4 -> singleShift3('S')
            Key.F5 -> tilde(15)
            Key.F6 -> tilde(17)
            Key.F7 -> tilde(18)
            Key.F8 -> tilde(19)
            Key.F9 -> tilde(20)
            Key.F10 -> tilde(21)
            Key.F11 -> tilde(23)
            Key.F12 -> tilde(24)
            Key.TAB -> if (mods and SHIFT != 0) "$ESC[Z" else "$altPrefix\t"
            Key.ENTER -> "$altPrefix\r"
            Key.BACKSPACE -> altPrefix + if (mods and CTRL != 0) "\b" else DELETE_CHARACTER
            Key.ESCAPE -> "$altPrefix$ESC"
        }
    }

    /**
     * A typed character with Ctrl and/or Alt held.
     * Example: ('c', ctrl) -> "\u0003", ('x', alt) -> "ESC x", ('[', ctrl) -> ESC
     *
     * Parameters:
     *     Mandatory:
     *         - codePoint (Int): The character typed.
     *         - ctrl (Boolean): Ctrl is held: letters and some symbols become control codes.
     *         - alt (Boolean): Alt is held: ESC is sent first.
     * Returns:
     *     String: The text to send to the program.
     */
    fun encodeChar(codePoint: Int, ctrl: Boolean, alt: Boolean): String {
        var code = codePoint
        if (ctrl) {
            code = when (codePoint) {
                in 'a'.code..'z'.code -> codePoint - 'a'.code + 1
                in 'A'.code..'Z'.code -> codePoint - 'A'.code + 1
                ' '.code, '@'.code, '2'.code -> CONTROL_NUL
                '['.code, '3'.code -> CONTROL_ESCAPE
                '\\'.code, '4'.code -> CONTROL_FILE_SEPARATOR
                ']'.code, '5'.code -> CONTROL_GROUP_SEPARATOR
                '^'.code, '6'.code -> CONTROL_RECORD_SEPARATOR
                '_'.code, '-'.code, '7'.code, '/'.code -> CONTROL_UNIT_SEPARATOR
                '?'.code, '8'.code -> CONTROL_DELETE
                else -> codePoint
            }
        }
        val text = String(Character.toChars(code))
        return if (alt) ESC + text else text
    }
}
