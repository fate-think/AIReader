package me.aireader.app

import android.content.res.Configuration
import android.net.Uri
import android.graphics.Typeface
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class DocumentImportTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private lateinit var model: ReaderViewModel
    private val fileUri = Uri.parse("content://test.docs/example")
    private val txt = imported("笔记.txt", DocumentFormat.TXT)
    private val markdown = imported("Markdown 读书笔记 —— 长文件名 📝 " + "notes ".repeat(20) + ".md", DocumentFormat.MARKDOWN)
    private val sourceBar get() = ui.onNodeWithTag("articleDocumentSource")
    private val importButton get() = ui.onNodeWithTag("importArticleDocument")

    @Before fun setup() {
        runBlocking { QuickReadSettings(ui.activity.applicationContext).setEnabled(false) }
        model = ui.runOnIdle { ViewModelProvider(ui.activity)[ReaderViewModel::class.java] }
        ui.waitUntil(5000) { model.state.value.loaded }
    }

    @Test fun importsFromEmptyThenConfirmsReplacingOrdinaryAndEditedSegmentedDocuments() {
        sourceBar.assertDoesNotExist()
        importButton.assertIsEnabled()
        assertTrue(importButton.getUnclippedBoundsInRoot().bottom <=
            ui.onNodeWithTag("readerArticle").getUnclippedBoundsInRoot().top)

        select { txt }
        val importedTxt = awaitDocument(txt)
        awaitSuccessNotice()
        sourceBar.performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("笔记.txt").assertIsDisplayed()
        ui.onNodeWithText("TXT").assertIsDisplayed()
        assertEquals(ReadingStatus.Idle, model.state.value.status)
        assertEquals("", model.state.value.result)

        select { markdown }
        awaitConfirmation().let { assertSame(importedTxt, it.expected) }
        assertSame(importedTxt, model.state.value.document)
        ui.onNodeWithText(text(R.string.document_import_replace_body)).assertIsDisplayed()
        ui.onNodeWithText(localized().uiString("取消")).performClick()
        assertSame(importedTxt, model.state.value.document)
        importButton.assertIsEnabled()

        val split = ui.runOnIdle {
            assertTrue(model.confirmSplit(importedTxt, ArticleSplitter.split(importedTxt.current, SplitMode.COUNT, 2)))
            model.setArticle(model.state.value.document.editorKey, "")
            model.state.value.document
        }
        assertTrue(split.parts[1].isNotBlank())
        sourceBar.assertExists()
        assertTrue(model.state.value.document.documentSource!!.edited)
        ui.onNodeWithText(text(R.string.document_import_edited)).performScrollTo().assertIsDisplayed()
        ui.onNodeWithTag("jumpArticlePart").assertExists()
        ui.onAllNodesWithTag("clearArticle").assertCountEquals(1)
        ui.onNodeWithTag("articlePreprocessSettings").assertIsEnabled()

        ui.runOnIdle { model.setMarkdown("# 旧工作区") }
        select { markdown }
        awaitConfirmation()
        ui.onNodeWithText(localized().getString(R.string.document_import_replace_segments, 2)).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.document_import_replace_confirm)).performClick()
        awaitDocument(markdown)
        awaitSuccessNotice()
        assertFalse(model.state.value.document.segmented)
        assertEquals("", model.state.value.result)
        assertEquals(markdown.current,
            ui.onNodeWithTag("readerArticle").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        sourceBar.performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("MD").assertIsDisplayed()
        ui.onNodeWithText(localized().getString(R.string.document_import_encoding, "UTF-8")).assertIsDisplayed()
        ui.onNodeWithTag("clearArticle").performScrollTo().performClick()
        sourceBar.assertDoesNotExist()

        select { markdown }
        val importedMarkdown = awaitDocument(markdown)
        ui.runOnIdle {
            assertTrue(model.confirmSplit(importedMarkdown, ArticleSplitter.split(importedMarkdown.current, SplitMode.COUNT, 2)))
        }
        val clear = ui.onNodeWithTag("clearArticle")
        clear.performScrollTo().performClick()
        ui.onNodeWithText(localized().uiString("取消")).performClick()
        assertEquals(markdown.documentSource, model.state.value.document.documentSource)
        clear.performScrollTo().performClick()
        ui.onNodeWithText(localized().uiString("确认")).performClick()
        sourceBar.assertDoesNotExist()
        assertFalse(model.state.value.document.segmented)

        select { markdown }
        awaitDocument(markdown)
        ui.runOnIdle { assertTrue(model.importClipboardArticle("来自快捷通知")) }
        sourceBar.assertDoesNotExist()
        assertEquals("来自快捷通知", model.state.value.article)
    }

    @Test fun longFileNameLeavesFormatAndEncodingVisibleAtLargeFontSizes() {
        val fontFile = listOf("NotoSerif-Regular.ttf", "Roboto-Regular.ttf", "DroidSansMono.ttf")
            .map { File("/system/fonts", it) }.first { it.isFile }
        val typography = typographyForFont(Typeface.createFromFile(fontFile))
        val dark = mutableStateOf(false)
        ui.runOnUiThread {
            ui.activity.setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.8f)) {
                    MaterialTheme(colorScheme = if (dark.value) darkColorScheme() else lightColorScheme(),
                        typography = typography) {
                        Column(Modifier.width(240.dp)) {
                            ArticleImportHeader(65536, true, DocumentImportState.Idle, {}, {})
                            ArticleDocumentSourceBar(requireNotNull(markdown.documentSource))
                        }
                    }
                }
            }
        }
        for (theme in listOf(false, true)) {
            ui.runOnIdle { dark.value = theme }
            val header = ui.onNodeWithTag("articleImportHeader").getUnclippedBoundsInRoot()
            val bar = sourceBar.getUnclippedBoundsInRoot()
            assertTrue(header.bottom <= bar.top)
            val action = importButton.getUnclippedBoundsInRoot()
            assertTrue(action.left >= header.left && action.right <= header.right)
            val encoding = ui.activity.getString(R.string.document_import_encoding, "UTF-8")
            for (label in listOf("MD", encoding)) {
                val node = ui.onNodeWithText(label).assertIsDisplayed().getUnclippedBoundsInRoot()
                assertTrue(node.left >= bar.left && node.right <= bar.right)
            }
        }
    }

    @Test fun readsThroughContentResolverAndKeepsTextWhenTheSourceIsDeleted() {
        val context = ui.activity.applicationContext
        val directory = File(context.cacheDir, "html_reports").apply { mkdirs() }
        val file = File.createTempFile("import-test-", ".markdown", directory)
        val article = "# 原始文档\r\n\r\n[链接](local.md) 😊  "
        try {
            file.writeText("\uFEFF" + article)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            ui.runOnIdle {
                assertTrue(model.beginDocumentSelection())
                model.completeDocumentSelection(uri)
            }
            ui.waitUntil(5000) { model.state.value.document.documentSource?.uri == uri.toString() }
            assertEquals(article, model.state.value.article)
            assertEquals(file.name, model.state.value.document.documentSource?.displayName)
            assertEquals(DocumentFormat.MARKDOWN, model.state.value.document.documentSource?.format)
            assertTrue(file.delete())
            ui.runOnIdle {
                val current = model.state.value.document
                model.setArticle(current.editorKey, article + "\r\n已编辑")
                val edited = model.state.value.document
                assertTrue(model.confirmSplit(edited, ArticleSplitter.split(edited.current, SplitMode.COUNT, 2)))
            }
            assertEquals(article + "\r\n已编辑", model.state.value.document.fullText())
            assertEquals(uri.toString(), model.state.value.document.documentSource?.uri)
            assertTrue(model.state.value.document.documentSource!!.edited)
        } finally {
            file.delete()
        }
    }

    @Test fun unsupportedOrUnreadableFileDoesNotShowSuccess() {
        select { throw DocumentImportException(DocumentImportIssue.UNSUPPORTED) }
        awaitFailure(DocumentImportIssue.UNSUPPORTED)
        assertEquals("", model.state.value.article)
        sourceBar.assertDoesNotExist()
        ui.onAllNodesWithText(text(R.string.document_import_success)).assertCountEquals(0)
    }

    @Test fun pickerCancelFailuresAndStaleReadsKeepTheLatestArticle() {
        select { txt }
        val importedTxt = awaitDocument(txt)
        ui.runOnIdle {
            assertTrue(model.beginDocumentSelection())
            assertFalse(model.beginDocumentSelection())
            model.completeDocumentSelection(null)
        }
        assertSame(importedTxt, model.state.value.document)

        for (issue in listOf(DocumentImportIssue.READ, DocumentImportIssue.ENCODING,
            DocumentImportIssue.TOO_LARGE, DocumentImportIssue.ACCESS)) {
            select { throw DocumentImportException(issue) }
            awaitFailure(issue)
            assertSame(importedTxt, model.state.value.document)
            sourceBar.assertExists()
            ui.onNodeWithTag("documentImportError").assertExists()
        }

        val oldRead = CompletableDeferred<Unit>()
        val finishOldRead = CompletableDeferred<Unit>()
        select {
            withContext(NonCancellable) {
                oldRead.complete(Unit)
                finishOldRead.await()
                markdown
            }
        }
        try {
            ui.waitUntil(5000) { oldRead.isCompleted }
            importButton.assertIsNotEnabled()
            ui.onNodeWithTag("documentImportLoading").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText(localized().uiString("取消")).performClick()
            importButton.assertIsEnabled()
            assertSame(importedTxt, model.state.value.document)
        } finally {
            finishOldRead.complete(Unit)
        }
        assertSame(importedTxt, model.state.value.document)

        val latestRead = CompletableDeferred<Unit>()
        select { latestRead.await(); markdown }
        val edited = ui.runOnIdle {
            model.setArticle(importedTxt.editorKey, "读取期间修改")
            model.state.value.document
        }
        latestRead.complete(Unit)
        awaitFailure(DocumentImportIssue.CHANGED)
        assertSame(edited, model.state.value.document)

        select { markdown }
        val confirmation = awaitConfirmation()
        val editedAgain = ui.runOnIdle {
            model.setArticle(edited.editorKey, "再次修改")
            val latest = model.state.value.document
            model.confirmDocumentImport(confirmation)
            latest
        }
        awaitFailure(DocumentImportIssue.CHANGED)
        assertSame(editedAgain, model.state.value.document)
        assertEquals(txt.documentSource?.uri, editedAgain.documentSource?.uri)
    }

    @Test fun firstImportOffersManualUtf16AndPreviewsFromOriginalBytes() {
        val content = "ASCII header\r\n\r\n第一段 UTF-16"
        val format = DocumentFormat.TXT
        val originalBytes = content.toByteArray(Charsets.UTF_16LE)
        selectBytes("manual.txt", format, originalBytes)
        ui.waitUntil(5000) { model.state.value.documentImport is DocumentImportState.ChoosingEncoding }
        assertEquals("", model.state.value.article)
        ui.onNodeWithTag("documentEncodingOption-UTF16_BE").performScrollTo().performClick()
        selectEncoding(TextEncoding.UTF16_LE)
        ui.onNodeWithTag("documentEncodingPreview").assertTextContains(content)
        assertEquals("", model.state.value.article)
        ui.onNodeWithTag("applyDocumentEncoding").performClick()
        ui.waitUntil(5000) { model.state.value.document.documentSource?.encoding == TextEncoding.UTF16_LE }
        assertEquals(content, model.state.value.article)
    }

    @Test fun rereadsSameUriAndProtectsEditedAndSplitDocuments() {
        val context = ui.activity.applicationContext
        val directory = File(context.cacheDir, "html_reports").apply { mkdirs() }
        val file = File.createTempFile("encoding-test-", ".txt", directory)
        val initial = "Initial article. Second line."
        val changed = "中文编码变更。\r\n新的正文。"
        try {
            file.writeText(initial)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            ui.runOnIdle {
                assertTrue(model.beginDocumentSelection())
                model.completeDocumentSelection(uri)
            }
            ui.waitUntil(5000) { model.state.value.article == initial }
            val original = model.state.value.document
            file.writeText("Changed on disk but still UTF-8")
            openEncoding()
            selectEncoding(TextEncoding.UTF8)
            ui.onNodeWithTag("applyDocumentEncoding").performClick()
            ui.waitUntil(5000) { !model.state.value.documentImport.busy }
            assertSame(original, model.state.value.document)
            openEncoding()
            selectEncoding(null)
            ui.onNodeWithTag("applyDocumentEncoding").performClick()
            ui.waitUntil(5000) { !model.state.value.documentImport.busy }
            assertSame(original, model.state.value.document)

            val split = ui.runOnIdle {
                assertTrue(model.confirmSplit(original, ArticleSplitter.split(initial, SplitMode.COUNT, 2)))
                val first = model.state.value.document
                model.setArticle(first.editorKey, "")
                model.state.value.document
            }
            file.writeText(changed, java.nio.charset.Charset.forName("GB18030"))
            openEncoding()
            selectEncoding(TextEncoding.GB18030)
            ui.onNodeWithTag("documentEncodingPreview").assertTextContains(changed)
            ui.onNodeWithTag("applyDocumentEncoding").performClick()
            assertSame(split, awaitConfirmation().expected)
            ui.onNodeWithText(localized().uiString("取消")).performClick()
            assertSame(split, model.state.value.document)

            openEncoding()
            selectEncoding(TextEncoding.GBK)
            ui.onNodeWithTag("applyDocumentEncoding").performClick()
            val confirmation = awaitConfirmation()
            ui.onNodeWithText(text(R.string.document_import_replace_confirm)).performClick()
            ui.waitUntil(5000) { model.state.value.document === confirmation.replacement }
            assertEquals(changed, model.state.value.article)
            assertEquals(TextEncoding.GBK, model.state.value.document.documentSource?.encoding)
            assertFalse(model.state.value.document.documentSource!!.edited)
            assertTrue(file.delete())
            openEncoding()
            awaitFailure(DocumentImportIssue.REREAD)
            assertSame(confirmation.replacement, model.state.value.document)
        } finally {
            file.delete()
        }
    }

    @Test fun aLongReportCanOnlyEnterTheEditorInSafeLosslessParts() {
        val original = "原有文章。"
        ui.runOnIdle { model.setArticle(model.state.value.document.editorKey, original) }
        val long = ("# Markdown\r\n\r\n~~~\r\n" + "长正文。".repeat(500) + "\r\n~~~\r\n").repeat(72)
        selectBytes("long.md", DocumentFormat.MARKDOWN, long.toByteArray())
        ui.waitUntil(5000) { model.state.value.documentImport is DocumentImportState.LongDocument }
        ui.onNodeWithTag("importFullDocument").assertDoesNotExist()
        ui.onNodeWithTag("splitImportedDocument").performClick()
        val confirmSplit = ui.onNodeWithTag("confirmArticleSplit")
        ui.waitUntil(10000) { !confirmSplit.fetchSemanticsNode().config.contains(SemanticsProperties.Disabled) }
        assertEquals(original, model.state.value.article)
        confirmSplit.performClick()
        val confirmation = awaitConfirmation()
        assertEquals(original, model.state.value.article)
        ui.onNodeWithText(text(R.string.document_import_replace_confirm)).performClick()
        ui.waitUntil(5000) { model.state.value.document === confirmation.replacement }
        val document = model.state.value.document
        assertTrue(document.segmented)
        assertEquals(0, document.index)
        assertEquals(long, document.fullText())
        assertTrue(document.parts.all { DocumentCapacity.fitsEditor(it.length.toLong()) })
        assertEquals(TextEncoding.UTF8, document.documentSource?.encoding)
        ui.onNodeWithTag("restoreArticle").assertIsNotEnabled()
        ui.onNodeWithText(text(R.string.doc_restore_limit)).assertExists()
        ui.onNodeWithTag("articlePreprocessSettings").assertIsEnabled()
        ui.onAllNodesWithTag("clearArticle").assertCountEquals(1)
        assertEquals(document.current,
            ui.onNodeWithTag("readerArticle").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
    }

    @Test fun mediumDocumentOffersDirectImportOrCancellation() {
        val body = "正文。".repeat(7000)
        selectBytes("medium.txt", DocumentFormat.TXT, body.toByteArray())
        ui.waitUntil(5000) { model.state.value.documentImport is DocumentImportState.LongDocument }
        ui.onNodeWithTag("importFullDocument").assertIsEnabled()
        ui.onNodeWithText(localized().uiString("取消")).performClick()
        assertEquals("", model.state.value.article)

        selectBytes("medium.txt", DocumentFormat.TXT, body.toByteArray())
        ui.waitUntil(5000) { model.state.value.documentImport is DocumentImportState.LongDocument }
        ui.onNodeWithTag("importFullDocument").performClick()
        ui.waitUntil(5000) { model.state.value.article == body }
        assertFalse(model.state.value.document.segmented)
    }

    private fun selectBytes(name: String, format: DocumentFormat, bytes: ByteArray) = ui.runOnIdle {
        assertTrue(model.beginDocumentSelection())
        model.completeDocumentSelection(fileUri) {
            DocumentFile(DocumentSource(name, format, fileUri.toString(), null, bytes.size.toLong()), bytes)
        }
    }

    private fun openEncoding() {
        ui.onNodeWithTag("documentEncoding").performScrollTo().performClick()
    }

    private fun selectEncoding(encoding: TextEncoding?) {
        ui.onNodeWithTag("documentEncodingOption-${encoding?.name ?: "AUTO"}").performScrollTo().performClick()
        ui.waitUntil(5000) {
            !ui.onNodeWithTag("applyDocumentEncoding").fetchSemanticsNode().config.contains(SemanticsProperties.Disabled)
        }
    }

    private fun awaitDocument(expected: ArticleDocument): ArticleDocument {
        ui.waitUntil(5000) {
            val current = model.state.value.document
            current.current == expected.current && current.documentSource?.displayName == expected.documentSource?.displayName &&
                !model.state.value.documentImport.busy
        }
        importButton.assertIsEnabled()
        return model.state.value.document
    }

    private fun awaitSuccessNotice() {
        ui.waitUntil(5000) {
            ui.onAllNodesWithText(text(R.string.document_import_success)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitConfirmation(): DocumentImportState.Confirming {
        ui.waitUntil(5000) { model.state.value.documentImport is DocumentImportState.Confirming }
        return model.state.value.documentImport as DocumentImportState.Confirming
    }

    private fun awaitFailure(issue: DocumentImportIssue) {
        ui.waitUntil(5000) { model.state.value.documentImport == DocumentImportState.Failed(issue) }
        importButton.assertIsEnabled()
    }

    private fun select(read: suspend (Uri) -> ArticleDocument) = ui.runOnIdle {
        assertTrue(model.beginDocumentSelection())
        model.completeDocumentSelection(fileUri) { uri ->
            val document = read(uri)
            DocumentFile(requireNotNull(document.documentSource), document.current.toByteArray())
        }
    }

    private fun imported(name: String, format: DocumentFormat) = ArticleDocument.plain(
        if (format == DocumentFormat.TXT) "甲乙丙丁\r\n戊己庚辛\r\n" else "# 标题\r\n\r\n- 项目\r\n",
        DocumentSource(name, format, fileUri.toString(), "text/plain", null)
    )

    private fun localized(): android.content.Context {
        val config = Configuration(ui.activity.resources.configuration)
        config.setLocale((model.state.value.languageMode ?: LanguageMode.systemFallback(config.locales[0])).locale)
        return ui.activity.createConfigurationContext(config)
    }

    private fun text(id: Int) = localized().getString(id)
}
