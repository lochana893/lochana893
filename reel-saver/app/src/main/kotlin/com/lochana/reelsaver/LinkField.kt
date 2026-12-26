package com.lochana.reelsaver

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.text.InputType
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.TextAttribute
import android.widget.EditText
import androidx.annotation.RequiresApi
import com.lochana.reelsaver.core.Links

/**
 * Takes links straight from the keyboard without ever putting them in the box. Changing the text behind the
 * keyboard's back makes it start over, which closes its clipboard after every single link.
 */
@SuppressLint("AppCompatCustomView", "ViewConstructor")
class LinkField(context: Context, private val onLinks: (String) -> Unit) : EditText(context) {
    init {
        background = null
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        setOnEditorActionListener { _, _, _ ->
            if (text.isNotBlank()) {
                onLinks(text.toString())
                text.clear()
            }
            true
        }
    }

    private fun take(text: CharSequence?): Boolean {
        if (text == null || Links.findAll(text.toString()).isEmpty()) return false
        val copy = text.toString()
        post { onLinks(copy) }
        return true
    }

    override fun onCreateInputConnection(info: EditorInfo): InputConnection? {
        val base = super.onCreateInputConnection(info) ?: return null
        return object : InputConnectionWrapper(base, false) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean =
                if (take(text)) dropUnfinished() else super.commitText(text, newCursorPosition)

            @RequiresApi(33)
            override fun commitText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean =
                if (take(text)) dropUnfinished() else super.commitText(text, newCursorPosition, textAttribute)

            /** A typed link was already showing as unfinished text; a tapped clip was not. */
            private fun dropUnfinished(): Boolean {
                if (BaseInputConnection.getComposingSpanStart(editableText) >= 0) super.commitText("", 1)
                return true
            }
        }
    }

    /** "Paste" from the long-press menu, and from keyboards that paste this way. */
    override fun onTextContextMenuItem(id: Int): Boolean {
        if (id == android.R.id.paste || id == android.R.id.pasteAsPlainText) {
            val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
            if (clip != null && clip.itemCount > 0 && take(clip.getItemAt(0).coerceToText(context))) return true
        }
        return super.onTextContextMenuItem(id)
    }
}
