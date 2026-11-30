package dev.shingwong08.mioterminal.terminal

import dev.shingwong08.mioterminal.terminal.KeyEncoder.Key
import org.junit.Assert.assertEquals
import org.junit.Test

class KeyEncoderTest {
    /** Arrows send CSI or SS3 by DECCKM; with modifiers always CSI 1;m. */
    @Test
    fun cursorKeysFollowApplicationMode() {
        assertEquals("\u001b[A", KeyEncoder.encode(Key.UP, 0, appCursorKeys = false))
        assertEquals("\u001bOA", KeyEncoder.encode(Key.UP, 0, appCursorKeys = true))
        assertEquals("\u001b[1;5A", KeyEncoder.encode(Key.UP, KeyEncoder.CTRL, appCursorKeys = true))
        assertEquals("\u001b[1;2D", KeyEncoder.encode(Key.LEFT, KeyEncoder.SHIFT, appCursorKeys = false))
    }

    /** Editing and function keys send xterm's sequences. */
    @Test
    fun editingAndFunctionKeys() {
        assertEquals("\u001b[3~", KeyEncoder.encode(Key.DELETE, 0, false))
        assertEquals("\u001b[5;3~", KeyEncoder.encode(Key.PAGE_UP, KeyEncoder.ALT, false))
        assertEquals("\u001bOP", KeyEncoder.encode(Key.F1, 0, false))
        assertEquals("\u001b[15~", KeyEncoder.encode(Key.F5, 0, false))
        assertEquals("\u001b[24~", KeyEncoder.encode(Key.F12, 0, false))
        assertEquals("\u001b[Z", KeyEncoder.encode(Key.TAB, KeyEncoder.SHIFT, false))
        assertEquals("\u007f", KeyEncoder.encode(Key.BACKSPACE, 0, false))
        assertEquals("\r", KeyEncoder.encode(Key.ENTER, 0, false))
    }

    /** Ctrl gives control codes, Alt puts ESC first, other characters pass through. */
    @Test
    fun controlAndAltCharacters() {
        assertEquals("\u0003", KeyEncoder.encodeChar('c'.code, ctrl = true, alt = false))
        assertEquals("\u0003", KeyEncoder.encodeChar('C'.code, ctrl = true, alt = false))
        assertEquals("\u001b", KeyEncoder.encodeChar('['.code, ctrl = true, alt = false))
        assertEquals("\u0000", KeyEncoder.encodeChar(' '.code, ctrl = true, alt = false))
        assertEquals("\u001bx", KeyEncoder.encodeChar('x'.code, ctrl = false, alt = true))
        assertEquals("中", KeyEncoder.encodeChar('中'.code, ctrl = false, alt = false))
    }
}
