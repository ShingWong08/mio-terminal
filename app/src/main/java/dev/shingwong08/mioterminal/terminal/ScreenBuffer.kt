package dev.shingwong08.mioterminal.terminal

/**
 * The screen plus its scrollback, stored in one ring of [Row]s.
 *
 * Row y is addressed relative to the top of the screen: 0 until [rows] is the screen, and
 * -[scrollback] until 0 is history. Scrolling the whole screen only advances the ring's start,
 * and the row that falls out of the history is cleared and reused, so a burst of output
 * allocates nothing once the ring is full.
 *
 * Parameters:
 *     Mandatory:
 *         - cols (Int): Screen width in cells.
 *         - rows (Int): Screen height in rows.
 *         - maxScrollback (Int): How many history rows are kept at most (0 for none, as on the
 *           alternate screen).
 */
class ScreenBuffer(cols: Int, rows: Int, private val maxScrollback: Int) {
    var cols = cols
        private set
    var rows = rows
        private set

    /** Number of history rows currently held above the screen. */
    var scrollback = 0
        private set

    private var ring = arrayOfNulls<Row>(rows + maxScrollback)
    private var top = 0 // ring index of screen row 0

    /**
     * Parameters:
     *     Mandatory:
     *         - y (Int): A row relative to the top of the screen (negative for history).
     * Returns:
     *     Int: Its index in the ring.
     */
    private fun ringIndexOf(y: Int): Int = Math.floorMod(top + y, ring.size)

    /**
     * A row of the screen or of the history, created when first used.
     *
     * Parameters:
     *     Mandatory:
     *         - y (Int): 0 until rows for the screen, -scrollback until 0 for history.
     * Returns:
     *     Row: The row.
     */
    fun row(y: Int): Row {
        val ringIndex = ringIndexOf(y)
        return ring[ringIndex] ?: Row(cols).also { created -> ring[ringIndex] = created }
    }

    /**
     * Scrolls rows [top, bottom] up; blank rows enter at the bottom.
     *
     * Parameters:
     *     Mandatory:
     *         - top (Int): First row of the region.
     *         - bottom (Int): Last row of the region.
     *         - count (Int): How many rows to scroll.
     *         - blankStyle (Long): Style of the rows that enter.
     *         - toScrollback (Boolean): Keep the rows that leave the top as history. Only
     *           happens when the region is the whole screen.
     */
    fun scrollUp(top: Int, bottom: Int, count: Int, blankStyle: Long, toScrollback: Boolean) {
        val scrolled = count.coerceAtMost(bottom - top + 1)
        if (scrolled <= 0) return
        if (toScrollback && maxScrollback > 0 && top == 0 && bottom == rows - 1) {
            repeat(scrolled) {
                this.top = (this.top + 1) % ring.size
                if (scrollback < maxScrollback) scrollback++
                row(rows - 1).clear(blankStyle)
            }
            return
        }
        val moved = arrayOfNulls<Row>(scrolled)
        for (offset in 0 until scrolled) moved[offset] = row(top + offset)
        for (y in top until bottom - scrolled + 1) ring[ringIndexOf(y)] = row(y + scrolled)
        for (offset in 0 until scrolled) {
            val reused = moved[offset]!!
            reused.clear(blankStyle)
            ring[ringIndexOf(bottom - scrolled + 1 + offset)] = reused
        }
    }

    /**
     * Scrolls rows [top, bottom] down; blank rows enter at the top.
     *
     * Parameters:
     *     Mandatory:
     *         - top (Int): First row of the region.
     *         - bottom (Int): Last row of the region.
     *         - count (Int): How many rows to scroll.
     *         - blankStyle (Long): Style of the rows that enter.
     */
    fun scrollDown(top: Int, bottom: Int, count: Int, blankStyle: Long) {
        val scrolled = count.coerceAtMost(bottom - top + 1)
        if (scrolled <= 0) return
        val moved = arrayOfNulls<Row>(scrolled)
        for (offset in 0 until scrolled) moved[offset] = row(bottom - offset)
        for (y in bottom downTo top + scrolled) ring[ringIndexOf(y)] = row(y - scrolled)
        for (offset in 0 until scrolled) {
            val reused = moved[offset]!!
            reused.clear(blankStyle)
            ring[ringIndexOf(top + offset)] = reused
        }
    }

    /**
     * Empties every row of the screen (the history stays).
     *
     * Parameters:
     *     Mandatory:
     *         - blankStyle (Long): Style of the empty cells.
     */
    fun clearScreen(blankStyle: Long) {
        for (y in 0 until rows) row(y).clear(blankStyle)
    }

    /** Drops the history (ED 3, `clear`). */
    fun clearScrollback() {
        for (y in -scrollback until 0) ring[ringIndexOf(y)] = null
        scrollback = 0
    }

    /**
     * Resizes the screen. The cursor anchors the content: when the screen gets shorter, rows
     * above the cursor move into history rather than the cursor's row being cut off; when it
     * gets taller, history rows come back onto the screen.
     *
     * Parameters:
     *     Mandatory:
     *         - newCols (Int): The new width.
     *         - newRows (Int): The new height.
     *         - cursorY (Int): The cursor's row before the resize.
     *         - blankStyle (Long): Style of the cells that are added.
     * Returns:
     *     Int: The cursor's row after the resize.
     */
    fun resize(newCols: Int, newRows: Int, cursorY: Int, blankStyle: Long): Int {
        if (newCols == cols && newRows == rows) return cursorY
        val lines = ArrayList<Row>(scrollback + rows)
        for (y in -scrollback until rows) lines.add(row(y))
        var screenStart = scrollback
        var newCursorY = cursorY
        var keep = lines.size
        if (newRows < rows) {
            val extra = rows - newRows
            val belowCursor = (rows - 1 - cursorY).coerceAtLeast(0)
            val dropped = extra.coerceAtMost(belowCursor)
            keep -= dropped
            screenStart += extra - dropped
            newCursorY -= extra - dropped
        } else if (newRows > rows) {
            val pulled = (newRows - rows).coerceAtMost(scrollback)
            screenStart -= pulled
            newCursorY += pulled
        }
        val newScrollback = screenStart.coerceAtMost(maxScrollback)
        val first = screenStart - newScrollback
        val newRing = arrayOfNulls<Row>(newRows + maxScrollback)
        var filled = 0
        for (lineIndex in first until keep) {
            if (filled >= newScrollback + newRows) break
            val line = lines[lineIndex]
            line.resize(newCols, blankStyle)
            newRing[filled++] = line
        }
        ring = newRing
        top = newScrollback
        scrollback = newScrollback
        cols = newCols
        rows = newRows
        return newCursorY.coerceIn(0, newRows - 1)
    }
}
