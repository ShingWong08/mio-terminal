package dev.shingwong08.mioterminal.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class TerminalEmulatorTest {
    private val replies = ByteArrayOutputStream()
    private var lastTitle = ""

    /**
     * A small emulator whose answers and title are recorded.
     *
     * Parameters:
     *     Optional:
     *         - cols (Int): Width.
     *         - rows (Int): Height.
     *         - scrollback (Int): History rows.
     *     Default:
     *         - cols: 10
     *         - rows: 4
     *         - scrollback: 100
     * Returns:
     *     TerminalEmulator: The emulator.
     */
    private fun emulator(cols: Int = 10, rows: Int = 4, scrollback: Int = 100): TerminalEmulator =
        TerminalEmulator(cols, rows, scrollback, object : TerminalEmulator.Client {
            override fun writeToProgram(data: ByteArray) = replies.write(data)
            override fun onTitleChanged(title: String) {
                lastTitle = title
            }
        })

    /** Feeds text as if the program printed it. */
    private fun TerminalEmulator.feed(text: String) = append(text.toByteArray(Charsets.UTF_8))

    /** The text of one row (trailing blanks dropped). */
    private fun TerminalEmulator.line(y: Int): String = row(y).text()

    /** Everything the emulator answered since the last call. */
    private fun reply(): String = replies.toString(Charsets.UTF_8.name()).also { replies.reset() }

    /** Text longer than the width continues on the next row, which is marked as wrapped. */
    @Test
    fun printsAndWrapsLongLines() {
        val terminal = emulator(cols = 5)
        terminal.feed("abcdefg")
        assertEquals("abcde", terminal.line(0))
        assertEquals("fg", terminal.line(1))
        assertTrue(terminal.row(0).wrapped)
        assertEquals(2, terminal.cursorX)
        assertEquals(1, terminal.cursorY)
    }

    /** Filling the last column does not wrap yet; CR LF afterwards does not mark a wrap. */
    @Test
    fun wrapIsDeferredAtTheLastColumn() {
        val terminal = emulator(cols = 5)
        terminal.feed("abcde")
        assertEquals(4, terminal.cursorX)
        assertEquals(0, terminal.cursorY)
        terminal.feed("\r\nx")
        assertEquals("x", terminal.line(1))
        assertFalse(terminal.row(0).wrapped)
    }

    /** CUP moves the cursor, EL and ED erase. */
    @Test
    fun cursorPositionAndEraseInLine() {
        val terminal = emulator()
        terminal.feed("hello\u001b[1;3H\u001b[K")
        assertEquals("he", terminal.line(0))
        terminal.feed("\u001b[2J")
        assertEquals("", terminal.line(0))
    }

    /** Rows scrolled off the top are kept above the screen. */
    @Test
    fun linesScrollIntoHistory() {
        val terminal = emulator(rows = 2)
        terminal.feed("1\r\n2\r\n3")
        assertEquals(1, terminal.scrollbackRows)
        assertEquals("1", terminal.line(-1))
        assertEquals("2", terminal.line(0))
        assertEquals("3", terminal.line(1))
    }

    /** The history keeps only the newest rows. */
    @Test
    fun historyIsCappedAndReused() {
        val terminal = emulator(rows = 2, scrollback = 3)
        for (eachNumber in 1..10) terminal.feed("$eachNumber\r\n")
        assertEquals(3, terminal.scrollbackRows)
        assertEquals("7", terminal.line(-3))
        assertEquals("10", terminal.line(0))
    }

    /** Inside a scroll region only its rows move, and nothing goes into the history. */
    @Test
    fun scrollRegionLeavesOtherRowsAlone() {
        val terminal = emulator(rows = 4)
        terminal.feed("top\u001b[2;3r\u001b[2;1Ha\r\nb\r\nc")
        assertEquals("top", terminal.line(0))
        assertEquals("b", terminal.line(1))
        assertEquals("c", terminal.line(2))
        assertEquals(0, terminal.scrollbackRows)
    }

    /** SGR: bold, palette, 24-bit (semicolon and colon forms) and reset. */
    @Test
    fun sgrColors() {
        val terminal = emulator()
        terminal.feed("\u001b[1;31mA\u001b[38;2;1;2;3;48;5;200mB\u001b[38:2::10:20:30mC\u001b[0mD")
        val row = terminal.row(0)
        assertEquals(1, Style.fg(row.style[0]))
        assertTrue(Style.flags(row.style[0]) and Style.BOLD != 0)
        assertEquals(Style.rgb(1, 2, 3), Style.fg(row.style[1]))
        assertEquals(200, Style.bg(row.style[1]))
        assertEquals(Style.rgb(10, 20, 30), Style.fg(row.style[2]))
        assertEquals(Style.NORMAL, row.style[3])
    }

    /** Leaving the alternate screen brings back the main screen and the cursor. */
    @Test
    fun alternateScreenRestoresMainScreenAndCursor() {
        val terminal = emulator()
        terminal.feed("main\u001b[?1049h")
        assertTrue(terminal.isAltScreen)
        terminal.feed("\u001b[Halt")
        assertEquals("alt", terminal.line(0))
        terminal.feed("\u001b[?1049l")
        assertFalse(terminal.isAltScreen)
        assertEquals("main", terminal.line(0))
        assertEquals(4, terminal.cursorX)
    }

    /** A wide character takes two cells and moves to the next row whole. */
    @Test
    fun wideCharactersTakeTwoCellsAndWrapWhole() {
        val terminal = emulator(cols = 5)
        terminal.feed("中文字")
        val row = terminal.row(0)
        assertEquals('中'.code, row.text[0])
        assertEquals(Row.WIDE_TAIL, row.text[1])
        assertEquals('文'.code, row.text[2])
        assertEquals("中文", terminal.line(0))
        assertEquals("字", terminal.line(1))
        assertTrue(row.wrapped)
        assertEquals(2, terminal.cursorX)
    }

    /** Writing over one half of a wide character erases its other half. */
    @Test
    fun overwritingHalfOfAWideCharacterClearsTheOtherHalf() {
        val terminal = emulator()
        terminal.feed("中\u001b[1;2Hx")
        assertEquals(" x", terminal.line(0))
    }

    /** A combining mark is drawn on the character before it, not in a cell of its own. */
    @Test
    fun combiningMarkJoinsThePreviousCell() {
        val terminal = emulator()
        terminal.feed("éx")
        assertEquals("éx", terminal.line(0))
        assertEquals(2, terminal.cursorX)
    }

    /** A UTF-8 sequence split between two reads still decodes. */
    @Test
    fun utf8SplitAcrossReads() {
        val terminal = emulator()
        val bytes = "é€".toByteArray(Charsets.UTF_8)
        terminal.append(bytes, 0, 1)
        terminal.append(bytes, 1, 2)
        terminal.append(bytes, 3, bytes.size - 3)
        assertEquals("é€", terminal.line(0))
    }

    /** DSR 6 reports the cursor, DA reports the terminal type. */
    @Test
    fun cursorPositionReport() {
        val terminal = emulator()
        terminal.feed("\u001b[2;3H\u001b[6n")
        assertEquals("\u001b[2;3R", reply())
        terminal.feed("\u001b[c")
        assertTrue(reply().startsWith("\u001b[?"))
    }

    /** DEC Special Graphics draws lines; ESC ( B switches back to ASCII. */
    @Test
    fun decLineDrawing() {
        val terminal = emulator()
        terminal.feed("\u001b(0lqk\u001b(Bq")
        assertEquals("┌─┐q", terminal.line(0))
    }

    /** OSC 0 and 2 set the title, ended by BEL or by ST. */
    @Test
    fun titleFromOsc() {
        val terminal = emulator()
        terminal.feed("\u001b]0;hello\u0007\u001b]2;world\u001b\\x")
        assertEquals("world", lastTitle)
        assertEquals("x", terminal.line(0))
    }

    /** ICH inserts blanks, DCH deletes cells. */
    @Test
    fun insertAndDeleteCharacters() {
        val terminal = emulator()
        terminal.feed("abcdef\u001b[1;3H\u001b[2@")
        assertEquals("ab  cdef", terminal.line(0))
        terminal.feed("\u001b[3P")
        assertEquals("abdef", terminal.line(0))
    }

    /** REP prints the last character again. */
    @Test
    fun repeatsLastCharacter() {
        val terminal = emulator()
        terminal.feed("a\u001b[3b")
        assertEquals("aaaa", terminal.line(0))
    }

    /** Getting shorter moves the top rows into history; getting taller brings them back. */
    @Test
    fun shrinkingKeepsTheCursorRowVisible() {
        val terminal = emulator(rows = 4)
        terminal.feed("1\r\n2\r\n3\r\n4")
        terminal.resize(10, 2)
        assertEquals(1, terminal.cursorY)
        assertEquals("3", terminal.line(0))
        assertEquals("4", terminal.line(1))
        assertEquals("2", terminal.line(-1))
        terminal.resize(10, 4)
        assertEquals("1", terminal.line(0))
        assertEquals(3, terminal.cursorY)
    }

    /** Too many parameters and huge numbers are ignored safely. */
    @Test
    fun malformedSequencesDoNotBreakTheParser() {
        val terminal = emulator()
        terminal.feed("\u001b[?;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;m\u001b[999999999Aok")
        assertEquals("ok", terminal.line(0))
    }
}
