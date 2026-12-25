package me.aireader.app

import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import me.aireader.app.epub.AndroidEpubSource
import me.aireader.app.epub.EpubExtraction
import me.aireader.app.epub.EpubUnitSelection
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class EpubDocumentImportDeviceTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private lateinit var model: ReaderViewModel
    private val short = "First chapter 😀."
    private val medium = "A medium chapter. ".repeat(1500).trimEnd()
    private val long = "A longer chapter. ".repeat(5000).trimEnd()

    @Before fun setup() {
        runBlocking { QuickReadSettings(ui.activity.applicationContext).setEnabled(false) }
        model = ui.runOnIdle { ViewModelProvider(ui.activity)[ReaderViewModel::class.java] }
    }

    @Test fun realImportAndReselectionSurviveRecreationAndReplacingEditedTextIsReversibleUntilConfirm() {
        val before = copies()
        withBook(short, medium) { file, uri ->
            open(uri)
            choose(0)
            ui.onNodeWithTag("confirmEpubSelection").assertIsEnabled().performClick()
            ui.waitUntil(10_000) { model.state.value.article == short }
            val original = model.state.value.document
            assertEquals(DocumentFormat.EPUB, original.documentSource?.format)
            assertTrue(original.documentSource!!.epubAvailable)
            ui.onNodeWithTag("documentEncoding").assertDoesNotExist()
            val copy = (copies() - before).single()
            assertTrue(file.delete())

            ui.runOnIdle { model.setArticle(original.editorKey, "") }
            val edited = model.state.value.document
            assertTrue(edited.documentSource!!.edited)
            assertTrue(copy.isFile)
            ui.onNodeWithTag("reselectEpubChapters").performScrollTo().performClick()
            val restored = awaitReady { it.matchesCommitted }
            ui.onNodeWithTag("confirmEpubSelection").assertIsNotEnabled()
            ui.activityRule.scenario.recreate()
            assertSame(model, ui.runOnIdle { ViewModelProvider(ui.activity)[ReaderViewModel::class.java] })
            assertSame(edited, model.state.value.document)
            assertEquals(restored.selected, awaitReady { it.matchesCommitted }.selected)

            choose(0)
            val changed = choose(1)
            confirm(changed)
            val replacement = awaitReplacement()
            assertSame(edited, model.state.value.document)
            assertEquals(medium, replacement.replacement.current)
            assertFalse(replacement.replacement.segmented)
            ui.runOnIdle { model.dismissDocumentReplacement(replacement) }
            val pending = awaitReady { it.canConfirm }
            assertEquals(changed.selected, pending.selected)
            ui.runOnIdle { model.cancelDocumentImport() }
            assertSame(edited, model.state.value.document)

            ui.runOnIdle { model.beginEpubReselection(edited) }
            assertEquals(restored.selected, awaitReady { it.matchesCommitted }.selected)
            choose(0)
            confirm(choose(1))
            val accepted = awaitReplacement()
            ui.runOnIdle {
                model.confirmDocumentImport(accepted)
                model.confirmDocumentImport(accepted)
            }
            assertEquals(medium, model.state.value.article)
            assertFalse(model.state.value.document.documentSource!!.edited)
            assertEquals(restored.version, model.state.value.document.documentSource!!.epubVersion)
            assertTrue(copy.isFile)
            ui.runOnIdle { assertTrue(model.importClipboardArticle("Clipboard replacement")) }
            ui.waitUntil(10_000) { !copy.exists() }
            assertNull(model.state.value.document.documentSource)
        }
    }

    @Test fun mandatorySplitReturnsToTheSameSelectionAndValidatesWholeTextBeforeReplacingTheWorkspace() {
        withBook(long, short) { _, uri ->
            val original = ui.runOnIdle {
                val draft = model.state.value.document
                model.setArticle(draft.editorKey, "Existing first part.\n\nExisting second part.")
                val edited = model.state.value.document
                assertTrue(model.confirmSplit(edited, ArticleSplitter.split(edited.current, SplitMode.COUNT, 2)))
                model.selectPart(model.state.value.document, 1)
                model.setMarkdown("# Existing Markdown")
                model.state.value.document
            }
            open(uri)
            val selected = choose(0)
            val searched = ui.runOnIdle {
                model.epubImport.setQuery("First")
                model.epubImport.toggleOnlySelected()
                ready()
            }
            confirm(searched)
            val split = awaitSplit()
            assertSame(original, model.state.value.document)
            assertEquals("# Existing Markdown", model.state.value.result)
            ui.onNodeWithTag("importFullDocument").assertDoesNotExist()
            ui.runOnIdle { model.dismissImportedSplit(split) }
            val returned = awaitReady { it.canConfirm }
            assertEquals(selected.selected, returned.selected)
            assertEquals("First", returned.query)
            assertTrue(returned.onlySelected)
            assertSame(original.editorKey, model.state.value.document.editorKey)

            confirm(returned)
            val next = awaitSplit()
            val actualText = next.prepared.text
            val confirmSplit = ui.onNodeWithTag("confirmArticleSplit")
            ui.waitUntil(10_000) { next.settings?.preview != null }
            confirmSplit.performClick()
            val firstAuthorization = awaitReplacement()
            val preview = next.settings!!.preview
            ui.runOnIdle { model.dismissDocumentReplacement(firstAuthorization) }
            assertSame(preview, awaitSplit().settings!!.preview)
            confirmSplit.performClick()
            val stale = awaitReplacement()
            ui.runOnIdle {
                model.setMarkdown("# Changed after confirmation showed")
                model.confirmDocumentImport(stale)
            }
            assertSame(original, model.state.value.document)
            assertEquals("# Changed after confirmation showed", model.state.value.result)
            assertEquals(DocumentImportState.Failed(DocumentImportIssue.CHANGED), model.state.value.documentImport)

            open(uri)
            confirm(choose(0))
            awaitSplit().let { ui.waitUntil(10_000) { it.settings?.preview != null } }
            confirmSplit.performClick()
            val fresh = awaitReplacement()
            ui.runOnIdle { model.confirmDocumentImport(fresh) }
            val document = model.state.value.document
            assertEquals(0, document.index)
            assertEquals(actualText, document.fullText())
            assertTrue(document.parts.all { it.length <= DocumentCapacity.MAX_EDITOR_LENGTH })
            assertEquals("", model.state.value.result)
            ui.onNodeWithTag("restoreArticle").assertIsNotEnabled()
            assertSame(document, model.state.value.document)
        }
    }

    @Test fun aFailedIncomingBookKeepsTheOldCopyAndImportingTheSameUriCreatesANewSession() {
        val before = copies()
        withBook(short, medium) { file, uri ->
            open(uri)
            confirm(choose(0))
            ui.waitUntil(10_000) { model.state.value.article == short }
            val first = model.state.value.document
            val oldCopy = (copies() - before).single()
            file.writeText("Invalid EPUB")
            open(uri)
            ui.waitUntil(10_000) { model.epubImport.state.value is PendingEpubState.Failed }
            ui.runOnIdle { model.cancelDocumentImport() }
            assertSame(first, model.state.value.document)
            assertTrue(oldCopy.isFile)

            writeEpub(file, "Changed external file.", medium)
            open(uri)
            val changed = choose(0)
            assertNotEquals(first.documentSource!!.epubVersion?.sessionId, changed.version.sessionId)
            confirm(changed)
            val confirmation = awaitReplacement()
            assertTrue(oldCopy.isFile)
            ui.runOnIdle { model.confirmDocumentImport(confirmation) }
            assertEquals("Changed external file.", model.state.value.article)
            ui.waitUntil(10_000) { !oldCopy.exists() }
            val newCopy = (copies() - before).single()
            ui.runOnIdle { model.clearArticle(model.state.value.document) }
            ui.waitUntil(10_000) { !newCopy.exists() }
            assertNull(model.state.value.document.documentSource)
        }
    }

    @Test fun anExpiredSourceLeavesTheArticleAndDisablesReselection() {
        withBook(short, medium) { _, uri ->
            open(uri)
            confirm(choose(0))
            ui.waitUntil(10_000) { model.state.value.article == short }
            val original = model.state.value.document
            ui.runOnIdle { model.beginEpubReselection(original) }
            awaitReady { it.matchesCommitted }
            val session = (model.state.value.documentImport as DocumentImportState.EpubPending).transaction.session!!
            assertFalse(ui.runOnIdle {
                val pending = model.state.value.documentImport as DocumentImportState.EpubPending
                model.confirmEpubSelection(pending, ready().selected)
            })
            choose(0)
            val changed = choose(1)
            runBlocking { session.release() }
            ui.runOnIdle {
                val pending = model.state.value.documentImport as? DocumentImportState.EpubPending
                if (pending != null) assertFalse(model.confirmEpubSelection(pending, changed.selected))
            }
            ui.waitUntil(10_000) { model.state.value.document.documentSource?.epubAvailable == false }
            assertEquals(short, model.state.value.article)
            assertSame(original.editorKey, model.state.value.document.editorKey)
            ui.onNodeWithTag("reselectEpubChapters").performScrollTo().assertIsNotEnabled()
        }
    }

    @Test fun destroyingTheViewModelClosesBothTheCommittedBookAndTheIncomingBook() {
        val before = copies()
        val store = ViewModelStore()
        val application = ui.activity.application
        val reader = ui.runOnIdle {
            ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory.getInstance(application))[ReaderViewModel::class.java]
        }
        model = reader
        try {
            withBook(short, medium) { _, uri ->
                open(uri)
                confirm(choose(0))
                ui.waitUntil(10_000) { model.state.value.article == short }
                open(uri)
                awaitReady()
                val owned = copies() - before
                assertEquals(2, owned.size)
                ui.runOnIdle { store.clear() }
                ui.waitUntil(10_000) { owned.none { it.exists() } }
            }
        } finally {
            ui.runOnIdle { store.clear() }
        }
    }

    @Test fun cancelledExtractionCannotSubmitOrReplaceTheResultOfTheSameSelectionRetried() {
        val application = ui.activity.application
        val store = ViewModelStore()
        val source = AndroidEpubSource(application)
        val entered = List(2) { CompletableDeferred<Unit>() }
        val finish = List(2) { CompletableDeferred<Unit>() }
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val reader = ui.runOnIdle {
            val factory = object : ViewModelProvider.Factory {
                override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                    val reader = ReaderViewModel(application) { request ->
                        val book = SelectionBook(source.open(Uri.parse(request.uri)))
                        object : EpubSelectionBook by book {
                            override suspend fun extractSelection(selection: EpubUnitSelection): EpubExtraction {
                                val result = book.extractSelection(selection)
                                val attempt = calls.getAndIncrement()
                                withContext(NonCancellable) {
                                    entered[attempt].complete(Unit)
                                    finish[attempt].await()
                                }
                                return result
                            }
                        }
                    }
                    return checkNotNull(modelClass.cast(reader))
                }
            }
            ViewModelProvider(store, factory)[ReaderViewModel::class.java]
        }
        model = reader
        try {
            withBook(short, medium) { _, uri ->
                val original = model.state.value.document
                open(uri)
                val selected = choose(0)
                confirm(selected)
                ui.waitUntil(10_000) { entered[0].isCompleted }
                val old = model.state.value.documentImport as DocumentImportState.EpubExtracting
                ui.runOnIdle { model.cancelEpubExtraction(old) }
                assertTrue((model.state.value.documentImport as DocumentImportState.EpubExtracting).cancelling)
                assertEquals(PendingEpubState.Idle, model.epubImport.state.value)
                assertSame(original, model.state.value.document)
                finish[0].complete(Unit)
                val returned = awaitReady { it.canConfirm }
                assertEquals(selected.selected, returned.selected)
                assertSame(original, model.state.value.document)
                confirm(returned)
                ui.waitUntil(10_000) { entered[1].isCompleted }
                ui.runOnIdle { model.cancelEpubExtraction(old) }
                assertFalse((model.state.value.documentImport as DocumentImportState.EpubExtracting).cancelling)
                assertSame(original, model.state.value.document)
                finish[1].complete(Unit)
                ui.waitUntil(10_000) { model.state.value.article == short }
                assertEquals(2, calls.get())
            }
        } finally {
            finish.forEach { it.complete(Unit) }
            ui.runOnIdle { store.clear() }
        }
    }

    private fun open(uri: Uri) = ui.runOnIdle {
        assertTrue(model.beginDocumentSelection())
        model.completeDocumentSelection(uri)
    }

    private fun ready(): EpubSelectionState = (model.epubImport.state.value as PendingEpubState.Ready).selection

    private fun awaitReady(predicate: (EpubSelectionState) -> Boolean = { true }): EpubSelectionState {
        ui.waitUntil(10_000) {
            (model.epubImport.state.value as? PendingEpubState.Ready)?.selection?.let(predicate) == true
        }
        return ready()
    }

    private fun choose(index: Int): EpubSelectionState {
        val previous = awaitReady()
        ui.runOnIdle {
            val id = previous.index.snapshot.chapters[index].id
            model.epubImport.toggleRow(EpubRowKey.Chapter(id))
        }
        return awaitReady { !it.selecting && it.selected != previous.selected &&
            (it.total is EpubTotal.Measured || it.total == EpubTotal.Empty) }
    }

    private fun confirm(state: EpubSelectionState) = ui.runOnIdle {
        assertTrue(model.confirmEpubSelection(model.state.value.documentImport as DocumentImportState.EpubPending, state.selected))
    }

    private fun awaitSplit(): DocumentImportState.LongDocument {
        ui.waitUntil(10_000) { (model.state.value.documentImport as? DocumentImportState.LongDocument)?.validating == false }
        return model.state.value.documentImport as DocumentImportState.LongDocument
    }

    private fun awaitReplacement(): DocumentImportState.Confirming {
        ui.waitUntil(10_000) { model.state.value.documentImport is DocumentImportState.Confirming }
        return model.state.value.documentImport as DocumentImportState.Confirming
    }

    private fun copies() = File(ui.activity.applicationContext.cacheDir, "epub").listFiles().orEmpty().toSet()

    private fun withBook(first: String, second: String, action: (File, Uri) -> Unit) {
        val context = ui.activity.applicationContext
        val directory = File(context.cacheDir, "html_reports").apply { mkdirs() }
        val file = File.createTempFile("epub-import-test-", ".epub", directory)
        try {
            writeEpub(file, first, second)
            action(file, FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file))
        } finally {
            file.delete()
        }
    }

    private fun writeEpub(file: File, first: String, second: String) {
        val entries = linkedMapOf(
            "mimetype" to "application/epub+zip",
            "META-INF/container.xml" to """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                <rootfiles><rootfile full-path="book.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>""",
            "book.opf" to """<package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                <manifest><item id="nav" href="nav.xhtml" properties="nav" media-type="application/xhtml+xml"/>
                <item id="one" href="first.xhtml" media-type="application/xhtml+xml"/>
                <item id="two" href="second.xhtml" media-type="application/xhtml+xml"/></manifest>
                <spine><itemref idref="one"/><itemref idref="two"/></spine></package>""",
            "nav.xhtml" to """<html xmlns:epub="http://www.idpf.org/2007/ops"><body><nav epub:type="toc">
                <ol><li><a href="first.xhtml">First</a></li><li><a href="second.xhtml">Second</a></li></ol></nav></body></html>""",
            "first.xhtml" to "<html><body><p>$first</p></body></html>",
            "second.xhtml" to "<html><body><p>$second</p></body></html>"
        )
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((path, content) in entries) {
                val bytes = content.toByteArray()
                zip.putNextEntry(ZipEntry(path).apply {
                    method = ZipEntry.STORED
                    size = bytes.size.toLong()
                    crc = CRC32().apply { update(bytes) }.value
                })
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }
}
