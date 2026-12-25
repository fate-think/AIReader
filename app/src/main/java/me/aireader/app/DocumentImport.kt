package me.aireader.app

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale
import me.aireader.app.epub.EpubDirectoryVersion

enum class DocumentFormat(val label: String) {
    TXT("TXT"), MARKDOWN("MD"), EPUB("EPUB")
}

data class DocumentSource(
    val displayName: String?,
    val format: DocumentFormat,
    val uri: String,
    val mimeType: String?,
    val sizeBytes: Long?,
    val encoding: TextEncoding = TextEncoding.UTF8,
    val edited: Boolean = false,
    val epubVersion: EpubDirectoryVersion? = null,
    val epubAvailable: Boolean = false
)

enum class DocumentImportIssue {
    UNSUPPORTED, EMPTY, ENCODING, UTF32, TOO_LARGE, ACCESS, READ, REREAD, CHANGED,
    EPUB_EMPTY, EPUB_INCOMPLETE, EPUB_MISMATCH, EPUB_EXTRACT, EPUB_TOO_LARGE, EPUB_STALE
}

enum class TextEncoding(val charsetName: String, val label: String = charsetName) {
    UTF8("UTF-8"), GB18030("GB18030"), GBK("GBK"),
    UTF16_LE("UTF-16LE", "UTF-16 LE"), UTF16_BE("UTF-16BE", "UTF-16 BE")
}

internal object DocumentCapacity {
    const val SUGGEST_SPLIT = 20_000
    const val MAX_EDITOR_LENGTH = 64 * 1024
    const val MAX_TEXT_LENGTH = 2_000_000
    const val MAX_FILE_BYTES = 8 * 1024 * 1024

    fun fitsEditor(length: Long) = length in 0..MAX_EDITOR_LENGTH.toLong()
    fun fitsDocument(length: Long) = length in 0..MAX_TEXT_LENGTH.toLong()
    fun oversizedPart(result: ArticleSplitResult): Int? =
        result.parts.indexOfFirst { !fitsEditor(it.length.toLong()) }.takeIf { it >= 0 }
}

internal sealed interface DocumentCandidate
internal class DocumentFile(val source: DocumentSource, val bytes: ByteArray) : DocumentCandidate
internal data class PreparedDocument(val source: DocumentSource, val text: String)
internal data class DocumentImportTarget(
    val expected: ArticleDocument,
    val markdownRevision: Any,
    val reread: Boolean = false
)

internal data class DocumentImportNotice(val parts: Int, val epub: Boolean, val reselected: Boolean)

internal class DocumentImportException(val issue: DocumentImportIssue) : Exception()

sealed interface DocumentImportState {
    data object Idle : DocumentImportState
    class Selecting internal constructor(internal val target: DocumentImportTarget) : DocumentImportState
    data object DiscardPickerResult : DocumentImportState
    class Loading : DocumentImportState
    class EpubPending internal constructor(internal val transaction: EpubImportTransaction) : DocumentImportState
    class EpubExtracting internal constructor(
        internal val transaction: EpubImportTransaction,
        val cancelling: Boolean = false
    ) : DocumentImportState
    class ChoosingEncoding internal constructor(
        internal val target: DocumentImportTarget,
        internal val file: DocumentFile,
        val selection: TextEncoding?,
        val issue: DocumentImportIssue? = null
    ) : DocumentImportState
    class LongDocument internal constructor(
        internal val target: DocumentImportTarget,
        internal val prepared: PreparedDocument,
        val splitting: Boolean = false,
        internal val epub: EpubImportTransaction? = null,
        internal val settings: SplitSettings? = null,
        val validating: Boolean = false
    ) : DocumentImportState {
        internal fun splitStep(validating: Boolean = false) =
            LongDocument(target, prepared, splitting = true, epub = epub, settings = settings, validating = validating)
    }

    class Confirming internal constructor(
        internal val target: DocumentImportTarget,
        internal val replacement: ArticleDocument,
        internal val epub: EpubImportTransaction? = null,
        internal val returnToSplit: LongDocument? = null,
        internal val replacesMarkdown: Boolean = false
    ) : DocumentImportState {
        internal val expected get() = target.expected
        val reread get() = target.reread
    }
    data class Failed(val issue: DocumentImportIssue) : DocumentImportState

    val busy: Boolean get() = this !is Idle && this !is Failed
}

internal object TextDocumentReader {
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
        if (sizeBytes != null && sizeBytes > DocumentCapacity.MAX_FILE_BYTES) {
            throw DocumentImportException(DocumentImportIssue.TOO_LARGE)
        }
    }

    fun read(input: InputStream, sizeBytes: Long?, checkCancelled: () -> Unit = {}): ByteArray {
        checkSize(sizeBytes)
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            checkCancelled()
            val remaining = DocumentCapacity.MAX_FILE_BYTES - output.size()
            val count = input.read(buffer, 0, minOf(buffer.size, remaining + 1))
            if (count == -1) break
            if (count == 0) throw DocumentImportException(DocumentImportIssue.READ)
            if (count > remaining) throw DocumentImportException(DocumentImportIssue.TOO_LARGE)
            output.write(buffer, 0, count)
        }
        checkCancelled()
        return output.toByteArray()
    }
}
