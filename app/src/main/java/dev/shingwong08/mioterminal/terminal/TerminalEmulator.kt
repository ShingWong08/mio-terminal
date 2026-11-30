package dev.shingwong08.mioterminal.terminal

private const val BYTE_MASK = 0xFF

// C0 control characters.
private const val BEL = 0x07
private const val BS = 0x08
private const val HT = 0x09
private const val LF = 0x0A
private const val VT = 0x0B
private const val FF = 0x0C
private const val CR = 0x0D
private const val SO = 0x0E
private const val SI = 0x0F
private const val CAN = 0x18
private const val SUB = 0x1A
private const val ESC = 0x1B
private const val SPACE = 0x20
private const val DEL = 0x7F

// Byte classes of the DEC parser (https://vt100.net/emu/dec_ansi_parser).
private const val PRINTABLE_LAST = 0x7E
private const val C1_FIRST = 0x80
private const val C1_LAST = 0x9F
private const val INTERMEDIATE_FIRST = 0x20
private const val INTERMEDIATE_LAST = 0x2F
private const val PRIVATE_MARKER_FIRST = 0x3C
private const val PRIVATE_MARKER_LAST = 0x3F
private const val FINAL_FIRST = 0x40
private const val FINAL_LAST = 0x7E

/** DEC Special Graphics replaces 0x5F - 0x7E when selected. */
private const val DEC_GRAPHICS_FIRST = 0x5F

/** Default tab stops are every 8 columns. */
private const val TAB_WIDTH = 8

/** Parameters after the 64th cannot be marked as colon sub-parameters (one bit each in a Long). */
private const val MAX_SUB_PARAM_BITS = 64

// Extended colors (SGR 38 / 48 / 58).
private const val COLOR_MODE_INDEXED = 5
private const val COLOR_MODE_RGB = 2
private const val MAX_PALETTE_INDEX = 255

/** XTWINOPS: report the text area size in characters. */
private const val REPORT_TEXT_AREA_SIZE = 18

// DECRQM answers: the mode is set, or reset.
private const val MODE_SET = 1
private const val MODE_RESET = 2

/**
 * VT100 / xterm terminal emulator: turns the program's output bytes into screen state.
 *
 * Not thread-safe. The session's reader thread calls [append] and the view reads the screen,
 * both while holding the emulator's monitor.
 *
 * The parser follows the DEC state machine described at https://vt100.net/emu/dec_ansi_parser.
 *
 * Parameters:
 *     Mandatory:
 *         - cols (Int): Screen width in cells.
 *         - rows (Int): Screen height in rows.
 *         - scrollbackRows (Int): How many history rows the main screen keeps.
 *         - client (Client): Receives answers for the program, the title and the bell.
 */
class TerminalEmulator(
    cols: Int,
    rows: Int,
    scrollbackRows: Int,
    private val client: Client,
) {
    interface Client {
        /** Bytes the terminal sends back to the program (status reports). */
        fun writeToProgram(data: ByteArray)
        fun onTitleChanged(title: String) {}
        fun onBell() {}

        /** RGB (0xRRGGBB) of the default foreground (10), background (11) or cursor (12) color. */
        fun colorFor(oscCode: Int): Int? = null
    }

    var cols = cols
        private set
    var rows = rows
        private set

    private val mainBuffer = ScreenBuffer(cols, rows, scrollbackRows)
    private val altBuffer = ScreenBuffer(cols, rows, 0)
    var screen = mainBuffer
        private set
    val isAltScreen: Boolean get() = screen === altBuffer

    var cursorX = 0
        private set
    var cursorY = 0
        private set

    /** The cursor is past the last column: the next character wraps first (xterm behavior). */
    private var pendingWrap = false
    private var style = Style.NORMAL
    private var scrollTop = 0
    private var scrollBottom = rows - 1

    // Modes.
    var autoWrap = true
        private set
    private var originMode = false
    private var insertMode = false
    private var newLineMode = false
    var appCursorKeys = false
        private set
    var appKeypad = false
        private set
    var cursorVisible = true
        private set
    var reverseVideo = false
        private set
    var bracketedPaste = false
        private set
    var mouseTracking = MOUSE_OFF
        private set
    var mouseSgr = false
        private set

    /** Cursor shape requested by the program (DECSCUSR), or [CURSOR_DEFAULT]. */
    var cursorShape = CURSOR_DEFAULT
        private set

    /** Blinking requested by the program, or null to use the user's setting. */
    var cursorBlink: Boolean? = null
        private set
    var title = ""
        private set

    private var tabStops = BooleanArray(cols)

    // Character sets: G0 / G1 designated as ASCII or DEC Special Graphics, SO/SI select one.
    private var g0Graphics = false
    private var g1Graphics = false
    private var useG1 = false

    /** What DECSC saves and DECRC restores. */
    private class SavedCursor {
        var x = 0
        var y = 0
        var style = Style.NORMAL
        var pendingWrap = false
        var originMode = false
        var g0Graphics = false
        var g1Graphics = false
        var useG1 = false
    }

    private val savedMain = SavedCursor()
    private val savedAlt = SavedCursor()

    // Parser state.
    private var state = GROUND
    private val params = IntArray(MAX_PARAMS)
    private var paramCount = 0

    /** Bit n is set when parameter n was introduced by ':' (a sub-parameter). */
    private var subParamMask = 0L
    private var privateMarker = 0
    private var intermediate = 0
    private val oscBuffer = StringBuilder()

    /** ESC was seen inside a string; a following '\' ends it (ST). */
    private var stringEscape = false
    private val utf8 = Utf8Decoder()

    /** The last printed character, for REP (CSI b); -1 when there is none. */
    private var lastPrinted = -1

    /** Incremented whenever the screen may have changed; lets the view skip redundant work. */
    @Volatile
    var changeCount = 0L
        private set

    init {
        resetTabStops()
    }

    /** Number of history rows above the current screen. */
    val scrollbackRows: Int get() = screen.scrollback

    /**
     * Parameters:
     *     Mandatory:
     *         - y (Int): A row of the current screen; negative rows are history.
     * Returns:
     *     Row: The row.
     */
    fun row(y: Int): Row = screen.row(y)

    // ---------------------------------------------------------------------------------------
    // Input

    /**
     * Feeds the program's output into the emulator. Printable ASCII on the ground state takes
     * a fast path that skips the UTF-8 decoder and the parser.
     *
     * Parameters:
     *     Mandatory:
     *         - data (ByteArray): The output bytes.
     *     Optional:
     *         - offset (Int): Where the bytes start in data.
     *         - length (Int): How many bytes to feed.
     *     Default:
     *         - offset: 0
     *         - length: data.size
     */
    fun append(data: ByteArray, offset: Int = 0, length: Int = data.size) {
        val end = offset + length
        var position = offset
        while (position < end) {
            val value = data[position].toInt() and BYTE_MASK
            position++
            if (state == GROUND && value in SPACE..PRINTABLE_LAST && utf8.isIdle) {
                printChar(value)
                continue
            }
            var codePoint = utf8.decode(value)
            if (codePoint == Utf8Decoder.NEED_MORE) continue
            if (codePoint == Utf8Decoder.RETRY) {
                process(Utf8Decoder.REPLACEMENT)
                codePoint = utf8.decode(value)
                if (codePoint == Utf8Decoder.NEED_MORE) continue
            }
            process(codePoint)
        }
        changeCount++
    }

    /**
     * Writes text to the screen as if the program had printed it (used for app notices).
     *
     * Parameters:
     *     Mandatory:
     *         - text (String): The text; escape sequences in it are interpreted too.
     */
    fun appendText(text: String) = append(text.toByteArray(Charsets.UTF_8))

    /**
     * Runs one decoded character through the parser.
     *
     * Parameters:
     *     Mandatory:
     *         - codePoint (Int): The character.
     */
    private fun process(codePoint: Int) {
        when (state) {
            GROUND -> when {
                codePoint < SPACE || codePoint == DEL -> control(codePoint)
                codePoint in C1_FIRST..C1_LAST -> Unit // 8-bit C1 controls are not used in UTF-8 mode
                else -> printChar(codePoint)
            }
            OSC_STRING -> oscChar(codePoint)
            IGNORE_STRING -> ignoreStringChar(codePoint)
            else -> {
                if (codePoint < SPACE) {
                    control(codePoint)
                    return
                }
                if (codePoint == DEL) return
                when (state) {
                    ESCAPE -> escape(codePoint)
                    ESCAPE_INTERMEDIATE -> escapeIntermediate(codePoint)
                    CSI -> csiChar(codePoint)
                    CSI_IGNORE -> if (codePoint in FINAL_FIRST..FINAL_LAST) state = GROUND
                }
            }
        }
    }

    /**
     * Carries out a C0 control character; the others are ignored.
     *
     * Parameters:
     *     Mandatory:
     *         - codePoint (Int): The control character (below 0x20, or DEL).
     */
    private fun control(codePoint: Int) {
        when (codePoint) {
            BEL -> client.onBell()
            BS -> if (cursorX > 0) {
                cursorX--
                pendingWrap = false
            }
            HT -> tab()
            LF, VT, FF -> {
                index()
                if (newLineMode) cursorX = 0
            }
            CR -> {
                cursorX = 0
                pendingWrap = false
            }
            SO -> useG1 = true
            SI -> useG1 = false
            CAN, SUB -> state = GROUND
            ESC -> {
                state = ESCAPE
                intermediate = 0
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Printing

    /**
     * Puts a character at the cursor and moves the cursor on, wrapping as xterm does.
     *
     * Parameters:
     *     Mandatory:
     *         - input (Int): The character (DEC Special Graphics is applied here).
     */
    private fun printChar(input: Int) {
        var codePoint = input
        val graphics = if (useG1) g1Graphics else g0Graphics
        if (graphics && codePoint in DEC_GRAPHICS_FIRST..PRINTABLE_LAST) codePoint = DEC_GRAPHICS[codePoint - DEC_GRAPHICS_FIRST]
        val width = CharWidth.of(codePoint)
        if (width == 0) {
            addCombining(codePoint)
            return
        }
        if (pendingWrap) {
            if (autoWrap) {
                screen.row(cursorY).wrapped = true
                cursorX = 0
                index()
            }
            pendingWrap = false
        }
        if (width == 2 && cursorX == cols - 1) {
            // A wide character does not fit in the last column: wrap first (or step back).
            if (autoWrap) {
                val row = screen.row(cursorY)
                row.clear(cursorX, cols, eraseStyle())
                row.wrapped = true
                cursorX = 0
                index()
            } else if (cols >= 2) {
                cursorX = cols - 2
            }
        }
        val row = screen.row(cursorY)
        if (insertMode) row.insertCells(cursorX, width, eraseStyle())
        val text = row.text
        if (text[cursorX] == Row.WIDE_TAIL && cursorX > 0) text[cursorX - 1] = 0
        val end = cursorX + width
        if (end < cols && text[end] == Row.WIDE_TAIL) text[end] = 0
        row.set(cursorX, codePoint, style)
        if (width == 2 && cursorX + 1 < cols) row.set(cursorX + 1, Row.WIDE_TAIL, style)
        lastPrinted = codePoint
        cursorX = end
        if (cursorX >= cols) {
            cursorX = cols - 1
            pendingWrap = autoWrap
        }
    }

    /**
     * Attaches a zero-width character to the character before the cursor.
     *
     * Parameters:
     *     Mandatory:
     *         - codePoint (Int): The combining mark.
     */
    private fun addCombining(codePoint: Int) {
        var x = if (pendingWrap) cursorX else cursorX - 1
        val row = screen.row(cursorY)
        if (x >= 0 && row.text[x] == Row.WIDE_TAIL) x--
        if (x >= 0 && row.text[x] != 0) row.addCombining(x, codePoint)
    }

    // ---------------------------------------------------------------------------------------
    // Cursor movement and scrolling

    /**
     * The style erased cells get: the current background, the default foreground, no flags
     * (like xterm's "background color erase").
     *
     * Returns:
     *     Long: The packed style.
     */
    private fun eraseStyle(): Long = Style.encode(Style.DEFAULT_FG, Style.bg(style), 0)

    /** IND / LF: moves the cursor down, scrolling the region up at its bottom. */
    private fun index() {
        pendingWrap = false
        if (cursorY == scrollBottom) {
            screen.scrollUp(scrollTop, scrollBottom, 1, eraseStyle(), toScrollback = true)
        } else if (cursorY < rows - 1) {
            cursorY++
        }
    }

    /** RI: moves the cursor up, scrolling the region down at its top. */
    private fun reverseIndex() {
        pendingWrap = false
        if (cursorY == scrollTop) {
            screen.scrollDown(scrollTop, scrollBottom, 1, eraseStyle())
        } else if (cursorY > 0) {
            cursorY--
        }
    }

    /**
     * CUP: puts the cursor at a position (inside the scroll region in origin mode).
     *
     * Parameters:
     *     Mandatory:
     *         - x (Int): Column, from 0.
     *         - y (Int): Row, from 0 (from the region's top in origin mode).
     */
    private fun setCursor(x: Int, y: Int) {
        val top = if (originMode) scrollTop else 0
        val bottom = if (originMode) scrollBottom else rows - 1
        cursorY = (top + y).coerceIn(top, bottom)
        cursorX = x.coerceIn(0, cols - 1)
        pendingWrap = false
    }

    /**
     * Moves the cursor within its row.
     *
     * Parameters:
     *     Mandatory:
     *         - x (Int): The column (clamped to the screen).
     */
    private fun setCursorX(x: Int) {
        cursorX = x.coerceIn(0, cols - 1)
        pendingWrap = false
    }

    /**
     * CUU: moves the cursor up, stopping at the top of the scroll region when inside it.
     *
     * Parameters:
     *     Mandatory:
     *         - count (Int): How many rows.
     */
    private fun cursorUp(count: Int) {
        val top = if (cursorY >= scrollTop) scrollTop else 0
        cursorY = (cursorY - count).coerceAtLeast(top)
        pendingWrap = false
    }

    /**
     * CUD: moves the cursor down, stopping at the bottom of the scroll region when inside it.
     *
     * Parameters:
     *     Mandatory:
     *         - count (Int): How many rows.
     */
    private fun cursorDown(count: Int) {
        val bottom = if (cursorY <= scrollBottom) scrollBottom else rows - 1
        cursorY = (cursorY + count).coerceAtMost(bottom)
        pendingWrap = false
    }

    /** HT: moves the cursor to the next tab stop (or the last column). */
    private fun tab() {
        var x = cursorX + 1
        while (x < cols - 1 && !tabStops[x]) x++
        cursorX = x.coerceAtMost(cols - 1)
        pendingWrap = false
    }

    /** CBT: moves the cursor to the previous tab stop (or the first column). */
    private fun backTab() {
        var x = cursorX - 1
        while (x > 0 && !tabStops[x]) x--
        cursorX = x.coerceAtLeast(0)
        pendingWrap = false
    }

    /** Puts the tab stops back to every 8 columns. */
    private fun resetTabStops() {
        tabStops = BooleanArray(cols) { column -> column > 0 && column % TAB_WIDTH == 0 }
    }

    /**
     * DECSTBM: sets the rows that scroll, then homes the cursor. A region of fewer than two rows
     * is ignored.
     *
     * Parameters:
     *     Mandatory:
     *         - top (Int): First row of the region, from 0.
     *         - bottom (Int): Last row of the region, from 0.
     */
    private fun setScrollRegion(top: Int, bottom: Int) {
        val clampedTop = top.coerceIn(0, rows - 1)
        val clampedBottom = bottom.coerceIn(0, rows - 1)
        if (clampedTop < clampedBottom) {
            scrollTop = clampedTop
            scrollBottom = clampedBottom
            setCursor(0, 0)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Erasing and editing

    /**
     * EL: erases part of the cursor's row.
     *
     * Parameters:
     *     Mandatory:
     *         - mode (Int): 0 from the cursor to the end, 1 from the start to the cursor, 2 all.
     */
    private fun eraseInLine(mode: Int) {
        val row = screen.row(cursorY)
        when (mode) {
            0 -> {
                row.clear(cursorX, cols, eraseStyle())
                row.wrapped = false
            }
            1 -> row.clear(0, cursorX + 1, eraseStyle())
            2 -> row.clear(eraseStyle())
        }
        pendingWrap = false
    }

    /**
     * ED: erases part of the screen.
     *
     * Parameters:
     *     Mandatory:
     *         - mode (Int): 0 from the cursor to the end, 1 from the start to the cursor,
     *           2 the whole screen, 3 the history.
     */
    private fun eraseInDisplay(mode: Int) {
        val blankStyle = eraseStyle()
        when (mode) {
            0 -> {
                eraseInLine(0)
                for (y in cursorY + 1 until rows) screen.row(y).clear(blankStyle)
            }
            1 -> {
                for (y in 0 until cursorY) screen.row(y).clear(blankStyle)
                eraseInLine(1)
            }
            2 -> screen.clearScreen(blankStyle)
            3 -> screen.clearScrollback()
        }
        pendingWrap = false
    }

    /**
     * IL: inserts blank rows at the cursor, inside the scroll region.
     *
     * Parameters:
     *     Mandatory:
     *         - count (Int): How many rows.
     */
    private fun insertLines(count: Int) {
        if (cursorY !in scrollTop..scrollBottom) return
        screen.scrollDown(cursorY, scrollBottom, count, eraseStyle())
        cursorX = 0
        pendingWrap = false
    }

    /**
     * DL: deletes rows at the cursor, inside the scroll region.
     *
     * Parameters:
     *     Mandatory:
     *         - count (Int): How many rows.
     */
    private fun deleteLines(count: Int) {
        if (cursorY !in scrollTop..scrollBottom) return
        screen.scrollUp(cursorY, scrollBottom, count, eraseStyle(), toScrollback = false)
        cursorX = 0
        pendingWrap = false
    }

    /** DECALN: fills the screen with 'E' (an alignment test pattern). */
    private fun decAlignmentTest() {
        for (y in 0 until rows) {
            val row = screen.row(y)
            for (x in 0 until cols) row.set(x, 'E'.code, Style.NORMAL)
        }
        scrollTop = 0
        scrollBottom = rows - 1
        setCursor(0, 0)
    }

    // ---------------------------------------------------------------------------------------
    // Escape sequences

    /**
     * Handles the character after ESC.
     *
     * Parameters:
     *     Mandatory:
     *         - codePoint (Int): The character.
     */
    private fun escape(codePoint: Int) {
        state = GROUND
        when (codePoint) {
            in INTERMEDIATE_FIRST..INTERMEDIATE_LAST -> {
                intermediate = codePoint
                state = ESCAPE_INTERMEDIATE
            }
            '['.code -> {
                paramCount = 0
                subParamMask = 0
                privateMarker = 0
                intermediate = 0
                state = CSI
            }
            ']'.code -> {
                oscBuffer.setLength(0)
                stringEscape = false
                state = OSC_STRING
            }
            'P'.code, 'X'.code, '^'.code, '_'.code -> {
                stringEscape = false
                state = IGNORE_STRING
            }
            '7'.code -> saveCursor()
            '8'.code -> restoreCursor()
            'D'.code -> index()
            'E'.code -> {
                cursorX = 0
                index()
            }
            'H'.code -> tabStops[cursorX] = true
            'M'.code -> reverseIndex()
            'c'.code -> reset()
            '='.code -> appKeypad = true
            '>'.code -> appKeypad = false
            'Z'.code -> reply(PRIMARY_DA)
        }
    }

    /**
     * Handles the final character of an ESC sequence with an intermediate (character set
     * designation, DECALN).
     *
     * Parameters:
     *     Mandatory:
     *         - codePoint (Int): The character.
     */
    private fun escapeIntermediate(codePoint: Int) {
        if (codePoint in INTERMEDIATE_FIRST..INTERMEDIATE_LAST) return
        state = GROUND
        when (intermediate) {
            '('.code -> g0Graphics = codePoint == '0'.code
            ')'.code -> g1Graphics = codePoint == '0'.code
            '#'.code -> if (codePoint == '8'.code) decAlignmentTest()
        }
    }

    /**
     * Collects one character of a CSI sequence: digits, separators, a private marker, an
     * intermediate, and finally the command.
     *
     * Parameters:
     *     Mandatory:
     *         - codePoint (Int): The character.
     */
    private fun csiChar(codePoint: Int) {
        when (codePoint) {
            in '0'.code..'9'.code -> {
                if (intermediate != 0) {
                    state = CSI_IGNORE
                    return
                }
                if (paramCount == 0) startParam()
                val last = paramCount - 1
                val value = params[last].coerceAtLeast(0)
                params[last] = (value * 10 + (codePoint - '0'.code)).coerceAtMost(MAX_PARAM_VALUE)
            }
            ';'.code, ':'.code -> {
                if (paramCount == 0) startParam()
                if (paramCount < MAX_PARAMS) {
                    if (codePoint == ':'.code) subParamMask = subParamMask or (1L shl paramCount)
                    startParam()
                }
            }
            in PRIVATE_MARKER_FIRST..PRIVATE_MARKER_LAST -> {
                if (paramCount == 0 && privateMarker == 0 && intermediate == 0) privateMarker = codePoint
                else state = CSI_IGNORE
            }
            in INTERMEDIATE_FIRST..INTERMEDIATE_LAST -> intermediate = codePoint
            in FINAL_FIRST..FINAL_LAST -> {
                state = GROUND
                dispatchCsi(codePoint)
            }
            else -> state = CSI_IGNORE
        }
    }

    /** Begins a new, still empty (-1) parameter. */
    private fun startParam() {
        params[paramCount] = -1
        paramCount++
    }

    /**
     * Parameters:
     *     Mandatory:
     *         - index (Int): The parameter's position.
     *         - default (Int): The value when it is missing or empty.
     * Returns:
     *     Int: The parameter's value.
     */
    private fun arg(index: Int, default: Int): Int =
        if (index < paramCount && params[index] >= 0) params[index] else default

    /**
     * A count parameter: missing or 0 means 1.
     *
     * Parameters:
     *     Optional:
     *         - index (Int): The parameter's position.
     *     Default:
     *         - index: 0
     * Returns:
     *     Int: The count, at least 1.
     */
    private fun count(index: Int = 0): Int = arg(index, 1).coerceAtLeast(1)

    /**
     * Parameters:
     *     Mandatory:
     *         - index (Int): The parameter's position.
     * Returns:
     *     Boolean: true when the parameter was introduced by ':'.
     */
    private fun isSubParam(index: Int): Boolean = index < MAX_SUB_PARAM_BITS && (subParamMask ushr index) and 1L != 0L

    /**
     * Carries out a complete CSI sequence.
     *
     * Parameters:
     *     Mandatory:
     *         - command (Int): The final character, e.g. 'H' for cursor position.
     */
    private fun dispatchCsi(command: Int) {
        when (privateMarker) {
            '?'.code -> {
                dispatchPrivateCsi(command)
                return
            }
            '>'.code -> {
                if (command == 'c'.code) reply(SECONDARY_DA)
                return
            }
            0 -> Unit
            else -> return
        }
        when (intermediate) {
            0 -> Unit
            ' '.code -> {
                if (command == 'q'.code) setCursorStyle(arg(0, 0))
                return
            }
            '!'.code -> {
                if (command == 'p'.code) softReset()
                return
            }
            '$'.code -> {
                if (command == 'p'.code) reportMode(arg(0, 0), decPrivate = false)
                return
            }
            else -> return
        }
        when (command.toChar()) {
            '@' -> {
                screen.row(cursorY).insertCells(cursorX, count(), eraseStyle())
                pendingWrap = false
            }
            'A' -> cursorUp(count())
            'B', 'e' -> cursorDown(count())
            'C', 'a' -> setCursorX(cursorX + count())
            'D' -> setCursorX(cursorX - count())
            'E' -> {
                cursorDown(count())
                cursorX = 0
            }
            'F' -> {
                cursorUp(count())
                cursorX = 0
            }
            'G', '`' -> setCursorX(arg(0, 1) - 1)
            'H', 'f' -> setCursor(arg(1, 1) - 1, arg(0, 1) - 1)
            'I' -> repeat(count()) { tab() }
            'Z' -> repeat(count()) { backTab() }
            'J' -> eraseInDisplay(arg(0, 0))
            'K' -> eraseInLine(arg(0, 0))
            'L' -> insertLines(count())
            'M' -> deleteLines(count())
            'P' -> {
                screen.row(cursorY).deleteCells(cursorX, count(), eraseStyle())
                pendingWrap = false
            }
            'S' -> screen.scrollUp(scrollTop, scrollBottom, count(), eraseStyle(), toScrollback = false)
            'T' -> if (paramCount <= 1) screen.scrollDown(scrollTop, scrollBottom, count(), eraseStyle())
            'X' -> {
                screen.row(cursorY).clear(cursorX, cursorX + count(), eraseStyle())
                pendingWrap = false
            }
            'b' -> if (lastPrinted >= 0) repeat(count().coerceAtMost(cols * rows)) { printChar(lastPrinted) }
            'c' -> if (arg(0, 0) == 0) reply(PRIMARY_DA)
            'd' -> setCursor(cursorX, arg(0, 1) - 1)
            'g' -> when (arg(0, 0)) {
                0 -> tabStops[cursorX] = false
                3 -> tabStops.fill(false)
            }
            'h' -> for (eachIndex in 0 until paramCount) setAnsiMode(arg(eachIndex, 0), true)
            'l' -> for (eachIndex in 0 until paramCount) setAnsiMode(arg(eachIndex, 0), false)
            'm' -> selectGraphicRendition()
            'n' -> when (arg(0, 0)) {
                5 -> reply("\u001b[0n")
                6 -> reply("\u001b[${cursorY - (if (originMode) scrollTop else 0) + 1};${cursorX + 1}R")
            }
            'r' -> setScrollRegion(arg(0, 1) - 1, arg(1, rows) - 1)
            's' -> saveCursor()
            'u' -> restoreCursor()
            't' -> if (arg(0, 0) == REPORT_TEXT_AREA_SIZE) reply("\u001b[8;$rows;${cols}t")
        }
    }

    /**
     * Carries out a CSI ? sequence (DEC private modes and reports).
     *
     * Parameters:
     *     Mandatory:
     *         - command (Int): The final character.
     */
    private fun dispatchPrivateCsi(command: Int) {
        when (command.toChar()) {
            'h' -> for (eachIndex in 0 until paramCount) setDecMode(arg(eachIndex, 0), true)
            'l' -> for (eachIndex in 0 until paramCount) setDecMode(arg(eachIndex, 0), false)
            'n' -> if (arg(0, 0) == 6) reply("\u001b[?${cursorY + 1};${cursorX + 1}R")
            'p' -> if (intermediate == '$'.code) reportMode(arg(0, 0), decPrivate = true)
            'J' -> eraseInDisplay(arg(0, 0))
            'K' -> eraseInLine(arg(0, 0))
        }
    }

    /**
     * SM / RM: sets or resets an ANSI mode.
     *
     * Parameters:
     *     Mandatory:
     *         - mode (Int): 4 insert mode (IRM), 20 new line mode (LNM); others are ignored.
     *         - on (Boolean): Set (true) or reset (false).
     */
    private fun setAnsiMode(mode: Int, on: Boolean) {
        when (mode) {
            4 -> insertMode = on
            20 -> newLineMode = on
        }
    }

    /**
     * DECSET / DECRST: sets or resets a DEC private mode.
     *
     * Parameters:
     *     Mandatory:
     *         - mode (Int): The mode number, e.g. 1 cursor keys, 25 cursor visible, 1049
     *           alternate screen, 2004 bracketed paste. Unknown modes are ignored.
     *         - on (Boolean): Set (true) or reset (false).
     */
    private fun setDecMode(mode: Int, on: Boolean) {
        when (mode) {
            1 -> appCursorKeys = on // DECCKM
            5 -> reverseVideo = on // DECSCNM
            6 -> { // DECOM
                originMode = on
                setCursor(0, 0)
            }
            7 -> { // DECAWM
                autoWrap = on
                if (!on) pendingWrap = false
            }
            12 -> cursorBlink = on
            25 -> cursorVisible = on // DECTCEM
            47 -> switchScreen(on)
            1047 -> {
                if (!on && isAltScreen) altBuffer.clearScreen(Style.NORMAL)
                switchScreen(on)
            }
            1048 -> if (on) saveCursor() else restoreCursor()
            1049 -> if (on) {
                if (!isAltScreen) {
                    saveCursor()
                    switchScreen(true)
                    altBuffer.clearScreen(eraseStyle())
                }
            } else if (isAltScreen) {
                switchScreen(false)
                restoreCursor()
            }
            1000 -> mouseTracking = if (on) MOUSE_PRESS_RELEASE else MOUSE_OFF
            1002 -> mouseTracking = if (on) MOUSE_BUTTON_MOTION else MOUSE_OFF
            1003 -> mouseTracking = if (on) MOUSE_ANY_MOTION else MOUSE_OFF
            1006 -> mouseSgr = on
            2004 -> bracketedPaste = on
        }
    }

    /**
     * The state of a DEC private mode, as DECRQM reports it.
     *
     * Parameters:
     *     Mandatory:
     *         - mode (Int): The mode number.
     * Returns:
     *     Int?: 1 when set, 2 when reset, null for a mode this emulator does not know.
     */
    private fun decModeState(mode: Int): Int? = when (mode) {
        1 -> appCursorKeys
        5 -> reverseVideo
        6 -> originMode
        7 -> autoWrap
        12 -> cursorBlink == true
        25 -> cursorVisible
        47, 1047, 1049 -> isAltScreen
        1000 -> mouseTracking == MOUSE_PRESS_RELEASE
        1002 -> mouseTracking == MOUSE_BUTTON_MOTION
        1003 -> mouseTracking == MOUSE_ANY_MOTION
        1006 -> mouseSgr
        2004 -> bracketedPaste
        else -> null
    }?.let { isSet -> if (isSet) MODE_SET else MODE_RESET }

    /**
     * DECRQM: answers whether a mode is set.
     *
     * Parameters:
     *     Mandatory:
     *         - mode (Int): The mode number.
     *         - decPrivate (Boolean): A DEC private mode (CSI ? ... $ p) rather than an ANSI one.
     */
    private fun reportMode(mode: Int, decPrivate: Boolean) {
        val value = if (decPrivate) {
            decModeState(mode)
        } else {
            when (mode) {
                4 -> if (insertMode) MODE_SET else MODE_RESET
                20 -> if (newLineMode) MODE_SET else MODE_RESET
                else -> null
            }
        }
        reply("\u001b[${if (decPrivate) "?" else ""}$mode;${value ?: 0}\$y")
    }

    /**
     * Switches between the main and the alternate screen.
     *
     * Parameters:
     *     Mandatory:
     *         - toAlt (Boolean): true for the alternate screen.
     */
    private fun switchScreen(toAlt: Boolean) {
        val target = if (toAlt) altBuffer else mainBuffer
        if (screen === target) return
        screen = target
        pendingWrap = false
    }

    /**
     * DECSCUSR: the cursor shape and blinking the program asks for.
     *
     * Parameters:
     *     Mandatory:
     *         - shape (Int): 0 the user's setting, 1/2 block, 3/4 underline, 5/6 bar; odd numbers
     *           blink, even ones do not.
     */
    private fun setCursorStyle(shape: Int) {
        when (shape) {
            0 -> {
                cursorShape = CURSOR_DEFAULT
                cursorBlink = null
            }
            1, 2 -> cursorShape = CURSOR_BLOCK
            3, 4 -> cursorShape = CURSOR_UNDERLINE
            5, 6 -> cursorShape = CURSOR_BAR
        }
        if (shape in 1..6) cursorBlink = shape % 2 == 1
    }

    /** SGR: applies the colors and attributes of a CSI m sequence to the current style. */
    private fun selectGraphicRendition() {
        if (paramCount == 0) {
            style = Style.NORMAL
            return
        }
        var foreground = Style.fg(style)
        var background = Style.bg(style)
        var flags = Style.flags(style)
        var index = 0
        while (index < paramCount) {
            val parameter = arg(index, 0)
            when (parameter) {
                0 -> {
                    foreground = Style.DEFAULT_FG
                    background = Style.DEFAULT_BG
                    flags = 0
                }
                1 -> flags = flags or Style.BOLD
                2 -> flags = flags or Style.DIM
                3 -> flags = flags or Style.ITALIC
                4 -> {
                    flags = flags and (Style.UNDERLINE or Style.DOUBLE_UNDERLINE).inv()
                    val kind = if (isSubParam(index + 1)) arg(++index, 1) else 1
                    flags = flags or when (kind) {
                        0 -> 0
                        2 -> Style.DOUBLE_UNDERLINE
                        else -> Style.UNDERLINE
                    }
                }
                5, 6 -> flags = flags or Style.BLINK
                7 -> flags = flags or Style.INVERSE
                8 -> flags = flags or Style.INVISIBLE
                9 -> flags = flags or Style.STRIKETHROUGH
                21 -> flags = flags or Style.DOUBLE_UNDERLINE
                22 -> flags = flags and (Style.BOLD or Style.DIM).inv()
                23 -> flags = flags and Style.ITALIC.inv()
                24 -> flags = flags and (Style.UNDERLINE or Style.DOUBLE_UNDERLINE).inv()
                25 -> flags = flags and Style.BLINK.inv()
                27 -> flags = flags and Style.INVERSE.inv()
                28 -> flags = flags and Style.INVISIBLE.inv()
                29 -> flags = flags and Style.STRIKETHROUGH.inv()
                in 30..37 -> foreground = parameter - 30
                39 -> foreground = Style.DEFAULT_FG
                in 40..47 -> background = parameter - 40
                49 -> background = Style.DEFAULT_BG
                in 90..97 -> foreground = parameter - 90 + 8
                in 100..107 -> background = parameter - 100 + 8
                38, 48, 58 -> {
                    val (color, consumed) = extendedColor(index)
                    index += consumed
                    if (color != null) {
                        if (parameter == 38) foreground = color else if (parameter == 48) background = color
                    }
                }
            }
            index++
        }
        style = Style.encode(foreground, background, flags)
    }

    /**
     * Parses the color after 38/48/58: `;5;N`, `;2;R;G;B`, or the colon forms `:5:N`,
     * `:2:R:G:B` and `:2:CS:R:G:B`.
     *
     * Parameters:
     *     Mandatory:
     *         - index (Int): The position of the 38, 48 or 58.
     * Returns:
     *     Pair<Int?, Int>: The color (null when it is incomplete or unknown) and how many
     *     parameters it used after index.
     */
    private fun extendedColor(index: Int): Pair<Int?, Int> {
        if (isSubParam(index + 1)) {
            var subCount = 0
            while (isSubParam(index + 1 + subCount)) subCount++
            val kind = arg(index + 1, -1)
            val color = when {
                kind == COLOR_MODE_INDEXED && subCount >= 2 -> arg(index + 2, 0).coerceIn(0, MAX_PALETTE_INDEX)
                kind == COLOR_MODE_RGB && subCount >= 4 -> {
                    // With a color space id (:2:CS:R:G:B) the RGB values are the last three.
                    val first = index + 1 + subCount - 3
                    Style.rgb(arg(first, 0), arg(first + 1, 0), arg(first + 2, 0))
                }
                else -> null
            }
            return color to subCount
        }
        return when (arg(index + 1, -1)) {
            COLOR_MODE_INDEXED ->
                (if (index + 2 < paramCount) arg(index + 2, 0).coerceIn(0, MAX_PALETTE_INDEX) else null) to 2
            COLOR_MODE_RGB ->
                (if (index + 4 < paramCount) Style.rgb(arg(index + 2, 0), arg(index + 3, 0), arg(index + 4, 0)) else null) to 4
            else -> null to 0
        }
    }

    // ---------------------------------------------------------------------------------------
    // OSC and other strings

    /**
     * Collects one character of an OSC string; BEL or ST (ESC \) ends it.
     *
     * Parameters:
     *     Mandatory:
     *         - codePoint (Int): The character.
     */
    private fun oscChar(codePoint: Int) {
        if (stringEscape) {
            stringEscape = false
            finishOsc()
            state = GROUND
            if (codePoint != '\\'.code) {
                state = ESCAPE
                escape(codePoint)
            }
            return
        }
        when (codePoint) {
            BEL -> {
                finishOsc()
                state = GROUND
            }
            ESC -> stringEscape = true
            CAN, SUB -> state = GROUND
            else -> if (codePoint >= SPACE && oscBuffer.length < MAX_OSC_LENGTH) oscBuffer.appendCodePoint(codePoint)
        }
    }

    /**
     * Skips one character of a DCS, SOS, PM or APC string (not supported); ST ends it.
     *
     * Parameters:
     *     Mandatory:
     *         - codePoint (Int): The character.
     */
    private fun ignoreStringChar(codePoint: Int) {
        if (stringEscape) {
            stringEscape = false
            state = GROUND
            if (codePoint != '\\'.code) {
                state = ESCAPE
                escape(codePoint)
            }
            return
        }
        when (codePoint) {
            ESC -> stringEscape = true
            CAN, SUB -> state = GROUND
        }
    }

    /** Carries out a complete OSC string: the title (0, 2) and color queries (10, 11, 12). */
    private fun finishOsc() {
        val content = oscBuffer.toString()
        val separator = content.indexOf(';')
        val code = (if (separator >= 0) content.substring(0, separator) else content).toIntOrNull() ?: return
        val text = if (separator >= 0) content.substring(separator + 1) else ""
        when (code) {
            0, 2 -> {
                title = text
                client.onTitleChanged(text)
            }
            10, 11, 12 -> if (text == "?") {
                val rgb = client.colorFor(code) ?: return
                fun hex(channel: Int) = "%02x%02x".format(channel, channel)
                val red = hex(rgb shr 16 and BYTE_MASK)
                val green = hex(rgb shr 8 and BYTE_MASK)
                val blue = hex(rgb and BYTE_MASK)
                reply("\u001b]$code;rgb:$red/$green/$blue\u001b\\")
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Save / restore / reset

    /** DECSC: saves the cursor position, style and character sets of the current screen. */
    private fun saveCursor() {
        val saved = if (isAltScreen) savedAlt else savedMain
        saved.x = cursorX
        saved.y = cursorY
        saved.style = style
        saved.pendingWrap = pendingWrap
        saved.originMode = originMode
        saved.g0Graphics = g0Graphics
        saved.g1Graphics = g1Graphics
        saved.useG1 = useG1
    }

    /** DECRC: restores what [saveCursor] saved for the current screen. */
    private fun restoreCursor() {
        val saved = if (isAltScreen) savedAlt else savedMain
        cursorX = saved.x.coerceIn(0, cols - 1)
        cursorY = saved.y.coerceIn(0, rows - 1)
        style = saved.style
        pendingWrap = saved.pendingWrap
        originMode = saved.originMode
        g0Graphics = saved.g0Graphics
        g1Graphics = saved.g1Graphics
        useG1 = saved.useG1
    }

    /** DECSTR: resets the modes, the scroll region and the style; the screen stays. */
    private fun softReset() {
        cursorVisible = true
        insertMode = false
        originMode = false
        autoWrap = true
        appCursorKeys = false
        appKeypad = false
        scrollTop = 0
        scrollBottom = rows - 1
        style = Style.NORMAL
        g0Graphics = false
        g1Graphics = false
        useG1 = false
        pendingWrap = false
        for (eachSaved in listOf(savedMain, savedAlt)) {
            eachSaved.x = 0
            eachSaved.y = 0
            eachSaved.style = Style.NORMAL
        }
    }

    /** Full reset (RIS): modes, both screens, the history and the title. */
    fun reset() {
        softReset()
        screen = mainBuffer
        mainBuffer.clearScreen(Style.NORMAL)
        mainBuffer.clearScrollback()
        altBuffer.clearScreen(Style.NORMAL)
        cursorX = 0
        cursorY = 0
        newLineMode = false
        reverseVideo = false
        bracketedPaste = false
        mouseTracking = MOUSE_OFF
        mouseSgr = false
        cursorShape = CURSOR_DEFAULT
        cursorBlink = null
        lastPrinted = -1
        resetTabStops()
        if (title.isNotEmpty()) {
            title = ""
            client.onTitleChanged("")
        }
        changeCount++
    }

    // ---------------------------------------------------------------------------------------
    // Size

    /**
     * Changes the screen size. The scroll region and tab stops are reset; the content follows
     * the cursor (see ScreenBuffer.resize).
     *
     * Parameters:
     *     Mandatory:
     *         - newCols (Int): The new width (at least 1).
     *         - newRows (Int): The new height (at least 1).
     */
    fun resize(newCols: Int, newRows: Int) {
        if (newCols < 1 || newRows < 1 || (newCols == cols && newRows == rows)) return
        if (isAltScreen) {
            savedMain.y = mainBuffer.resize(newCols, newRows, savedMain.y, Style.NORMAL)
            cursorY = altBuffer.resize(newCols, newRows, cursorY, Style.NORMAL)
        } else {
            cursorY = mainBuffer.resize(newCols, newRows, cursorY, Style.NORMAL)
            altBuffer.resize(newCols, newRows, cursorY, Style.NORMAL)
        }
        cols = newCols
        rows = newRows
        cursorX = cursorX.coerceIn(0, cols - 1)
        savedMain.x = savedMain.x.coerceIn(0, cols - 1)
        savedAlt.x = savedAlt.x.coerceIn(0, cols - 1)
        savedAlt.y = savedAlt.y.coerceIn(0, rows - 1)
        scrollTop = 0
        scrollBottom = rows - 1
        pendingWrap = false
        resetTabStops()
        changeCount++
    }

    // ---------------------------------------------------------------------------------------

    /**
     * Sends an answer (a status report) to the program.
     *
     * Parameters:
     *     Mandatory:
     *         - answer (String): The escape sequence.
     */
    private fun reply(answer: String) = client.writeToProgram(answer.toByteArray(Charsets.UTF_8))

    /**
     * The text between two cells, for copying a selection.
     *
     * Parameters:
     *     Mandatory:
     *         - startY (Int): First row (negative for history).
     *         - startX (Int): First column of the first row.
     *         - endY (Int): Last row (inclusive).
     *         - endX (Int): Column after the last one, in the last row.
     * Returns:
     *     String: The text; rows end with "\n" unless they were wrapped (then they are joined).
     */
    fun text(startY: Int, startX: Int, endY: Int, endX: Int): String {
        val result = StringBuilder()
        for (y in startY..endY) {
            val row = screen.row(y)
            val from = if (y == startY) startX else 0
            val to = if (y == endY) endX else cols
            result.append(row.text(from, to))
            if (y != endY && !row.wrapped) result.append('\n')
        }
        return result.toString()
    }

    companion object {
        const val CURSOR_DEFAULT = 0
        const val CURSOR_BLOCK = 1
        const val CURSOR_UNDERLINE = 2
        const val CURSOR_BAR = 3

        const val MOUSE_OFF = 0
        const val MOUSE_PRESS_RELEASE = 1
        const val MOUSE_BUTTON_MOTION = 2
        const val MOUSE_ANY_MOTION = 3

        // Parser states.
        private const val GROUND = 0
        private const val ESCAPE = 1
        private const val ESCAPE_INTERMEDIATE = 2
        private const val CSI = 3
        private const val CSI_IGNORE = 4
        private const val OSC_STRING = 5
        private const val IGNORE_STRING = 6

        private const val MAX_PARAMS = 32
        private const val MAX_PARAM_VALUE = 65535
        private const val MAX_OSC_LENGTH = 4096

        // VT220 with ANSI color.
        private const val PRIMARY_DA = "\u001b[?62;22c"
        private const val SECONDARY_DA = "\u001b[>1;10;0c"

        /** DEC Special Graphics for 0x5F..0x7E (line drawing). */
        private val DEC_GRAPHICS = intArrayOf(
            0x0020, 0x25C6, 0x2592, 0x2409, 0x240C, 0x240D, 0x240A, 0x00B0,
            0x00B1, 0x2424, 0x240B, 0x2518, 0x2510, 0x250C, 0x2514, 0x253C,
            0x23BA, 0x23BB, 0x2500, 0x23BC, 0x23BD, 0x251C, 0x2524, 0x2534,
            0x252C, 0x2502, 0x2264, 0x2265, 0x03C0, 0x2260, 0x00A3, 0x00B7,
        )
    }
}
