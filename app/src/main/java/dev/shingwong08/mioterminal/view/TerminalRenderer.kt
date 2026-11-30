package dev.shingwong08.mioterminal.view

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import dev.shingwong08.mioterminal.terminal.ColorScheme
import dev.shingwong08.mioterminal.terminal.Row
import dev.shingwong08.mioterminal.terminal.Style
import dev.shingwong08.mioterminal.terminal.TerminalEmulator
import kotlin.math.ceil
import kotlin.math.max

/** A broken imported font can measure 0; the cell is then this fraction of the text size. */
private const val FALLBACK_CELL_WIDTH = 0.6f
private const val FALLBACK_LINE_HEIGHT = 1.2f

/** Underline and strike-through thickness, as a fraction of the text size. */
private const val LINE_THICKNESS_RATIO = 14f
private const val ITALIC_SKEW = -0.22f

/** A glyph up to 5 % wider than its cell is drawn as it is; wider ones are squeezed. */
private const val SQUEEZE_TOLERANCE = 1.05f
private const val CURSOR_UNDERLINE_RATIO = 8f
private const val CURSOR_BAR_RATIO = 6f
private const val MIN_CURSOR_THICKNESS = 2f
private const val BATCH_CHARS = 1024
private const val PRINTABLE_FIRST = 0x20
private const val PRINTABLE_LAST = 0x7E

/** Bold text in colors 0 - 7 becomes 8 - 15 when bold_is_bright is on. */
private const val BRIGHT_OFFSET = 8
private const val BASE_COLOR_LAST = 7
private const val CHANNEL_MASK = 0xFF
private const val OPAQUE_ALPHA = 0xFF
private const val LOW_32_BITS = 0xFFFFFFFFL

/**
 * Draws the emulator's visible rows. Cells with the same style form a run: one background rect
 * per run, and printable ASCII inside a run goes out in one drawText call (a monospace font's
 * advance equals the cell width). Other characters are placed cell by cell, because fallback
 * fonts (CJK, symbols) do not share that advance.
 *
 * Parameters:
 *     Mandatory:
 *         - typeface (Typeface): The terminal font.
 *         - textSizePx (Float): Text size in pixels.
 *         - lineSpacing (Float): Line height as a multiple of the font's own.
 */
class TerminalRenderer(typeface: Typeface, textSizePx: Float, lineSpacing: Float) {
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.typeface = typeface
        textSize = textSizePx
    }
    private val fillPaint = Paint()

    // A broken imported font can measure 0; never let that turn into "infinitely many columns".
    val cellWidth: Float = textPaint.measureText("M").takeIf { width -> width >= 1f }
        ?: (textSizePx * FALLBACK_CELL_WIDTH).coerceAtLeast(1f)
    val cellHeight: Int
    private val baseline: Float
    private val lineThickness = max(1f, textSizePx / LINE_THICKNESS_RATIO)

    /** Reused for every drawText call, so drawing allocates nothing. */
    private val chars = CharArray(BATCH_CHARS)

    init {
        val metrics = textPaint.fontMetrics
        val natural = (metrics.descent - metrics.ascent).takeIf { height -> height >= 1f } ?: (textSizePx * FALLBACK_LINE_HEIGHT)
        cellHeight = ceil(natural * lineSpacing).toInt().coerceAtLeast(1)
        baseline = (cellHeight - natural) / 2f - metrics.ascent
    }

    class Cursor(val visible: Boolean, val shape: Int, val focused: Boolean)

    /** Selected cells, rows in emulator coordinates (negative = history), end inclusive. */
    class Selection(val startRow: Int, val startCol: Int, val endRow: Int, val endCol: Int)

    /** Bold text in one of the 8 base colors uses the matching bright color (classic xterm). */
    var boldIsBright = false

    /**
     * The color behind the text where no cell sets its own (reverse video swaps it).
     *
     * Parameters:
     *     Mandatory:
     *         - emulator (TerminalEmulator): Gives the reverse video mode.
     *         - scheme (ColorScheme): The colors.
     * Returns:
     *     Int: The ARGB color.
     */
    fun defaultBackground(emulator: TerminalEmulator, scheme: ColorScheme): Int =
        if (emulator.reverseVideo) scheme.foreground else scheme.background

    /**
     * Draws every visible row, the selection and the cursor. Call while holding the emulator's
     * monitor.
     *
     * Parameters:
     *     Mandatory:
     *         - canvas (Canvas): Where to draw.
     *         - emulator (TerminalEmulator): The screen to draw.
     *         - scheme (ColorScheme): The colors.
     *         - topRow (Int): The emulator row shown at the top (negative while scrolled back).
     *         - cursor (Cursor): Whether and how to draw the cursor.
     *         - left (Float): x of the first column.
     *         - top (Float): y of the first row.
     *     Optional:
     *         - selection (Selection?): Cells to highlight.
     *     Default:
     *         - selection: null
     */
    fun draw(
        canvas: Canvas,
        emulator: TerminalEmulator,
        scheme: ColorScheme,
        topRow: Int,
        cursor: Cursor,
        left: Float,
        top: Float,
        selection: Selection? = null,
    ) {
        val screenBackground = defaultBackground(emulator, scheme)
        val cols = emulator.cols
        for (screenRow in 0 until emulator.rows) {
            val rowIndex = topRow + screenRow
            val row = emulator.row(rowIndex)
            val rowTop = top + screenRow * cellHeight
            val cellCount = minOf(cols, row.cols)
            // Selected cells of this row: [selectedFrom, selectedTo).
            var selectedFrom = -1
            var selectedTo = -1
            if (selection != null && rowIndex >= selection.startRow && rowIndex <= selection.endRow) {
                selectedFrom = if (rowIndex == selection.startRow) selection.startCol else 0
                selectedTo = if (rowIndex == selection.endRow) selection.endCol + 1 else cols
            }
            var x = 0
            while (x < cellCount) {
                val cellStyle = row.style[x]
                val selected = x in selectedFrom until selectedTo
                var end = x + 1
                while (end < cellCount && row.style[end] == cellStyle && (end in selectedFrom until selectedTo) == selected) end++
                drawRun(canvas, emulator, scheme, row, x, end, cellStyle, screenBackground, left, rowTop, selected)
                x = end
            }
            if (selectedTo > cellCount) {
                fillPaint.color = scheme.selection
                val selectionLeft = left + maxOf(cellCount, selectedFrom) * cellWidth
                canvas.drawRect(selectionLeft, rowTop, left + selectedTo * cellWidth, rowTop + cellHeight, fillPaint)
            }
        }
        val cursorRow = emulator.cursorY - topRow
        if (cursor.visible && emulator.cursorVisible && cursorRow in 0 until emulator.rows) {
            drawCursor(canvas, emulator, scheme, cursor, left, top + cursorRow * cellHeight)
        }
    }

    /**
     * The colors a style is drawn with, after bold-is-bright, inverse and dim.
     *
     * Parameters:
     *     Mandatory:
     *         - emulator (TerminalEmulator): Gives the reverse video mode.
     *         - scheme (ColorScheme): The colors.
     *         - cellStyle (Long): The packed style.
     * Returns:
     *     Long: Foreground in the high 32 bits, background in the low 32 bits (no allocation).
     */
    private fun colors(emulator: TerminalEmulator, scheme: ColorScheme, cellStyle: Long): Long {
        val flags = Style.flags(cellStyle)
        var foregroundIndex = Style.fg(cellStyle)
        if (boldIsBright && flags and Style.BOLD != 0 && foregroundIndex in 0..BASE_COLOR_LAST) foregroundIndex += BRIGHT_OFFSET
        var foreground = scheme.resolve(foregroundIndex)
        var background = scheme.resolve(Style.bg(cellStyle))
        if ((flags and Style.INVERSE != 0) != emulator.reverseVideo) {
            val swapped = foreground
            foreground = background
            background = swapped
        }
        if (flags and Style.DIM != 0) foreground = blend(foreground, background)
        return (foreground.toLong() shl 32) or (background.toLong() and LOW_32_BITS)
    }

    /**
     * Draws cells [start, end) of a row, which all share one style.
     *
     * Parameters:
     *     Mandatory:
     *         - canvas (Canvas): Where to draw.
     *         - emulator (TerminalEmulator): Gives the reverse video mode.
     *         - scheme (ColorScheme): The colors.
     *         - row (Row): The row.
     *         - start (Int): First cell.
     *         - end (Int): Cell after the last one.
     *         - cellStyle (Long): The style of the run.
     *         - defaultBackground (Int): Backgrounds of this color are not drawn (the view
     *           already filled it).
     *         - left (Float): x of the first column.
     *         - rowTop (Float): y of the row's top.
     *         - selected (Boolean): Draw the selection background.
     */
    private fun drawRun(
        canvas: Canvas,
        emulator: TerminalEmulator,
        scheme: ColorScheme,
        row: Row,
        start: Int,
        end: Int,
        cellStyle: Long,
        defaultBackground: Int,
        left: Float,
        rowTop: Float,
        selected: Boolean,
    ) {
        val pair = colors(emulator, scheme, cellStyle)
        val foreground = (pair ushr 32).toInt()
        val background = if (selected) scheme.selection else pair.toInt()
        val runLeft = left + start * cellWidth
        val runRight = left + end * cellWidth
        if (background != defaultBackground) {
            fillPaint.color = background
            canvas.drawRect(runLeft, rowTop, runRight, rowTop + cellHeight, fillPaint)
        }
        val flags = Style.flags(cellStyle)
        if (flags and Style.INVISIBLE != 0) return

        textPaint.color = foreground
        textPaint.isFakeBoldText = flags and Style.BOLD != 0
        textPaint.textSkewX = if (flags and Style.ITALIC != 0) ITALIC_SKEW else 0f
        val y = rowTop + baseline

        val text = row.text
        var batchStart = -1
        var batchLength = 0
        for (cell in start until end) {
            val codePoint = text[cell]
            if (codePoint in PRINTABLE_FIRST..PRINTABLE_LAST && row.combiningAt(cell) == null && batchLength < chars.size) {
                if (batchStart < 0) batchStart = cell
                chars[batchLength++] = codePoint.toChar()
                continue
            }
            if (batchLength > 0) {
                canvas.drawText(chars, 0, batchLength, left + batchStart * cellWidth, y, textPaint)
                batchLength = 0
                batchStart = -1
            }
            if (codePoint <= PRINTABLE_FIRST || codePoint == Row.WIDE_TAIL) continue
            val cells = if (cell + 1 < row.cols && text[cell + 1] == Row.WIDE_TAIL) 2 else 1
            drawCell(canvas, codePoint, row.combiningAt(cell), left + cell * cellWidth, cells, y)
        }
        if (batchLength > 0) canvas.drawText(chars, 0, batchLength, left + batchStart * cellWidth, y, textPaint)

        if (flags and (Style.UNDERLINE or Style.DOUBLE_UNDERLINE) != 0) {
            val underlineY = y + lineThickness * 1.5f
            fillPaint.color = foreground
            canvas.drawRect(runLeft, underlineY, runRight, underlineY + lineThickness, fillPaint)
            if (flags and Style.DOUBLE_UNDERLINE != 0) {
                canvas.drawRect(runLeft, underlineY + lineThickness * 2, runRight, underlineY + lineThickness * 3, fillPaint)
            }
        }
        if (flags and Style.STRIKETHROUGH != 0) {
            val strikeY = rowTop + cellHeight / 2f
            fillPaint.color = foreground
            canvas.drawRect(runLeft, strikeY, runRight, strikeY + lineThickness, fillPaint)
        }
    }

    /**
     * One character centered in its cell(s), squeezed if the glyph is wider than them.
     *
     * Parameters:
     *     Mandatory:
     *         - canvas (Canvas): Where to draw.
     *         - codePoint (Int): The character.
     *         - combining (String?): Combining marks drawn with it, or null.
     *         - x (Float): Left edge of the cell.
     *         - cells (Int): 1, or 2 for a wide character.
     *         - y (Float): The text baseline.
     */
    private fun drawCell(canvas: Canvas, codePoint: Int, combining: String?, x: Float, cells: Int, y: Float) {
        val available = cells * cellWidth
        if (combining == null) {
            val length = Character.toChars(codePoint, chars, 0)
            val measured = textPaint.measureText(chars, 0, length)
            if (measured > available * SQUEEZE_TOLERANCE) {
                textPaint.textScaleX = available / measured
                canvas.drawText(chars, 0, length, x, y, textPaint)
                textPaint.textScaleX = 1f
            } else {
                canvas.drawText(chars, 0, length, x + (available - measured) / 2f, y, textPaint)
            }
        } else {
            val text = String(Character.toChars(codePoint)) + combining
            val measured = textPaint.measureText(text)
            canvas.drawText(text, x + ((available - measured) / 2f).coerceAtLeast(0f), y, textPaint)
        }
    }

    /**
     * Draws the cursor: a block (with the character in the background color), an underline or
     * a bar; an outline when the terminal does not have focus.
     *
     * Parameters:
     *     Mandatory:
     *         - canvas (Canvas): Where to draw.
     *         - emulator (TerminalEmulator): Gives the cursor position and shape.
     *         - scheme (ColorScheme): The colors.
     *         - cursor (Cursor): The user's shape and the focus.
     *         - left (Float): x of the first column.
     *         - rowTop (Float): y of the cursor row's top.
     */
    private fun drawCursor(
        canvas: Canvas,
        emulator: TerminalEmulator,
        scheme: ColorScheme,
        cursor: Cursor,
        left: Float,
        rowTop: Float,
    ) {
        val row = emulator.row(emulator.cursorY)
        val x = emulator.cursorX
        val cells = if (x + 1 < row.cols && row.text[x + 1] == Row.WIDE_TAIL) 2 else 1
        val cursorLeft = left + x * cellWidth
        val cursorRight = cursorLeft + cells * cellWidth
        fillPaint.color = scheme.cursor
        val shape = if (emulator.cursorShape != TerminalEmulator.CURSOR_DEFAULT) emulator.cursorShape else cursor.shape
        when {
            !cursor.focused -> {
                fillPaint.style = Paint.Style.STROKE
                fillPaint.strokeWidth = lineThickness
                canvas.drawRect(cursorLeft, rowTop, cursorRight, rowTop + cellHeight, fillPaint)
                fillPaint.style = Paint.Style.FILL
            }
            shape == TerminalEmulator.CURSOR_UNDERLINE -> {
                val height = max(MIN_CURSOR_THICKNESS, cellHeight / CURSOR_UNDERLINE_RATIO)
                canvas.drawRect(cursorLeft, rowTop + cellHeight - height, cursorRight, rowTop + cellHeight, fillPaint)
            }
            shape == TerminalEmulator.CURSOR_BAR -> {
                val width = max(MIN_CURSOR_THICKNESS, cellWidth / CURSOR_BAR_RATIO)
                canvas.drawRect(cursorLeft, rowTop, cursorLeft + width, rowTop + cellHeight, fillPaint)
            }
            else -> {
                canvas.drawRect(cursorLeft, rowTop, cursorRight, rowTop + cellHeight, fillPaint)
                val codePoint = row.text[x]
                if (codePoint > PRINTABLE_FIRST) {
                    textPaint.color = defaultBackground(emulator, scheme)
                    val cellStyle = row.style[x]
                    textPaint.isFakeBoldText = Style.flags(cellStyle) and Style.BOLD != 0
                    textPaint.textSkewX = 0f
                    drawCell(canvas, codePoint, row.combiningAt(x), cursorLeft, cells, rowTop + baseline)
                }
            }
        }
    }

    /**
     * Halfway between two colors (for dim text).
     *
     * Parameters:
     *     Mandatory:
     *         - foreground (Int): ARGB.
     *         - background (Int): ARGB.
     * Returns:
     *     Int: The opaque average of the two.
     */
    private fun blend(foreground: Int, background: Int): Int {
        fun mix(shift: Int) = (((foreground shr shift) and CHANNEL_MASK) + ((background shr shift) and CHANNEL_MASK)) / 2
        return (OPAQUE_ALPHA shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }
}
