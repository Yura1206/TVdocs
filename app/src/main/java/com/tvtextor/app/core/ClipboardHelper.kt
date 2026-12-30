package com.tvtextor.app.core

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context

class ClipboardHelper(private val context: Context) {

    private val clipboard: ClipboardManager?
        get() = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager

    fun copyText(text: CharSequence, label: String = "TVdocs"): Boolean {
        val cm = clipboard ?: return false
        return try {
            cm.setPrimaryClip(ClipData.newPlainText(label, text))
            true
        } catch (_: Exception) {
            false
        }
    }

    fun getText(): String? {
        val cm = clipboard ?: return null
        return try {
            if (!cm.hasPrimaryClip()) return null
            val clip = cm.primaryClip ?: return null
            if (clip.itemCount == 0) return null
            val item = clip.getItemAt(0)
            val coerced = item.coerceToText(context)
            val str = coerced?.toString()
            if (str.isNullOrEmpty()) null else str
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Checks clipboard metadata ONLY (primaryClipDescription) so Android 12+ does not display
     * the "app pasted from your clipboard" privacy toast when updating button states.
     */
    fun hasText(): Boolean {
        val cm = clipboard ?: return false
        return try {
            if (!cm.hasPrimaryClip()) return false
            val desc = cm.primaryClipDescription ?: return false
            desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) ||
                desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML) ||
                desc.hasMimeType("text/*")
        } catch (_: Exception) {
            false
        }
    }

    fun addListener(listener: ClipboardManager.OnPrimaryClipChangedListener) {
        try {
            clipboard?.addPrimaryClipChangedListener(listener)
        } catch (_: Exception) {
        }
    }

    fun removeListener(listener: ClipboardManager.OnPrimaryClipChangedListener) {
        try {
            clipboard?.removePrimaryClipChangedListener(listener)
        } catch (_: Exception) {
        }
    }
}
