package dev.shingwong08.mioterminal.terminal

private const val COLOR_MASK = 0x1FFFFFFL
private const val BACKGROUND_SHIFT = 25
private const val FLAGS_SHIFT = 50
private const val BYTE_MASK = 0xFF

/**
 * A cell's style packed into one Long, so a row of styles is a primitive LongArray.
 *
 * | bits  | meaning                                                                   |
 * |-------|---------------------------------------------------------------------------|
 * | 0–24  | foreground color                                                          |
 * | 25–49 | background color                                                          |
 * | 50–63 | attribute flags                                                           |
 *
 * A color is either a palette index (0–255), [DEFAULT_FG], [DEFAULT_BG], or a 24-bit RGB value
 * with [TRUECOLOR] set.
 */
object Style {
    const val DEFAULT_FG = 256
    const val DEFAULT_BG = 257
    const val TRUECOLOR = 1 shl 24

    const val BOLD = 1
    const val DIM = 1 shl 1
    const val ITALIC = 1 shl 2
    const val UNDERLINE = 1 shl 3
    const val BLINK = 1 shl 4
    const val INVERSE = 1 shl 5
    const val INVISIBLE = 1 shl 6
    const val STRIKETHROUGH = 1 shl 7
    const val DOUBLE_UNDERLINE = 1 shl 8

    val NORMAL: Long = encode(DEFAULT_FG, DEFAULT_BG, 0)

    /**
     * Packs a style.
     *
     * Parameters:
     *     Mandatory:
     *         - fg (Int): Foreground color (palette index, DEFAULT_FG or a TRUECOLOR value).
     *         - bg (Int): Background color (palette index, DEFAULT_BG or a TRUECOLOR value).
     *         - flags (Int): BOLD, ITALIC, ... combined with `or`.
     * Returns:
     *     Long: The packed style.
     */
    fun encode(fg: Int, bg: Int, flags: Int): Long =
        (fg.toLong() and COLOR_MASK) or
            ((bg.toLong() and COLOR_MASK) shl BACKGROUND_SHIFT) or
            (flags.toLong() shl FLAGS_SHIFT)

    /**
     * Parameters:
     *     Mandatory:
     *         - style (Long): A packed style.
     * Returns:
     *     Int: Its foreground color.
     */
    fun fg(style: Long): Int = (style and COLOR_MASK).toInt()

    /**
     * Parameters:
     *     Mandatory:
     *         - style (Long): A packed style.
     * Returns:
     *     Int: Its background color.
     */
    fun bg(style: Long): Int = ((style ushr BACKGROUND_SHIFT) and COLOR_MASK).toInt()

    /**
     * Parameters:
     *     Mandatory:
     *         - style (Long): A packed style.
     * Returns:
     *     Int: Its attribute flags.
     */
    fun flags(style: Long): Int = (style ushr FLAGS_SHIFT).toInt()

    /**
     * Parameters:
     *     Mandatory:
     *         - style (Long): A packed style.
     *         - fg (Int): The new foreground color.
     * Returns:
     *     Long: The style with only the foreground changed.
     */
    fun withFg(style: Long, fg: Int): Long = encode(fg, bg(style), flags(style))

    /**
     * Parameters:
     *     Mandatory:
     *         - style (Long): A packed style.
     *         - bg (Int): The new background color.
     * Returns:
     *     Long: The style with only the background changed.
     */
    fun withBg(style: Long, bg: Int): Long = encode(fg(style), bg, flags(style))

    /**
     * Parameters:
     *     Mandatory:
     *         - style (Long): A packed style.
     *         - flags (Int): The new attribute flags.
     * Returns:
     *     Long: The style with only the flags changed.
     */
    fun withFlags(style: Long, flags: Int): Long = encode(fg(style), bg(style), flags)

    /**
     * A 24-bit color value for a style (SGR 38;2;r;g;b).
     *
     * Parameters:
     *     Mandatory:
     *         - red (Int): 0 - 255.
     *         - green (Int): 0 - 255.
     *         - blue (Int): 0 - 255.
     * Returns:
     *     Int: The color with [TRUECOLOR] set.
     */
    fun rgb(red: Int, green: Int, blue: Int): Int =
        TRUECOLOR or ((red and BYTE_MASK) shl 16) or ((green and BYTE_MASK) shl 8) or (blue and BYTE_MASK)

    /**
     * Parameters:
     *     Mandatory:
     *         - color (Int): A color of a style.
     * Returns:
     *     Boolean: true for a 24-bit color, false for a palette index or a default.
     */
    fun isTrueColor(color: Int): Boolean = color and TRUECOLOR != 0
}
