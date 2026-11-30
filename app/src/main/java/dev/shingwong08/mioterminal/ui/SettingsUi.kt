package dev.shingwong08.mioterminal.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import dev.shingwong08.mioterminal.R
import dev.shingwong08.mioterminal.settings.ConfigFile
import dev.shingwong08.mioterminal.settings.Themes
import kotlin.math.roundToInt

// Settings rows (dp).
private const val SECTION_TITLE_PADDING_SIDE_DP = 28f
private const val SECTION_TITLE_PADDING_TOP_DP = 20f
private const val SECTION_TITLE_PADDING_BOTTOM_DP = 8f
private const val CARD_MARGIN_DP = 16f
private const val CARD_PADDING_DP = 6f
private const val ROW_MIN_HEIGHT_DP = 56f
private const val ROW_PADDING_SIDE_DP = 16f
private const val ROW_PADDING_VERTICAL_DP = 10f
private const val SLIDER_PADDING_BOTTOM_DP = 2f
private const val CHOICE_GAP_DP = 8f
private const val SWATCH_SIZE_DP = 28f
private const val SWATCH_STROKE_ALPHA = 0x40

// Theme preview card (dp).
private const val PREVIEW_WIDTH_DP = 112
private const val PREVIEW_HEIGHT_DP = 70
private const val PREVIEW_TEXT_SP = 11f
private const val PREVIEW_RADIUS_DP = 12f
private const val PREVIEW_SELECTED_STROKE_DP = 2.5f
private const val PREVIEW_SWATCH_COUNT = 6

// Color picker.
private const val PICKER_PADDING_SIDE_DP = 24
private const val PICKER_PADDING_TOP_DP = 12
private const val PICKER_PREVIEW_HEIGHT_DP = 56
private const val PICKER_PREVIEW_RADIUS_DP = 12f
private const val PICKER_GAP_DP = 12
private const val PICKER_LABEL_GAP_DP = 8
private const val MAX_HUE = 360f
private const val PERCENT = 100f
private const val OPAQUE = 0xFF000000.toInt()

/**
 * Builds Material 3 settings rows in code (no androidx.preference).
 *
 * Parameters:
 *     Mandatory:
 *         - context (Context): The settings screen.
 *         - parent (LinearLayout): Where the sections are added.
 */
class SettingsBuilder(private val context: Context, private val parent: LinearLayout) {
    /**
     * Parameters:
     *     Mandatory:
     *         - value (Float): A size in dp.
     * Returns:
     *     Int: The size in whole pixels.
     */
    private fun dp(value: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.resources.displayMetrics).toInt()

    /**
     * Parameters:
     *     Mandatory:
     *         - attr (Int): A color attribute of the theme.
     * Returns:
     *     Int: Its color (the terminal theme's or Material You's).
     */
    private fun color(attr: Int): Int = MaterialColors.getColor(context, attr, 0)

    /**
     * A label with a text appearance of the theme.
     *
     * Parameters:
     *     Mandatory:
     *         - appearance (Int): A text appearance attribute, e.g. textAppearanceBodyLarge.
     *         - value (CharSequence): The text.
     *     Optional:
     *         - colorAttr (Int?): A color attribute for the text.
     *     Default:
     *         - colorAttr: null (the appearance's color)
     * Returns:
     *     TextView: The label.
     */
    private fun text(appearance: Int, value: CharSequence, colorAttr: Int? = null): TextView = TextView(context).apply {
        setTextAppearance(resolveAppearance(appearance))
        text = value
        colorAttr?.let { attr -> setTextColor(color(attr)) }
    }

    /**
     * Parameters:
     *     Mandatory:
     *         - attr (Int): A text appearance attribute.
     * Returns:
     *     Int: The style resource it points to.
     */
    private fun resolveAppearance(attr: Int): Int {
        val value = TypedValue()
        context.theme.resolveAttribute(attr, value, true)
        return value.resourceId
    }

    /**
     * Adds a titled card; rows are added to what it returns.
     *
     * Parameters:
     *     Mandatory:
     *         - title (String): The section title.
     * Returns:
     *     LinearLayout: The card's body.
     */
    fun section(title: String): LinearLayout {
        parent.addView(
            text(com.google.android.material.R.attr.textAppearanceLabelLarge, title, androidx.appcompat.R.attr.colorPrimary).apply {
                setPadding(
                    dp(SECTION_TITLE_PADDING_SIDE_DP), dp(SECTION_TITLE_PADDING_TOP_DP),
                    dp(SECTION_TITLE_PADDING_SIDE_DP), dp(SECTION_TITLE_PADDING_BOTTOM_DP),
                )
            },
        )
        val card = MaterialCardView(context, null, com.google.android.material.R.attr.materialCardViewFilledStyle)
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(CARD_PADDING_DP), 0, dp(CARD_PADDING_DP))
        }
        card.addView(body)
        parent.addView(
            card,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(CARD_MARGIN_DP)
                marginEnd = dp(CARD_MARGIN_DP)
            },
        )
        return body
    }

    /**
     * A title with an optional summary below it.
     *
     * Parameters:
     *     Mandatory:
     *         - title (String): The title.
     *         - summary (String?): The summary, or null / "" for none.
     * Returns:
     *     LinearLayout: The two labels.
     */
    private fun texts(title: String, summary: String?): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(text(com.google.android.material.R.attr.textAppearanceBodyLarge, title))
        if (!summary.isNullOrEmpty()) {
            addView(text(com.google.android.material.R.attr.textAppearanceBodyMedium, summary, com.google.android.material.R.attr.colorOnSurfaceVariant))
        }
    }

    /**
     * Returns:
     *     LinearLayout: An empty horizontal row with the standard height and padding.
     */
    private fun row(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(ROW_MIN_HEIGHT_DP)
        setPadding(dp(ROW_PADDING_SIDE_DP), dp(ROW_PADDING_VERTICAL_DP), dp(ROW_PADDING_SIDE_DP), dp(ROW_PADDING_VERTICAL_DP))
    }

    /**
     * Makes a view tappable, with the theme's ripple.
     *
     * Parameters:
     *     Mandatory:
     *         - view (View): The view.
     *         - onClick (() -> Unit): Runs on a tap.
     */
    private fun clickable(view: View, onClick: () -> Unit) {
        val value = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true)
        view.setBackgroundResource(value.resourceId)
        view.isClickable = true
        view.setOnClickListener { onClick() }
    }

    /**
     * Adds a row with a switch; tapping anywhere on the row toggles it.
     *
     * Parameters:
     *     Mandatory:
     *         - body (LinearLayout): The section.
     *         - title (String): The title.
     *         - summary (String?): The summary, or null.
     *         - checked (Boolean): The current value.
     *         - onChange ((Boolean) -> Unit): Gets the new value.
     */
    fun switch(body: LinearLayout, title: String, summary: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
        val switchRow = row()
        switchRow.addView(texts(title, summary), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val toggle = MaterialSwitch(context).apply { isChecked = checked }
        toggle.setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
        switchRow.addView(toggle)
        clickable(switchRow) { toggle.toggle() }
        body.addView(switchRow)
    }

    /**
     * Adds a row with a slider; the chosen value is shown at the right of the title.
     *
     * Parameters:
     *     Mandatory:
     *         - body (LinearLayout): The section.
     *         - title (String): The title.
     *         - value (Float): The current value (snapped to the steps).
     *         - from (Float): The smallest value.
     *         - to (Float): The largest value.
     *         - step (Float): The step between values.
     *         - label ((Float) -> String): Formats a value, e.g. "13 sp".
     *         - onCommit ((Float) -> Unit): Gets the value when the finger lifts, so dragging
     *           writes nothing.
     *     Optional:
     *         - summary (String?): The summary.
     *     Default:
     *         - summary: null
     */
    fun slider(
        body: LinearLayout,
        title: String,
        value: Float,
        from: Float,
        to: Float,
        step: Float,
        summary: String? = null,
        label: (Float) -> String,
        onCommit: (Float) -> Unit,
    ) {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ROW_PADDING_SIDE_DP), dp(ROW_PADDING_VERTICAL_DP), dp(ROW_PADDING_SIDE_DP), dp(SLIDER_PADDING_BOTTOM_DP))
        }
        val header = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        header.addView(texts(title, summary), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val valueText = text(com.google.android.material.R.attr.textAppearanceLabelLarge, "", androidx.appcompat.R.attr.colorPrimary)
        header.addView(valueText)
        box.addView(header)
        val snapped = (from + ((value.coerceIn(from, to) - from) / step).roundToInt() * step).coerceIn(from, to)
        val slider = Slider(context).apply {
            valueFrom = from
            valueTo = to
            stepSize = step
            this.value = snapped
            setLabelFormatter { shown -> label(shown) }
        }
        valueText.text = label(snapped)
        slider.addOnChangeListener { _, newValue, _ -> valueText.text = label(newValue) }
        slider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) = Unit
            override fun onStopTrackingTouch(slider: Slider) = onCommit(slider.value)
        })
        box.addView(slider)
        body.addView(box)
    }

    /**
     * Adds a row of toggle buttons, one of which is always selected.
     *
     * Parameters:
     *     Mandatory:
     *         - body (LinearLayout): The section.
     *         - title (String): The title.
     *         - options (List<Pair<String, String>>): (value, label) of each button.
     *         - selected (String): The value selected now.
     *         - onChange ((String) -> Unit): Gets the newly selected value.
     */
    fun choice(body: LinearLayout, title: String, options: List<Pair<String, String>>, selected: String, onChange: (String) -> Unit) {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ROW_PADDING_SIDE_DP), dp(ROW_PADDING_VERTICAL_DP), dp(ROW_PADDING_SIDE_DP), dp(ROW_PADDING_VERTICAL_DP))
        }
        box.addView(texts(title, null))
        val group = MaterialButtonToggleGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        val valuesById = HashMap<Int, String>()
        for ((eachValue, eachLabel) in options) {
            val button = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                id = View.generateViewId()
                text = eachLabel
                isCheckable = true
            }
            valuesById[button.id] = eachValue
            group.addView(button, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (eachValue == selected) group.check(button.id)
        }
        // The page is not rebuilt after a change, so remember what is selected now.
        var current = selected
        group.addOnButtonCheckedListener { _, checkedId, isChecked ->
            val value = valuesById[checkedId]
            if (isChecked && value != null && value != current) {
                current = value
                onChange(value)
            }
        }
        box.addView(
            group,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(CHOICE_GAP_DP)
            },
        )
        body.addView(box)
    }

    /**
     * Adds a tappable row.
     *
     * Parameters:
     *     Mandatory:
     *         - body (LinearLayout): The section.
     *         - title (String): The title.
     *         - summary (String?): The summary, or null.
     *         - onClick (() -> Unit): Runs on a tap.
     *     Optional:
     *         - trailing (View?): A view at the right (e.g. a color swatch).
     *     Default:
     *         - trailing: null
     */
    fun action(body: LinearLayout, title: String, summary: String?, trailing: View? = null, onClick: () -> Unit) {
        val actionRow = row()
        actionRow.addView(texts(title, summary), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        trailing?.let { view -> actionRow.addView(view) }
        clickable(actionRow, onClick)
        body.addView(actionRow)
    }

    /**
     * A round color sample with a thin outline.
     *
     * Parameters:
     *     Mandatory:
     *         - color (Int): The color.
     *     Optional:
     *         - sizeDp (Float): Its diameter.
     *     Default:
     *         - sizeDp: 28
     * Returns:
     *     View: The swatch, with its size set in its layout parameters.
     */
    fun swatch(color: Int, sizeDp: Float = SWATCH_SIZE_DP): View = View(context).apply {
        val outline = ColorUtils.setAlphaComponent(this@SettingsBuilder.color(com.google.android.material.R.attr.colorOnSurface), SWATCH_STROKE_ALPHA)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            setStroke(dp(1f), outline)
        }
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    /**
     * Adds any view to a section.
     *
     * Parameters:
     *     Mandatory:
     *         - body (LinearLayout): The section.
     *         - view (View): The view.
     */
    fun custom(body: LinearLayout, view: View) = body.addView(view)
}

/**
 * A miniature terminal showing a theme's background, text, cursor and six ANSI colors.
 *
 * Parameters:
 *     Mandatory:
 *         - context (Context): The settings screen.
 *         - theme (Themes.Theme): The theme to show.
 *         - selected (Boolean): Draw an outline (the theme in use).
 *         - accent (Int): The outline's color.
 */
class ThemePreviewView(
    context: Context,
    private val theme: Themes.Theme,
    private val selected: Boolean,
    private val accent: Int,
) : View(context) {
    private val density = context.resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, PREVIEW_TEXT_SP, context.resources.displayMetrics)
    }
    private val card = RectF()

    /**
     * Always the same size.
     *
     * Parameters:
     *     Mandatory:
     *         - widthMeasureSpec (Int): Ignored.
     *         - heightMeasureSpec (Int): Ignored.
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension((PREVIEW_WIDTH_DP * density).toInt(), (PREVIEW_HEIGHT_DP * density).toInt())
    }

    /**
     * Draws "~ $ ls", a block cursor, "bin etc" and a row of color dots.
     *
     * Parameters:
     *     Mandatory:
     *         - canvas (Canvas): Where to draw.
     */
    override fun onDraw(canvas: Canvas) {
        val radius = PREVIEW_RADIUS_DP * density
        card.set(2 * density, 2 * density, width - 2 * density, height - 2 * density)
        fill.style = Paint.Style.FILL
        fill.color = theme.background
        canvas.drawRoundRect(card, radius, radius, fill)
        val x = 12 * density
        var y = 20 * density
        textPaint.color = theme.ansi[2]
        canvas.drawText("~", x, y, textPaint)
        val tildeWidth = textPaint.measureText("~ ")
        textPaint.color = theme.foreground
        canvas.drawText("$ ls", x + tildeWidth, y, textPaint)
        val cursorX = x + tildeWidth + textPaint.measureText("$ ls ")
        fill.color = theme.cursor
        canvas.drawRect(cursorX, y - textPaint.textSize * 0.8f, cursorX + textPaint.textSize * 0.55f, y + 2 * density, fill)
        y += 16 * density
        textPaint.color = theme.ansi[4]
        canvas.drawText("bin", x, y, textPaint)
        textPaint.color = theme.ansi[6]
        canvas.drawText("etc", x + textPaint.measureText("bin "), y, textPaint)
        val dotRadius = 4 * density
        for (eachColor in 1..PREVIEW_SWATCH_COUNT) {
            fill.color = theme.ansi[eachColor]
            canvas.drawCircle(x + dotRadius + (eachColor - 1) * dotRadius * 3.2f, height - 13 * density, dotRadius, fill)
        }
        if (selected) {
            fill.style = Paint.Style.STROKE
            fill.strokeWidth = PREVIEW_SELECTED_STROKE_DP * density
            fill.color = accent
            canvas.drawRoundRect(card, radius, radius, fill)
        }
    }
}

/** Hex field plus hue / saturation / lightness sliders. */
object ColorPicker {
    /**
     * Shows the color picker dialog.
     *
     * Parameters:
     *     Mandatory:
     *         - context (Context): The settings screen.
     *         - title (String): The dialog title, e.g. "Cursor".
     *         - initial (Int): The color shown at first.
     *         - allowReset (Boolean): Offer "Use the theme's" (the color is an override now).
     *         - onPick ((Int?) -> Unit): Gets the chosen color, or null for "use the theme".
     */
    fun show(context: Context, title: String, initial: Int, allowReset: Boolean, onPick: (Int?) -> Unit) {
        val density = context.resources.displayMetrics.density
        fun px(dp: Int) = (dp * density).toInt()
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(PICKER_PADDING_SIDE_DP), px(PICKER_PADDING_TOP_DP), px(PICKER_PADDING_SIDE_DP), 0)
        }
        val preview = View(context)
        val previewBackground = GradientDrawable().apply { cornerRadius = PICKER_PREVIEW_RADIUS_DP * density }
        preview.background = previewBackground
        box.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(PICKER_PREVIEW_HEIGHT_DP)))

        val hexLayout = TextInputLayout(context, null, com.google.android.material.R.attr.textInputOutlinedStyle).apply {
            hint = context.getString(R.string.color_hex)
        }
        val hex = TextInputEditText(hexLayout.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            typeface = Typeface.MONOSPACE
            setSingleLine()
        }
        hexLayout.addView(hex)
        box.addView(
            hexLayout,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(PICKER_GAP_DP)
            },
        )

        var current = initial or OPAQUE
        var updating = false
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(current, hsl)

        /**
         * Adds a labeled slider.
         *
         * Parameters:
         *     Mandatory:
         *         - label (Int): String resource of the label.
         *         - to (Float): The largest value.
         *         - value (Float): The value at first.
         * Returns:
         *     Slider: The slider.
         */
        fun slider(label: Int, to: Float, value: Float): Slider {
            box.addView(
                TextView(context).apply {
                    text = context.getString(label)
                    setPadding(0, px(PICKER_LABEL_GAP_DP), 0, 0)
                },
            )
            return Slider(context).apply {
                valueFrom = 0f
                valueTo = to
                this.value = value.coerceIn(0f, to)
            }.also { created -> box.addView(created) }
        }
        val hue = slider(R.string.color_hue, MAX_HUE, hsl[0])
        val saturation = slider(R.string.color_saturation, PERCENT, hsl[1] * PERCENT)
        val lightness = slider(R.string.color_lightness, PERCENT, hsl[2] * PERCENT)

        /**
         * Shows a color in the preview, the sliders and (unless it came from there) the field.
         *
         * Parameters:
         *     Mandatory:
         *         - color (Int): The color.
         *         - fromText (Boolean): It was typed, so the field is left alone.
         */
        fun showColor(color: Int, fromText: Boolean) {
            current = color
            previewBackground.setColor(color)
            updating = true
            if (!fromText) hex.setText(ConfigFile.formatColor(color))
            ColorUtils.colorToHSL(color, hsl)
            hue.value = hsl[0].coerceIn(0f, MAX_HUE)
            saturation.value = (hsl[1] * PERCENT).coerceIn(0f, PERCENT)
            lightness.value = (hsl[2] * PERCENT).coerceIn(0f, PERCENT)
            updating = false
        }
        val fromSliders = Slider.OnChangeListener { _, _, fromUser ->
            if (updating || !fromUser) return@OnChangeListener
            val color = ColorUtils.HSLToColor(floatArrayOf(hue.value, saturation.value / PERCENT, lightness.value / PERCENT))
            current = color
            previewBackground.setColor(color)
            updating = true
            hex.setText(ConfigFile.formatColor(color))
            updating = false
        }
        hue.addOnChangeListener(fromSliders)
        saturation.addOnChangeListener(fromSliders)
        lightness.addOnChangeListener(fromSliders)
        hex.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(text: Editable?) {
                if (updating) return
                val color = ConfigFile.parseColor(text?.toString()?.trim().orEmpty())
                hexLayout.error = if (color == null) " " else null
                if (color != null) showColor(color, fromText = true)
            }
        })
        showColor(current, fromText = false)

        MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ -> onPick(current) }
            .setNegativeButton(android.R.string.cancel, null)
            .apply { if (allowReset) setNeutralButton(R.string.color_reset) { _, _ -> onPick(null) } }
            .showStyled()
    }
}
