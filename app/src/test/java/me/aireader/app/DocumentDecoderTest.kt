package me.aireader.app

import java.nio.charset.Charset
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class DocumentDecoderTest {
    private fun encoded(text: String, encoding: TextEncoding) =
        text.toByteArray(Charset.forName(encoding.charsetName))

    @Test fun byteOrderMarksDetermineTheActualEncodingAndOnlyTheFirstMarkIsRemoved() {
        val text = "\uFEFF标题 English 👩🏽‍💻 e\u0301\r\n\r\n正文 "
        for (encoding in listOf(TextEncoding.UTF8, TextEncoding.UTF16_LE, TextEncoding.UTF16_BE)) {
            val bytes = encoded("\uFEFF$text", encoding)
            assertEquals(DecodedDocumentText(encoding, text), DocumentDecoder.decode(bytes))
            assertEquals(DecodedDocumentText(encoding, text), DocumentDecoder.decode(bytes, encoding))
        }
        for (signature in listOf(byteArrayOf(-1, -2, 0, 0), byteArrayOf(0, 0, -2, -1))) {
            assertIssue(DocumentImportIssue.UTF32) { DocumentDecoder.decode(signature) }
            assertIssue(DocumentImportIssue.UTF32) { DocumentDecoder.decode(signature, TextEncoding.UTF16_LE) }
        }
        assertIssue(DocumentImportIssue.ENCODING) {
            DocumentDecoder.decode(byteArrayOf(-17, -69, -65, -1))
        }
    }

    @Test fun noBomUtf16SupportsManualEndiannessAndLegacyChineseFallsBackToGb18030() {
        val mixed = "ASCII head\r\n你好，中文！"
        for (encoding in listOf(TextEncoding.UTF16_LE, TextEncoding.UTF16_BE)) {
            val raw = encoded(mixed, encoding)
            assertIssue(DocumentImportIssue.ENCODING) { DocumentDecoder.decode(raw) }
            assertEquals(mixed, DocumentDecoder.decode(raw, encoding).text)
            val chinese = "天地玄黄宇宙洪荒"
            assertEquals(chinese, DocumentDecoder.decode(encoded(chinese, encoding), encoding).text)
        }
        val gbk = "简体中文测试"
        val gbkBytes = encoded(gbk, TextEncoding.GBK)
        assertEquals(DecodedDocumentText(TextEncoding.GBK, gbk), DocumentDecoder.decode(gbkBytes, TextEncoding.GBK))
        assertEquals(DecodedDocumentText(TextEncoding.GB18030, gbk), DocumentDecoder.decode(gbkBytes))
        val extended = "扩展字符 𠀀"
        assertEquals(DecodedDocumentText(TextEncoding.GB18030, extended),
            DocumentDecoder.decode(encoded(extended, TextEncoding.GB18030)))
        assertEquals(TextEncoding.UTF8, DocumentDecoder.decode("ASCII also decodes in GB18030".toByteArray()).encoding)
    }

    @Test fun invalidInputsAndBinarySignaturesRemainRejectedInManualMode() {
        assertIssue(DocumentImportIssue.ENCODING) {
            DocumentDecoder.decode(byteArrayOf(65), TextEncoding.UTF16_BE)
        }
        assertIssue(DocumentImportIssue.ENCODING) {
            DocumentDecoder.decode(byteArrayOf(0x81.toByte()), TextEncoding.GB18030)
        }
        assertIssue(DocumentImportIssue.UNSUPPORTED) {
            DocumentDecoder.decode(byteArrayOf(0x50, 0x4b, 3, 4, 65, 66), TextEncoding.UTF16_LE)
        }
        assertIssue(DocumentImportIssue.EMPTY) {
            DocumentDecoder.decode(encoded("\uFEFF\r\n\t", TextEncoding.UTF16_LE))
        }
    }

    @Test fun previewKeepsUnicodeBoundariesAndFullDecodeStillValidatesTheTail() {
        for (encoding in listOf(TextEncoding.UTF8, TextEncoding.UTF16_LE, TextEncoding.UTF16_BE, TextEncoding.GB18030)) {
            val boundary = "甲".repeat(799) + "𠀀"
            val text = boundary + " 后文 ".repeat(1000)
            assertEquals(boundary, DocumentDecoder.decode(encoded(text, encoding), encoding, preview = true).text)
        }
        val badTail = ("中".repeat(1800)).toByteArray() + byteArrayOf(0xf0.toByte())
        assertEquals(800, DocumentDecoder.decode(badTail, TextEncoding.UTF8, preview = true).text.length)
        assertIssue(DocumentImportIssue.ENCODING) { DocumentDecoder.decode(badTail, TextEncoding.UTF8) }
        assertThrows(CancellationException::class.java) {
            DocumentDecoder.decode(badTail, TextEncoding.UTF8) { throw CancellationException() }
        }
    }

    @Test fun capacityLimitsAndLosslessSplittingUseUtf16Lengths() {
        assertTrue(DocumentCapacity.fitsEditor(DocumentCapacity.MAX_EDITOR_LENGTH.toLong()))
        assertFalse(DocumentCapacity.fitsEditor(DocumentCapacity.MAX_EDITOR_LENGTH.toLong() + 1))
        assertFalse(DocumentCapacity.fitsEditor(-1))
        assertFalse(DocumentCapacity.fitsDocument(Long.MAX_VALUE))
        assertTrue(DocumentCapacity.fitsDocument(DocumentCapacity.MAX_TEXT_LENGTH.toLong()))
        val emoji = "𠀀".repeat(DocumentCapacity.MAX_EDITOR_LENGTH / 2 + 1)
        assertFalse(DocumentCapacity.fitsEditor(emoji.length.toLong()))
        for (length in listOf(20_000, 100_000, 500_000, 850_000, 1_999_980)) {
            val line = "# 标题\r\n\r\n~~~\r\n正文。\r\n~~~\r\n"
            val original = line.repeat(length / line.length)
            val source = DocumentSource("long.md", DocumentFormat.MARKDOWN, "content://test/md", null, null,
                TextEncoding.UTF16_BE)
            val decoded = DocumentDecoder.decode(encoded(original, source.encoding), source.encoding)
            val split = ArticleSplitter.split(decoded.text, SplitMode.TARGET_LENGTH, 10_000)
            assertNull(DocumentCapacity.oversizedPart(split))
            val document = ArticleDocument.fromSplit(split, source)
            assertEquals(original, document.fullText())
            assertEquals(0, document.index)
            assertEquals(source, document.documentSource)
        }
        val atLimit = "甲".repeat(DocumentCapacity.MAX_EDITOR_LENGTH)
        val uneven = ArticleSplitResult(listOf(atLimit + "乙", "丙"), atLimit.length + 2, false)
        assertEquals(0, DocumentCapacity.oversizedPart(uneven))
    }

    private fun assertIssue(issue: DocumentImportIssue, action: () -> Unit) {
        assertEquals(issue, assertThrows(DocumentImportException::class.java) { action() }.issue)
    }
}
