package me.aireader.app

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

internal data class DecodedDocumentText(val encoding: TextEncoding, val text: String)

internal object DocumentDecoder {
    private const val PREVIEW_CODE_POINTS = 800

    fun decode(bytes: ByteArray, selection: TextEncoding? = null, preview: Boolean = false,
               checkCancelled: () -> Unit = {}): DecodedDocumentText {
        if (bytes.size > DocumentCapacity.MAX_FILE_BYTES) fail(DocumentImportIssue.TOO_LARGE)
        fun signature(vararg prefix: Int): Boolean =
            bytes.size >= prefix.size && prefix.indices.all { (bytes[it].toInt() and 255) == prefix[it] }

        if (signature(0xff, 0xfe, 0, 0) || signature(0, 0, 0xfe, 0xff)) fail(DocumentImportIssue.UTF32)
        if (signature(0x25, 0x50, 0x44, 0x46, 0x2d) || signature(0x7b, 0x5c, 0x72, 0x74, 0x66) ||
            signature(0x50, 0x4b, 3, 4) || signature(0x50, 0x4b, 5, 6) ||
            signature(0x89, 0x50, 0x4e, 0x47) || signature(0xff, 0xd8, 0xff) ||
            signature(0x1f, 0x8b) || signature(0x7f, 0x45, 0x4c, 0x46)) fail(DocumentImportIssue.UNSUPPORTED)

        val bom = when {
            signature(0xef, 0xbb, 0xbf) -> TextEncoding.UTF8
            signature(0xff, 0xfe) -> TextEncoding.UTF16_LE
            signature(0xfe, 0xff) -> TextEncoding.UTF16_BE
            else -> null
        }
        val offset = when (bom) {
            TextEncoding.UTF8 -> 3
            TextEncoding.UTF16_LE, TextEncoding.UTF16_BE -> 2
            else -> 0
        }
        if (selection != null && bom != null && selection != bom) fail(DocumentImportIssue.ENCODING)

        fun read(encoding: TextEncoding) = DecodedDocumentText(encoding,
            decodeText(bytes, offset, encoding, preview, checkCancelled))
        (selection ?: bom)?.let { return read(it) }

        // A zero-heavy, alternating prefix is ambiguous without a byte-order mark.
        // Let the user select the byte order rather than silently interpreting it as legacy Chinese.
        if (looksLikeUtf16(bytes)) fail(DocumentImportIssue.ENCODING)
        return try { read(TextEncoding.UTF8) }
        catch (error: DocumentImportException) {
            if (error.issue != DocumentImportIssue.ENCODING) throw error
            read(TextEncoding.GB18030)
        }
    }

    private fun looksLikeUtf16(bytes: ByteArray): Boolean {
        val pairs = minOf(bytes.size / 2, 128)
        if (pairs == 0) return false
        var even = 0
        var odd = 0
        repeat(pairs) { i ->
            if (bytes[i * 2].toInt() == 0) even++
            if (bytes[i * 2 + 1].toInt() == 0) odd++
        }
        return maxOf(even, odd) * 3 >= pairs && minOf(even, odd) * 5 <= maxOf(even, odd)
    }

    private fun decodeText(bytes: ByteArray, offset: Int, encoding: TextEncoding, preview: Boolean,
                           checkCancelled: () -> Unit): String {
        val decoder = Charset.forName(encoding.charsetName).newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        val input = ByteBuffer.wrap(bytes, offset, bytes.size - offset)
        val output = CharBuffer.allocate(if (preview) PREVIEW_CODE_POINTS * 2 else 4096)
        val text = StringBuilder()
        var unfinished = false
        while (true) {
            checkCancelled()
            val result = decoder.decode(input, output, true)
            output.flip()
            if (text.length + output.remaining() > DocumentCapacity.MAX_TEXT_LENGTH) fail(DocumentImportIssue.TOO_LARGE)
            text.append(output)
            if (result.isError && (!preview || text.codePointCount(0, text.length) < PREVIEW_CODE_POINTS)) {
                fail(DocumentImportIssue.ENCODING)
            }
            output.clear()
            if (preview || result.isUnderflow) {
                unfinished = !result.isUnderflow
                break
            }
        }
        if (!unfinished) {
            val result = decoder.flush(output)
            if (!result.isUnderflow) fail(DocumentImportIssue.ENCODING)
            output.flip()
            if (text.length + output.remaining() > DocumentCapacity.MAX_TEXT_LENGTH) fail(DocumentImportIssue.TOO_LARGE)
            text.append(output)
        }
        if (preview && text.codePointCount(0, text.length) > PREVIEW_CODE_POINTS) {
            text.setLength(text.offsetByCodePoints(0, PREVIEW_CODE_POINTS))
        }
        if (text.startsWith("%PDF-") || text.startsWith("{\\rtf") ||
            text.any { it.isISOControl() && it !in "\t\r\n\u000C\u0085" }) fail(DocumentImportIssue.UNSUPPORTED)
        if (text.isBlank() && (!preview || !unfinished)) fail(DocumentImportIssue.EMPTY)
        checkCancelled()
        return text.toString()
    }

    private fun fail(issue: DocumentImportIssue): Nothing = throw DocumentImportException(issue)
}
