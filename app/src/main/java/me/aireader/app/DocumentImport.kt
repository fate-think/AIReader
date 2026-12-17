package me.aireader.app

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Locale

enum class DocumentFormat(val label: String) {
    TXT("TXT"), MARKDOWN("MD")
}

data class DocumentSource(
    val displayName: String?,
    val format: DocumentFormat,
    val uri: String,
    val mimeType: String?,
    val sizeBytes: Long?,
    val encoding: String = "UTF-8",
    val edited: Boolean = false
)

enum class DocumentImportIssue { UNSUPPORTED, EMPTY, ENCODING, TOO_LARGE, ACCESS, READ, CHANGED }

internal class DocumentImportException(val issue: DocumentImportIssue) : Exception()

sealed interface DocumentImportState {
    data object Idle : DocumentImportState
    class Selecting(internal val expected: ArticleDocument) : DocumentImportState
    data object DiscardPickerResult : DocumentImportState
    class Loading(internal val expected: ArticleDocument) : DocumentImportState
    class Confirming(internal val expected: ArticleDocument, internal val replacement: ArticleDocument) : DocumentImportState
    data class Failed(val issue: DocumentImportIssue) : DocumentImportState

    val busy: Boolean get() = this !is Idle && this !is Failed
}

internal object TextDocumentReader {
    const val MAX_FILE_BYTES = 256 * 1024
    const val MAX_TEXT_LENGTH = 64 * 1024

    fun format(name: String?, mimeType: String?): DocumentFormat {
        val extension = name.orEmpty().substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (extension) {
            "txt" -> DocumentFormat.TXT
            "md", "markdown" -> DocumentFormat.MARKDOWN
            "" -> when (mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)) {
                "text/plain" -> DocumentFormat.TXT
                "text/markdown", "text/x-markdown" -> DocumentFormat.MARKDOWN
                else -> throw DocumentImportException(DocumentImportIssue.UNSUPPORTED)
            }
            else -> throw DocumentImportException(DocumentImportIssue.UNSUPPORTED)
        }
    }

    fun checkSize(sizeBytes: Long?) {
        if (sizeBytes != null && sizeBytes > MAX_FILE_BYTES) {
            throw DocumentImportException(DocumentImportIssue.TOO_LARGE)
        }
    }

    fun read(input: InputStream, sizeBytes: Long?, checkCancelled: () -> Unit = {}): String {
        checkSize(sizeBytes)
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            checkCancelled()
            val remaining = MAX_FILE_BYTES - output.size()
            val count = input.read(buffer, 0, minOf(buffer.size, remaining + 1))
            if (count == -1) break
            if (count == 0) throw DocumentImportException(DocumentImportIssue.READ)
            if (count > remaining) throw DocumentImportException(DocumentImportIssue.TOO_LARGE)
            output.write(buffer, 0, count)
        }
        checkCancelled()
        val bytes = output.toByteArray()
        val start = if (bytes.size >= 3 && bytes[0] == 0xef.toByte() &&
            bytes[1] == 0xbb.toByte() && bytes[2] == 0xbf.toByte()) 3 else 0
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, start, bytes.size - start))
        } catch (_: CharacterCodingException) {
            throw DocumentImportException(DocumentImportIssue.ENCODING)
        }
        if (text.length > MAX_TEXT_LENGTH) throw DocumentImportException(DocumentImportIssue.TOO_LARGE)
        if (text.startsWith("%PDF-") || text.startsWith("{\\rtf") ||
            text.any { it.isISOControl() && it !in "\t\r\n\u000C\u0085" }) {
            throw DocumentImportException(DocumentImportIssue.UNSUPPORTED)
        }
        if (text.isBlank()) throw DocumentImportException(DocumentImportIssue.EMPTY)
        checkCancelled()
        return text.toString()
    }
}
