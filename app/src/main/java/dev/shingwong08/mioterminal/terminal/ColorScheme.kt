package dev.shingwong08.mioterminal.terminal

private const val OPAQUE = 0xFF000000.toInt()
private const val ANSI_COLOR_COUNT = 16
private const val PALETTE_SIZE = 256

// The xterm 256-color palette: a 6x6x6 color cube after the 16 ANSI colors, then 24 grays.
private const val CUBE_START = 16
private const val CUBE_SIZE = 216
private const val CUBE_SIDE = 6
private val CUBE_STEPS = intArrayOf(0, 95, 135, 175, 215, 255)
private const val GRAY_START = 232
private const val GRAY_COUNT = 24
private const val GRAY_FIRST_LEVEL = 8
private const val GRAY_STEP = 10
private const val RGB_MASK = 0xFFFFFF
private const val PALETTE_INDEX_MASK = 0xFF

/**
 * Terminal colors as ARGB ints: default foreground / background / cursor / selection, the 16
 * ANSI colors, and the derived xterm 256-color palette (6×6×6 cube plus 24 grays).
 *
 * Parameters:
 *     Mandatory:
 *         - foreground (Int): Default text color.
 *         - background (Int): Default background color.
 *         - cursor (Int): Cursor color.
 *         - selection (Int): Selection background.
 *         - ansi (IntArray): The 16 ANSI colors, color0 first.
 * Raises:
 *     IllegalArgumentException: When ansi does not hold exactly 16 colors.
 */
class ColorScheme(
    val foreground: Int,
    val background: Int,
    val cursor: Int,
    val selection: Int,
    ansi: IntArray,
) {
    init {
        require(ansi.size == ANSI_COLOR_COUNT) { "16 ANSI colors required" }
    }

    /** The 256 palette colors: the ANSI colors, the color cube, then the grays. */
    val palette = IntArray(PALETTE_SIZE).also { colors ->
        ansi.copyInto(colors)
        for (eachCube in 0 until CUBE_SIZE) {
            val red = CUBE_STEPS[eachCube / (CUBE_SIDE * CUBE_SIDE)]
            val green = CUBE_STEPS[eachCube / CUBE_SIDE % CUBE_SIDE]
            val blue = CUBE_STEPS[eachCube % CUBE_SIDE]
            colors[CUBE_START + eachCube] = argb(red, green, blue)
        }
        for (eachGray in 0 until GRAY_COUNT) {
            val level = GRAY_FIRST_LEVEL + eachGray * GRAY_STEP
            colors[GRAY_START + eachGray] = argb(level, level, level)
        }
    }

    /**
     * The ARGB color a style color stands for.
     *
     * Parameters:
     *     Mandatory:
     *         - color (Int): A [Style] color value: a palette index, DEFAULT_FG, DEFAULT_BG or a
     *           TRUECOLOR value.
     * Returns:
     *     Int: The opaque color to draw.
     */
    fun resolve(color: Int): Int = when {
        Style.isTrueColor(color) -> OPAQUE or (color and RGB_MASK)
        color == Style.DEFAULT_FG -> foreground
        color == Style.DEFAULT_BG -> background
        else -> palette[color and PALETTE_INDEX_MASK]
    }

    companion object {
        /**
         * Parameters:
         *     Mandatory:
         *         - red (Int): 0 - 255.
         *         - green (Int): 0 - 255.
         *         - blue (Int): 0 - 255.
         * Returns:
         *     Int: The opaque ARGB color.
         */
        fun argb(red: Int, green: Int, blue: Int): Int = OPAQUE or (red shl 16) or (green shl 8) or blue

        /**
         * Parameters:
         *     Mandatory:
         *         - rgb (Int): 0xRRGGBB.
         * Returns:
         *     Int: 0xFFRRGGBB.
         */
        private fun hex(rgb: Int): Int = OPAQUE or rgb

        /** Used before the configuration is loaded. */
        val DEFAULT = ColorScheme(
            foreground = hex(0xD7DAE0),
            background = hex(0x16181D),
            cursor = hex(0x7CC4FF),
            selection = hex(0x3E4451),
            ansi = intArrayOf(
                hex(0x2C313A), hex(0xE06C75), hex(0x98C379), hex(0xE5C07B),
                hex(0x61AFEF), hex(0xC678DD), hex(0x56B6C2), hex(0xABB2BF),
                hex(0x5C6370), hex(0xFF7A85), hex(0xB5E890), hex(0xF0D197),
                hex(0x7CC4FF), hex(0xDA9CF0), hex(0x7ED4DD), hex(0xFFFFFF),
            ),
        )
    }
}
