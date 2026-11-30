package dev.shingwong08.mioterminal.settings

import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import dev.shingwong08.mioterminal.R
import dev.shingwong08.mioterminal.terminal.ColorScheme

private const val ANSI_COLOR_COUNT = 16
private const val OPAQUE = 0xFF000000.toInt()

/** Built-in color themes (palettes follow the upstream kitty theme files). */
object Themes {
    /**
     * One color theme.
     *
     * Parameters:
     *     Mandatory:
     *         - id (String): What the config's `theme` line holds, e.g. "dracula".
     *         - name (String): Shown in Settings, e.g. "Dracula".
     *         - foreground (Int): Default text color (ARGB).
     *         - background (Int): Default background color (ARGB).
     *         - cursor (Int): Cursor color (ARGB).
     *         - selection (Int): Selection background (ARGB).
     *         - ansi (IntArray): The 16 ANSI colors (ARGB).
     */
    class Theme(
        val id: String,
        val name: String,
        val foreground: Int,
        val background: Int,
        val cursor: Int,
        val selection: Int,
        val ansi: IntArray,
    )

    const val DEFAULT_ID = "default"
    const val MATERIAL_ID = "material"

    /**
     * Makes a color opaque, so the presets can be written as 0xRRGGBB.
     *
     * Parameters:
     *     Mandatory:
     *         - rgb (Int): 0xRRGGBB.
     * Returns:
     *     Int: 0xFFRRGGBB.
     */
    private fun opaque(rgb: Int): Int = OPAQUE or rgb

    /**
     * The 16 ANSI colors of a preset.
     *
     * Parameters:
     *     Mandatory:
     *         - rgb (vararg Int): Exactly 16 colors as 0xRRGGBB, color0 first.
     * Returns:
     *     IntArray: The opaque colors.
     */
    private fun ansi(vararg rgb: Int): IntArray = IntArray(ANSI_COLOR_COUNT) { index -> opaque(rgb[index]) }

    private val DEFAULT_ANSI = intArrayOf(
        0x2C313A, 0xE06C75, 0x98C379, 0xE5C07B, 0x61AFEF, 0xC678DD, 0x56B6C2, 0xABB2BF,
        0x5C6370, 0xFF7A85, 0xB5E890, 0xF0D197, 0x7CC4FF, 0xDA9CF0, 0x7ED4DD, 0xFFFFFF,
    )

    val presets: List<Theme> = listOf(
        Theme(DEFAULT_ID, "Default", opaque(0xD7DAE0), opaque(0x16181D), opaque(0x7CC4FF), opaque(0x3E4451), ansi(*DEFAULT_ANSI)),
        Theme(MATERIAL_ID, "Material You", opaque(0xE2E2E9), opaque(0x111318), opaque(0xAAC7FF), opaque(0x284777), ansi(*DEFAULT_ANSI)),
        Theme("amoled", "AMOLED Black", opaque(0xE6E6E6), opaque(0x000000), opaque(0x7CC4FF), opaque(0x33373F), ansi(
            0x2C313A, 0xE06C75, 0x98C379, 0xE5C07B, 0x61AFEF, 0xC678DD, 0x56B6C2, 0xC8CCD4,
            0x5C6370, 0xFF7A85, 0xB5E890, 0xF0D197, 0x7CC4FF, 0xDA9CF0, 0x7ED4DD, 0xFFFFFF,
        )),
        Theme("catppuccin-mocha", "Catppuccin Mocha", opaque(0xCDD6F4), opaque(0x1E1E2E), opaque(0xF5E0DC), opaque(0x45475A), ansi(
            0x45475A, 0xF38BA8, 0xA6E3A1, 0xF9E2AF, 0x89B4FA, 0xF5C2E7, 0x94E2D5, 0xBAC2DE,
            0x585B70, 0xF38BA8, 0xA6E3A1, 0xF9E2AF, 0x89B4FA, 0xF5C2E7, 0x94E2D5, 0xA6ADC8,
        )),
        Theme("tokyo-night", "Tokyo Night", opaque(0xC0CAF5), opaque(0x1A1B26), opaque(0xC0CAF5), opaque(0x33467C), ansi(
            0x15161E, 0xF7768E, 0x9ECE6A, 0xE0AF68, 0x7AA2F7, 0xBB9AF7, 0x7DCFFF, 0xA9B1D6,
            0x414868, 0xF7768E, 0x9ECE6A, 0xE0AF68, 0x7AA2F7, 0xBB9AF7, 0x7DCFFF, 0xC0CAF5,
        )),
        Theme("dracula", "Dracula", opaque(0xF8F8F2), opaque(0x282A36), opaque(0xF8F8F2), opaque(0x44475A), ansi(
            0x21222C, 0xFF5555, 0x50FA7B, 0xF1FA8C, 0xBD93F9, 0xFF79C6, 0x8BE9FD, 0xF8F8F2,
            0x6272A4, 0xFF6E6E, 0x69FF94, 0xFFFFA5, 0xD6ACFF, 0xFF92DF, 0xA4FFFF, 0xFFFFFF,
        )),
        Theme("nord", "Nord", opaque(0xD8DEE9), opaque(0x2E3440), opaque(0xD8DEE9), opaque(0x434C5E), ansi(
            0x3B4252, 0xBF616A, 0xA3BE8C, 0xEBCB8B, 0x81A1C1, 0xB48EAD, 0x88C0D0, 0xE5E9F0,
            0x4C566A, 0xBF616A, 0xA3BE8C, 0xEBCB8B, 0x81A1C1, 0xB48EAD, 0x8FBCBB, 0xECEFF4,
        )),
        Theme("gruvbox-dark", "Gruvbox Dark", opaque(0xEBDBB2), opaque(0x282828), opaque(0xEBDBB2), opaque(0x504945), ansi(
            0x282828, 0xCC241D, 0x98971A, 0xD79921, 0x458588, 0xB16286, 0x689D6A, 0xA89984,
            0x928374, 0xFB4934, 0xB8BB26, 0xFABD2F, 0x83A598, 0xD3869B, 0x8EC07C, 0xEBDBB2,
        )),
        Theme("one-dark", "One Dark", opaque(0xABB2BF), opaque(0x282C34), opaque(0x528BFF), opaque(0x3E4451), ansi(
            0x3F4451, 0xE06C75, 0x98C379, 0xE5C07B, 0x61AFEF, 0xC678DD, 0x56B6C2, 0xABB2BF,
            0x5C6370, 0xE06C75, 0x98C379, 0xD19A66, 0x61AFEF, 0xC678DD, 0x56B6C2, 0xFFFFFF,
        )),
        Theme("monokai", "Monokai", opaque(0xF8F8F2), opaque(0x272822), opaque(0xF8F8F0), opaque(0x49483E), ansi(
            0x272822, 0xF92672, 0xA6E22E, 0xF4BF75, 0x66D9EF, 0xAE81FF, 0xA1EFE4, 0xF8F8F2,
            0x75715E, 0xF92672, 0xA6E22E, 0xF4BF75, 0x66D9EF, 0xAE81FF, 0xA1EFE4, 0xF9F8F5,
        )),
        Theme("rose-pine", "Rosé Pine", opaque(0xE0DEF4), opaque(0x191724), opaque(0xE0DEF4), opaque(0x403D52), ansi(
            0x26233A, 0xEB6F92, 0x31748F, 0xF6C177, 0x9CCFD8, 0xC4A7E7, 0xEBBCBA, 0xE0DEF4,
            0x6E6A86, 0xEB6F92, 0x31748F, 0xF6C177, 0x9CCFD8, 0xC4A7E7, 0xEBBCBA, 0xE0DEF4,
        )),
        Theme("solarized-dark", "Solarized Dark", opaque(0x839496), opaque(0x002B36), opaque(0x93A1A1), opaque(0x073642), ansi(
            0x073642, 0xDC322F, 0x859900, 0xB58900, 0x268BD2, 0xD33682, 0x2AA198, 0xEEE8D5,
            0x002B36, 0xCB4B16, 0x586E75, 0x657B83, 0x839496, 0x6C71C4, 0x93A1A1, 0xFDF6E3,
        )),
        Theme("solarized-light", "Solarized Light", opaque(0x657B83), opaque(0xFDF6E3), opaque(0x586E75), opaque(0xEEE8D5), ansi(
            0x073642, 0xDC322F, 0x859900, 0xB58900, 0x268BD2, 0xD33682, 0x2AA198, 0xEEE8D5,
            0x002B36, 0xCB4B16, 0x586E75, 0x657B83, 0x839496, 0x6C71C4, 0x93A1A1, 0xFDF6E3,
        )),
    )

    /**
     * The ids of every built-in theme, in the order Settings shows them.
     *
     * Returns:
     *     List<String>: e.g. ["default", "material", "amoled", ...].
     */
    fun ids(): List<String> = presets.map { eachTheme -> eachTheme.id }

    /**
     * Looks up a built-in theme.
     *
     * Parameters:
     *     Mandatory:
     *         - id (String): A theme id.
     * Returns:
     *     Theme?: The preset as written in [presets], or null for an unknown id.
     */
    fun find(id: String): Theme? = presets.firstOrNull { eachTheme -> eachTheme.id == id }

    /**
     * The theme to use for an id. "material" is computed from the wallpaper colors.
     *
     * Parameters:
     *     Mandatory:
     *         - context (Context): For the Material You colors.
     *         - id (String): A theme id.
     * Returns:
     *     Theme: The theme; the Default theme for an unknown id, and the stored Material You
     *     preset where the device has no dynamic colors (Android 11).
     */
    fun resolve(context: Context, id: String): Theme {
        if (id == MATERIAL_ID) material(context)?.let { materialTheme -> return materialTheme }
        return find(id) ?: presets.first()
    }

    /**
     * The terminal colors of a theme with the config's single-color overrides applied.
     *
     * Parameters:
     *     Mandatory:
     *         - theme (Theme): The theme.
     *         - config (TerminalConfig): Gives foreground, background, cursor, selection and
     *           the ANSI color overrides.
     * Returns:
     *     ColorScheme: The colors the terminal draws with.
     */
    fun scheme(theme: Theme, config: TerminalConfig): ColorScheme = ColorScheme(
        foreground = config.foreground ?: theme.foreground,
        background = config.background ?: theme.background,
        cursor = config.cursor ?: theme.cursor,
        selection = config.selection ?: theme.selection,
        ansi = IntArray(ANSI_COLOR_COUNT) { index -> config.palette[index] ?: theme.ansi[index] },
    )

    /**
     * Builds the Material You theme from the wallpaper colors (dark variant). The ANSI colors
     * are the Default theme's, nudged towards the wallpaper's hue.
     *
     * Parameters:
     *     Mandatory:
     *         - context (Context): For the configuration and the dynamic colors.
     * Returns:
     *     Theme?: The theme, or null where dynamic colors are not available.
     */
    private fun material(context: Context): Theme? {
        if (!DynamicColors.isDynamicColorAvailable()) return null
        val night = Configuration(context.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
        }
        val themed = DynamicColors.wrapContextIfAvailable(
            ContextThemeWrapper(context.createConfigurationContext(night), R.style.Theme_MioTerminal),
        )
        fun attr(id: Int) = MaterialColors.getColor(themed, id, 0)
        val primary = attr(androidx.appcompat.R.attr.colorPrimary)
        val base = presets.first { eachTheme -> eachTheme.id == MATERIAL_ID }
        return Theme(
            MATERIAL_ID, base.name,
            foreground = attr(com.google.android.material.R.attr.colorOnSurface),
            background = attr(com.google.android.material.R.attr.colorSurfaceContainerLowest),
            cursor = primary,
            selection = attr(com.google.android.material.R.attr.colorPrimaryContainer),
            ansi = IntArray(ANSI_COLOR_COUNT) { index -> MaterialColors.harmonize(base.ansi[index], primary) },
        )
    }
}
