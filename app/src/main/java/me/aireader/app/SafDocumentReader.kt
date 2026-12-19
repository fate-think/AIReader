package me.aireader.app

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import android.provider.OpenableColumns
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

internal class SafDocumentReader(private val resolver: ContentResolver) {
    suspend fun read(uri: Uri): DocumentFile = coroutineScope {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
            throw DocumentImportException(DocumentImportIssue.ACCESS)
        }
        val signal = CancellationSignal()
        val cancelProvider = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { signal.cancel() }
        }
        try {
            runInterruptible(Dispatchers.IO) {
                val mimeType = try { resolver.getType(uri) } catch (_: UnsupportedOperationException) { null }
                var name: String? = null
                var size: Long? = null
                val metadata = try {
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                        null, null, null, signal)
                } catch (_: UnsupportedOperationException) {
                    null
                }
                metadata?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameColumn >= 0) name = cursor.getString(nameColumn)?.takeIf { it.isNotBlank() }
                        if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) {
                            size = cursor.getLong(sizeColumn).takeIf { it >= 0 }
                        }
                    }
                }
                val format = TextDocumentReader.format(name, mimeType)
                TextDocumentReader.checkSize(size)
                val file = resolver.openAssetFileDescriptor(uri, "r", signal)
                    ?: throw DocumentImportException(DocumentImportIssue.READ)
                val bytes = file.use { asset ->
                    asset.createInputStream().use { input ->
                        TextDocumentReader.read(input, size) { coroutineContext.ensureActive() }
                    }
                }
                DocumentFile(DocumentSource(name, format, uri.toString(), mimeType, bytes.size.toLong()), bytes)
            }
        } finally {
            cancelProvider.cancel()
        }
    }
}
