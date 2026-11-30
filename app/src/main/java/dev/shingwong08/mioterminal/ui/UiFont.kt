package dev.shingwong08.mioterminal.ui

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import dev.shingwong08.mioterminal.R

/**
 * The interface font (ui_font_family). Android has no app-wide font setting, so it is put on
 * the labels of each screen, menu and dialog as they are built. Weight and italics are kept;
 * monospace fields (the config editor, hex colors, key layouts) stay monospace.
 */
object UiFont {
    /**
     * Puts a font on every label under a view. Each label remembers its own font the first
     * time, so applying null later puts it back.
     *
     * Parameters:
     *     Mandatory:
     *         - root (View): The view; it and all its descendants are changed.
     *         - typeface (Typeface?): The interface font, or null for the original fonts.
     */
    fun apply(root: View, typeface: Typeface?) {
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) apply(root.getChildAt(index), typeface)
        }
        if (root !is TextView) return
        val original = root.getTag(R.id.ui_font_original) as? Typeface
        if (typeface == null) {
            if (original != null) {
                root.typeface = original
                root.setTag(R.id.ui_font_original, null)
            }
            return
        }
        val base = original ?: root.typeface ?: Typeface.DEFAULT
        if (original == null) {
            if (base == Typeface.MONOSPACE) return
            root.setTag(R.id.ui_font_original, base)
        }
        root.typeface = Typeface.create(typeface, base.weight, base.isItalic)
    }
}

/**
 * The screen a (possibly wrapped) context belongs to.
 *
 * Returns:
 *     ThemedActivity?: The screen, or null for a context of no screen (e.g. the application).
 */
fun Context.themedActivity(): ThemedActivity? {
    var current: Context? = this
    while (current != null) {
        if (current is ThemedActivity) return current
        current = (current as? ContextWrapper)?.baseContext
    }
    return null
}

/**
 * show(), with the interface font on the dialog's title, text, rows and buttons.
 *
 * Returns:
 *     AlertDialog: The dialog, already showing.
 */
fun AlertDialog.Builder.showStyled(): AlertDialog {
    val typeface = context.themedActivity()?.uiTypeface
    val dialog = create()
    if (typeface != null) {
        dialog.create()
        dialog.window?.decorView?.let { decor -> UiFont.apply(decor, typeface) }
        // List rows are only made during layout.
        dialog.listView?.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View?) {
                child?.let { added -> UiFont.apply(added, typeface) }
            }

            override fun onChildViewRemoved(parent: View?, child: View?) = Unit
        })
    }
    dialog.show()
    return dialog
}
