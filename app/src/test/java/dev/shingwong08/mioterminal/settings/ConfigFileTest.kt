package dev.shingwong08.mioterminal.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigFileTest {
    /** The file written on first launch parses back to the defaults, without warnings. */
    @Test
    fun templateParsesToTheDefaults() {
        val result = ConfigFile.parse(ConfigFile.template())
        assertEquals(emptyList<String>(), result.warnings)
        assertEquals(TerminalConfig(), result.config)
    }

    /** A new install starts quiet: no connection, no pop-ups, no sounds or vibrations. */
    @Test
    fun defaultsAreQuietAndLocal() {
        val defaults = TerminalConfig()
        assertEquals(TerminalConfig.CursorShape.BEAM, defaults.cursorShape)
        assertEquals(12, defaults.windowPadding)
        assertFalse(defaults.showExtraKeys)
        assertEquals(TerminalConfig.Bell.NONE, defaults.bell)
        assertFalse(defaults.hapticFeedback)
        assertFalse(defaults.confirmExit)
        assertFalse(defaults.autoConnect)
        assertFalse(defaults.autoPair)
    }

    /** Every kind of option parses; bad values and unknown options are reported and skipped. */
    @Test
    fun parsesOptionsAndReportsProblems() {
        val text = """
            # comment
            theme dracula
            font_size 15
            font_size abc
            foreground #abc
            color1 #ff0000
            cursor_shape underline
            bell vibrate
            tab_bar_edge bottom
            auto_pair yes
            ui_font_family terminal
            ui_font_scale 1.2
            ui_font_scale 9
            extra_keys ESC TAB
            extra_keys UP DOWN
            no_such_option 1
            theme no-such-theme
        """.trimIndent()
        val result = ConfigFile.parse(text)
        val config = result.config
        assertEquals("dracula", config.theme)
        assertEquals(15f, config.fontSize)
        assertEquals(0xFFAABBCC.toInt(), config.foreground)
        assertEquals(0xFFFF0000.toInt(), config.palette[1])
        assertEquals(TerminalConfig.CursorShape.UNDERLINE, config.cursorShape)
        assertEquals(TerminalConfig.Bell.VIBRATE, config.bell)
        assertEquals(TerminalConfig.Edge.BOTTOM, config.tabBarEdge)
        assertTrue(config.autoPair)
        assertEquals(Fonts.UI_TERMINAL, config.uiFontFamily)
        assertEquals(1.2f, config.uiFontScale)
        assertEquals(listOf("ESC TAB", "UP DOWN"), config.extraKeys)
        assertEquals(4, result.warnings.size)
        assertTrue(result.warnings.any { eachWarning -> "ui_font_scale" in eachWarning })
        assertTrue(result.warnings.any { eachWarning -> "font_size" in eachWarning })
        assertTrue(result.warnings.any { eachWarning -> "no_such_option" in eachWarning })
        assertTrue(result.warnings.any { eachWarning -> "no-such-theme" in eachWarning })
    }

    /** A version-1 file keeps the user's choices, gets the new defaults, and is migrated once. */
    @Test
    fun migratesVersionOneFiles() {
        val versionOne = listOf(
            "# Mio Terminal configuration (kitty.conf style).",
            "theme dracula",
            "font_size 20",
            "cursor_shape block",
            "background_opacity 0.5",
            "bell visual",
            "show_extra_keys yes",
            "haptic_feedback yes",
            "confirm_exit yes",
            "auto_connect yes",
            "window_padding_width 4",
            "",
        ).joinToString("\n")
        val migrated = ConfigFile.migrate(versionOne)
        assertTrue(migrated.contains(ConfigFile.VERSION_MARKER))
        assertFalse(migrated.contains("background_opacity"))
        val result = ConfigFile.parse(migrated)
        assertEquals(emptyList<String>(), result.warnings)
        val config = result.config
        // The user's own choices survive...
        assertEquals("dracula", config.theme)
        assertEquals(20f, config.fontSize)
        // ...and the new defaults replace the old ones.
        assertEquals(TerminalConfig.CursorShape.BEAM, config.cursorShape)
        assertEquals(12, config.windowPadding)
        assertFalse(config.showExtraKeys)
        assertEquals(TerminalConfig.Bell.NONE, config.bell)
        assertFalse(config.hapticFeedback)
        assertFalse(config.confirmExit)
        assertFalse(config.autoConnect)
        // A second run changes nothing.
        assertEquals(migrated, ConfigFile.migrate(migrated))
    }

    /** Writing a configuration and reading it back gives the same values. */
    @Test
    fun renderRoundTripsCustomValues() {
        val config = TerminalConfig(
            theme = "nord",
            foreground = 0xFF112233.toInt(),
            selection = 0xFF445566.toInt(),
            palette = mapOf(3 to 0xFFABCDEF.toInt()),
            extraKeys = listOf("ESC TAB", "\"ls -la\\n\" PASTE"),
            fontSize = 15.5f,
            uiFontFamily = "Inter.ttf",
            uiFontScale = 1.15f,
            windowPadding = 20,
            autoPair = true,
        )
        assertEquals(config, ConfigFile.parse(ConfigFile.render(config)).config)
    }

    /** Editing an option changes only its line; comments stay. */
    @Test
    fun setValueEditsInPlaceAndKeepsComments() {
        val text = "# my settings\nfont_size 13\n# cursor #ffffff\n"
        val replaced = ConfigFile.setValue(text, "font_size", "16")
        assertEquals("# my settings\nfont_size 16\n# cursor #ffffff\n", replaced)
        // A commented example line becomes the active one.
        val uncommented = ConfigFile.setValue(replaced, "cursor", "#00ff00")
        assertEquals("# my settings\nfont_size 16\ncursor #00ff00\n", uncommented)
        // A new key is appended (before the trailing newline).
        val appended = ConfigFile.setValue(uncommented, "bell", "none")
        assertEquals("# my settings\nfont_size 16\ncursor #00ff00\nbell none\n", appended)
        // Null removes the override.
        val removed = ConfigFile.setValue(appended, "cursor", null)
        assertEquals("# my settings\nfont_size 16\nbell none\n", removed)
    }

    /** Lines of a repeated option are replaced where the first of them was. */
    @Test
    fun setLinesReplacesEveryRowInPlace() {
        val text = "a 1\nextra_keys ESC\nb 2\nextra_keys TAB\nc 3"
        assertEquals(
            "a 1\nextra_keys X Y\nextra_keys Z\nb 2\nc 3",
            ConfigFile.setLines(text, "extra_keys", listOf("X Y", "Z")),
        )
    }

    /** Colors and numbers are read and written in the file's format, whatever the locale. */
    @Test
    fun colorsAndNumbers() {
        assertEquals(0xFF112233.toInt(), ConfigFile.parseColor("#112233"))
        assertEquals(0xFF112233.toInt(), ConfigFile.parseColor("112233"))
        assertEquals(null, ConfigFile.parseColor("#12"))
        assertEquals("#0a0b0c", ConfigFile.formatColor(0xFF0A0B0C.toInt()))
        assertEquals("13", ConfigFile.formatNumber(13f))
        assertEquals("1.25", ConfigFile.formatNumber(1.25f))
        assertFalse(ConfigFile.formatNumber(0.8f).contains(","))
    }
}
