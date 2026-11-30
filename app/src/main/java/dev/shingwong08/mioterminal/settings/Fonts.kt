package dev.shingwong08.mioterminal.settings

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import kotlin.math.abs

private const val FONTS_FOLDER = "fonts"
private const val FALLBACK_FILE_NAME = "font.ttf"
private val FONT_EXTENSIONS = setOf("ttf", "otf")

/** Characters a file name may keep; anything else becomes "_". */
private val UNSAFE_FILE_NAME_CHARACTERS = Regex("[^A-Za-z0-9._-]")

// The monospace test compares a narrow and a wide text at a large size.
private const val MEASURE_TEXT_SIZE = 48f
private const val MONOSPACE_TOLERANCE = 0.03f

/** Terminal fonts: two system monospace families plus fonts the user imported (.ttf / .otf). */
object Fonts {
    const val SYSTEM_MONO = "monospace"

    /** Older versions offered it; a hand-written `font_family serif-monospace` still works. */
    const val SERIF_MONO = "serif-monospace"

    /** ui_font_family values besides an imported file: the system font, or the terminal's. */
    const val UI_DEFAULT = "default"
    const val UI_TERMINAL = "terminal"

    private val cache = HashMap<String, Typeface>()

    /**
     * The folder imported fonts are copied into.
     *
     * Parameters:
     *     Mandatory:
     *         - context (Context): Any context of the app.
     * Returns:
     *     File: filesDir/fonts (it may not exist yet).
     */
    fun dir(context: Context): File = File(context.filesDir, FONTS_FOLDER)

    /**
     * The typeface of a font_family value, loaded once and then cached.
     *
     * Parameters:
     *     Mandatory:
     *         - context (Context): Any context of the app.
     *         - family (String): "monospace", "serif-monospace", or the file name of an imported font.
     * Returns:
     *     Typeface: The font; the system monospace when an imported file is missing or broken.
     */
    @Synchronized
    fun typeface(context: Context, family: String): Typeface = cache.getOrPut(family) {
        when (family) {
            SYSTEM_MONO -> Typeface.MONOSPACE
            SERIF_MONO -> Typeface.create(SERIF_MONO, Typeface.NORMAL)
            else -> {
                val file = File(dir(context), family)
                if (file.isFile) {
                    runCatching { Typeface.createFromFile(file) }.getOrNull() ?: Typeface.MONOSPACE
                } else {
                    Typeface.MONOSPACE
                }
            }
        }
    }

    /**
     * The interface font of a configuration.
     *
     * Parameters:
     *     Mandatory:
     *         - context (Context): Any context of the app.
     *         - config (TerminalConfig): Gives ui_font_family (and font_family for "terminal").
     * Returns:
     *     Typeface?: The font, or null for the system font (Material's own typefaces stay);
     *     also null when the imported file is gone.
     */
    fun uiTypeface(context: Context, config: TerminalConfig): Typeface? = when (config.uiFontFamily) {
        UI_DEFAULT -> null
        UI_TERMINAL -> typeface(context, config.fontFamily)
        else -> if (File(dir(context), config.uiFontFamily).isFile) typeface(context, config.uiFontFamily) else null
    }

    class Imported(val name: String, val monospace: Boolean)

    /**
     * Copies a font picked with the document picker into the app. The copy is written next to
     * its target and renamed, so a half-copied file is never used.
     *
     * Parameters:
     *     Mandatory:
     *         - context (Context): Any context of the app.
     *         - uri (Uri): The document the user picked.
     * Returns:
     *     Imported?: The file name to put in the config and whether the font is monospaced, or
     *     null when the file is not a font Android can load.
     */
    fun import(context: Context, uri: Uri): Imported? {
        val displayName = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null } ?: FALLBACK_FILE_NAME
        var name = displayName.replace(UNSAFE_FILE_NAME_CHARACTERS, "_")
        if (name.substringAfterLast('.', "").lowercase() !in FONT_EXTENSIONS) name += ".ttf"
        val target = File(dir(context), name)
        dir(context).mkdirs()
        val temporary = File(dir(context), "$name.tmp")
        val copied = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                temporary.outputStream().use { output -> input.copyTo(output) }
            } != null
        }.getOrDefault(false)
        val typeface = if (copied) runCatching { Typeface.createFromFile(temporary) }.getOrNull() else null
        if (typeface == null || typeface == Typeface.DEFAULT) {
            temporary.delete()
            return null
        }
        if (!temporary.renameTo(target)) {
            temporary.delete()
            return null
        }
        synchronized(this) { cache.remove(name) }
        return Imported(name, isMonospace(typeface))
    }

    /**
     * Tells whether every character of a font has the same width, by comparing "iiii" with "WWWW".
     *
     * Parameters:
     *     Mandatory:
     *         - typeface (Typeface): The font to test.
     * Returns:
     *     Boolean: true when the two widths differ by at most 3 %.
     */
    fun isMonospace(typeface: Typeface): Boolean {
        val paint = Paint().apply {
            this.typeface = typeface
            textSize = MEASURE_TEXT_SIZE
        }
        val narrow = paint.measureText("iiii")
        val wide = paint.measureText("WWWW")
        return abs(narrow - wide) <= wide * MONOSPACE_TOLERANCE
    }
}
