package dev.shingwong08.mioterminal.ui

import android.content.Context
import android.graphics.Typeface
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import dev.shingwong08.mioterminal.App
import dev.shingwong08.mioterminal.settings.Fonts
import dev.shingwong08.mioterminal.settings.TerminalConfig

/**
 * After this many theme changes in one screen it is recreated instead, which drops the color
 * tables the earlier changes left behind (see UiTheme.apply).
 */
private const val MAX_RECOLORS = 16

/**
 * Base of every screen. Before any view exists it applies the interface text size, the colors
 * (terminal theme or Material You) and the system bar icons; [refreshUi] keeps them current.
 */
abstract class ThemedActivity : AppCompatActivity() {
    protected val app: App get() = application as App

    private var uiKey: Any? = null
    private var uiScale = 1f
    private var recolors = 0

    /** The app's colors are dark (light system bar icons). */
    protected var uiDark = true
        private set

    /** Font for tabs, menus, settings and dialogs; null means the system font. */
    var uiTypeface: Typeface? = null
        private set

    /**
     * Applies the interface text size (ui_font_scale): it can only be set when the screen's
     * context is created.
     *
     * Parameters:
     *     Mandatory:
     *         - newBase (Context): The context Android gives the screen.
     */
    override fun attachBaseContext(newBase: Context) {
        uiScale = (newBase.applicationContext as App).config.config.value.uiFontScale
        super.attachBaseContext(UiTheme.scaled(newBase, uiScale))
    }

    /**
     * Applies the colors, the interface font and edge-to-edge system bars, before the screen
     * creates any view. Subclasses call super.onCreate() first.
     *
     * Parameters:
     *     Mandatory:
     *         - savedInstanceState (Bundle?): Passed on.
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        val config = app.config.config.value
        uiDark = UiTheme.apply(this, config)
        uiKey = UiTheme.key(config)
        uiTypeface = Fonts.uiTypeface(this, config)
        enableEdgeToEdge(UiTheme.barStyle(uiDark), UiTheme.barStyle(uiDark))
        super.onCreate(savedInstanceState)
    }

    /**
     * Brings colors and font up to date with a new configuration.
     *
     * Parameters:
     *     Mandatory:
     *         - config (TerminalConfig): The configuration now.
     * Returns:
     *     Boolean: false when the screen is being recreated instead (stop updating it): a new
     *     interface text size only applies to a new screen, and so do colors after many changes.
     */
    protected fun refreshUi(config: TerminalConfig): Boolean {
        val key = UiTheme.key(config)
        if (config.uiFontScale != uiScale || (key != uiKey && recolors >= MAX_RECOLORS)) {
            recreate()
            return false
        }
        uiTypeface = Fonts.uiTypeface(this, config)
        if (key != uiKey) {
            uiKey = key
            recolors++
            uiDark = UiTheme.apply(this, config)
            onUiColorsChanged()
        }
        return true
    }

    /** Views that already exist keep their colors: recolor them here (super sets the bar icons). */
    protected open fun onUiColorsChanged() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !uiDark
            isAppearanceLightNavigationBars = !uiDark
        }
    }
}
