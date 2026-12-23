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
    private data class Metadata(val name: String?, val mimeType: String?, val size: Long?)

    suspend fun read(uri: Uri): DocumentFile = access(uri) { signal, checkCancelled ->
        readText(uri, metadata(uri, signal), signal, checkCancelled)
    }

    suspend fun readImport(uri: Uri): DocumentCandidate = access(uri) { signal, checkCancelled ->
        val details = metadata(uri, signal)
        if (EpubImportSource.matches(details.name, details.mimeType)) {
            EpubImportSource(uri.toString(), details.name, details.mimeType, details.size)
        } else {
            readText(uri, details, signal, checkCancelled)
        }
    }

    private fun readText(uri: Uri, details: Metadata, signal: CancellationSignal, checkCancelled: () -> Unit): DocumentFile {
        val (name, mimeType, size) = details
        val format = TextDocumentReader.format(name, mimeType)
        TextDocumentReader.checkSize(size)
        val file = resolver.openAssetFileDescriptor(uri, "r", signal)
            ?: throw DocumentImportException(DocumentImportIssue.READ)
        val bytes = file.use { asset ->
            asset.createInputStream().use { input -> TextDocumentReader.read(input, size, checkCancelled) }
        }
        return DocumentFile(DocumentSource(name, format, uri.toString(), mimeType, bytes.size.toLong()), bytes)
    }

    private fun metadata(uri: Uri, signal: CancellationSignal): Metadata {
        val mimeType = try { resolver.getType(uri) } catch (_: UnsupportedOperationException) { null }
        val cursor = try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null, signal)
        } catch (_: UnsupportedOperationException) {
            null
        }
        return cursor?.use {
            if (!it.moveToFirst()) return@use null
            val nameColumn = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeColumn = it.getColumnIndex(OpenableColumns.SIZE)
            val name = if (nameColumn >= 0) it.getString(nameColumn)?.takeIf(String::isNotBlank) else null
            val size = if (sizeColumn >= 0 && !it.isNull(sizeColumn)) it.getLong(sizeColumn).takeIf { value -> value >= 0 } else null
            Metadata(name, mimeType, size)
        } ?: Metadata(null, mimeType, null)
    }

    private suspend fun <T> access(uri: Uri, read: (CancellationSignal, () -> Unit) -> T): T = coroutineScope {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw DocumentImportException(DocumentImportIssue.ACCESS)
        val signal = CancellationSignal()
        val cancelProvider = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { signal.cancel() }
        }
        try {
            runInterruptible(Dispatchers.IO) { read(signal) { coroutineContext.ensureActive() } }
        } finally {
            cancelProvider.cancel()
        }
    }
}
