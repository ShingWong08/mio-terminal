package dev.shingwong08.mioterminal.terminal

/** Everything below U+0300 (combining marks start there) is one column wide. */
private const val FIRST_COMBINING = 0x300

/** Nothing below U+1100 (Hangul Jamo) is wide. */
private const val FIRST_WIDE = 0x1100
private const val ZERO_WIDTH_SPACE = 0x200B

/** Hangul medial vowels and final consonants: they join the leading consonant before them. */
private const val HANGUL_JAMO_JOINING_FIRST = 0x1160
private const val HANGUL_JAMO_JOINING_LAST = 0x11FF

/**
 * Terminal column width of a code point: 0 (combining / format), 1, or 2 (East Asian Wide and
 * Fullwidth, emoji presentation). Wide ranges follow Unicode 16 EastAsianWidth.txt (W and F).
 */
object CharWidth {
    /**
     * How many columns a character takes in the terminal.
     * Example: 'a' -> 1, '中' -> 2, U+0301 (combining acute accent) -> 0
     *
     * Parameters:
     *     Mandatory:
     *         - codePoint (Int): The Unicode code point.
     * Returns:
     *     Int: 0, 1 or 2.
     */
    fun of(codePoint: Int): Int {
        if (codePoint < FIRST_COMBINING) return 1
        if (isZeroWidth(codePoint)) return 0
        return if (isWide(codePoint)) 2 else 1
    }

    /**
     * Tells whether a character takes no column of its own (it joins the one before it).
     *
     * Parameters:
     *     Mandatory:
     *         - codePoint (Int): The Unicode code point.
     * Returns:
     *     Boolean: true for combining and enclosing marks, format characters, zero width space
     *     and the Hangul medial vowels and final consonants.
     */
    private fun isZeroWidth(codePoint: Int): Boolean {
        if (codePoint in HANGUL_JAMO_JOINING_FIRST..HANGUL_JAMO_JOINING_LAST) return true
        if (codePoint == ZERO_WIDTH_SPACE) return true
        return when (Character.getType(codePoint)) {
            Character.NON_SPACING_MARK.toInt(),
            Character.ENCLOSING_MARK.toInt(),
            Character.FORMAT.toInt() -> true
            else -> false
        }
    }

    /**
     * Tells whether a character takes two columns, with a binary search through [WIDE].
     *
     * Parameters:
     *     Mandatory:
     *         - codePoint (Int): The Unicode code point.
     * Returns:
     *     Boolean: true for East Asian Wide and Fullwidth characters and wide emoji.
     */
    fun isWide(codePoint: Int): Boolean {
        if (codePoint < FIRST_WIDE) return false
        var low = 0
        var high = WIDE.size / 2 - 1
        while (low <= high) {
            val middle = (low + high) ushr 1
            when {
                codePoint < WIDE[middle * 2] -> high = middle - 1
                codePoint > WIDE[middle * 2 + 1] -> low = middle + 1
                else -> return true
            }
        }
        return false
    }

    // Sorted, non-overlapping [first, last] pairs.
    private val WIDE = intArrayOf(
        0x1100, 0x115F, 0x231A, 0x231B, 0x2329, 0x232A, 0x23E9, 0x23EC, 0x23F0, 0x23F0,
        0x23F3, 0x23F3, 0x25FD, 0x25FE, 0x2614, 0x2615, 0x2648, 0x2653, 0x267F, 0x267F,
        0x2693, 0x2693, 0x26A1, 0x26A1, 0x26AA, 0x26AB, 0x26BD, 0x26BE, 0x26C4, 0x26C5,
        0x26CE, 0x26CE, 0x26D4, 0x26D4, 0x26EA, 0x26EA, 0x26F2, 0x26F3, 0x26F5, 0x26F5,
        0x26FA, 0x26FA, 0x26FD, 0x26FD, 0x2705, 0x2705, 0x270A, 0x270B, 0x2728, 0x2728,
        0x274C, 0x274C, 0x274E, 0x274E, 0x2753, 0x2755, 0x2757, 0x2757, 0x2795, 0x2797,
        0x27B0, 0x27B0, 0x27BF, 0x27BF, 0x2B1B, 0x2B1C, 0x2B50, 0x2B50, 0x2B55, 0x2B55,
        0x2E80, 0x2E99, 0x2E9B, 0x2EF3, 0x2F00, 0x2FD5, 0x2FF0, 0x303E, 0x3041, 0x3096,
        0x3099, 0x30FF, 0x3105, 0x312F, 0x3131, 0x318E, 0x3190, 0x31E5, 0x31EF, 0x321E,
        0x3220, 0x3247, 0x3250, 0x4DBF, 0x4E00, 0xA48C, 0xA490, 0xA4C6, 0xA960, 0xA97C,
        0xAC00, 0xD7A3, 0xF900, 0xFAFF, 0xFE10, 0xFE19, 0xFE30, 0xFE52, 0xFE54, 0xFE66,
        0xFE68, 0xFE6B, 0xFF01, 0xFF60, 0xFFE0, 0xFFE6,
        0x16FE0, 0x16FE4, 0x16FF0, 0x16FF1, 0x17000, 0x187F7, 0x18800, 0x18CD5,
        0x18D00, 0x18D08, 0x1AFF0, 0x1AFF3, 0x1AFF5, 0x1AFFB, 0x1AFFD, 0x1AFFE,
        0x1B000, 0x1B122, 0x1B132, 0x1B132, 0x1B150, 0x1B152, 0x1B155, 0x1B155,
        0x1B164, 0x1B167, 0x1B170, 0x1B2FB, 0x1F004, 0x1F004, 0x1F0CF, 0x1F0CF,
        0x1F18E, 0x1F18E, 0x1F191, 0x1F19A, 0x1F200, 0x1F202, 0x1F210, 0x1F23B,
        0x1F240, 0x1F248, 0x1F250, 0x1F251, 0x1F260, 0x1F265, 0x1F300, 0x1F320,
        0x1F32D, 0x1F335, 0x1F337, 0x1F37C, 0x1F37E, 0x1F393, 0x1F3A0, 0x1F3CA,
        0x1F3CF, 0x1F3D3, 0x1F3E0, 0x1F3F0, 0x1F3F4, 0x1F3F4, 0x1F3F8, 0x1F43E,
        0x1F440, 0x1F440, 0x1F442, 0x1F4FC, 0x1F4FF, 0x1F53D, 0x1F54B, 0x1F54E,
        0x1F550, 0x1F567, 0x1F57A, 0x1F57A, 0x1F595, 0x1F596, 0x1F5A4, 0x1F5A4,
        0x1F5FB, 0x1F64F, 0x1F680, 0x1F6C5, 0x1F6CC, 0x1F6CC, 0x1F6D0, 0x1F6D2,
        0x1F6D5, 0x1F6D7, 0x1F6DC, 0x1F6DF, 0x1F6EB, 0x1F6EC, 0x1F6F4, 0x1F6FC,
        0x1F7E0, 0x1F7EB, 0x1F7F0, 0x1F7F0, 0x1F90C, 0x1F93A, 0x1F93C, 0x1F945,
        0x1F947, 0x1F9FF, 0x1FA70, 0x1FA7C, 0x1FA80, 0x1FA89, 0x1FA8F, 0x1FAC6,
        0x1FACE, 0x1FADC, 0x1FADF, 0x1FAE9, 0x1FAF0, 0x1FAF8,
        0x20000, 0x2FFFD, 0x30000, 0x3FFFD,
    )
}
