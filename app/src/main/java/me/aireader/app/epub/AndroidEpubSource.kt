package me.aireader.app.epub

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.provider.OpenableColumns
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

/** Adapter for a caller holding an existing SAF read grant. No persisted permission is needed after copying. */
class AndroidEpubSource(context: Context) {
    private val resolver = context.applicationContext.contentResolver
    private val directory = File(context.applicationContext.cacheDir, "epub")

    suspend fun open(uri: Uri, parser: EpubParser = EpubParser()): EpubBookSession {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw EpubException(EpubError.ACCESS)
        var session: EpubBookSession? = null
        try {
            return coroutineScope {
                val signal = CancellationSignal()
                val cancelRead = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally { signal.cancel() }
                }
                try {
                    val displayName = runInterruptible(Dispatchers.IO) {
                        try {
                            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null, signal)?.use { cursor ->
                                val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
                            }
                        } catch (_: UnsupportedOperationException) { null }
                    }
                    parser.openStream(directory, displayName ?: "EPUB") {
                        val descriptor = resolver.openAssetFileDescriptor(uri, "r", signal)
                            ?: throw EpubException(EpubError.ACCESS)
                        try { descriptor.createInputStream() }
                        catch (failure: Throwable) {
                            descriptor.close()
                            throw failure
                        }
                    }.also { session = it }
                } finally {
                    cancelRead.cancel()
                }
            }
        } catch (failure: Throwable) {
            session?.let { runCatching { it.close() } }
            if (failure is SecurityException) throw EpubException(EpubError.ACCESS, cause = failure)
            throw failure
        }
    }
}
