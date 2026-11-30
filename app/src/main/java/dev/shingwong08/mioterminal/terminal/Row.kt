package dev.shingwong08.mioterminal.terminal

/** Code point of an empty cell (drawn as a space). */
private const val EMPTY = 0

/**
 * One terminal line: a code point and a packed [Style] per cell, in primitive arrays.
 *
 * A code point of 0 is an empty cell (drawn as a space). The right half of a double-width
 * character holds [WIDE_TAIL]. Combining marks are rare, so they live in a lazily created side
 * array instead of widening every cell.
 *
 * Parameters:
 *     Mandatory:
 *         - cols (Int): Number of cells.
 *     Optional:
 *         - style (Long): Style of the empty cells.
 *     Default:
 *         - style: Style.NORMAL
 */
class Row(cols: Int, style: Long = Style.NORMAL) {
    var text = IntArray(cols)
        private set
    var style = LongArray(cols).also { styles -> styles.fill(style) }
        private set

    /** The line continues on the next row (it was wrapped, not ended by a newline). */
    var wrapped = false
    private var combining: Array<String?>? = null

    val cols: Int get() = text.size

    /**
     * Writes one cell; any combining marks it had are dropped.
     *
     * Parameters:
     *     Mandatory:
     *         - x (Int): The column.
     *         - codePoint (Int): The character, 0 for empty, or [WIDE_TAIL].
     *         - cellStyle (Long): The packed style.
     */
    fun set(x: Int, codePoint: Int, cellStyle: Long) {
        text[x] = codePoint
        style[x] = cellStyle
        combining?.set(x, null)
    }

    /**
     * Parameters:
     *     Mandatory:
     *         - x (Int): The column.
     * Returns:
     *     String?: The combining marks drawn on top of the cell, or null when it has none.
     */
    fun combiningAt(x: Int): String? = combining?.get(x)

    /**
     * Adds a combining mark (an accent, a variation selector) to a cell.
     *
     * Parameters:
     *     Mandatory:
     *         - x (Int): The column of the character the mark belongs to.
     *         - codePoint (Int): The mark.
     */
    fun addCombining(x: Int, codePoint: Int) {
        val marks = combining ?: arrayOfNulls<String>(cols).also { created -> combining = created }
        marks[x] = (marks[x] ?: "") + String(Character.toChars(codePoint))
    }

    /**
     * Empties the whole row.
     *
     * Parameters:
     *     Mandatory:
     *         - blankStyle (Long): Style of the empty cells (its background shows).
     */
    fun clear(blankStyle: Long) {
        text.fill(EMPTY)
        style.fill(blankStyle)
        wrapped = false
        combining = null
    }

    /**
     * Empties cells [from, to), also clearing the other half of any wide character cut in two.
     *
     * Parameters:
     *     Mandatory:
     *         - from (Int): First column (clamped to the row).
     *         - to (Int): Column after the last one (clamped to the row).
     *         - blankStyle (Long): Style of the empty cells.
     */
    fun clear(from: Int, to: Int, blankStyle: Long) {
        val start = from.coerceIn(0, cols)
        val end = to.coerceIn(start, cols)
        if (start >= end) return
        if (start > 0 && text[start] == WIDE_TAIL) text[start - 1] = EMPTY
        if (end < cols && text[end] == WIDE_TAIL) text[end] = EMPTY
        text.fill(EMPTY, start, end)
        style.fill(blankStyle, start, end)
        combining?.fill(null, start, end)
    }

    /**
     * Inserts blank cells (ICH); cells pushed past the right edge are lost.
     *
     * Parameters:
     *     Mandatory:
     *         - x (Int): Where the blanks go.
     *         - count (Int): How many blanks.
     *         - blankStyle (Long): Style of the blanks.
     */
    fun insertCells(x: Int, count: Int, blankStyle: Long) {
        if (x !in 0 until cols) return
        val inserted = count.coerceAtMost(cols - x)
        if (text[x] == WIDE_TAIL && x > 0) text[x - 1] = EMPTY
        System.arraycopy(text, x, text, x + inserted, cols - x - inserted)
        System.arraycopy(style, x, style, x + inserted, cols - x - inserted)
        combining?.let { marks -> System.arraycopy(marks, x, marks, x + inserted, cols - x - inserted) }
        clear(x, x + inserted, blankStyle)
        // A wide character split by the right edge loses its tail.
        if (text[cols - 1] != WIDE_TAIL && cols >= 2 && CharWidth.isWide(text[cols - 1])) text[cols - 1] = EMPTY
    }

    /**
     * Deletes cells (DCH), shifting the rest left and filling the end with blanks.
     *
     * Parameters:
     *     Mandatory:
     *         - x (Int): The first cell to delete.
     *         - count (Int): How many cells.
     *         - blankStyle (Long): Style of the blanks that enter at the right.
     */
    fun deleteCells(x: Int, count: Int, blankStyle: Long) {
        if (x !in 0 until cols) return
        val deleted = count.coerceAtMost(cols - x)
        if (text[x] == WIDE_TAIL && x > 0) text[x - 1] = EMPTY
        if (x + deleted < cols && text[x + deleted] == WIDE_TAIL) text[x + deleted] = EMPTY
        System.arraycopy(text, x + deleted, text, x, cols - x - deleted)
        System.arraycopy(style, x + deleted, style, x, cols - x - deleted)
        combining?.let { marks -> System.arraycopy(marks, x + deleted, marks, x, cols - x - deleted) }
        text.fill(EMPTY, cols - deleted, cols)
        style.fill(blankStyle, cols - deleted, cols)
        combining?.fill(null, cols - deleted, cols)
    }

    /**
     * Changes the number of cells, keeping the content on the left.
     *
     * Parameters:
     *     Mandatory:
     *         - newCols (Int): The new width.
     *         - blankStyle (Long): Style of the cells added on the right.
     */
    fun resize(newCols: Int, blankStyle: Long) {
        if (newCols == cols) return
        val oldCols = cols
        text = text.copyOf(newCols)
        style = style.copyOf(newCols)
        combining = combining?.copyOf(newCols)
        if (newCols > oldCols) {
            style.fill(blankStyle, oldCols, newCols)
        } else if (newCols > 0 && CharWidth.isWide(text[newCols - 1])) {
            text[newCols - 1] = EMPTY // its tail was cut off
        }
    }

    /**
     * Returns:
     *     Int: The column after the last non-empty cell (0 for an empty row).
     */
    fun contentLength(): Int {
        var length = cols
        while (length > 0 && text[length - 1] == EMPTY) length--
        return length
    }

    /**
     * The text of a part of the row, for copying and for tests.
     *
     * Parameters:
     *     Optional:
     *         - from (Int): First column.
     *         - to (Int): Column after the last one.
     *     Default:
     *         - from: 0
     *         - to: cols
     * Returns:
     *     String: Empty cells become spaces, trailing empty cells are dropped, combining marks
     *     follow their character.
     */
    fun text(from: Int = 0, to: Int = cols): String {
        val end = to.coerceAtMost(contentLength())
        val result = StringBuilder()
        for (x in from.coerceAtLeast(0) until end) {
            when (val codePoint = text[x]) {
                WIDE_TAIL -> continue
                EMPTY -> result.append(' ')
                else -> result.appendCodePoint(codePoint)
            }
            combining?.get(x)?.let { marks -> result.append(marks) }
        }
        return result.toString()
    }

    companion object {
        const val WIDE_TAIL = -1
    }
}
