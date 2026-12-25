package me.aireader.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import me.aireader.app.epub.EpubCompleteness
import me.aireader.app.epub.EpubError
import me.aireader.app.epub.EpubException
import me.aireader.app.epub.EpubExtraction
import me.aireader.app.epub.EpubTextLength
import me.aireader.app.epub.EpubUnitSelection
import org.junit.Assert.*
import org.junit.Test

class EpubDocumentImportTest {
    private val request = directoryView().select("first").selected
    private val source = EpubImportSource("content://books/import", "test.epub", "application/epub+zip")

    @Test fun validatesActualUtf16CapacityAtEveryBoundary() {
        for (size in listOf(20_000, 20_001, 65_536, 65_537, 2_000_000)) {
            val text = "😀".repeat(size / 2) + if (size % 2 == 0) "" else "文"
            val stats = measured(request, size.toLong())
            assertSame(text, verifiedEpubText(stats, EpubExtraction(stats, text)))
            assertEquals(size <= 65_536, stats.canUseSingleEditor)
            assertEquals(size > 20_000 && size <= 65_536, stats.capacityHint() == EpubCapacityHint.SUGGEST_SPLIT)
        }
        val large = measured(request, 2_000_001)
        reject(DocumentImportIssue.EPUB_TOO_LARGE) {
            verifiedEpubText(measured(request, 2_000_000), EpubExtraction(large, null))
        }
    }

    @Test fun rejectsEmptyIncompleteAndUnverifiedExtraction() {
        val stats = measured(request, 4)
        reject(DocumentImportIssue.EPUB_EMPTY) {
            verifiedEpubText(stats, EpubExtraction(measured(request, 0, EpubCompleteness.NO_TEXT), null))
        }
        reject(DocumentImportIssue.EPUB_INCOMPLETE) {
            verifiedEpubText(stats, EpubExtraction(measured(request, 4, EpubCompleteness.PARTIAL), "测试😀"))
        }
        for (actual in listOf(
            EpubExtraction(stats, "短"),
            EpubExtraction(measured(request, 3), "abc"),
            EpubExtraction(stats.copy(length = EpubTextLength(4, 3)), "测试😀"),
            EpubExtraction(stats.copy(request = EpubUnitSelection(request.version, emptySet())), "测试😀"),
            EpubExtraction(stats.copy(version = directoryView().version), "测试😀")
        )) {
            reject(DocumentImportIssue.EPUB_MISMATCH) { verifiedEpubText(stats, actual) }
        }
    }

    @Test fun finalSplitMustRespectCapacityAndReconstructEveryUtf16UnitInOrder() {
        val original = "唯一开头。\n\n" + ("第一段。\n\n第二段😀\r\n").repeat(6000)
        val split = ArticleSplitter.split(original, SplitMode.TARGET_LENGTH, 10_000)
        assertTrue(split.matchesImportedText(original) {})
        assertEquals(0, ArticleDocument.fromSplit(split, null).index)
        assertFalse(ArticleSplitResult(split.parts.reversed(), original.length, false).matchesImportedText(original) {})
        assertFalse(ArticleSplitResult(listOf(original.take(65_537), original.drop(65_537)),
            original.length, false).matchesImportedText(original) {})
        assertFalse(ArticleSplitResult(listOf(original), original.length, false).matchesImportedText(original) {})
    }

    @Test fun confirmedExtractionWaitsForCancelledBrowseWorkAndCloseWaitsForExtraction() = scenario {
        val browseStarted = CompletableDeferred<Unit>()
        val browseDone = CompletableDeferred<Unit>()
        val extractStarted = CompletableDeferred<Unit>()
        val extractDone = CompletableDeferred<Unit>()
        val actual = TestBook().apply {
            beforeChapterCount = {
                if (it == setOf("other")) {
                    browseStarted.complete(Unit)
                    withContext(NonCancellable) { browseDone.await() }
                }
            }
        }
        val book = object : EpubSelectionBook by actual {
            override suspend fun extractSelection(selection: EpubUnitSelection): EpubExtraction {
                extractStarted.complete(Unit)
                withContext(NonCancellable) { extractDone.await() }
                return EpubExtraction(measured(selection, 32), "文".repeat(32))
            }
        }
        val controller = PendingEpubImport(this, { book }, Dispatchers.Unconfined, Dispatchers.Unconfined, 0)
        var confirmed: ConfirmedEpubSelection? = null
        try {
            controller.open(source)
            controller.awaitReady()
            controller.toggleRow(chapter("first"))
            val view = controller.awaitConfirmed()
            controller.setVisible(view.version, listOf(chapter("other")))
            browseStarted.await()
            assertTrue(controller.confirm(view.selected) { confirmed = it; true })
            val result = checkNotNull(confirmed)
            val extraction = async(start = CoroutineStart.UNDISPATCHED) {
                try { result.extract(); null } catch (error: EpubException) { error.code }
            }
            assertFalse(extractStarted.isCompleted)
            browseDone.complete(Unit)
            extractStarted.await()
            val close = async(start = CoroutineStart.UNDISPATCHED) { result.release() }
            assertEquals(0, actual.closes.get())
            extractDone.complete(Unit)
            assertEquals(EpubError.CLOSED, extraction.await())
            close.await()
            assertEquals(1, actual.closes.get())
        } finally {
            browseDone.complete(Unit)
            extractDone.complete(Unit)
            controller.cancel()
            confirmed?.release()
        }
    }

    @Test fun rejectedBorrowAndStaleDirectoryDoNotCloseTheFormalOwnerOrRestoreOldUnits() = scenario {
        val book = TestBook()
        val controller = PendingEpubImport(this, { book }, Dispatchers.Unconfined, Dispatchers.Unconfined, 0)
        var owner: ConfirmedEpubSelection? = null
        try {
            controller.open(source)
            controller.awaitReady()
            controller.toggleRow(chapter("first"))
            val initial = controller.awaitConfirmed()
            assertTrue(controller.confirm(initial.selected) { owner = it; true })
            val result = checkNotNull(owner)
            val committed = result.snapshot.forReselection()

            controller.resume(source, result.session, committed)
            controller.awaitReady { it.matchesCommitted }
            controller.toggleRow(chapter("other"))
            val changed = controller.awaitConfirmed()
            assertFalse(controller.confirm(changed.selected) {
                assertFalse(it.takeOwnership())
                throw IllegalStateException("Receiver rejected the selection")
            })
            assertEquals(0, book.closes.get())
            assertEquals(PendingEpubState.Idle, controller.state.value)

            controller.resume(source, result.session, committed)
            val restored = controller.awaitReady { it.matchesCommitted }
            assertEquals(initial.selected, restored.selected)
            book.directorySnapshot = book.directorySnapshot.copy(version = restored.version.copy(revision = 1))
            assertFalse(controller.confirm(restored.selected) { error("Old selection must not be transferred") })
            val failed = controller.state.first { it is PendingEpubState.Failed } as PendingEpubState.Failed
            assertEquals(EpubError.STALE_SELECTION, failed.issue)
            assertEquals(0, book.closes.get())
            result.release()
            assertEquals(1, book.closes.get())
        } finally {
            controller.cancel()
            owner?.release()
        }
    }

    private fun reject(issue: DocumentImportIssue, action: () -> Unit) {
        try {
            action()
            fail("Expected $issue")
        } catch (error: DocumentImportException) {
            assertEquals(issue, error.issue)
        }
    }
}
