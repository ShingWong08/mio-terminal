package dev.shingwong08.mioterminal.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import androidx.activity.SystemBarStyle
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.ColorResourcesOverride
import com.google.android.material.color.DynamicColors
import dev.shingwong08.mioterminal.settings.TerminalConfig
import dev.shingwong08.mioterminal.settings.Themes
import dev.shingwong08.mioterminal.terminal.ColorScheme
import com.google.android.material.R as MR

/** Below this luminance the background counts as dark. */
private const val DARK_LUMINANCE = 0.5

/** WCAG contrast for large text and UI parts: accents must reach it on the background. */
private const val MIN_CONTRAST = 3.0
private const val OPAQUE_ALPHA = 0xFF

// ANSI palette slots the accents come from.
private const val ANSI_RED = 1
private const val ANSI_BLUE = 4
private const val ANSI_MAGENTA = 5
private const val ANSI_BRIGHT_RED = 9
private const val ANSI_BRIGHT_BLUE = 12
private const val ANSI_BRIGHT_MAGENTA = 13

/**
 * Colors of everything around the terminal. With `ui_colors terminal` every Material component
 * (settings rows, switches, sliders, dialogs, sheets, snackbars) takes its colors from the
 * terminal theme; with `ui_colors material`, from Material You.
 *
 * It works the way Material You does: Material's color resources are replaced for one activity
 * (a ResourcesLoader, Android 11+) and a theme overlay points every color role at them. The
 * activity always uses the dark variant of the theme; a light terminal theme still gives light
 * colors, because every color role is replaced.
 */
object UiTheme {
    /**
     * Material color roles derived from a terminal color scheme.
     *
     * Parameters:
     *     Mandatory:
     *         - scheme (ColorScheme): The terminal colors.
     */
    class Palette(scheme: ColorScheme) {
        val background = scheme.background
        val foreground = scheme.foreground
        val dark = ColorUtils.calculateLuminance(background) < DARK_LUMINANCE

        /** Accent: the theme's blue, which is its signature color in most themes. */
        val primary = readable(scheme.palette[ANSI_BLUE], scheme.palette[ANSI_BRIGHT_BLUE])
        val tertiary = readable(scheme.palette[ANSI_MAGENTA], scheme.palette[ANSI_BRIGHT_MAGENTA])
        val error = readable(scheme.palette[ANSI_RED], scheme.palette[ANSI_BRIGHT_RED])

        /** Secondary text and icons. */
        val onSurfaceVariant = ColorUtils.blendARGB(foreground, background, 0.3f)

        /** Tab bar. */
        val surfaceContainer = mix(0.06f)

        /** Menus and dialogs. */
        val surfaceContainerHigh = mix(0.10f)

        /** Dividers. */
        val outlineVariant = mix(0.18f)

        /**
         * Parameters:
         *     Mandatory:
         *         - amount (Float): 0 gives the background, 1 the foreground.
         * Returns:
         *     Int: A color between the two.
         */
        fun mix(amount: Float): Int = ColorUtils.blendARGB(background, foreground, amount)

        /**
         * Parameters:
         *     Mandatory:
         *         - first (Int): A color (may be translucent).
         *         - second (Int): A color (made opaque).
         * Returns:
         *     Double: Their WCAG contrast ratio, 1 to 21.
         */
        private fun contrast(first: Int, second: Int): Double =
            ColorUtils.calculateContrast(first, ColorUtils.setAlphaComponent(second, OPAQUE_ALPHA))

        /**
         * Picks an accent that can be read on the background.
         *
         * Parameters:
         *     Mandatory:
         *         - color (Int): The preferred color.
         *         - fallback (Int): Tried when the preferred one is too faint.
         * Returns:
         *     Int: The first with at least 3:1 contrast to the background, else the foreground.
         */
        private fun readable(color: Int, fallback: Int): Int = when {
            contrast(color, background) >= MIN_CONTRAST -> color
            contrast(fallback, background) >= MIN_CONTRAST -> fallback
            else -> foreground
        }

        /**
         * Text drawn on a color: the theme's background or foreground, whichever reads better.
         *
         * Parameters:
         *     Mandatory:
         *         - color (Int): The color the text sits on.
         * Returns:
         *     Int: background or foreground; black or white when neither reaches 3:1.
         */
        fun on(color: Int): Int {
            val onBackground = contrast(background, color)
            val onForeground = contrast(foreground, color)
            return when {
                maxOf(onBackground, onForeground) < MIN_CONTRAST ->
                    if (ColorUtils.calculateLuminance(color) > DARK_LUMINANCE) Color.BLACK else Color.WHITE
                onBackground >= onForeground -> background
                else -> foreground
            }
        }

        /**
         * Material's color resources mapped to these colors.
         *
         * Returns:
         *     Map<Int, Int>: Resource id of every material_personalized_color_* to its color.
         */
        @SuppressLint("PrivateResource")
        fun resources(): Map<Int, Int> {
            val secondary = ColorUtils.blendARGB(primary, onSurfaceVariant, 0.35f)
            fun container(color: Int, amount: Float) = ColorUtils.blendARGB(background, color, amount)
            val lowest = if (dark) {
                ColorUtils.blendARGB(background, Color.BLACK, 0.3f)
            } else {
                ColorUtils.blendARGB(background, Color.WHITE, 0.6f)
            }
            return mapOf(
                MR.color.material_personalized_color_primary to primary,
                MR.color.material_personalized_color_on_primary to on(primary),
                MR.color.material_personalized_color_primary_inverse to ColorUtils.blendARGB(primary, background, 0.45f),
                MR.color.material_personalized_color_primary_container to container(primary, 0.3f),
                MR.color.material_personalized_color_on_primary_container to foreground,
                MR.color.material_personalized_color_secondary to secondary,
                MR.color.material_personalized_color_on_secondary to on(secondary),
                MR.color.material_personalized_color_secondary_container to container(primary, 0.22f),
                MR.color.material_personalized_color_on_secondary_container to foreground,
                MR.color.material_personalized_color_tertiary to tertiary,
                MR.color.material_personalized_color_on_tertiary to on(tertiary),
                MR.color.material_personalized_color_tertiary_container to container(tertiary, 0.28f),
                MR.color.material_personalized_color_on_tertiary_container to foreground,
                MR.color.material_personalized_color_background to background,
                MR.color.material_personalized_color_on_background to foreground,
                MR.color.material_personalized_color_surface to background,
                MR.color.material_personalized_color_on_surface to foreground,
                MR.color.material_personalized_color_surface_variant to mix(0.12f),
                MR.color.material_personalized_color_on_surface_variant to onSurfaceVariant,
                MR.color.material_personalized_color_surface_inverse to foreground,
                MR.color.material_personalized_color_on_surface_inverse to background,
                MR.color.material_personalized_color_surface_bright to if (dark) mix(0.14f) else background,
                MR.color.material_personalized_color_surface_dim to if (dark) background else mix(0.08f),
                MR.color.material_personalized_color_surface_container_lowest to lowest,
                MR.color.material_personalized_color_surface_container_low to mix(0.035f),
                MR.color.material_personalized_color_surface_container to surfaceContainer,
                MR.color.material_personalized_color_surface_container_high to surfaceContainerHigh,
                MR.color.material_personalized_color_surface_container_highest to mix(0.14f),
                MR.color.material_personalized_color_outline to mix(0.42f),
                MR.color.material_personalized_color_outline_variant to outlineVariant,
                MR.color.material_personalized_color_error to error,
                MR.color.material_personalized_color_on_error to on(error),
                MR.color.material_personalized_color_error_container to container(error, 0.28f),
                MR.color.material_personalized_color_on_error_container to foreground,
                MR.color.material_personalized_color_control_activated to primary,
                MR.color.material_personalized_color_control_normal to onSurfaceVariant,
                MR.color.material_personalized_color_control_highlight to ColorUtils.setAlphaComponent(foreground, 0x24),
                MR.color.material_personalized_color_text_primary_inverse to background,
                MR.color.material_personalized_color_text_secondary_and_tertiary_inverse to mix(0.3f),
                MR.color.material_personalized_color_text_secondary_and_tertiary_inverse_disabled to mix(0.55f),
                MR.color.material_personalized_color_text_primary_inverse_disable_only to background,
                MR.color.material_personalized_color_text_hint_foreground_inverse to mix(0.4f),
            )
        }
    }

    /**
     * The color roles of a configuration's terminal theme.
     *
     * Parameters:
     *     Mandatory:
     *         - context (Context): For the Material You theme.
     *         - config (TerminalConfig): Gives the theme and the color overrides.
     * Returns:
     *     Palette: The roles.
     */
    fun palette(context: Context, config: TerminalConfig): Palette =
        Palette(Themes.scheme(Themes.resolve(context, config.theme), config))

    /**
     * What a screen's colors are built from; when it changes, call [apply] again.
     *
     * Parameters:
     *     Mandatory:
     *         - config (TerminalConfig): The configuration.
     * Returns:
     *     Any: Compares equal for configurations that give the same colors.
     */
    fun key(config: TerminalConfig): Any =
        if (config.uiColors == TerminalConfig.UiColors.MATERIAL) {
            TerminalConfig.UiColors.MATERIAL
        } else {
            listOf(config.theme, config.foreground, config.background, config.cursor, config.selection, config.palette)
        }

    /**
     * Gives a screen its colors. Call before super.onCreate(), and again after [key] changed:
     * views created from then on (rebuilt rows, dialogs, menus) get the new colors. Each call
     * adds a few kilobytes that live as long as the screen, because Android offers no way to
     * list the loaders Material added and remove them.
     *
     * Parameters:
     *     Mandatory:
     *         - activity (Activity): The screen.
     *         - config (TerminalConfig): Gives ui_colors and the terminal theme.
     * Returns:
     *     Boolean: true when the colors are dark (light system bar icons).
     */
    fun apply(activity: Activity, config: TerminalConfig): Boolean {
        if (config.uiColors == TerminalConfig.UiColors.TERMINAL) {
            val palette = palette(activity, config)
            if (applyTerminal(activity, palette)) return palette.dark
        }
        // Material You (also the fallback if the resources cannot be replaced).
        DynamicColors.applyToActivityIfAvailable(activity)
        return true
    }

    /**
     * Replaces Material's color resources for one screen.
     *
     * Parameters:
     *     Mandatory:
     *         - activity (Activity): The screen.
     *         - palette (Palette): The colors.
     * Returns:
     *     Boolean: false when the device cannot do it (the caller falls back to Material You).
     */
    @SuppressLint("RestrictedApi")
    private fun applyTerminal(activity: Activity, palette: Palette): Boolean = runCatching {
        ColorResourcesOverride.getInstance()?.applyIfPossible(activity, palette.resources()) == true
    }.getOrDefault(false)

    /**
     * Transparent system bars with icons that read on the app's colors.
     *
     * Parameters:
     *     Mandatory:
     *         - dark (Boolean): The app's colors are dark.
     * Returns:
     *     SystemBarStyle: Light icons on dark colors, dark icons on light ones.
     */
    fun barStyle(dark: Boolean): SystemBarStyle =
        if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)

    /**
     * A context with the interface text size (ui_font_scale) on top of Android's font size.
     *
     * Parameters:
     *     Mandatory:
     *         - base (Context): The screen's original context.
     *         - scale (Float): The interface text size, e.g. 1.2 for 120 %.
     * Returns:
     *     Context: base itself at 100 %, otherwise a context with the larger or smaller font scale.
     */
    fun scaled(base: Context, scale: Float): Context {
        if (scale == 1f) return base
        val configuration = Configuration(base.resources.configuration)
        configuration.fontScale *= scale
        return base.createConfigurationContext(configuration)
    }
}
