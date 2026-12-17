package me.aireader.app

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class TextDocumentReaderTest {
    @Test fun recognizesExtensionsAndUsesMimeOnlyWhenExtensionIsMissing() {
        for (name in listOf("article.txt", "article.TXT")) {
            assertEquals(DocumentFormat.TXT, TextDocumentReader.format(name, null))
        }
        for (name in listOf("article.md", "article.MD", "article.markdown", "article.Markdown")) {
            assertEquals(DocumentFormat.MARKDOWN, TextDocumentReader.format(name, "text/plain"))
            assertEquals(DocumentFormat.MARKDOWN, TextDocumentReader.format(name, "application/octet-stream"))
        }
        assertEquals(DocumentFormat.MARKDOWN, TextDocumentReader.format(null, "text/x-markdown; charset=utf-8"))
        assertEquals(DocumentFormat.TXT, TextDocumentReader.format("Readme", "text/plain"))
        for (name in listOf("article.pdf", "article.epub", "article.html", "article.zip", "article.docx",
            "article.rtf", "article.pptx", "article.md.exe")) {
            assertIssue(DocumentImportIssue.UNSUPPORTED) { TextDocumentReader.format(name, "text/plain") }
        }
        assertIssue(DocumentImportIssue.UNSUPPORTED) { TextDocumentReader.format(null, "application/octet-stream") }
    }

    @Test fun preservesExactUtf8TextAndOnlyStripsTheLeadingBom() {
        val markdown = "  # 标题 🧑🏽‍🚀 e\u0301\r\n\r\n- list\r\n> quote\r\n" +
            "~~~kotlin\r\nfun main() {}\r\n~~~\r\n|A|B|\r\n|--|--|\r\n|a|b|\r\n" +
            "![image](https://example.invalid/a) [link](other.md) **粗体** _italic_ ~~删除~~  \r\n "
        for (sample in listOf("中文。", "  English text \n\n", "中 English\r\nEmoji 😊 ", markdown,
            "  正文内\uFEFF的字符 \uFFFD\r\n  ")) {
            assertEquals(sample, read(sample.toByteArray(), null))
            assertEquals(sample, read(("\uFEFF" + sample).toByteArray()))
        }
        assertEquals("\uFEFF正文", read("\uFEFF\uFEFF正文".toByteArray()))
    }

    @Test fun rejectsInvalidEncodingBinaryAndBlankFiles() {
        for (bytes in listOf(byteArrayOf(0xC0.toByte(), 0xAF.toByte()), byteArrayOf(0xE4.toByte(), 0xB8.toByte()))) {
            assertIssue(DocumentImportIssue.ENCODING) { read(bytes) }
        }
        for (text in listOf("%PDF-1.4", "{\\rtf1 test}", "PK\u0003\u0004data", "abc\u0000def")) {
            assertIssue(DocumentImportIssue.UNSUPPORTED) { read(text.toByteArray()) }
        }
        for (text in listOf("", " \t\r\n\n", "\uFEFF")) {
            assertIssue(DocumentImportIssue.EMPTY) { read(text.toByteArray()) }
        }
    }

    @Test fun checksDeclaredAndActualBytesAndDecodedLengthIndependently() {
        val bytes = ByteArray(DocumentCapacity.MAX_FILE_BYTES + 1) { 'a'.code.toByte() }
        assertIssue(DocumentImportIssue.TOO_LARGE) { read(byteArrayOf(65), Long.MAX_VALUE) }
        assertIssue(DocumentImportIssue.TOO_LARGE) { read(bytes, null) }
        assertIssue(DocumentImportIssue.TOO_LARGE) { read(bytes, 1) }
        val atLimit = "中".repeat(DocumentCapacity.MAX_TEXT_LENGTH)
        assertEquals(atLimit, read(atLimit.toByteArray()))
        assertIssue(DocumentImportIssue.TOO_LARGE) { read((atLimit + "A").toByteArray()) }
    }

    @Test fun readErrorsAndCancellationPropagate() {
        val broken = object : InputStream() {
            override fun read(): Int = throw IOException()
        }
        assertThrows(IOException::class.java) { TextDocumentReader.read(broken, null) }
        assertThrows(CancellationException::class.java) {
            TextDocumentReader.read(ByteArrayInputStream(byteArrayOf(65)), null) { throw CancellationException() }
        }
    }

    private fun read(bytes: ByteArray, size: Long? = bytes.size.toLong()) =
        ByteArrayInputStream(bytes).use {
            DocumentDecoder.decode(TextDocumentReader.read(it, size), TextEncoding.UTF8).text
        }

    private fun assertIssue(issue: DocumentImportIssue, action: () -> Unit) {
        assertEquals(issue, assertThrows(DocumentImportException::class.java) { action() }.issue)
    }
}
