package me.aireader.app

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.aireader.app.epub.*
import org.junit.Assert.*
import org.junit.Test

class PendingEpubImportTest {
    @Test fun independentlyTogglesParentOwnAndChildrenAndClearsCheckedParent() = scenario {
        val book = TestBook()
        val controller = controller(book)
        controller.open(source)
        controller.awaitReady()
        controller.toggleRow(chapter("first"))
        assertEquals(setOf("first"), controller.awaitConfirmed().selected.keys())
        controller.toggleRow(chapter("leaf"))
        val children = controller.awaitConfirmed()
        assertEquals(setOf("first", "leaf"), children.selected.keys())
        assertEquals(EpubCheck.PARTIAL, children.parentCheck())
        controller.toggleRow(chapter("parent"))
        val whole = controller.awaitConfirmed()
        assertEquals(setOf("parent", "first", "leaf"), whole.selected.keys())
        assertEquals(EpubCheck.ON, whole.parentCheck())
        controller.toggleRow(chapter("first"))
        assertEquals(setOf("parent", "leaf"), controller.awaitConfirmed().selected.keys())
        controller.toggleRow(EpubRowKey.Own("parent"))
        assertEquals(setOf("leaf"), controller.awaitConfirmed().selected.keys())
        controller.toggleRow(chapter("parent"))
        controller.awaitConfirmed()
        controller.toggleRow(chapter("parent"))
        assertTrue(controller.awaitReady().selected.unitIds.isEmpty())
        controller.cancel()
    }

    @Test fun expandsBeforeShowingOnlyCertifiedParentBody() = scenario {
        val controller = controller(TestBook())
        controller.open(source)
        controller.awaitReady()
        controller.toggleExpanded("parent")
        val expanded = controller.awaitReady { it.own["parent"]?.id != null }
        assertTrue(expanded.projection().rows().any { it.key == EpubRowKey.Own("parent") })
        controller.toggleRow(EpubRowKey.Own("parent"))
        assertEquals(setOf("parent"), controller.awaitConfirmed().selected.keys())
        controller.toggleExpanded("parent")
        assertEquals(EpubCheck.PARTIAL, controller.awaitReady().parentCheck())
        controller.cancel()
    }

    @Test fun bulkSelectionSkipsInvalidChildButRetainsTrustedDescendantsAndParentCheck() = scenario {
        val book = TestBook().apply {
            unavailable["first"] = ChapterStatus.UNRELIABLE_BOUNDARY
            unavailable["parent"] = ChapterStatus.PARTIAL
        }
        val controller = controller(book)
        controller.open(source)
        controller.awaitReady()
        controller.toggleRow(chapter("parent"))
        val view = controller.awaitConfirmed()
        assertEquals(setOf("leaf"), view.selected.keys())
        assertEquals(EpubCheck.ON, view.parentCheck())
        assertEquals(EpubSelectionNotice.SOME_UNAVAILABLE, view.notice)
        controller.cancel()
    }

    @Test fun searchForParentSelectsDescendantsButAncestorContextDoesNotBroadenChildMatch() = scenario {
        val controller = controller(TestBook())
        controller.open(source)
        controller.awaitReady()
        controller.setQuery("中文")
        controller.selectAll()
        assertEquals(setOf("leaf"), controller.awaitConfirmed().selected.keys())
        controller.clearSelection()
        controller.setQuery("parent")
        controller.selectAll()
        assertEquals(setOf("parent", "first", "leaf"), controller.awaitConfirmed().selected.keys())
        controller.cancel()
    }

    @Test fun selectedOnlyDoesNotExpandBulkScopeAndAllowsDeselectingHiddenPathItems() = scenario {
        val controller = controller(TestBook())
        controller.open(source)
        controller.awaitReady()
        controller.toggleRow(chapter("leaf"))
        controller.awaitConfirmed()
        controller.toggleOnlySelected()
        controller.selectAll()
        assertEquals(setOf("leaf"), controller.awaitReady().selected.keys())
        controller.toggleRow(chapter("leaf"))
        assertTrue(controller.awaitReady().projection().rows().isEmpty())
        assertTrue(controller.awaitReady().onlySelected)
        controller.cancel()
    }

    @Test fun incompleteSupplementScanCanStillMixVerifiedUnitsAndCountsOnlyOnDemand() = scenario {
        val book = TestBook()
        val controller = controller(book)
        controller.open(source)
        controller.awaitReady()
        assertEquals(0, book.scanCalls)
        controller.toggleRow(chapter("first"))
        controller.awaitConfirmed()
        controller.scanSupplements()
        val scanned = controller.awaitReady { it.supplements is EpubSupplements.Found }
        val supplements = scanned.supplements as EpubSupplements.Found
        assertFalse(supplements.complete)
        assertEquals(1, supplements.entries.size)
        controller.selectSupplements()
        assertEquals(setOf("first", "supplement"), controller.awaitConfirmed().selected.keys())
        controller.setQuery("other")
        controller.toggleOnlySelected()
        assertEquals(1, book.scanCalls)
        assertEquals(64L, (controller.awaitReady().total as EpubTotal.Measured).value.utf16Length)
        controller.cancel()
    }

    @Test fun directoryFallbackUsesValidatedSnapshotAndRejectsOldVersion() = scenario {
        val book = TestBook()
        val controller = controller(book)
        controller.open(source)
        controller.awaitReady()
        controller.toggleRow(chapter("first"))
        val previous = controller.awaitConfirmed()
        book.directorySnapshot = book.directorySnapshot.copy(
            version = EpubDirectoryVersion(previous.version.sessionId, 1), source = EpubDirectory.SPINE)
        controller.setVisible(previous.version, listOf(chapter("first")))
        val fresh = controller.awaitReady { it.version != previous.version }
        assertTrue(fresh.fallback)
        assertTrue(fresh.selected.unitIds.isEmpty())
        controller.toggleRow(chapter("first"))
        val selectable = controller.awaitConfirmed()
        assertTrue(selectable.canConfirm)
        assertEquals(setOf("first"), selectable.selected.keys())
        var transfers = 0
        assertFalse(controller.confirm(previous.selected) { transfers++; true })
        assertEquals(0, transfers)
        assertEquals(0, book.closes.get())
        assertEquals(selectable.selected, controller.awaitReady().selected)
        var accepted: ConfirmedEpubSelection? = null
        try {
            assertTrue(controller.confirm(selectable.selected) { accepted = it; transfers++; true })
            assertEquals(1, transfers)
        } finally {
            accepted?.release()
        }
        assertEquals(1, book.closes.get())
    }

    @Test fun oldSelectionStatisticsCannotOverwriteNewerSelection() = scenario {
        val oldCount = CompletableDeferred<Unit>()
        val finishOld = CompletableDeferred<Unit>()
        val book = TestBook().apply {
            count = { request ->
                if (request.keys() == setOf("first")) {
                    oldCount.complete(Unit)
                    withContext(NonCancellable) { finishOld.await() }
                }
                measured(request, request.unitIds.size * 32L)
            }
        }
        val controller = controller(book)
        try {
            controller.open(source)
            controller.awaitReady()
            controller.toggleRow(chapter("first"))
            oldCount.await()
            assertEquals(EpubTotal.Counting, controller.awaitReady().total)
            controller.toggleRow(chapter("leaf"))
            finishOld.complete(Unit)
            val latest = controller.awaitConfirmed()
            assertEquals(setOf("first", "leaf"), latest.selected.keys())
            assertEquals(latest.selected, (latest.total as EpubTotal.Measured).value.request)
        } finally {
            finishOld.complete(Unit)
            controller.cancel()
        }
    }

    @Test fun clearingWhileParentQueryIsInFlightDiscardsLateUnits() = scenario {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val book = TestBook().apply {
            beforeUnits = { id -> if (id == "parent") {
                started.complete(Unit)
                withContext(NonCancellable) { finish.await() }
            } }
        }
        val controller = controller(book)
        try {
            controller.open(source)
            controller.awaitReady()
            controller.toggleRow(chapter("parent"))
            started.await()
            assertTrue(controller.awaitReady().selecting)
            controller.clearSelection()
            controller.toggleRow(chapter("other"))
            finish.complete(Unit)
            assertEquals(setOf("other"), controller.awaitConfirmed().selected.keys())
        } finally {
            finish.complete(Unit)
            controller.cancel()
        }
    }

    @Test fun quickIndependentChoicesAreResolvedTogetherWithoutPublishingTheCancelledRequest() = scenario {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var firstQuery = true
        val controller = controller(TestBook().apply {
            beforeUnits = { id -> if (id == "first" && firstQuery) {
                firstQuery = false
                started.complete(Unit)
                withContext(NonCancellable) { finish.await() }
            } }
        })
        try {
            controller.open(source)
            controller.awaitReady()
            controller.toggleRow(chapter("first"))
            started.await()
            controller.toggleRow(chapter("other"))
            val pending = controller.awaitReady()
            val plan = checkNotNull(pending.choice)
            val assigned = pending.index.entries.withIndex().filter { plan.affectsChapter(it.index) }
                .mapTo(hashSetOf()) { it.value.node.id }
            assertEquals(setOf("first", "other"), assigned)
            assertTrue(pending.selected.unitIds.isEmpty())
            finish.complete(Unit)
            assertEquals(setOf("first", "other"), controller.awaitConfirmed().selected.keys())
        } finally {
            finish.complete(Unit)
            controller.cancel()
        }
    }

    @Test fun clickingSamePendingChapterCancelsThatIntent() = scenario {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val controller = controller(TestBook().apply {
            beforeUnits = { id -> if (id == "first") {
                started.complete(Unit)
                withContext(NonCancellable) { finish.await() }
            } }
        })
        try {
            controller.open(source)
            controller.awaitReady()
            controller.toggleRow(chapter("first"))
            started.await()
            controller.toggleRow(chapter("first"))
            finish.complete(Unit)
            controller.toggleRow(chapter("other"))
            assertEquals(setOf("other"), controller.awaitConfirmed().selected.keys())
        } finally {
            finish.complete(Unit)
            controller.cancel()
        }
    }

    @Test fun lateUnitQueryFromPreviousDirectoryRevisionCannotEnterNewSnapshot() = scenario {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val book = TestBook()
        val previous = book.directorySnapshot
        book.beforeUnits = {
            val oldSnapshot = book.directorySnapshot
            started.complete(Unit)
            finish.await()
            book.directorySnapshot = oldSnapshot.copy(version = EpubDirectoryVersion(previous.version.sessionId, 1))
        }
        val controller = controller(book)
        try {
            controller.open(source)
            controller.awaitReady()
            controller.toggleRow(chapter("parent"))
            started.await()
            finish.complete(Unit)
            val next = controller.awaitReady { it.version != previous.version }
            assertTrue(next.selected.unitIds.isEmpty())
            assertFalse(next.selecting)
            assertTrue(next.fallback)
        } finally {
            finish.complete(Unit)
            controller.cancel()
        }
    }

    @Test fun cancellingAnOpeningBookClosesAnyLateReturnedSession() = scenario {
        val entered = CompletableDeferred<Unit>()
        val returnBook = CompletableDeferred<Unit>()
        val late = TestBook()
        val controller = PendingEpubImport(this, {
            entered.complete(Unit)
            withContext(NonCancellable) { returnBook.await(); late }
        }, Dispatchers.Unconfined, Dispatchers.Unconfined, 0)
        try {
            controller.open(source)
            entered.await()
            assertTrue(controller.state.value is PendingEpubState.Loading)
            controller.cancel()
            returnBook.complete(Unit)
            late.closed.await()
            assertEquals(PendingEpubState.Idle, controller.state.value)
            assertEquals(1, late.closes.get())
        } finally {
            returnBook.complete(Unit)
            controller.cancel()
        }
    }

    @Test fun replacingAnOpeningBookKeepsOnlyNewSessionAndClosesLateSession() = scenario {
        val entered = CompletableDeferred<Unit>()
        val returnBook = CompletableDeferred<Unit>()
        val first = TestBook()
        val second = TestBook()
        val controller = PendingEpubImport(this, { request ->
            if (request == source) {
                entered.complete(Unit)
                withContext(NonCancellable) { returnBook.await(); first }
            } else second
        }, Dispatchers.Unconfined, Dispatchers.Unconfined, 0)
        try {
            controller.open(source)
            entered.await()
            controller.open(source.copy(uri = "content://book/second"))
            assertEquals(second.directorySnapshot.version, controller.awaitReady().version)
            returnBook.complete(Unit)
            first.closed.await()
            assertEquals(second.directorySnapshot.version, controller.awaitReady().version)
            assertEquals(0, second.closes.get())
        } finally {
            returnBook.complete(Unit)
            controller.cancel()
        }
    }

    @Test fun cancellingSupplementScanCannotRepublishAnOldPanel() = scenario {
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val book = TestBook().apply {
            beforeScan = {
                entered.complete(Unit)
                withContext(NonCancellable) { finish.await(); finished.complete(Unit) }
            }
        }
        val controller = controller(book)
        try {
            controller.open(source)
            controller.awaitReady()
            controller.scanSupplements()
            entered.await()
            controller.cancel()
            finish.complete(Unit)
            finished.await()
            book.closed.await()
            assertEquals(PendingEpubState.Idle, controller.state.value)
        } finally {
            finish.complete(Unit)
            controller.cancel()
        }
    }

    @Test fun currentSelectionPreemptsVisibleBackgroundStatistics() = scenario {
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val controller = controller(TestBook().apply {
            beforeChapterCount = { ids ->
                if (ids == setOf("other")) {
                    entered.complete(Unit)
                    try { CompletableDeferred<Unit>().await() } finally { cancelled.complete(Unit) }
                }
            }
        })
        controller.open(source)
        controller.awaitReady()
        controller.setVisible(controller.awaitReady().version, listOf(chapter("other")))
        entered.await()
        assertTrue(chapter("other") in controller.awaitReady().statisticsInProgress)
        controller.toggleRow(chapter("first"))
        cancelled.await()
        assertEquals(setOf("first"), controller.awaitConfirmed().selected.keys())
        controller.cancel()
    }

    @Test fun confirmTransfersOnceAndCancellingDoesNotCloseTheReceiversSession() = scenario {
        val book = TestBook()
        val controller = controller(book)
        controller.open(source)
        controller.awaitReady()
        controller.toggleRow(chapter("first"))
        val view = controller.awaitConfirmed()
        var received: ConfirmedEpubSelection? = null
        assertTrue(controller.confirm(view.selected) { received = it; true })
        val result = checkNotNull(received)
        try {
            assertEquals(source, result.source)
            assertEquals(view.version, result.version)
            assertEquals(view.selected, result.statistics.request)
            assertFalse(controller.confirm(view.selected) { error("duplicate callback") })
            controller.cancel()
            assertEquals(0, book.closes.get())
        } finally {
            result.release()
            result.release()
        }
        assertEquals(1, book.closes.get())
    }

    @Test fun rejectedMissingOrThrowingReceiversReleaseTheBook() = scenario {
        val outcomes: List<((ConfirmedEpubSelection) -> Boolean)?> =
            listOf(null, { false }, { throw IllegalStateException("rejected") })
        for (receiver in outcomes) {
            val book = TestBook()
            val controller = controller(book)
            controller.open(source)
            controller.awaitReady()
            controller.toggleRow(chapter("first"))
            val view = controller.awaitConfirmed()
            assertFalse(controller.confirm(view.selected, receiver))
            book.closed.await()
            assertEquals(1, book.closes.get())
            assertEquals(PendingEpubState.Idle, controller.state.value)
        }
    }

    @Test fun repeatedLifecycleObservationKeepsOpenBook() = scenario {
        var opens = 0
        val book = TestBook()
        val controller = PendingEpubImport(this, { opens++; book },
            Dispatchers.Unconfined, Dispatchers.Unconfined, 0)
        controller.open(source)
        controller.awaitReady()
        controller.toggleRow(chapter("first"))
        val oldObservation = controller.awaitConfirmed()
        controller.setVisible(oldObservation.version, emptyList())
        val recreatedObservation = controller.awaitReady()
        assertEquals(oldObservation.selected, recreatedObservation.selected)
        assertEquals(1, opens)
        controller.cancel()
        book.closed.await()
        controller.toggleRow(chapter("first"))
        assertEquals(PendingEpubState.Idle, controller.state.value)
    }

    private fun CoroutineScope.controller(book: TestBook) = PendingEpubImport(this, { book },
        Dispatchers.Unconfined, Dispatchers.Unconfined, 0)
}

private val source = EpubImportSource("content://book/1", "test.epub", "application/epub+zip")

internal fun scenario(block: suspend CoroutineScope.() -> Unit) {
    runBlocking { withTimeout(6_000) { block() } }
}

internal suspend fun PendingEpubImport.awaitReady(predicate: (EpubSelectionState) -> Boolean = { true }): EpubSelectionState =
    (state.first { it is PendingEpubState.Ready && predicate(it.selection) } as PendingEpubState.Ready).selection

internal suspend fun PendingEpubImport.awaitConfirmed() = awaitReady { it.canConfirm }

internal fun EpubUnitSelection.keys() = unitIds.mapTo(hashSetOf()) { it.key }
private fun EpubSelectionState.parentCheck() = projection().check(index.entries[index.positions.getValue("parent")])

internal class TestBook(initial: EpubSelectionState = directoryView()) : EpubSelectionBook {
    override var directorySnapshot = initial.index.snapshot
    override val metadata = initial.metadata
    override val warnings = emptyList<EpubWarning>()
    val closes = AtomicInteger()
    val closed = CompletableDeferred<Unit>()
    var onClose: () -> Unit = {}
    val unavailable = mutableMapOf<String, ChapterStatus>()
    var scanCalls = 0
    var validate: suspend () -> EpubDirectorySnapshot = { directorySnapshot }
    var beforeUnits: suspend (String) -> Unit = {}
    var beforeChapterCount: suspend (Set<String>) -> Unit = {}
    var beforeScan: suspend () -> Unit = {}
    var count: suspend (EpubUnitSelection) -> EpubSelection = { measured(it, it.unitIds.size * 32L) }

    override suspend fun validateDirectory() = validate().also { directorySnapshot = it }

    override suspend fun chapterUnits(id: String, includeDescendants: Boolean): List<EpubTextUnit> {
        val snapshot = directorySnapshot
        beforeUnits(id)
        fun EpubChapterNode.units(): List<EpubTextUnit> {
            val own = if (target == null) emptyList() else listOf(unit(this.id, snapshot.version))
            return own + if (includeDescendants) children.flatMap { it.units() } else emptyList()
        }
        val index = EpubDirectoryIndex(snapshot)
        return index.entries[index.positions.getValue(id)].node.units()
    }

    override suspend fun countChapters(ids: Set<String>): List<EpubResolvedChapter> {
        beforeChapterCount(ids)
        return ids.map {
            val unit = unit(it, directorySnapshot.version)
            val length = when (unit.status) {
                ChapterStatus.AVAILABLE -> ChapterLength.Counted(32L)
                ChapterStatus.NO_TEXT -> ChapterLength.Empty
                else -> ChapterLength.Failed(unit.status)
            }
            EpubResolvedChapter(it, it, unit.status, unit.ranges, length = length, version = unit.id.version)
        }
    }

    override suspend fun countSelection(selection: EpubUnitSelection) = count(selection)

    override suspend fun scanSupplements(): EpubSupplementScan {
        scanCalls++
        beforeScan()
        val available = unit("supplement", directorySnapshot.version).copy(chapterId = null)
        val unavailable = unit("unconfirmed", directorySnapshot.version).copy(chapterId = null, status = ChapterStatus.PARTIAL)
        return EpubSupplementScan(directorySnapshot.version, listOf(
            EpubSupplement("Appendix", EpubResourceSlice(0, 0, 20), available),
            EpubSupplement("Unknown", EpubResourceSlice(0, 20, 40), unavailable)
        ), false, emptyList(), setOf(1), emptyList())
    }

    override suspend fun extractSelection(selection: EpubUnitSelection): EpubExtraction =
        error("Phase 5 must not extract text")

    private fun unit(id: String, version: EpubDirectoryVersion): EpubTextUnit =
        EpubTextUnit(EpubTextUnitId(version, id), id, listOf(ChapterRange(BookPosition(0, 0), BookPosition(0, 32))),
            unavailable[id] ?: ChapterStatus.AVAILABLE, emptyList())

    override fun close() {
        closes.incrementAndGet()
        onClose()
        closed.complete(Unit)
    }
}
