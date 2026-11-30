package dev.shingwong08.mioterminal.settings

/**
 * Every user-tunable option. Stored as a kitty.conf-style text file (see [ConfigFile]); this
 * class is the parsed form. Each property's default is the value a new install starts with.
 */
data class TerminalConfig(
    // Colors
    /** A theme id of [Themes.presets]. */
    val theme: String = Themes.DEFAULT_ID,
    /** Single-color overrides of the theme; null takes the theme's color. */
    val foreground: Int? = null,
    val background: Int? = null,
    val cursor: Int? = null,
    val selection: Int? = null,
    /** Overrides of the 16 ANSI colors, by index (0 - 15). */
    val palette: Map<Int, Int> = emptyMap(),
    /** Bold text in colors 0 - 7 is drawn with the bright colors 8 - 15. */
    val boldIsBright: Boolean = false,
    /** Colors of the app around the terminal. */
    val uiColors: UiColors = UiColors.TERMINAL,

    // Fonts
    /** [Fonts.SYSTEM_MONO] or the file name of an imported font. */
    val fontFamily: String = Fonts.SYSTEM_MONO,
    /** Terminal text size in sp ([MIN_FONT_SIZE] - [MAX_FONT_SIZE]). */
    val fontSize: Float = 13f,
    /** Line height as a multiple of the font's own. */
    val lineSpacing: Float = 1f,
    /** Font of tabs, menus, settings and dialogs: [Fonts.UI_DEFAULT], [Fonts.UI_TERMINAL] or a file. */
    val uiFontFamily: String = Fonts.UI_DEFAULT,
    /** Interface text size, relative to Android's font size ([MIN_UI_SCALE] - [MAX_UI_SCALE]). */
    val uiFontScale: Float = 1f,

    // Cursor
    val cursorShape: CursorShape = CursorShape.BEAM,
    /** Blinking stops after 15 s without typing, to save power. */
    val cursorBlink: Boolean = false,

    // Layout
    val tabBarEdge: Edge = Edge.TOP,
    /** Pixels around the text, on all four sides (0 - [MAX_PADDING]). */
    val windowPadding: Int = 12,
    val showExtraKeys: Boolean = false,
    /** One string per extra keys row (see [KeyLayout]). */
    val extraKeys: List<String> = KeyLayout.DEFAULT_ROWS,

    // Behavior
    /** Rows of history per tab; applies to new tabs. */
    val scrollbackLines: Int = 5000,
    val copyOnSelect: Boolean = false,
    val bell: Bell = Bell.NONE,
    /** A short vibration when an extra key is pressed. */
    val hapticFeedback: Boolean = false,
    val keepScreenOn: Boolean = false,
    /** Ask before "Close all and exit" while programs are running. */
    val confirmExit: Boolean = false,

    // Connection
    /** Connect adb over Wireless debugging when the app starts. */
    val autoConnect: Boolean = false,
    /** Start the notification pairing helper by itself when a connection finds no pairing. */
    val autoPair: Boolean = false,
) {
    enum class CursorShape(val id: String) { BLOCK("block"), BEAM("beam"), UNDERLINE("underline") }
    enum class Edge(val id: String) { TOP("top"), BOTTOM("bottom") }
    enum class Bell(val id: String) { NONE("none"), VIBRATE("vibrate"), VISUAL("visual") }

    /** Colors of the app around the terminal: derived from the terminal theme, or Material You. */
    enum class UiColors(val id: String) { TERMINAL("terminal"), MATERIAL("material") }

    companion object {
        const val MIN_FONT_SIZE = 6f
        const val MAX_FONT_SIZE = 40f
        const val MAX_PADDING = 64
        const val MIN_UI_SCALE = 0.8f
        const val MAX_UI_SCALE = 1.4f
    }
}
