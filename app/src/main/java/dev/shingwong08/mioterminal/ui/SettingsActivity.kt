package dev.shingwong08.mioterminal.ui

import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import dev.shingwong08.mioterminal.BuildConfig
import dev.shingwong08.mioterminal.R
import dev.shingwong08.mioterminal.adb.AdbConnection
import dev.shingwong08.mioterminal.databinding.ActivitySettingsBinding
import dev.shingwong08.mioterminal.settings.ConfigFile
import dev.shingwong08.mioterminal.settings.Fonts
import dev.shingwong08.mioterminal.settings.KeyLayout
import dev.shingwong08.mioterminal.settings.TerminalConfig
import dev.shingwong08.mioterminal.settings.Themes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

private const val CONFIG_PATH_LABEL = "~/.config/mio-terminal/terminal.conf"
private const val ANY_FILE = "*/*"

// Ranges of the sliders.
private const val FONT_SIZE_MIN = 6f
private const val FONT_SIZE_MAX = 32f
private const val FONT_SIZE_STEP = 0.5f
private const val LINE_SPACING_MIN = 0.8f
private const val LINE_SPACING_MAX = 1.6f
private const val LINE_SPACING_STEP = 0.05f
private const val UI_SCALE_STEP = 0.05f
private const val PADDING_MAX = 48f
private const val PADDING_STEP = 2f
private const val SCROLLBACK_MIN = 1000f
private const val SCROLLBACK_MAX = 50000f
private const val SCROLLBACK_STEP = 1000f
private const val PERCENT = 100

private const val ANSI_COLOR_COUNT = 16
private const val ANSI_COLORS_PER_LINE = 8
private const val SWATCH_GRID_SIZE_DP = 30f
private const val SWATCH_CELL_HEIGHT_DP = 40f
private const val CONTENT_BOTTOM_PADDING_DP = 24f

/** Every option the "Reset colors" row puts back to the theme's. */
private val COLOR_KEYS = listOf("foreground", "background", "cursor", "selection_background") +
    (0 until ANSI_COLOR_COUNT).map { eachIndex -> "color$eachIndex" }

/**
 * Settings, built in code. Every control edits one line of the config file through
 * [dev.shingwong08.mioterminal.settings.ConfigStore], so the GUI and hand edits never disagree.
 */
class SettingsActivity : ThemedActivity() {
    private lateinit var binding: ActivitySettingsBinding
    private val store get() = app.config

    /** The configuration the page shows; the page is rebuilt when the file differs. */
    private var rendered: TerminalConfig? = null

    private val importFont = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onFontPicked(uri)
    }

    private val importUiFont = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onUiFontPicked(uri)
    }

    /**
     * Builds the page.
     *
     * Parameters:
     *     Mandatory:
     *         - savedInstanceState (Bundle?): Passed on (the scroll position comes back by itself).
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState) // ThemedActivity: colors, interface font and text size
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            binding.toolbar.updatePadding(top = bars.top, left = bars.left, right = bars.right)
            binding.content.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom + dp(CONTENT_BOTTOM_PADDING_DP))
            WindowInsetsCompat.CONSUMED
        }
        render() // first build: not inside any callback
    }

    /** The file may have been edited in the config editor or from a shell meanwhile. */
    override fun onResume() {
        super.onResume()
        store.reloadIfChanged()
        if (store.config.value != rendered) scheduleRender()
    }

    private var renderPending = false

    /**
     * Writes one option. Sliders, switches and toggle buttons already show their new value, so by
     * default nothing is rebuilt.
     *
     * Parameters:
     *     Mandatory:
     *         - key (String): The option.
     *         - value (String?): Its new value as written in the file, or null for the default.
     *     Optional:
     *         - refresh (Boolean): Rebuild the page, for changes other rows depend on (theme,
     *           colors, fonts).
     *     Default:
     *         - refresh: false
     */
    private fun set(key: String, value: String?, refresh: Boolean = false) {
        store.set(key, value)
        rendered = store.config.value
        if (refresh) scheduleRender()
    }

    /**
     * Rebuilds the page on the next frame, never inside a widget callback: a Slider reports its
     * value while it is still handling the touch event, and tearing the views down at that point
     * makes Android send the Slider a cancel event, which reports again and rebuilds re-entrantly
     * (the second rebuild's views get nulled out by the first one: NullPointerException in measure).
     */
    private fun scheduleRender() {
        if (renderPending) return
        renderPending = true
        binding.root.post {
            renderPending = false
            render()
        }
    }

    /**
     * Parameters:
     *     Mandatory:
     *         - flag (Boolean): A switch's value.
     * Returns:
     *     String: "yes" or "no", as the file stores it.
     */
    private fun bool(flag: Boolean): String = ConfigFile.formatBool(flag)

    /** The theme changed while Settings is open: recolor what is not rebuilt by [render]. */
    override fun onUiColorsChanged() {
        super.onUiColorsChanged()
        fun attr(id: Int) = MaterialColors.getColor(this, id, 0)
        val surface = attr(com.google.android.material.R.attr.colorSurface)
        window.setBackgroundDrawable(ColorDrawable(surface))
        binding.root.setBackgroundColor(surface)
        binding.toolbar.setTitleTextColor(attr(com.google.android.material.R.attr.colorOnSurface))
        binding.toolbar.setNavigationIconTint(attr(com.google.android.material.R.attr.colorOnSurfaceVariant))
    }

    /** Builds every section from the current configuration, keeping the scroll position. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun render() {
        val scrollY = binding.scroll.scrollY
        val config = store.config.value
        rendered = config
        if (!refreshUi(config)) return // recreating for a new interface text size
        val content = binding.content
        content.removeAllViews()
        val builder = SettingsBuilder(this, content)
        val theme = Themes.resolve(this, config.theme)

        renderAppearance(builder, config)
        renderColors(builder, config, theme)
        renderText(builder, config)
        renderCursor(builder, config)
        renderLayout(builder, config)
        renderBehavior(builder, config)
        renderConnection(builder, config)
        renderAdvancedAndAbout(builder)

        UiFont.apply(binding.root, uiTypeface) // toolbar and every row
        binding.scroll.post { binding.scroll.scrollTo(0, scrollY) }
    }

    /**
     * Theme, app colors, interface font and size, bold-is-bright.
     *
     * Parameters:
     *     Mandatory:
     *         - builder (SettingsBuilder): Adds the rows.
     *         - config (TerminalConfig): The values shown.
     */
    private fun renderAppearance(builder: SettingsBuilder, config: TerminalConfig) {
        val appearance = builder.section(getString(R.string.sec_appearance))
        themePicker(builder, appearance, config)
        builder.choice(
            appearance, getString(R.string.set_ui_colors),
            listOf(
                TerminalConfig.UiColors.TERMINAL.id to getString(R.string.opt_ui_terminal),
                TerminalConfig.UiColors.MATERIAL.id to "Material You",
            ),
            config.uiColors.id,
        ) { mode -> set("ui_colors", mode, refresh = true) }
        builder.action(appearance, getString(R.string.set_ui_font), uiFontLabel(config.uiFontFamily)) { pickUiFont(config) }
        builder.slider(
            appearance, getString(R.string.set_ui_font_scale), config.uiFontScale,
            TerminalConfig.MIN_UI_SCALE, TerminalConfig.MAX_UI_SCALE, UI_SCALE_STEP, getString(R.string.set_ui_font_scale_summary),
            { scale -> "${(scale * PERCENT).roundToInt()}%" },
        ) { scale -> set("ui_font_scale", ConfigFile.formatNumber(scale), refresh = true) }
        builder.switch(appearance, getString(R.string.set_bold_bright), null, config.boldIsBright) { on ->
            set("bold_is_bright", bool(on))
        }
    }

    /**
     * The four single-color overrides, the 16 ANSI colors and "Reset colors".
     *
     * Parameters:
     *     Mandatory:
     *         - builder (SettingsBuilder): Adds the rows.
     *         - config (TerminalConfig): The overrides.
     *         - theme (Themes.Theme): The theme's own colors, shown where nothing is overridden.
     */
    private fun renderColors(builder: SettingsBuilder, config: TerminalConfig, theme: Themes.Theme) {
        val colors = builder.section(getString(R.string.sec_colors))
        colorRow(builder, colors, getString(R.string.color_foreground), "foreground", config.foreground, theme.foreground)
        colorRow(builder, colors, getString(R.string.color_background), "background", config.background, theme.background)
        colorRow(builder, colors, getString(R.string.color_cursor), "cursor", config.cursor, theme.cursor)
        colorRow(builder, colors, getString(R.string.color_selection), "selection_background", config.selection, theme.selection)
        ansiGrid(builder, colors, config, theme)
        builder.action(colors, getString(R.string.colors_reset), null) { resetColors() }
    }

    /**
     * Terminal font, font size and line spacing.
     *
     * Parameters:
     *     Mandatory:
     *         - builder (SettingsBuilder): Adds the rows.
     *         - config (TerminalConfig): The values shown.
     */
    private fun renderText(builder: SettingsBuilder, config: TerminalConfig) {
        val text = builder.section(getString(R.string.sec_text))
        builder.action(text, getString(R.string.set_font), fontLabel(config.fontFamily)) { pickFont(config) }
        builder.slider(
            text, getString(R.string.set_font_size), config.fontSize, FONT_SIZE_MIN, FONT_SIZE_MAX, FONT_SIZE_STEP, null,
            { size -> ConfigFile.formatNumber(size) + " sp" },
        ) { size -> set("font_size", ConfigFile.formatNumber(size)) }
        builder.slider(
            text, getString(R.string.set_line_spacing), config.lineSpacing, LINE_SPACING_MIN, LINE_SPACING_MAX, LINE_SPACING_STEP, null,
            { spacing -> "%.2f".format(Locale.ROOT, spacing) },
        ) { spacing -> set("line_spacing", ConfigFile.formatNumber(spacing)) }
    }

    /**
     * Cursor shape and blinking.
     *
     * Parameters:
     *     Mandatory:
     *         - builder (SettingsBuilder): Adds the rows.
     *         - config (TerminalConfig): The values shown.
     */
    private fun renderCursor(builder: SettingsBuilder, config: TerminalConfig) {
        val cursor = builder.section(getString(R.string.sec_cursor))
        builder.choice(
            cursor, getString(R.string.set_cursor_shape),
            listOf(
                TerminalConfig.CursorShape.BLOCK.id to getString(R.string.opt_block),
                TerminalConfig.CursorShape.BEAM.id to getString(R.string.opt_beam),
                TerminalConfig.CursorShape.UNDERLINE.id to getString(R.string.opt_underline),
            ),
            config.cursorShape.id,
        ) { shape -> set("cursor_shape", shape) }
        builder.switch(cursor, getString(R.string.set_cursor_blink), getString(R.string.set_cursor_blink_summary), config.cursorBlink) { on ->
            set("cursor_blink", bool(on))
        }
    }

    /**
     * Tab bar position, padding and the extra keys row.
     *
     * Parameters:
     *     Mandatory:
     *         - builder (SettingsBuilder): Adds the rows.
     *         - config (TerminalConfig): The values shown.
     */
    private fun renderLayout(builder: SettingsBuilder, config: TerminalConfig) {
        val layout = builder.section(getString(R.string.sec_layout))
        builder.choice(
            layout, getString(R.string.set_tab_bar),
            listOf(TerminalConfig.Edge.TOP.id to getString(R.string.opt_top), TerminalConfig.Edge.BOTTOM.id to getString(R.string.opt_bottom)),
            config.tabBarEdge.id,
        ) { edge -> set("tab_bar_edge", edge) }
        builder.slider(
            layout, getString(R.string.set_padding), config.windowPadding.toFloat(), 0f, PADDING_MAX, PADDING_STEP,
            getString(R.string.set_padding_summary), { padding -> "${padding.toInt()} px" },
        ) { padding -> set("window_padding_width", padding.toInt().toString()) }
        builder.switch(layout, getString(R.string.set_show_keys), null, config.showExtraKeys) { on -> set("show_extra_keys", bool(on)) }
        builder.action(layout, getString(R.string.set_keys_layout), config.extraKeys.joinToString("  ·  ")) { editKeys(config) }
    }

    /**
     * Scrollback, copy on select, bell, haptics, screen on, exit confirmation.
     *
     * Parameters:
     *     Mandatory:
     *         - builder (SettingsBuilder): Adds the rows.
     *         - config (TerminalConfig): The values shown.
     */
    private fun renderBehavior(builder: SettingsBuilder, config: TerminalConfig) {
        val behavior = builder.section(getString(R.string.sec_behavior))
        builder.slider(
            behavior, getString(R.string.set_scrollback), config.scrollbackLines.toFloat(), SCROLLBACK_MIN, SCROLLBACK_MAX, SCROLLBACK_STEP,
            getString(R.string.set_scrollback_summary), { lines -> "%,d".format(Locale.ROOT, lines.toInt()) },
        ) { lines -> set("scrollback_lines", lines.toInt().toString()) }
        builder.switch(behavior, getString(R.string.set_copy_on_select), null, config.copyOnSelect) { on -> set("copy_on_select", bool(on)) }
        builder.choice(
            behavior, getString(R.string.set_bell),
            listOf(
                TerminalConfig.Bell.NONE.id to getString(R.string.opt_none),
                TerminalConfig.Bell.VIBRATE.id to getString(R.string.opt_vibrate),
                TerminalConfig.Bell.VISUAL.id to getString(R.string.opt_visual),
            ),
            config.bell.id,
        ) { bell -> set("bell", bell) }
        builder.switch(behavior, getString(R.string.set_haptics), null, config.hapticFeedback) { on -> set("haptic_feedback", bool(on)) }
        builder.switch(behavior, getString(R.string.set_keep_screen_on), null, config.keepScreenOn) { on -> set("keep_screen_on", bool(on)) }
        builder.switch(behavior, getString(R.string.set_confirm_exit), null, config.confirmExit) { on -> set("confirm_exit", bool(on)) }
    }

    /**
     * Connect on launch, auto pair, and the permission to turn Wireless debugging on.
     *
     * Parameters:
     *     Mandatory:
     *         - builder (SettingsBuilder): Adds the rows.
     *         - config (TerminalConfig): The values shown.
     */
    private fun renderConnection(builder: SettingsBuilder, config: TerminalConfig) {
        val connection = builder.section(getString(R.string.sec_connection))
        builder.switch(connection, getString(R.string.set_auto_connect), getString(R.string.set_auto_connect_summary), config.autoConnect) { on ->
            set("auto_connect", bool(on))
        }
        builder.switch(connection, getString(R.string.set_auto_pair), getString(R.string.set_auto_pair_summary), config.autoPair) { on ->
            set("auto_pair", bool(on))
        }
        val granted = app.connection.canWriteSecureSettings()
        builder.action(
            connection, getString(R.string.set_auto_enable),
            getString(if (granted) R.string.set_auto_enable_granted else R.string.set_auto_enable_missing),
        ) { if (!granted) grantAutoEnable() }
    }

    /**
     * The config editor, "Reset all", the version and the licenses.
     *
     * Parameters:
     *     Mandatory:
     *         - builder (SettingsBuilder): Adds the rows.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun renderAdvancedAndAbout(builder: SettingsBuilder) {
        val advanced = builder.section(getString(R.string.sec_advanced))
        builder.action(advanced, getString(R.string.set_edit_config), CONFIG_PATH_LABEL) {
            startActivity(Intent(this, ConfigEditorActivity::class.java))
        }
        builder.action(advanced, getString(R.string.set_reset), null) { confirmReset() }

        val about = builder.section(getString(R.string.sec_about))
        val adbVersion = if (app.adbStatus.isCompleted) app.adbStatus.getCompleted().version ?: "—" else "…"
        builder.action(about, getString(R.string.app_name), getString(R.string.about_version, BuildConfig.VERSION_NAME, adbVersion)) {}
        builder.action(about, getString(R.string.about_licenses), null) {
            MaterialAlertDialogBuilder(this).setTitle(R.string.about_licenses).setMessage(R.string.licenses_text)
                .setPositiveButton(android.R.string.ok, null).showStyled()
        }
    }

    // -----------------------------------------------------------------------------------------

    /**
     * A horizontal strip of theme previews; tapping one switches the theme.
     *
     * Parameters:
     *     Mandatory:
     *         - builder (SettingsBuilder): Adds the strip.
     *         - body (LinearLayout): The section.
     *         - config (TerminalConfig): Gives the theme in use.
     */
    private fun themePicker(builder: SettingsBuilder, body: LinearLayout, config: TerminalConfig) {
        val accent = MaterialColors.getColor(binding.root, androidx.appcompat.R.attr.colorPrimary)
        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(dp(12f), dp(8f), dp(12f), dp(4f))
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        var selectedView: LinearLayout? = null
        for (eachPreset in Themes.presets) {
            val shown = if (eachPreset.id == Themes.MATERIAL_ID) Themes.resolve(this, eachPreset.id) else eachPreset
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(4f), 0, dp(4f), 0)
                isClickable = true
                setOnClickListener { if (eachPreset.id != config.theme) set("theme", eachPreset.id, refresh = true) }
            }
            item.addView(ThemePreviewView(this, shown, eachPreset.id == config.theme, accent))
            item.addView(
                TextView(this).apply {
                    text = eachPreset.name
                    setTextAppearance(resolveAppearance(com.google.android.material.R.attr.textAppearanceLabelMedium))
                    gravity = Gravity.CENTER
                    setPadding(0, dp(4f), 0, dp(6f))
                },
            )
            if (eachPreset.id == config.theme) selectedView = item
            row.addView(item)
        }
        scroll.addView(row)
        builder.custom(body, scroll)
        // Scroll the theme in use into view.
        selectedView?.let { selected -> scroll.post { scroll.scrollTo((selected.left - dp(24f)).coerceAtLeast(0), 0) } }
    }

    /**
     * A color override row: its swatch, and the color picker on a tap.
     *
     * Parameters:
     *     Mandatory:
     *         - builder (SettingsBuilder): Adds the row.
     *         - body (LinearLayout): The section.
     *         - title (String): e.g. "Cursor".
     *         - key (String): The option, e.g. "cursor".
     *         - override (Int?): The override, or null when the theme's color applies.
     *         - themeColor (Int): The theme's color.
     */
    private fun colorRow(builder: SettingsBuilder, body: LinearLayout, title: String, key: String, override: Int?, themeColor: Int) {
        val shown = override ?: themeColor
        val summary = if (override == null) getString(R.string.color_from_theme) else ConfigFile.formatColor(override)
        builder.action(body, title, summary, builder.swatch(shown)) {
            ColorPicker.show(this, title, shown, allowReset = override != null) { picked ->
                set(key, picked?.let(ConfigFile::formatColor), refresh = true)
            }
        }
    }

    /**
     * The 16 ANSI colors as two rows of swatches; each opens the color picker.
     *
     * Parameters:
     *     Mandatory:
     *         - builder (SettingsBuilder): Adds the grid.
     *         - body (LinearLayout): The section.
     *         - config (TerminalConfig): The palette overrides.
     *         - theme (Themes.Theme): The theme's own colors.
     */
    private fun ansiGrid(builder: SettingsBuilder, body: LinearLayout, config: TerminalConfig, theme: Themes.Theme) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
        }
        box.addView(
            TextView(this).apply {
                text = getString(R.string.color_ansi)
                setTextAppearance(resolveAppearance(com.google.android.material.R.attr.textAppearanceBodyLarge))
            },
        )
        box.addView(
            TextView(this).apply {
                text = getString(R.string.color_ansi_summary)
                setTextAppearance(resolveAppearance(com.google.android.material.R.attr.textAppearanceBodyMedium))
                setTextColor(MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOnSurfaceVariant))
            },
        )
        for (eachLine in 0 until ANSI_COLOR_COUNT / ANSI_COLORS_PER_LINE) {
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(8f), 0, 0)
            }
            for (eachColumn in 0 until ANSI_COLORS_PER_LINE) {
                val number = eachLine * ANSI_COLORS_PER_LINE + eachColumn
                val color = config.palette[number] ?: theme.ansi[number]
                val cell = FrameLayout(this)
                val swatch = builder.swatch(color, SWATCH_GRID_SIZE_DP)
                (swatch.layoutParams as LinearLayout.LayoutParams).let { params ->
                    cell.addView(swatch, FrameLayout.LayoutParams(params.width, params.height, Gravity.CENTER))
                }
                cell.setOnClickListener {
                    ColorPicker.show(this, "color$number", color, allowReset = config.palette.containsKey(number)) { picked ->
                        set("color$number", picked?.let(ConfigFile::formatColor), refresh = true)
                    }
                }
                line.addView(cell, LinearLayout.LayoutParams(0, dp(SWATCH_CELL_HEIGHT_DP), 1f))
            }
            box.addView(line)
        }
        builder.custom(body, box)
    }

    /** Removes every color override: the theme's own colors apply again. */
    private fun resetColors() {
        var text = store.text()
        for (eachKey in COLOR_KEYS) text = ConfigFile.setValue(text, eachKey, null)
        store.saveText(text)
        scheduleRender()
    }

    /**
     * Parameters:
     *     Mandatory:
     *         - family (String): font_family.
     * Returns:
     *     String: "Default (system monospace)" or "Custom: <file name without extension>".
     */
    private fun fontLabel(family: String): String =
        if (family == Fonts.SYSTEM_MONO) getString(R.string.font_default) else getString(R.string.font_custom_name, family.substringBeforeLast('.'))

    /**
     * Terminal font: two choices only, the default monospace font or a font file the user imports.
     *
     * Parameters:
     *     Mandatory:
     *         - config (TerminalConfig): Gives the font in use.
     */
    private fun pickFont(config: TerminalConfig) {
        val labels = arrayOf(getString(R.string.font_default), getString(R.string.font_import_custom))
        val checked = if (config.fontFamily == Fonts.SYSTEM_MONO) 0 else 1
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.set_font)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                dialog.dismiss()
                if (which == 0) set("font_family", Fonts.SYSTEM_MONO, refresh = true) else importFont.launch(arrayOf(ANY_FILE))
            }
            .showStyled()
    }

    /**
     * Parameters:
     *     Mandatory:
     *         - family (String): ui_font_family.
     * Returns:
     *     String: The label of the interface font in use.
     */
    private fun uiFontLabel(family: String): String = when (family) {
        Fonts.UI_DEFAULT -> getString(R.string.ui_font_default)
        Fonts.UI_TERMINAL -> getString(R.string.ui_font_terminal)
        else -> getString(R.string.font_custom_name, family.substringBeforeLast('.'))
    }

    /**
     * Interface font: the system font, the terminal's font, or an imported one.
     *
     * Parameters:
     *     Mandatory:
     *         - config (TerminalConfig): Gives the font in use.
     */
    private fun pickUiFont(config: TerminalConfig) {
        val labels = arrayOf(
            getString(R.string.ui_font_default),
            getString(R.string.ui_font_terminal),
            getString(R.string.font_import_custom),
        )
        val checked = when (config.uiFontFamily) {
            Fonts.UI_DEFAULT -> 0
            Fonts.UI_TERMINAL -> 1
            else -> 2
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.set_ui_font)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                dialog.dismiss()
                when (which) {
                    0 -> set("ui_font_family", Fonts.UI_DEFAULT, refresh = true)
                    1 -> set("ui_font_family", Fonts.UI_TERMINAL, refresh = true)
                    else -> importUiFont.launch(arrayOf(ANY_FILE))
                }
            }
            .showStyled()
    }

    /**
     * Imports the picked file as the interface font.
     *
     * Parameters:
     *     Mandatory:
     *         - uri (Uri): The document the user picked.
     */
    private fun onUiFontPicked(uri: Uri) {
        lifecycleScope.launch {
            val imported = withContext(Dispatchers.IO) { Fonts.import(this@SettingsActivity, uri) }
            if (imported == null) {
                Toast.makeText(this@SettingsActivity, R.string.font_import_failed, Toast.LENGTH_LONG).show()
                return@launch
            }
            set("ui_font_family", imported.name, refresh = true)
            Toast.makeText(this@SettingsActivity, R.string.font_imported, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Imports the picked file as the terminal font; warns when it is not monospaced.
     *
     * Parameters:
     *     Mandatory:
     *         - uri (Uri): The document the user picked.
     */
    private fun onFontPicked(uri: Uri) {
        lifecycleScope.launch {
            val imported = withContext(Dispatchers.IO) { Fonts.import(this@SettingsActivity, uri) }
            if (imported == null) {
                Toast.makeText(this@SettingsActivity, R.string.font_import_failed, Toast.LENGTH_LONG).show()
                return@launch
            }
            set("font_family", imported.name, refresh = true)
            Toast.makeText(
                this@SettingsActivity,
                if (imported.monospace) R.string.font_imported else R.string.font_not_mono,
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    /**
     * Edits the extra keys rows as text, one row per line.
     *
     * Parameters:
     *     Mandatory:
     *         - config (TerminalConfig): Gives the rows now.
     */
    private fun editKeys(config: TerminalConfig) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24f), dp(8f), dp(24f), 0)
        }
        box.addView(
            TextView(this).apply {
                text = getString(R.string.keys_help, KeyLayout.TOKEN_HELP)
                setTextAppearance(resolveAppearance(com.google.android.material.R.attr.textAppearanceBodySmall))
            },
        )
        val edit = TextInputEditText(this).apply {
            setText(config.extraKeys.joinToString("\n"))
            typeface = Typeface.MONOSPACE
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 3
            setHorizontallyScrolling(false)
        }
        box.addView(
            edit,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12f)
            },
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.set_keys_layout)
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val rows = edit.text?.toString().orEmpty().lines()
                    .map(String::trim)
                    .filter(String::isNotEmpty)
                    .take(KeyLayout.MAX_ROWS)
                store.setLines("extra_keys", rows.ifEmpty { KeyLayout.DEFAULT_ROWS })
                scheduleRender()
            }
            .setNeutralButton(R.string.keys_reset) { _, _ ->
                store.setLines("extra_keys", KeyLayout.DEFAULT_ROWS)
                scheduleRender()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .showStyled()
    }

    /** Grants WRITE_SECURE_SETTINGS through the adb connection (needs one). */
    private fun grantAutoEnable() {
        val serial = (app.connection.state.value as? AdbConnection.State.Connected)?.serial
        if (serial == null) {
            Toast.makeText(this, R.string.set_auto_enable_need_connection, Toast.LENGTH_LONG).show()
            return
        }
        lifecycleScope.launch {
            val granted = app.connection.grantAutoEnable(serial)
            Toast.makeText(this@SettingsActivity, if (granted) R.string.auto_granted else R.string.auto_failed, Toast.LENGTH_SHORT).show()
            scheduleRender()
        }
    }

    /** Asks, then puts every option back to its default. */
    private fun confirmReset() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.set_reset)
            .setMessage(R.string.reset_confirm)
            .setPositiveButton(R.string.set_reset) { _, _ ->
                store.reset()
                scheduleRender()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .showStyled()
    }

    /**
     * Parameters:
     *     Mandatory:
     *         - attr (Int): A text appearance attribute.
     * Returns:
     *     Int: The style resource it points to.
     */
    private fun resolveAppearance(attr: Int): Int {
        val value = TypedValue()
        theme.resolveAttribute(attr, value, true)
        return value.resourceId
    }

    /**
     * Parameters:
     *     Mandatory:
     *         - value (Float): A size in dp.
     * Returns:
     *     Int: The size in whole pixels.
     */
    private fun dp(value: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics).toInt()
}
