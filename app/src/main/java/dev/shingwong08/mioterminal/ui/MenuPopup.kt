package dev.shingwong08.mioterminal.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.graphics.ColorUtils

// Sizes in dp (Material 3 menus: 48 dp rows, 168 - 280 dp wide).
private const val LIST_PADDING_DP = 8f
private const val DIVIDER_MARGIN_VERTICAL_DP = 6f
private const val DIVIDER_MARGIN_SIDE_DP = 16f
private const val CORNER_RADIUS_DP = 16f
private const val MIN_WIDTH_DP = 168f
private const val MAX_WIDTH_DP = 280f
private const val SCREEN_MARGIN_DP = 32f
private const val ELEVATION_DP = 8f
private const val OFFSET_X_DP = -4f
private const val OFFSET_Y_DP = 2f
private const val ROW_HEIGHT_DP = 48f
private const val ROW_PADDING_START_DP = 16f
private const val ROW_PADDING_END_DP = 24f
private const val ICON_SIZE_DP = 20f
private const val ICON_GAP_DP = 16f
private const val TEXT_SIZE_SP = 15f
private const val RIPPLE_ALPHA = 0x24

/** Only the mask's shape matters, not its color. */
private const val RIPPLE_MASK_COLOR = 0xFFFFFFFF.toInt()

/**
 * A small grouped menu card (icon + label rows, dividers between groups). Built in code so its
 * spacing is exactly what we want, and colored to match the terminal chrome.
 *
 * Parameters:
 *     Mandatory:
 *         - context (Context): The screen's context.
 *         - colors (Colors): Card, text, icon, divider and "danger" colors.
 *     Optional:
 *         - typeface (Typeface?): The interface font.
 *     Default:
 *         - typeface: null (the system font)
 */
class MenuPopup(private val context: Context, private val colors: Colors, private val typeface: Typeface? = null) {
    class Colors(val background: Int, val text: Int, val icon: Int, val divider: Int, val danger: Int)

    class Item(val id: Int, val icon: Int, val title: CharSequence, val danger: Boolean = false)

    /**
     * Parameters:
     *     Mandatory:
     *         - value (Float): A size in dp.
     * Returns:
     *     Int: The size in whole pixels.
     */
    private fun dp(value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.resources.displayMetrics).toInt()

    /**
     * Shows the menu below the anchor, right edges aligned (above it when there is no room).
     *
     * Parameters:
     *     Mandatory:
     *         - anchor (View): The button that opened the menu.
     *         - groups (List<List<Item>>): The items; a divider separates the groups, and empty
     *           groups are left out.
     *         - onClick ((Int) -> Unit): Gets the id of the chosen item (the menu closes first).
     */
    fun show(anchor: View, groups: List<List<Item>>, onClick: (Int) -> Unit) {
        val popup = PopupWindow(context)
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(LIST_PADDING_DP), 0, dp(LIST_PADDING_DP))
        }
        groups.filter { eachGroup -> eachGroup.isNotEmpty() }.forEachIndexed { groupIndex, eachGroup ->
            if (groupIndex > 0) {
                list.addView(
                    Divider(context).apply { setBackgroundColor(colors.divider) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f)).apply {
                        topMargin = dp(DIVIDER_MARGIN_VERTICAL_DP)
                        bottomMargin = dp(DIVIDER_MARGIN_VERTICAL_DP)
                        marginStart = dp(DIVIDER_MARGIN_SIDE_DP)
                        marginEnd = dp(DIVIDER_MARGIN_SIDE_DP)
                    },
                )
            }
            for (eachItem in eachGroup) {
                list.addView(
                    row(eachItem) {
                        popup.dismiss()
                        onClick(eachItem.id)
                    },
                )
            }
        }
        UiFont.apply(list, typeface)
        // Read outside apply{}: inside it `colors` would resolve to GradientDrawable.getColors().
        val cardColor = colors.background
        fun card() = GradientDrawable().apply {
            cornerRadius = dp(CORNER_RADIUS_DP).toFloat()
            setColor(cardColor)
        }
        // The popup background casts the shadow; the same shape on the list clips row ripples
        // to the rounded corners.
        list.background = card()
        list.clipToOutline = true
        popup.contentView = list
        // As wide as the longest item, within Material's menu widths.
        val unspecified = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        list.measure(unspecified, unspecified)
        val maxWidth = minOf(dp(MAX_WIDTH_DP), context.resources.displayMetrics.widthPixels - dp(SCREEN_MARGIN_DP))
        popup.width = list.measuredWidth.coerceIn(minOf(dp(MIN_WIDTH_DP), maxWidth), maxWidth)
        popup.height = ViewGroup.LayoutParams.WRAP_CONTENT
        popup.isFocusable = true
        popup.isOutsideTouchable = true
        popup.elevation = dp(ELEVATION_DP).toFloat()
        popup.setBackgroundDrawable(card())
        popup.animationStyle = android.R.style.Animation_Dialog
        popup.showAsDropDown(anchor, dp(OFFSET_X_DP), dp(OFFSET_Y_DP), Gravity.END)
    }

    /**
     * One menu row: icon and label, with a ripple.
     *
     * Parameters:
     *     Mandatory:
     *         - item (Item): The item.
     *         - onClick (() -> Unit): Runs when the row is tapped.
     * Returns:
     *     View: The row.
     */
    private fun row(item: Item, onClick: () -> Unit): View {
        val tint = if (item.danger) colors.danger else colors.icon
        val textColor = if (item.danger) colors.danger else colors.text
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(ROW_HEIGHT_DP)
            setPadding(dp(ROW_PADDING_START_DP), 0, dp(ROW_PADDING_END_DP), 0)
            background = RippleDrawable(
                ColorStateList.valueOf(ColorUtils.setAlphaComponent(colors.text, RIPPLE_ALPHA)),
                null,
                ColorDrawable(RIPPLE_MASK_COLOR),
            )
            isClickable = true
            setOnClickListener { onClick() }
            addView(
                ImageView(context).apply {
                    setImageResource(item.icon)
                    imageTintList = ColorStateList.valueOf(tint)
                },
                LinearLayout.LayoutParams(dp(ICON_SIZE_DP), dp(ICON_SIZE_DP)),
            )
            addView(
                TextView(context).apply {
                    text = item.title
                    setTextColor(textColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, TEXT_SIZE_SP)
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END // only past the 280 dp limit
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(ICON_GAP_DP)
                },
            )
        }
    }

    /**
     * A 1 dp line between groups. It takes the menu's width once that is known; a plain View
     * would claim all the width it is offered and stretch the menu across the screen.
     *
     * Parameters:
     *     Mandatory:
     *         - context (Context): The screen's context.
     */
    private class Divider(context: Context) : View(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(widthMeasureSpec) else 0
            setMeasuredDimension(width, getDefaultSize(suggestedMinimumHeight, heightMeasureSpec))
        }
    }
}
