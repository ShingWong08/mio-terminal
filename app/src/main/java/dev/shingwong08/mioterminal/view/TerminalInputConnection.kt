package dev.shingwong08.mioterminal.view

import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection

/** A keyboard asking to delete more than this at once is capped (it cannot be meant). */
private const val MAX_DELETE = 256
private const val ASCII_END = 0x80

/**
 * Bridges the soft keyboard to the terminal.
 *
 * The editor buffer only ever holds the current composing text; committed text is sent and the
 * buffer emptied, so the keyboard never edits stale text.
 *
 * Composing text is handled two ways:
 * - ASCII (English prediction on Samsung Keyboard / Gboard, Pinyin letters) is echoed to the
 *   program immediately. When the keyboard changes it (autocorrect, a chosen Hanzi), the
 *   difference is sent as backspaces plus the new text.
 * - Anything else (Cangjie or Zhuyin radicals) stays local until a character is chosen.
 *
 * Parameters:
 *     Mandatory:
 *         - view (TerminalView): Where keys and text are sent.
 */
class TerminalInputConnection(private val view: TerminalView) : BaseInputConnection(view, true) {
    /** Composing text already sent to the program. */
    private var echoed = ""

    /**
     * The keyboard is composing (a word being predicted, radicals being typed).
     *
     * Parameters:
     *     Mandatory:
     *         - text (CharSequence): The whole composing text.
     *         - newCursorPosition (Int): Passed on to the editor buffer.
     * Returns:
     *     Boolean: Always true.
     */
    override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean {
        super.setComposingText(text, newCursorPosition)
        val composing = text.toString()
        replaceEchoed(if (composing.all { eachChar -> eachChar.code < ASCII_END }) composing else "")
        return true
    }

    /**
     * The keyboard committed text (a word, a chosen character, a typed letter).
     *
     * Parameters:
     *     Mandatory:
     *         - text (CharSequence): The committed text.
     *         - newCursorPosition (Int): Passed on to the editor buffer.
     * Returns:
     *     Boolean: Always true.
     */
    override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
        super.commitText(text, newCursorPosition)
        sendBufferAndClear()
        return true
    }

    /**
     * The keyboard keeps the composing text as it is (e.g. the user tapped elsewhere).
     *
     * Returns:
     *     Boolean: Always true.
     */
    override fun finishComposingText(): Boolean {
        super.finishComposingText()
        sendBufferAndClear()
        return true
    }

    /**
     * The keyboard deletes text (backspace on most keyboards).
     *
     * Parameters:
     *     Mandatory:
     *         - beforeLength (Int): Characters before the cursor to delete.
     *         - afterLength (Int): Characters after the cursor to delete.
     * Returns:
     *     Boolean: true.
     */
    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        // The buffer is empty between commits, so a delete request means "erase on the terminal".
        if (editable.isNullOrEmpty()) {
            repeat(beforeLength.coerceAtMost(MAX_DELETE)) { view.sendKey(KeyEvent.KEYCODE_DEL) }
            return true
        }
        return super.deleteSurroundingText(beforeLength, afterLength)
    }

    /**
     * A key event from the keyboard (Enter, arrows of some keyboards).
     *
     * Parameters:
     *     Mandatory:
     *         - event (KeyEvent): The event; only key-down events are used.
     * Returns:
     *     Boolean: Always true.
     */
    override fun sendKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) view.onKeyDown(event.keyCode, event)
        return true
    }

    /**
     * The keyboard's action button (Enter / Go / Send) was pressed.
     *
     * Parameters:
     *     Mandatory:
     *         - actionCode (Int): Which action; all of them send Enter.
     * Returns:
     *     Boolean: Always true.
     */
    override fun performEditorAction(actionCode: Int): Boolean {
        view.sendText("\r")
        return true
    }

    /** The buffer now holds final text: send what was not echoed yet, then start over. */
    private fun sendBufferAndClear() {
        val buffer = editable ?: return
        val text = buffer.toString()
        buffer.clear()
        replaceEchoed(text)
        echoed = ""
    }

    /**
     * Makes the program's view of the composing text match [target]: backspaces for the part
     * that changed, then the new part.
     *
     * Parameters:
     *     Mandatory:
     *         - target (String): The text the program should have received.
     */
    private fun replaceEchoed(target: String) {
        if (target == echoed) return
        val common = echoed.commonPrefixWith(target)
        val removed = echoed.codePointCount(common.length, echoed.length)
        repeat(removed) { view.sendKey(KeyEvent.KEYCODE_DEL) }
        val added = target.substring(common.length)
        if (added.isNotEmpty()) view.sendText(added)
        echoed = target
    }
}
