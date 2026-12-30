package com.tvtextor.app.core

import android.net.Uri
import java.nio.charset.Charset

/**
 * In-memory holder used solely to preserve unsaved document state across Activity recreation
 * (for example, when switching between Dark and Light theme in Settings), avoiding Binder
 * TransactionTooLargeException on large text files.
 */
object EditorSession {
    var hasActiveSession: Boolean = false
    var text: String = ""
    var documentUri: Uri? = null
    var documentName: String = "Без названия.txt"
    var charset: Charset = Charsets.UTF_8
    var isModified: Boolean = false
    var selStart: Int = 0
    var selEnd: Int = 0
    var shouldRestoreToEditor: Boolean = false

    fun save(
        text: String,
        uri: Uri?,
        name: String,
        charset: Charset,
        isModified: Boolean,
        selStart: Int,
        selEnd: Int
    ) {
        this.hasActiveSession = true
        this.text = text
        this.documentUri = uri
        this.documentName = name
        this.charset = charset
        this.isModified = isModified
        this.selStart = selStart
        this.selEnd = selEnd
    }

    fun clear() {
        hasActiveSession = false
        text = ""
        documentUri = null
        documentName = "Без названия.txt"
        charset = Charsets.UTF_8
        isModified = false
        selStart = 0
        selEnd = 0
        shouldRestoreToEditor = false
    }
}
