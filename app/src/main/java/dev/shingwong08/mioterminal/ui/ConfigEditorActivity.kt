package dev.shingwong08.mioterminal.ui

import android.os.Bundle
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.shingwong08.mioterminal.R
import dev.shingwong08.mioterminal.databinding.ActivityConfigEditorBinding

private const val KEY_SAVED = "saved"
private const val CONFIG_PATH_LABEL = "~/.config/mio-terminal/terminal.conf"

/** Plain-text editor for terminal.conf, for kitty-style configuration by hand. */
class ConfigEditorActivity : ThemedActivity() {
    private lateinit var binding: ActivityConfigEditorBinding

    /** The text as it was last loaded or saved; leaving with other text asks first. */
    private var saved = ""

    /**
     * Shows the file in a monospace editor, with Save in the toolbar.
     *
     * Parameters:
     *     Mandatory:
     *         - savedInstanceState (Bundle?): After a recreation: the last saved text.
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState) // ThemedActivity: colors, interface font and text size
        binding = ActivityConfigEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            binding.toolbar.updatePadding(top = bars.top, left = bars.left, right = bars.right)
            binding.editor.updatePadding(bottom = maxOf(bars.bottom, ime.bottom) + binding.editor.paddingTop)
            WindowInsetsCompat.CONSUMED
        }
        binding.toolbar.subtitle = CONFIG_PATH_LABEL
        binding.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
        binding.toolbar.inflateMenu(R.menu.editor)
        binding.toolbar.setOnMenuItemClickListener {
            save()
            true
        }
        UiFont.apply(binding.toolbar, uiTypeface) // the editor itself stays monospace
        if (savedInstanceState == null) {
            saved = app.config.text()
            binding.editor.setText(saved)
        } else {
            saved = savedInstanceState.getString(KEY_SAVED).orEmpty()
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = leave()
        })
    }

    /** Back: leaves at once when nothing changed, otherwise asks to discard or save. */
    private fun leave() {
        if (binding.editor.text.toString() == saved) {
            finish()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.editor_discard)
            .setPositiveButton(R.string.editor_discard_yes) { _, _ -> finish() }
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.editor_save) { _, _ ->
                save()
                finish()
            }
            .showStyled()
    }

    /**
     * Keeps the last saved text across a recreation (the editor keeps its own text).
     *
     * Parameters:
     *     Mandatory:
     *         - outState (Bundle): Where to keep it.
     */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_SAVED, saved)
    }

    /** Saves and applies the text; problems in it are listed in a dialog. */
    private fun save() {
        val text = binding.editor.text.toString()
        val warnings = app.config.saveText(text)
        saved = text
        if (warnings.isEmpty()) {
            Toast.makeText(this, R.string.editor_saved, Toast.LENGTH_SHORT).show()
        } else {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.editor_warnings)
                .setMessage(warnings.joinToString("\n"))
                .setPositiveButton(android.R.string.ok, null)
                .showStyled()
        }
    }
}
