package com.tvtextor.app.core

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.Charset

class DocumentManager(private val context: Context) {

    data class ReadFileResult(
        val uri: Uri,
        val displayName: String,
        val bytes: ByteArray
    )

    data class SavedFileEntry(
        val uri: Uri,
        val displayName: String,
        val sizeBytes: Long
    )

    data class SaveResult(
        val uri: Uri,
        val displayName: String,
        val savedInDownloads: Boolean
    )

    companion object {
        const val DOWNLOADS_SUBFOLDER = "TV Textor"
    }

    fun readBytes(uri: Uri): Result<ReadFileResult> {
        return runCatching {
            val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var read: Int
                while (input.read(buffer).also { read = it } != -1) {
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            } ?: throw IOException("Не удалось открыть файл для чтения")

            val name = resolveDisplayName(uri)
            ReadFileResult(uri = uri, displayName = name, bytes = bytes)
        }
    }

    /**
     * Encodes the text in memory BEFORE opening the output stream so that any encoding error
     * can never truncate or corrupt the existing file on disk.
     */
    fun writeText(uri: Uri, text: String, charset: Charset = Charsets.UTF_8): Result<Unit> {
        return runCatching {
            val encodedBytes = text.toByteArray(charset)
            val stream = runCatching { context.contentResolver.openOutputStream(uri, "wt") }.getOrNull()
                ?: runCatching { context.contentResolver.openOutputStream(uri, "rwt") }.getOrNull()
                ?: runCatching { context.contentResolver.openOutputStream(uri, "w") }.getOrNull()
                ?: context.contentResolver.openOutputStream(uri)
                ?: throw IOException("Не удалось открыть файл для записи")

            stream.use { out ->
                out.write(encodedBytes)
                out.flush()
            }
        }
    }

    /**
     * Saves a document directly to the public "Download" folder in internal storage
     * (/storage/emulated/0/Download). Creates the folder if needed.
     * - On Android 10+ (API 29+): uses MediaStore.Downloads with IS_PENDING commit (no permission needed).
     * - On Android 6–9 (or as fallback): writes directly to Environment.DIRECTORY_DOWNLOADS + triggers media scan.
     * - Only falls back to app-private Documents if public Download is completely inaccessible,
     *   and reports savedInDownloads=false so the UI can inform the user honestly.
     */
    fun saveToDownloads(
        displayName: String,
        text: String,
        charset: Charset = Charsets.UTF_8
    ): Result<SaveResult> {
        val encodedBytes = try {
            text.toByteArray(charset)
        } catch (e: Exception) {
            return Result.failure(e)
        }

        // 1. Android 10+ (API 29+): MediaStore.Downloads (writes directly into /storage/emulated/0/Download)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val mediaStoreResult = saveViaMediaStoreDownloads(displayName, encodedBytes)
            if (mediaStoreResult != null) {
                return Result.success(mediaStoreResult)
            }
        }

        // 2. Direct write to /storage/emulated/0/Download (primary for Android 6–9, backup for Android 10+)
        val directResult = runCatching {
            @Suppress("DEPRECATION")
            val pubDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!pubDir.exists()) {
                pubDir.mkdirs()
            }
            val file = File(pubDir, displayName)
            file.writeBytes(encodedBytes)
            MediaScannerConnection.scanFile(
                context,
                arrayOf(file.absolutePath),
                arrayOf("text/plain"),
                null
            )
            SaveResult(Uri.fromFile(file), file.name, savedInDownloads = true)
        }
        if (directResult.isSuccess) {
            return directResult
        }

        // 3. Last-resort fallback to app-private Documents folder
        return runCatching {
            val file = File(getFallbackDocumentsDir(), displayName)
            file.writeBytes(encodedBytes)
            SaveResult(Uri.fromFile(file), file.name, savedInDownloads = false)
        }
    }

    private fun saveViaMediaStoreDownloads(displayName: String, encodedBytes: ByteArray): SaveResult? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val resolver = context.contentResolver
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI

        // First try updating an existing file with the same name in Download/ if we own it
        val existingUri = findMediaStoreDownloadUri(displayName)
        if (existingUri != null) {
            val updated = runCatching {
                val stream = runCatching { resolver.openOutputStream(existingUri, "wt") }.getOrNull()
                    ?: runCatching { resolver.openOutputStream(existingUri, "w") }.getOrNull()
                    ?: resolver.openOutputStream(existingUri)
                    ?: throw IOException("Cannot open existing MediaStore URI")
                stream.use { out ->
                    out.write(encodedBytes)
                    out.flush()
                }
                val resolvedName = resolveDisplayName(existingUri).ifBlank { displayName }
                SaveResult(existingUri, resolvedName, savedInDownloads = true)
            }.getOrNull()
            if (updated != null) return updated
        }

        // Otherwise insert a brand-new entry into Download/ with IS_PENDING
        return runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val insertedUri = resolver.insert(collection, values) ?: return null
            try {
                val stream = runCatching { resolver.openOutputStream(insertedUri, "wt") }.getOrNull()
                    ?: runCatching { resolver.openOutputStream(insertedUri, "w") }.getOrNull()
                    ?: resolver.openOutputStream(insertedUri)
                    ?: throw IOException("Cannot open inserted MediaStore URI")
                stream.use { out ->
                    out.write(encodedBytes)
                    out.flush()
                }
                val finishValues = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                resolver.update(insertedUri, finishValues, null, null)
                val resolvedName = resolveDisplayName(insertedUri).ifBlank { displayName }
                SaveResult(insertedUri, resolvedName, savedInDownloads = true)
            } catch (e: Exception) {
                runCatching { resolver.delete(insertedUri, null, null) }
                throw e
            }
        }.getOrNull()
    }

    private fun findMediaStoreDownloadUri(displayName: String): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return try {
            val projection = arrayOf(MediaStore.Downloads._ID)
            val selection = "${MediaStore.Downloads.DISPLAY_NAME} = ? AND " +
                "(${MediaStore.Downloads.RELATIVE_PATH} = ? OR ${MediaStore.Downloads.RELATIVE_PATH} = ?)"
            val args = arrayOf(
                displayName,
                "${Environment.DIRECTORY_DOWNLOADS}/",
                Environment.DIRECTORY_DOWNLOADS
            )
            context.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                args,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val id = cursor.getLong(0)
                    ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id)
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    fun listSavedFiles(): List<SavedFileEntry> {
        val entries = mutableListOf<SavedFileEntry>()
        val seenNames = mutableSetOf<String>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val projection = arrayOf(
                    MediaStore.Downloads._ID,
                    MediaStore.Downloads.DISPLAY_NAME,
                    MediaStore.Downloads.SIZE
                )
                val selection = "${MediaStore.Downloads.RELATIVE_PATH} IN (?, ?, ?, ?)"
                val args = arrayOf(
                    "${Environment.DIRECTORY_DOWNLOADS}/",
                    Environment.DIRECTORY_DOWNLOADS,
                    "${Environment.DIRECTORY_DOWNLOADS}/$DOWNLOADS_SUBFOLDER/",
                    "${Environment.DIRECTORY_DOWNLOADS}/$DOWNLOADS_SUBFOLDER"
                )
                context.contentResolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    args,
                    "${MediaStore.Downloads.DATE_MODIFIED} DESC"
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                    val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.SIZE)
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(nameCol) ?: continue
                        val ext = name.substringAfterLast('.', "")
                        if (ext.equals("txt", true) || ext.equals("log", true) || ext.equals("md", true) || !name.contains('.')) {
                            val uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cursor.getLong(idCol))
                            entries.add(SavedFileEntry(uri, name, cursor.getLong(sizeCol)))
                            seenNames.add(name.lowercase())
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        // Also scan public Download folder directly if readable
        try {
            @Suppress("DEPRECATION")
            val pubDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (pubDir.exists() && pubDir.canRead()) {
                val pubFiles = pubDir.listFiles { f ->
                    f.isFile && (f.extension.equals("txt", true) || f.extension.equals("log", true) || f.extension.equals("md", true))
                }?.sortedByDescending { it.lastModified() }.orEmpty()
                for (f in pubFiles) {
                    if (seenNames.add(f.name.lowercase())) {
                        entries.add(SavedFileEntry(Uri.fromFile(f), f.name, f.length()))
                    }
                }
            }
        } catch (_: Exception) {
        }

        // Include any older files saved in the app Documents folder
        for (f in listFallbackFiles()) {
            if (seenNames.add(f.name.lowercase())) {
                entries.add(SavedFileEntry(Uri.fromFile(f), f.name, f.length()))
            }
        }

        return entries
    }

    fun takePersistablePermission(uri: Uri, writeAccess: Boolean = true) {
        val flags = if (writeAccess) {
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        } else {
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
        try {
            context.contentResolver.takePersistableUriPermission(uri, flags)
        } catch (_: SecurityException) {
            // Some content providers do not grant persistable permissions; safe to ignore
        } catch (_: IllegalArgumentException) {
        }
    }

    fun resolveDisplayName(uri: Uri): String {
        if (uri.scheme == "file") {
            return uri.lastPathSegment?.takeIf { it.isNotBlank() } ?: "Документ.txt"
        }
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        } catch (_: Exception) {
        }
        try {
            val doc = DocumentFile.fromSingleUri(context, uri)
            if (!doc?.name.isNullOrBlank()) return doc!!.name!!
        } catch (_: Exception) {
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "Документ.txt"
    }

    /**
     * Fallback local folder used only when public Downloads cannot be accessed.
     */
    fun getFallbackDocumentsDir(): File {
        val dir = context.getExternalFilesDir(null)?.let { File(it, "Documents") }
            ?: File(context.filesDir, "Documents")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun listFallbackFiles(): List<File> {
        val dir = getFallbackDocumentsDir()
        return dir.listFiles { f -> f.isFile && (f.extension.equals("txt", true) || f.extension.equals("log", true) || f.extension.equals("md", true) || f.extension.isEmpty()) }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }
}
