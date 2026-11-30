package dev.shingwong08.mioterminal.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.google.android.material.color.MaterialColors
import dev.shingwong08.mioterminal.settings.KeyLayout
import dev.shingwong08.mioterminal.terminal.KeyEncoder

/** A held key starts repeating after this long, then repeats at this interval. */
private const val REPEAT_DELAY_MS = 400L
private const val REPEAT_INTERVAL_MS = 50L

private const val ROW_HEIGHT_DP = 40f
private const val LABEL_SIZE_SP = 13f
private const val KEY_INSET_DP = 3f
private const val KEY_RADIUS_DP = 8f

// States of the sticky CTRL and ALT keys; a tap moves to the next one.
private const val MODIFIER_OFF = 0
private const val MODIFIER_ONCE = 1
private const val MODIFIER_LOCKED = 2
private const val MODIFIER_STATES = 3

/** No background is drawn for a key in its normal state. */
private const val NO_COLOR = 0

/**
 * The key row above the soft keyboard, laid out from [KeyLayout]. One view draws every key (no
 * child views), so it costs almost nothing to lay out and draw.
 *
 * CTRL and ALT are sticky: one tap applies to the next key, a second tap locks, a third releases.
 * Arrow, page and delete keys repeat while held.
 *
 * Parameters:
 *     Mandatory:
 *         - context (Context): The screen's context.
 *     Optional:
 *         - attrs (AttributeSet?): Layout attributes.
 *     Default:
 *         - attrs: null
 */
class ExtraKeysView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var rows: List<List<KeyLayout.Key>> = KeyLayout.parse(KeyLayout.DEFAULT_ROWS)

    /** A key that sends something, with the modifiers that apply to it. */
    var onKey: ((KeyLayout.Key, Int) -> Unit)? = null
    var onCommand: ((KeyLayout.Cmd) -> Unit)? = null
    var haptics = true

    private var ctrl = MODIFIER_OFF
    private var alt = MODIFIER_OFF

    private val rowHeight = dp(ROW_HEIGHT_DP)
    private val labelSize = sp(LABEL_SIZE_SP)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textSize = labelSize
        textAlign = Paint.Align.CENTER
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyRect = RectF()

    private var colorText = 0
    private var colorPressed = 0
    private var colorOnce = 0
    private var colorOnOnce = 0
    private var colorLocked = 0
    private var colorOnLocked = 0

    private var pressedRow = -1
    private var pressedColumn = -1
    private var repeated = false
    private val repeater = object : Runnable {
        override fun run() {
            val key = pressedKey() ?: return
            repeated = true
            fire(key)
            postDelayed(this, REPEAT_INTERVAL_MS)
        }
    }

    init {
        useThemeColors()
    }

    /** Takes the key colors from the Material theme (ui_colors material). */
    fun useThemeColors() {
        setColors(
            text = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant),
            pressed = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerHighest),
            once = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSecondaryContainer),
            onOnce = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSecondaryContainer),
            locked = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary),
            onLocked = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnPrimary),
        )
    }

    /**
     * Sets the key colors (ui_colors terminal takes them from the terminal theme).
     *
     * Parameters:
     *     Mandatory:
     *         - text (Int): Labels of keys in their normal state.
     *         - pressed (Int): Background of the key being pressed.
     *         - once (Int): Background of a modifier armed for the next key.
     *         - onOnce (Int): Its label.
     *         - locked (Int): Background of a locked modifier.
     *         - onLocked (Int): Its label.
     */
    fun setColors(text: Int, pressed: Int, once: Int, onOnce: Int, locked: Int, onLocked: Int) {
        colorText = text
        colorPressed = pressed
        colorOnce = once
        colorOnOnce = onOnce
        colorLocked = locked
        colorOnLocked = onLocked
        invalidate()
    }

    /**
     * Shows another key layout; the modifiers are released.
     *
     * Parameters:
     *     Mandatory:
     *         - newRows (List<List<KeyLayout.Key>>): The rows; empty gives the default layout.
     */
    fun setLayout(newRows: List<List<KeyLayout.Key>>) {
        if (newRows == rows) return
        rows = newRows.ifEmpty { KeyLayout.parse(KeyLayout.DEFAULT_ROWS) }
        ctrl = MODIFIER_OFF
        alt = MODIFIER_OFF
        requestLayout()
        invalidate()
    }

    /**
     * The modifiers for the next key; one-shot modifiers are released.
     *
     * Returns:
     *     Int: KeyEncoder.CTRL and/or KeyEncoder.ALT, or 0.
     */
    fun consumeModifiers(): Int {
        val mods = (if (ctrl > MODIFIER_OFF) KeyEncoder.CTRL else 0) or (if (alt > MODIFIER_OFF) KeyEncoder.ALT else 0)
        if (ctrl == MODIFIER_ONCE) ctrl = MODIFIER_OFF
        if (alt == MODIFIER_ONCE) alt = MODIFIER_OFF
        if (mods != 0) invalidate()
        return mods
    }

    /**
     * As wide as offered, as tall as the rows need.
     *
     * Parameters:
     *     Mandatory:
     *         - widthMeasureSpec (Int): From the parent.
     *         - heightMeasureSpec (Int): From the parent.
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val height = (rowHeight * rows.size).toInt() + paddingTop + paddingBottom
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), resolveSize(height, heightMeasureSpec))
    }

    /**
     * Draws every key: its background when pressed or armed, and its label.
     *
     * Parameters:
     *     Mandatory:
     *         - canvas (Canvas): Where to draw.
     */
    override fun onDraw(canvas: Canvas) {
        val contentWidth = (width - paddingLeft - paddingRight).toFloat()
        val inset = dp(KEY_INSET_DP)
        val radius = dp(KEY_RADIUS_DP)
        for ((rowIndex, eachRow) in rows.withIndex()) {
            val keyWidth = contentWidth / eachRow.size
            val top = paddingTop + rowIndex * rowHeight
            for ((columnIndex, eachKey) in eachRow.withIndex()) {
                val left = paddingLeft + columnIndex * keyWidth
                keyRect.set(left + inset, top + inset, left + keyWidth - inset, top + rowHeight - inset)
                val state = when ((eachKey as? KeyLayout.Modifier)?.modifier) {
                    KeyEncoder.CTRL -> ctrl
                    KeyEncoder.ALT -> alt
                    else -> MODIFIER_OFF
                }
                val background = when {
                    state == MODIFIER_LOCKED -> colorLocked
                    state == MODIFIER_ONCE -> colorOnce
                    rowIndex == pressedRow && columnIndex == pressedColumn -> colorPressed
                    else -> NO_COLOR
                }
                if (background != NO_COLOR) {
                    fillPaint.color = background
                    canvas.drawRoundRect(keyRect, radius, radius, fillPaint)
                }
                textPaint.color = when (state) {
                    MODIFIER_LOCKED -> colorOnLocked
                    MODIFIER_ONCE -> colorOnOnce
                    else -> colorText
                }
                // Shrink long labels (macros) to fit their key.
                textPaint.textSize = labelSize
                val labelWidth = textPaint.measureText(eachKey.label)
                val room = keyRect.width() - inset * 2
                if (labelWidth > room) textPaint.textSize = labelSize * room / labelWidth
                val baseline = keyRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2
                canvas.drawText(eachKey.label, keyRect.centerX(), baseline, textPaint)
            }
        }
    }

    /**
     * Presses, repeats and releases keys. A key fires when the finger lifts, unless it already
     * repeated while held.
     *
     * Parameters:
     *     Mandatory:
     *         - event (MotionEvent): The touch.
     * Returns:
     *     Boolean: true when the touch is on a key.
     */
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val rowIndex = ((event.y - paddingTop) / rowHeight).toInt()
                val row = rows.getOrNull(rowIndex) ?: return false
                val keyWidth = (width - paddingLeft - paddingRight).toFloat() / row.size
                val columnIndex = ((event.x - paddingLeft) / keyWidth).toInt()
                if (columnIndex !in row.indices) return false
                pressedRow = rowIndex
                pressedColumn = columnIndex
                repeated = false
                if (haptics) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                if ((row[columnIndex] as? KeyLayout.Press)?.repeats == true) postDelayed(repeater, REPEAT_DELAY_MS)
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(repeater)
                val key = pressedKey()
                if (key != null && !repeated) fire(key)
                clearPressed()
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(repeater)
                clearPressed()
            }
        }
        return true
    }

    /**
     * Returns:
     *     KeyLayout.Key?: The key under the finger, or null.
     */
    private fun pressedKey(): KeyLayout.Key? = rows.getOrNull(pressedRow)?.getOrNull(pressedColumn)

    /** The finger left: no key is drawn pressed. */
    private fun clearPressed() {
        pressedRow = -1
        pressedColumn = -1
        invalidate()
    }

    /**
     * Carries out a key: modifiers change state, commands go to [onCommand], everything else to
     * [onKey] with the modifiers that apply.
     *
     * Parameters:
     *     Mandatory:
     *         - key (KeyLayout.Key): The key.
     */
    private fun fire(key: KeyLayout.Key) {
        when (key) {
            is KeyLayout.Modifier -> when (key.modifier) {
                KeyEncoder.CTRL -> ctrl = (ctrl + 1) % MODIFIER_STATES
                KeyEncoder.ALT -> alt = (alt + 1) % MODIFIER_STATES
            }
            is KeyLayout.Command -> onCommand?.invoke(key.command)
            else -> onKey?.invoke(key, consumeModifiers())
        }
        invalidate()
    }

    /** Stops a repeating key when the view goes away. */
    override fun onDetachedFromWindow() {
        removeCallbacks(repeater)
        super.onDetachedFromWindow()
    }

    /**
     * Parameters:
     *     Mandatory:
     *         - value (Float): A size in dp.
     * Returns:
     *     Float: The size in pixels.
     */
    private fun dp(value: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    /**
     * Like the terminal, the keys ignore the interface text size (ui_font_scale).
     *
     * Parameters:
     *     Mandatory:
     *         - value (Float): A size in sp.
     * Returns:
     *     Float: The size in pixels, with Android's font size only.
     */
    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, context.applicationContext.resources.displayMetrics)
}
