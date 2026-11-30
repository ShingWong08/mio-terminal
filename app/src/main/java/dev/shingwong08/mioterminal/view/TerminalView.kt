package dev.shingwong08.mioterminal.view

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.Typeface
import android.os.SystemClock
import android.text.InputType
import android.util.AttributeSet
import android.util.TypedValue
import android.view.ActionMode
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.OverScroller
import androidx.core.graphics.ColorUtils
import dev.shingwong08.mioterminal.session.TerminalSession
import dev.shingwong08.mioterminal.settings.KeyLayout
import dev.shingwong08.mioterminal.terminal.ColorScheme
import dev.shingwong08.mioterminal.terminal.KeyEncoder
import dev.shingwong08.mioterminal.terminal.KeyEncoder.Key
import dev.shingwong08.mioterminal.terminal.Row
import dev.shingwong08.mioterminal.terminal.TerminalEmulator
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

private const val DEFAULT_TEXT_SP = 13f
private const val MIN_TEXT_SP = 6f
private const val MAX_TEXT_SP = 40f

/** The grid never gets smaller than this, however large the font. */
private const val MIN_COLUMNS = 4
private const val MIN_ROWS = 2

private const val MENU_COPY = 1
private const val MENU_PASTE = 2
private const val MENU_SELECT_ALL = 3

private const val BLINK_INTERVAL_MS = 530L

/** Blinking stops after this long without typing, so an idle terminal draws nothing at all. */
private const val BLINK_STOP_AFTER_MS = 15_000L
private const val FLASH_MS = 120L
private const val FLASH_ALPHA = 0x30

/** A pinch changes the font size in steps of 8 %, so the grid does not resize on every frame. */
private const val PINCH_STEP = 0.08f
private const val BRACKETED_PASTE_START = "\u001b[200~"
private const val BRACKETED_PASTE_END = "\u001b[201~"

/**
 * Shows a [TerminalSession] and sends keyboard and touch input to it.
 *
 * Parameters:
 *     Mandatory:
 *         - context (Context): The screen's context.
 *     Optional:
 *         - attrs (AttributeSet?): Layout attributes.
 *     Default:
 *         - attrs: null
 */
class TerminalView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var session: TerminalSession? = null
        private set

    var colorScheme: ColorScheme = ColorScheme.DEFAULT
        set(value) {
            field = value
            invalidate()
        }

    var boldIsBright: Boolean
        get() = renderer.boldIsBright
        set(value) {
            renderer.boldIsBright = value
            invalidate()
        }

    /** Cursor shape when the program does not choose one (TerminalEmulator.CURSOR_*). */
    var cursorShape = TerminalEmulator.CURSOR_BLOCK
        set(value) {
            field = value
            invalidate()
        }

    var cursorBlink = false
        set(value) {
            field = value
            restartBlink()
        }

    var copyOnSelect = false

    /** Sticky modifiers from the extra keys row, consumed by the next key. */
    var stickyModifiers: (() -> Int)? = null

    /** A key was pressed in a session whose program has exited. */
    var onRestartRequest: ((TerminalSession) -> Unit)? = null

    /** A pinch changed the font size (in sp), so the config can store it. */
    var onTextSizeChanged: ((Float) -> Unit)? = null

    var onCopied: (() -> Unit)? = null

    private var textSizeSp = DEFAULT_TEXT_SP
    private var typeface: Typeface = Typeface.MONOSPACE
    private var lineSpacing = 1.0f
    private var renderer = TerminalRenderer(typeface, sp(textSizeSp), lineSpacing)

    /** First visible row: 0 shows the live screen, negative values show history. */
    private var topRow = 0
    private var scrollRemainder = 0f
    private val scroller = OverScroller(context)
    private val framePending = AtomicBoolean(false)

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    /**
     * Shows another session (a tab was selected), at its live screen.
     *
     * Parameters:
     *     Mandatory:
     *         - newSession (TerminalSession): The session to show.
     */
    fun attach(newSession: TerminalSession) {
        if (session !== newSession) clearSelection()
        session = newSession
        topRow = 0
        scroller.forceFinished(true)
        framePending.set(false)
        noteTyping() // a freshly shown tab blinks its cursor for a while
        updateSize()
        invalidate()
    }

    /**
     * Font, size and line spacing; rebuilds the glyph metrics only when something changed.
     *
     * Parameters:
     *     Mandatory:
     *         - newTypeface (Typeface): The terminal font.
     *         - sizeSp (Float): Text size in sp (clamped to 6 - 40).
     *         - spacing (Float): Line height as a multiple of the font's own.
     */
    fun setFont(newTypeface: Typeface, sizeSp: Float, spacing: Float) {
        val size = sizeSp.coerceIn(MIN_TEXT_SP, MAX_TEXT_SP)
        if (newTypeface == typeface && size == textSizeSp && spacing == lineSpacing) return
        typeface = newTypeface
        textSizeSp = size
        lineSpacing = spacing
        val bright = renderer.boldIsBright
        renderer = TerminalRenderer(typeface, sp(textSizeSp), lineSpacing).also { newRenderer -> newRenderer.boldIsBright = bright }
        updateSize()
        invalidate()
    }

    /**
     * Changes only the text size (pinch to zoom).
     *
     * Parameters:
     *     Mandatory:
     *         - value (Float): The new size in sp.
     */
    private fun setTextSizeSp(value: Float) = setFont(typeface, value, lineSpacing)

    /**
     * Columns and rows that fit the view at the current font size.
     *
     * Parameters:
     *     Optional:
     *         - viewWidth (Int): Width to fit, in pixels.
     *         - viewHeight (Int): Height to fit, in pixels.
     *     Default:
     *         - viewWidth: the view's width
     *         - viewHeight: the view's height
     * Returns:
     *     Pair<Int, Int>: (columns, rows), at least 4 x 2.
     */
    fun gridSize(viewWidth: Int = width, viewHeight: Int = height): Pair<Int, Int> {
        val cols = ((viewWidth - paddingLeft - paddingRight) / renderer.cellWidth).toInt().coerceAtLeast(MIN_COLUMNS)
        val rows = ((viewHeight - paddingTop - paddingBottom) / renderer.cellHeight).coerceAtLeast(MIN_ROWS)
        return cols to rows
    }

    /** Safe from any thread; at most one redraw per frame however much output arrives. */
    fun requestFrame() {
        if (framePending.compareAndSet(false, true)) postInvalidateOnAnimation()
    }

    /** A frame requested while detached was dropped; allow new requests. */
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        framePending.set(false)
        invalidate()
    }

    /**
     * The view changed size (rotation, keyboard): the session gets the new grid.
     *
     * Parameters:
     *     Mandatory:
     *         - newWidth (Int): New width in pixels.
     *         - newHeight (Int): New height in pixels.
     *         - oldWidth (Int): Old width in pixels.
     *         - oldHeight (Int): Old height in pixels.
     */
    override fun onSizeChanged(newWidth: Int, newHeight: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(newWidth, newHeight, oldWidth, oldHeight)
        updateSize()
    }

    /**
     * Sets the padding (window_padding_width) and resizes the grid when it changed.
     *
     * Parameters:
     *     Mandatory:
     *         - left (Int): Pixels.
     *         - top (Int): Pixels.
     *         - right (Int): Pixels.
     *         - bottom (Int): Pixels.
     */
    override fun setPadding(left: Int, top: Int, right: Int, bottom: Int) {
        val changed = left != paddingLeft || top != paddingTop || right != paddingRight || bottom != paddingBottom
        super.setPadding(left, top, right, bottom)
        if (changed) updateSize()
    }

    /** Tells the session how many columns and rows fit now. */
    private fun updateSize() {
        val current = session ?: return
        if (width == 0 || height == 0) return
        val (cols, rows) = gridSize()
        current.resize(cols, rows, width, height)
    }

    /**
     * Draws the session: background, rows, selection, cursor and the visual bell.
     *
     * Parameters:
     *     Mandatory:
     *         - canvas (Canvas): Where to draw.
     */
    override fun onDraw(canvas: Canvas) {
        framePending.set(false)
        val current = session
        if (current == null) {
            canvas.drawColor(colorScheme.background)
            return
        }
        val emulator = current.emulator
        synchronized(emulator) {
            canvas.drawColor(renderer.defaultBackground(emulator, colorScheme))
            topRow = topRow.coerceIn(-emulator.scrollbackRows, 0)
            renderer.draw(
                canvas, emulator, colorScheme, topRow,
                TerminalRenderer.Cursor(visible = topRow == 0 && blinkOn, shape = cursorShape, focused = hasFocus()),
                paddingLeft.toFloat(), paddingTop.toFloat(),
                currentSelection(),
            )
        }
        if (SystemClock.uptimeMillis() < flashUntil) {
            canvas.drawColor(ColorUtils.setAlphaComponent(colorScheme.foreground, FLASH_ALPHA))
        }
    }

    /**
     * The cursor is drawn hollow without focus, and blinks only with it.
     *
     * Parameters:
     *     Mandatory:
     *         - gainFocus (Boolean): Focus was gained (true) or lost.
     *         - direction (Int): Passed on.
     *         - previouslyFocusedRect (Rect?): Passed on.
     */
    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        restartBlink()
        invalidate()
    }

    // ---------------------------------------------------------------------------------------
    // Cursor blinking and the visual bell. Blinking stops after a while without typing, so an
    // idle terminal draws nothing at all.

    private var blinkOn = true
    private var lastTyping = 0L
    private var flashUntil = 0L

    private val blinker = object : Runnable {
        override fun run() {
            val idle = SystemClock.uptimeMillis() - lastTyping > BLINK_STOP_AFTER_MS
            if (!cursorBlink || !hasFocus() || idle) {
                if (!blinkOn) {
                    blinkOn = true
                    invalidate()
                }
                return
            }
            blinkOn = !blinkOn
            invalidate()
            postDelayed(this, BLINK_INTERVAL_MS)
        }
    }

    /** Shows the cursor and starts blinking again (if blinking is on and the view has focus). */
    private fun restartBlink() {
        removeCallbacks(blinker)
        blinkOn = true
        if (cursorBlink && hasFocus()) postDelayed(blinker, BLINK_INTERVAL_MS)
    }

    /** The user typed: keep blinking for another while. */
    private fun noteTyping() {
        lastTyping = SystemClock.uptimeMillis()
        if (cursorBlink) restartBlink()
    }

    /** Briefly tints the screen (visual bell). */
    fun flash() {
        flashUntil = SystemClock.uptimeMillis() + FLASH_MS
        invalidate()
        postDelayed({ invalidate() }, FLASH_MS + 10)
    }

    /** Stops blinking when the view goes away. */
    override fun onDetachedFromWindow() {
        removeCallbacks(blinker)
        super.onDetachedFromWindow()
    }

    // ---------------------------------------------------------------------------------------
    // Text input

    /**
     * Returns:
     *     Boolean: true, so the soft keyboard can be shown for this view.
     */
    override fun onCheckIsTextEditor(): Boolean = true

    /**
     * Connects the soft keyboard.
     *
     * Parameters:
     *     Mandatory:
     *         - outAttrs (EditorInfo): Filled in with the input type and options.
     * Returns:
     *     InputConnection: A [TerminalInputConnection].
     */
    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        // A text field (not TYPE_NULL) so composing input methods such as Pinyin, Cangjie and
        // Zhuyin work; suggestions off so plain keys are committed one by one.
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_ACTION_NONE
        return TerminalInputConnection(this)
    }

    /** Takes the focus and shows the soft keyboard. */
    fun showKeyboard() {
        requestFocus()
        context.getSystemService(InputMethodManager::class.java)?.showSoftInput(this, 0)
    }

    /** Hides the soft keyboard when it is shown, shows it otherwise (the ⌨ extra key). */
    fun toggleKeyboard() {
        val inputMethods = context.getSystemService(InputMethodManager::class.java) ?: return
        val visible = rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
        if (visible) inputMethods.hideSoftInputFromWindow(windowToken, 0) else showKeyboard()
    }

    /**
     * The session to type into. Typing also ends a selection and jumps back to the live screen.
     *
     * Returns:
     *     TerminalSession?: The session, or null when there is none or its program has exited
     *     (the restart request is sent instead).
     */
    private fun liveSession(): TerminalSession? {
        val current = session ?: return null
        if (current.exitCode != null) {
            onRestartRequest?.invoke(current)
            return null
        }
        clearSelection()
        snapToBottom()
        noteTyping()
        return current
    }

    /**
     * Text from the keyboard. Newlines become carriage returns, as from a real terminal.
     *
     * Parameters:
     *     Mandatory:
     *         - text (String): The text; a single character gets the sticky modifiers.
     */
    fun sendText(text: String) {
        val current = liveSession() ?: return
        val mods = stickyModifiers?.invoke() ?: 0
        if (mods != 0 && text.codePointCount(0, text.length) == 1) {
            current.write(KeyEncoder.encodeChar(text.codePointAt(0), mods and KeyEncoder.CTRL != 0, mods and KeyEncoder.ALT != 0))
            return
        }
        current.write(text.replace("\r\n", "\r").replace('\n', '\r'))
    }

    /**
     * A key from the extra keys row, with its modifiers already resolved.
     *
     * Parameters:
     *     Mandatory:
     *         - key (KeyLayout.Key): The key.
     *         - mods (Int): KeyEncoder.CTRL and/or KeyEncoder.ALT, or 0.
     */
    fun sendExtraKey(key: KeyLayout.Key, mods: Int) {
        val current = liveSession() ?: return
        when (key) {
            is KeyLayout.Press -> {
                val appCursor = synchronized(current.emulator) { current.emulator.appCursorKeys }
                current.write(KeyEncoder.encode(key.key, mods, appCursor))
            }
            is KeyLayout.Type -> {
                val text = key.text
                if (mods != 0 && text.codePointCount(0, text.length) == 1) {
                    current.write(KeyEncoder.encodeChar(text.codePointAt(0), mods and KeyEncoder.CTRL != 0, mods and KeyEncoder.ALT != 0))
                } else {
                    current.write(text)
                }
            }
            is KeyLayout.Modifier, is KeyLayout.Command -> Unit
        }
    }

    /**
     * Sends a key as if it was pressed on a hardware keyboard.
     *
     * Parameters:
     *     Mandatory:
     *         - keyCode (Int): A KeyEvent.KEYCODE_* value, e.g. KEYCODE_DEL.
     */
    fun sendKey(keyCode: Int) {
        onKeyDown(keyCode, KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
    }

    /**
     * A key from a hardware keyboard (or [sendKey]): special keys become escape sequences,
     * characters are sent with Ctrl / Alt applied.
     *
     * Parameters:
     *     Mandatory:
     *         - keyCode (Int): The key.
     *         - event (KeyEvent): The event, for the character and the modifiers.
     * Returns:
     *     Boolean: true when the key went to the terminal.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (session == null) return super.onKeyDown(keyCode, event)
        val key = mapKey(keyCode)
        val codePoint = if (key == null) {
            event.getUnicodeChar(event.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_MASK).inv())
        } else {
            0
        }
        if (key == null && (codePoint == 0 || codePoint and KeyCharacterMap.COMBINING_ACCENT != 0)) {
            return super.onKeyDown(keyCode, event)
        }
        val current = liveSession() ?: return true
        var mods = stickyModifiers?.invoke() ?: 0
        if (event.isShiftPressed) mods = mods or KeyEncoder.SHIFT
        if (event.isAltPressed) mods = mods or KeyEncoder.ALT
        if (event.isCtrlPressed) mods = mods or KeyEncoder.CTRL
        if (key != null) {
            val appCursor = synchronized(current.emulator) { current.emulator.appCursorKeys }
            current.write(KeyEncoder.encode(key, mods, appCursor))
        } else {
            current.write(KeyEncoder.encodeChar(codePoint, mods and KeyEncoder.CTRL != 0, mods and KeyEncoder.ALT != 0))
        }
        return true
    }

    /**
     * Parameters:
     *     Mandatory:
     *         - keyCode (Int): A KeyEvent.KEYCODE_* value.
     * Returns:
     *     Key?: The terminal key it stands for, or null for a key that types a character.
     */
    private fun mapKey(keyCode: Int): Key? = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP -> Key.UP
        KeyEvent.KEYCODE_DPAD_DOWN -> Key.DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> Key.LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> Key.RIGHT
        KeyEvent.KEYCODE_MOVE_HOME -> Key.HOME
        KeyEvent.KEYCODE_MOVE_END -> Key.END
        KeyEvent.KEYCODE_PAGE_UP -> Key.PAGE_UP
        KeyEvent.KEYCODE_PAGE_DOWN -> Key.PAGE_DOWN
        KeyEvent.KEYCODE_INSERT -> Key.INSERT
        KeyEvent.KEYCODE_FORWARD_DEL -> Key.DELETE
        KeyEvent.KEYCODE_DEL -> Key.BACKSPACE
        KeyEvent.KEYCODE_TAB -> Key.TAB
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> Key.ENTER
        KeyEvent.KEYCODE_ESCAPE -> Key.ESCAPE
        in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> Key.entries[Key.F1.ordinal + keyCode - KeyEvent.KEYCODE_F1]
        else -> null
    }

    /** Pastes the clipboard, wrapped in bracketed-paste markers when the program asked for them. */
    fun paste() {
        val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip ?: return
        if (clip.itemCount == 0) return
        val text = clip.getItemAt(0).coerceToText(context).toString()
        if (text.isEmpty()) return
        val current = liveSession() ?: return
        val body = text.replace("\r\n", "\r").replace('\n', '\r')
        val bracketed = synchronized(current.emulator) { current.emulator.bracketedPaste }
        current.write(if (bracketed) "$BRACKETED_PASTE_START$body$BRACKETED_PASTE_END" else body)
    }

    /** Jumps back to the live screen (stops a fling through the history). */
    private fun snapToBottom() {
        scroller.forceFinished(true)
        if (topRow != 0) {
            topRow = 0
            invalidate()
        }
    }

    // ---------------------------------------------------------------------------------------
    // Selection

    private var selectionAnchorRow = 0
    private var selectionAnchorColumn = 0
    private var selectionEndRow = 0
    private var selectionEndColumn = 0
    private var hasSelection = false
    private var selecting = false
    private var actionMode: ActionMode? = null

    /**
     * Returns:
     *     TerminalRenderer.Selection?: The selected cells with the start before the end, or
     *     null when nothing is selected.
     */
    private fun currentSelection(): TerminalRenderer.Selection? {
        if (!hasSelection) return null
        val anchorFirst = selectionAnchorRow < selectionEndRow ||
            (selectionAnchorRow == selectionEndRow && selectionAnchorColumn <= selectionEndColumn)
        return if (anchorFirst) {
            TerminalRenderer.Selection(selectionAnchorRow, selectionAnchorColumn, selectionEndRow, selectionEndColumn)
        } else {
            TerminalRenderer.Selection(selectionEndRow, selectionEndColumn, selectionAnchorRow, selectionAnchorColumn)
        }
    }

    /**
     * The cell under a touch.
     *
     * Parameters:
     *     Mandatory:
     *         - x (Float): Touch x in view pixels.
     *         - y (Float): Touch y in view pixels.
     *         - emulator (TerminalEmulator): For the grid size and the history.
     * Returns:
     *     Pair<Int, Int>: (row in emulator coordinates, column), clamped to the content.
     */
    private fun cellAt(x: Float, y: Float, emulator: TerminalEmulator): Pair<Int, Int> {
        val row = (topRow + ((y - paddingTop) / renderer.cellHeight).toInt()).coerceIn(-emulator.scrollbackRows, emulator.rows - 1)
        val column = ((x - paddingLeft) / renderer.cellWidth).toInt().coerceIn(0, emulator.cols - 1)
        return row to column
    }

    /**
     * Long press: selects the word under the finger (or the single cell) and starts dragging.
     *
     * Parameters:
     *     Mandatory:
     *         - event (MotionEvent): The long press.
     */
    private fun startSelection(event: MotionEvent) {
        val current = session ?: return
        val emulator = current.emulator
        synchronized(emulator) {
            val (row, column) = cellAt(event.x, event.y, emulator)
            val text = emulator.row(row).text
            fun isWord(cell: Int) = cell in text.indices && text[cell] != 0 && text[cell] != ' '.code
            var start = column
            var end = column
            if (isWord(column) || (column < text.size && text[column] == Row.WIDE_TAIL)) {
                while (start > 0 && (isWord(start - 1) || text[start - 1] == Row.WIDE_TAIL)) start--
                while (end + 1 < text.size && (isWord(end + 1) || text[end + 1] == Row.WIDE_TAIL)) end++
            }
            selectionAnchorRow = row
            selectionAnchorColumn = start
            selectionEndRow = row
            selectionEndColumn = end
        }
        hasSelection = true
        selecting = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        invalidate()
    }

    /**
     * Dragging after the long press: the selection follows the finger.
     *
     * Parameters:
     *     Mandatory:
     *         - event (MotionEvent): The move.
     */
    private fun extendSelection(event: MotionEvent) {
        val current = session ?: return
        synchronized(current.emulator) {
            val (row, column) = cellAt(event.x, event.y, current.emulator)
            selectionEndRow = row
            selectionEndColumn = column
        }
        invalidate()
    }

    /** Ends the selection and its floating toolbar. */
    fun clearSelection() {
        if (!hasSelection) return
        hasSelection = false
        selecting = false
        actionMode?.finish()
        actionMode = null
        invalidate()
    }

    /**
     * Returns:
     *     String: The selected text, or "" when nothing is selected.
     */
    private fun selectedText(): String {
        val current = session ?: return ""
        val selection = currentSelection() ?: return ""
        return synchronized(current.emulator) {
            current.emulator.text(selection.startRow, selection.startCol, selection.endRow, selection.endCol + 1)
        }
    }

    /** Puts the selected text on the clipboard. */
    private fun copySelection() {
        val text = selectedText()
        if (text.isEmpty()) return
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("terminal", text))
        onCopied?.invoke()
    }

    /** Shows the floating Copy / Paste / Select all toolbar above the selection. */
    private fun showSelectionActions() {
        actionMode?.let { shown ->
            shown.invalidateContentRect()
            return
        }
        actionMode = startActionMode(object : ActionMode.Callback2() {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                menu.add(Menu.NONE, MENU_COPY, 0, android.R.string.copy)
                menu.add(Menu.NONE, MENU_PASTE, 1, android.R.string.paste)
                menu.add(Menu.NONE, MENU_SELECT_ALL, 2, android.R.string.selectAll)
                return true
            }

            override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false

            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                when (item.itemId) {
                    MENU_COPY -> {
                        copySelection()
                        clearSelection()
                    }
                    MENU_PASTE -> {
                        clearSelection()
                        paste()
                    }
                    MENU_SELECT_ALL -> {
                        val current = session ?: return true
                        synchronized(current.emulator) {
                            selectionAnchorRow = -current.emulator.scrollbackRows
                            selectionAnchorColumn = 0
                            selectionEndRow = current.emulator.rows - 1
                            selectionEndColumn = current.emulator.cols - 1
                        }
                        invalidate()
                        mode.invalidateContentRect()
                    }
                }
                return true
            }

            override fun onDestroyActionMode(mode: ActionMode) {
                if (actionMode === mode) actionMode = null
            }

            override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
                val selection = currentSelection()
                if (selection == null) {
                    outRect.set(0, 0, width, 0)
                    return
                }
                val firstVisible = (selection.startRow - topRow).coerceIn(0, Int.MAX_VALUE)
                val top = paddingTop + firstVisible * renderer.cellHeight
                outRect.set(paddingLeft, top, width - paddingRight, top + renderer.cellHeight)
            }
        }, ActionMode.TYPE_FLOATING)
    }

    // ---------------------------------------------------------------------------------------
    // Touch

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent): Boolean {
            scroller.forceFinished(true)
            return true
        }

        override fun onSingleTapUp(event: MotionEvent): Boolean {
            if (hasSelection) clearSelection() else showKeyboard()
            return true
        }

        override fun onLongPress(event: MotionEvent) = startSelection(event)

        override fun onScroll(start: MotionEvent?, current: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            scrollByPixels(distanceY)
            return true
        }

        override fun onFling(start: MotionEvent?, current: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            val shown = session ?: return false
            val history = synchronized(shown.emulator) { if (shown.emulator.isAltScreen) -1 else shown.emulator.scrollbackRows }
            if (history <= 0) return false
            val rowHeight = renderer.cellHeight
            scroller.fling(0, topRow * rowHeight, 0, -velocityY.toInt(), 0, 0, -history * rowHeight, 0)
            postInvalidateOnAnimation()
            return true
        }
    })

    private var pendingScale = 1f
    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            pendingScale *= detector.scaleFactor
            if (abs(pendingScale - 1f) > PINCH_STEP) {
                setTextSizeSp(textSizeSp * pendingScale)
                pendingScale = 1f
            }
            return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) {
            onTextSizeChanged?.invoke(textSizeSp)
        }
    })

    /**
     * Touch: selecting, pinching, scrolling, tapping (shows the keyboard).
     *
     * Parameters:
     *     Mandatory:
     *         - event (MotionEvent): The touch.
     * Returns:
     *     Boolean: Always true.
     */
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (selecting) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> extendSelection(event)
                MotionEvent.ACTION_UP -> {
                    selecting = false
                    if (copyOnSelect) copySelection()
                    showSelectionActions()
                }
                MotionEvent.ACTION_CANCEL -> selecting = false
            }
            return true
        }
        scaleDetector.onTouchEvent(event)
        if (!scaleDetector.isInProgress) gestures.onTouchEvent(event)
        return true
    }

    /** Moves through the history while a fling is running. */
    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            topRow = Math.floorDiv(scroller.currY, renderer.cellHeight)
            postInvalidateOnAnimation()
        }
    }

    /**
     * Scrolls the history by a finger movement. On the alternate screen (less, vim, top) there
     * is no history, so arrow keys are sent instead.
     *
     * Parameters:
     *     Mandatory:
     *         - distance (Float): Pixels; positive (finger moving up) shows newer lines.
     */
    private fun scrollByPixels(distance: Float) {
        val current = session ?: return
        scrollRemainder += distance
        val lines = (scrollRemainder / renderer.cellHeight).toInt()
        if (lines == 0) return
        scrollRemainder -= lines * renderer.cellHeight
        val emulator = current.emulator
        synchronized(emulator) {
            if (emulator.isAltScreen) {
                // Full-screen programs (less, vim, top) have no history: send arrow keys instead.
                val sequence = KeyEncoder.encode(if (lines > 0) Key.DOWN else Key.UP, 0, emulator.appCursorKeys)
                repeat(abs(lines)) { current.write(sequence) }
            } else {
                topRow = (topRow + lines).coerceIn(-emulator.scrollbackRows, 0)
            }
        }
        invalidate()
    }

    /**
     * Android's font size only: the interface text size (ui_font_scale) is not the terminal's.
     *
     * Parameters:
     *     Mandatory:
     *         - value (Float): A size in sp.
     * Returns:
     *     Float: The size in pixels.
     */
    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, context.applicationContext.resources.displayMetrics)
}
