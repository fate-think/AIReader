package me.aireader.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import me.aireader.app.epub.*
import org.junit.Assert.*
import org.junit.Test

class EpubChoiceRecoveryTest {
    @Test fun childParentChildKeepsLastRemovalWithEitherProofTiming() = scenario {
        for (firstCompleted in listOf(false, true)) {
            val entered = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Boolean>()
            val book = tree()
            var first = true
            book.beforeUnits = { id ->
                val blocked = if (firstCompleted) id == "P" else id == "C"
                if (blocked && first) {
                    first = false
                    val work = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]!!
                    entered.complete(Unit)
                    withContext(NonCancellable) { finish.await() }
                    cancelled.complete(work.isCancelled)
                }
            }
            val controller = start(book)
            try {
                controller.toggleRow(chapter("C"))
                if (firstCompleted) assertEquals(setOf("C"), controller.awaitConfirmed().selected.keys())
                else entered.await()
                controller.toggleRow(chapter("P"))
                entered.await()
                assertEquals(EpubCheck.ON, controller.awaitReady().check("C"))
                controller.toggleRow(chapter("C"))
                assertEquals(EpubCheck.PARTIAL, controller.awaitReady().check("P"))
                assertFalse(controller.awaitReady().canConfirm)
                finish.complete(Unit)
                assertEquals(!firstCompleted, cancelled.await())
                val chosen = controller.awaitConfirmed()
                assertEquals(setOf("D"), chosen.selected.keys())
                assertEquals(chosen.selected, (chosen.total as EpubTotal.Measured).value.request)
            } finally {
                finish.complete(Unit)
                controller.cancel()
            }
        }
    }

    @Test fun parentChildParentReappliesTheLastParentAddition() = scenario {
        val pause = PausedUnits("P")
        val controller = start(tree().apply { beforeUnits = pause::hold })
        try {
            controller.toggleRow(chapter("P"))
            pause.started.await()
            assertEquals(EpubCheck.ON, controller.awaitReady().check("P"))
            controller.toggleRow(chapter("C"))
            assertEquals(EpubCheck.PARTIAL, controller.awaitReady().check("P"))
            controller.toggleRow(chapter("P"))
            assertEquals(EpubCheck.ON, controller.awaitReady().check("P"))
            pause.finish.complete(Unit)
            assertEquals(setOf("C", "D"), controller.awaitConfirmed().selected.keys())
        } finally { pause.finish.complete(Unit); controller.cancel() }
    }

    @Test fun bulkAndSearchBulkKeepLaterChildRemoval() = scenario {
        for (searching in listOf(false, true)) {
            for (firstCompleted in listOf(false, true)) {
                val pause = PausedUnits(if (firstCompleted) "P" else "C")
                val controller = start(tree().apply { beforeUnits = pause::hold })
                try {
                    controller.toggleRow(chapter("C"))
                    if (firstCompleted) controller.awaitConfirmed() else pause.started.await()
                    if (searching) controller.setQuery("Parent")
                    controller.selectAll()
                    pause.started.await()
                    controller.setQuery("")
                    assertEquals(EpubCheck.ON, controller.awaitReady().check("C"))
                    controller.toggleRow(chapter("C"))
                    pause.finish.complete(Unit)
                    assertEquals(setOf("D"), controller.awaitConfirmed().selected.keys())
                } finally { pause.finish.complete(Unit); controller.cancel() }
            }
        }
    }

    @Test fun pendingWholeParentSupportsChildExclusionAndClearDiscardsIt() = scenario {
        for (clear in listOf(false, true)) {
            val pause = PausedUnits("P")
            val queries = mutableListOf<String>()
            val controller = start(tree(extra = true).apply {
                beforeUnits = { id ->
                    queries.add(id)
                    pause.hold(id)
                }
            })
            try {
                if (clear) controller.toggleRow(chapter("C"))
                controller.toggleRow(chapter("P"))
                pause.started.await()
                controller.toggleRow(chapter("C"))
                if (clear) {
                    controller.clearSelection()
                    val done = controller.awaitReady()
                    assertTrue(done.selected.unitIds.isEmpty())
                    assertNull(done.choice)
                    // A second unrelated choice waits behind the cancelled proof. Its exact result detects a stale commit.
                    controller.toggleRow(chapter("E"))
                }
                pause.finish.complete(Unit)
                val chosen = controller.awaitConfirmed()
                assertEquals(setOf(if (clear) "E" else "D"), chosen.selected.keys())
                if (!clear) {
                    assertEquals(listOf("P"), queries)
                    assertNotNull(chosen.own["C"]?.id)
                }
            } finally { pause.finish.complete(Unit); controller.cancel() }
        }
    }

    @Test fun excludedBranchDoesNotEnterNewProofOrLeafCount() = scenario {
        val pause = PausedUnits("C")
        val queries = mutableListOf<String>()
        val counts = mutableListOf<Set<String>>()
        val controller = start(treeWithExcludedBranch().apply {
            beforeUnits = { id ->
                queries.add(id)
                pause.hold(id)
            }
            beforeChapterCount = { counts.add(it) }
        })
        try {
            controller.toggleRow(chapter("C"))
            pause.started.await()
            controller.toggleRow(chapter("P"))
            assertEquals(EpubCheck.ON, controller.awaitReady().check("A"))
            controller.toggleRow(chapter("A"))
            assertEquals(EpubCheck.OFF, controller.awaitReady().check("A"))
            assertEquals(listOf("C"), queries)
            assertTrue(counts.isEmpty())

            pause.finish.complete(Unit)
            val chosen = controller.awaitConfirmed()
            // No viewport is reported, so every recorded call is selection work.
            assertEquals(listOf("C", "D"), queries)
            assertEquals(listOf(setOf("C"), setOf("D")), counts)
            assertEquals(setOf("C", "D"), chosen.own.keys)
            assertEquals(setOf("C", "D"), chosen.selected.keys())
            val total = (chosen.total as EpubTotal.Measured).value
            assertEquals(chosen.selected, total.request)
            assertEquals(64L, total.utf16Length)
            assertTrue(chosen.canConfirm)
        } finally { pause.finish.complete(Unit); controller.cancel() }
    }

    @Test fun readdingOneExcludedLeafSchedulesItsProofAfterAnIntersectingProof() = scenario {
        val first = PausedUnits("C")
        val second = PausedUnits("D")
        val queries = mutableListOf<String>()
        val counts = mutableListOf<Set<String>>()
        val controller = start(treeWithExcludedBranch().apply {
            beforeUnits = { id ->
                queries.add(id)
                first.hold(id)
                second.hold(id)
            }
            beforeChapterCount = { counts.add(it) }
        })
        try {
            controller.toggleRow(chapter("C"))
            first.started.await()
            controller.toggleRow(chapter("P"))
            controller.toggleRow(chapter("A"))
            first.finish.complete(Unit)
            second.started.await()
            assertEquals(listOf("C", "D"), queries)
            controller.toggleRow(chapter("A2"))
            val pending = controller.awaitReady()
            assertEquals(EpubCheck.ON, pending.check("A2"))
            assertEquals(EpubCheck.OFF, pending.check("A1"))
            assertFalse(pending.canConfirm)

            second.finish.complete(Unit)
            val chosen = controller.awaitConfirmed()
            assertEquals(listOf("C", "D", "A2"), queries)
            assertEquals(listOf(setOf("C"), setOf("D"), setOf("A2")), counts)
            assertEquals(setOf("C", "D", "A2"), chosen.own.keys)
            assertEquals(setOf("C", "D", "A2"), chosen.selected.keys())
        } finally {
            first.finish.complete(Unit)
            second.finish.complete(Unit)
            controller.cancel()
        }
    }

    @Test fun pendingParentKeepsOwnBodyAndChildExclusionsIndependent() = scenario {
        val activeBook = tree(pure = false)
        val controller = start(activeBook)
        controller.toggleExpanded("P")
        val own = controller.awaitReady { it.own["P"]?.id != null }
        assertTrue(own.expanded.contains("P"))
        val pause = PausedUnits("P")
        // Keep the real controller's prior own proof and block only the following subtree query.
        activeBook.beforeUnits = pause::hold
        try {
            controller.toggleRow(chapter("P"))
            pause.started.await()
            controller.toggleRow(EpubRowKey.Own("P"))
            controller.toggleRow(chapter("C"))
            pause.finish.complete(Unit)
            assertEquals(setOf("D"), controller.awaitConfirmed().selected.keys())
        } finally { pause.finish.complete(Unit); controller.cancel() }
    }

    @Test fun supplementOverridesSurviveAnOverlappingBulkAddition() = scenario {
        val pause = PausedUnits("P")
        val controller = start(tree().apply { beforeUnits = pause::hold })
        try {
            controller.scanSupplements()
            val scanned = controller.awaitReady { it.supplements is EpubSupplements.Found }
            val supplement = (scanned.supplements as EpubSupplements.Found).entries.single().id
            controller.toggleRow(EpubRowKey.Supplement(supplement))
            assertEquals(setOf("supplement"), controller.awaitConfirmed().selected.keys())
            controller.selectAll()
            pause.started.await()
            controller.selectSupplements()
            controller.toggleRow(EpubRowKey.Supplement(supplement))
            pause.finish.complete(Unit)
            assertEquals(setOf("C", "D"), controller.awaitConfirmed().selected.keys())
        } finally { pause.finish.complete(Unit); controller.cancel() }
    }

    @Test fun partialParentAddsWhenRemainingBodyIsUnavailableEmptyOrReliable() = scenario {
        data class Case(val pure: Boolean, val parent: ChapterStatus?, val child: ChapterStatus?,
                        val expected: Set<String>)
        val cases = listOf(
            Case(true, null, ChapterStatus.INVALID_TARGET, setOf("C")),
            Case(true, null, ChapterStatus.NO_TEXT, setOf("C")),
            Case(false, ChapterStatus.NO_TEXT, null, setOf("C", "D")),
            Case(true, null, null, setOf("C", "D")),
            Case(false, null, ChapterStatus.UNRELIABLE_BOUNDARY, setOf("P", "C"))
        )
        for (case in cases) {
            val book = tree(case.pure)
            case.parent?.let { book.unavailable["P"] = it }
            case.child?.let { book.unavailable["D"] = it }
            val controller = start(book)
            try {
                controller.toggleRow(chapter("C"))
                controller.awaitConfirmed()
                if (case.parent == ChapterStatus.NO_TEXT) {
                    controller.toggleRow(chapter("D"))
                    controller.awaitConfirmed()
                }
                val before = controller.awaitReady()
                assertEquals(EpubCheck.PARTIAL, before.check("P"))
                controller.toggleRow(chapter("P"))
                val end = controller.awaitConfirmed()
                assertEquals(case.expected, end.selected.keys())
                assertEquals(EpubCheck.ON, end.check("P"))
                assertEquals(case.expected.size * 32L, (end.total as EpubTotal.Measured).value.utf16Length)
            } finally { controller.cancel() }
        }
    }

    @Test fun checkedParentClearsOnlyItsOwnScope() = scenario {
        val controller = start(tree(pure = false, extra = true))
        try {
            controller.selectAll()
            assertEquals(EpubCheck.ON, controller.awaitConfirmed().check("P"))
            controller.toggleRow(chapter("P"))
            assertEquals(setOf("E"), controller.awaitConfirmed().selected.keys())
        } finally { controller.cancel() }
    }

    @Test fun ownOnlyFailureRetriesUntilSuccessWithoutChangingSelectionOrItsTotal() = scenario {
        val book = tree()
        var fail = true
        var attempts = 0
        book.beforeUnits = { id ->
            if (id == "D") {
                attempts++
                if (fail) throw EpubException(EpubError.ACCESS)
            }
        }
        val controller = start(book)
        try {
            controller.toggleRow(chapter("C"))
            controller.awaitConfirmed()
            controller.toggleRow(chapter("D"))
            controller.awaitReady { it.own["D"]?.statistic?.retryable == true }
            controller.toggleRow(chapter("P"))
            val partial = controller.awaitConfirmed()
            assertEquals(setOf("C"), partial.selected.keys())
            assertEquals(EpubCheck.PARTIAL, partial.check("P"))
            assertTrue(partial.own.getValue("D").statistic.readFailed)
            assertNull(partial.statistics[chapter("D")])
            controller.toggleExpanded("P")
            controller.setVisible(partial.version, listOf(chapter("D")))
            controller.awaitReady { "D" in it.retryTargets().own }
            controller.setQuery("C")
            assertTrue(controller.awaitReady().retryTargets().isEmpty)
            controller.setQuery("")
            controller.toggleExpanded("P")
            assertTrue(controller.awaitReady().retryTargets().isEmpty)
            controller.toggleExpanded("P")
            controller.toggleOnlySelected()
            assertTrue(controller.awaitReady().retryTargets().isEmpty)
            controller.toggleOnlySelected()

            val attempted = attempts
            controller.retryVisibleStatistics()
            val failedAgain = controller.awaitReady { !it.retrying && "D" in it.retryTargets().own }
            assertEquals(attempted + 1, attempts)
            assertNull(failedAgain.own.getValue("D").id)
            fail = false
            controller.retryVisibleStatistics()
            val recovered = controller.awaitReady { !it.retrying && it.own["D"]?.id != null }
            assertTrue(recovered.retryTargets().isEmpty)
            assertEquals(EpubCheck.PARTIAL, recovered.check("P"))
            assertEquals(partial.selected, recovered.selected)
            assertSame(partial.total, recovered.total)
            controller.toggleRow(chapter("D"))
            assertEquals(setOf("C", "D"), controller.awaitConfirmed().selected.keys())
        } finally { controller.cancel() }
    }

    @Test fun ordinaryStatisticsRetryAndPermanentFailuresDoNotOfferRetry() = scenario {
        val book = tree(extra = true)
        var fail = true
        book.beforeChapterCount = { ids -> if (fail && "E" in ids) throw EpubException(EpubError.ACCESS) }
        book.unavailable["D"] = ChapterStatus.INVALID_TARGET
        val controller = start(book)
        try {
            val initial = controller.awaitReady()
            controller.setVisible(initial.version, listOf(chapter("E")))
            controller.awaitReady { chapter("E") in it.retryTargets().statistics }
            fail = false
            controller.retryVisibleStatistics()
            val recovered = controller.awaitReady { it.statistics[chapter("E")]?.length is ChapterLength.Counted }
            assertTrue(recovered.retryTargets().isEmpty)
            controller.toggleExpanded("P")
            controller.toggleRow(chapter("P"))
            controller.awaitConfirmed()
            controller.setVisible(initial.version, listOf(chapter("D")))
            assertTrue(controller.awaitReady().retryTargets().isEmpty)
        } finally { controller.cancel() }
    }

    @Test fun failedOwnProofOnVisibleParentRetriesWithoutCreatingAnAutomaticSelection() = scenario {
        val book = tree(pure = false)
        var fail = true
        book.count = { request ->
            if (request.keys() == setOf("P") && fail) throw EpubException(EpubError.ACCESS)
            measured(request, request.unitIds.size * 32L)
        }
        val controller = start(book)
        try {
            val initial = controller.awaitReady()
            controller.setVisible(initial.version, listOf(chapter("P")))
            controller.toggleExpanded("P")
            val failed = controller.awaitReady { "P" in it.retryTargets().own }
            assertNull(failed.own.getValue("P").id)
            fail = false
            controller.retryVisibleStatistics()
            val recovered = controller.awaitReady { it.own["P"]?.id != null }
            assertTrue(recovered.selected.unitIds.isEmpty())
            assertTrue(recovered.projection().rows().any { it.key == EpubRowKey.Own("P") && it.selectable })
        } finally { controller.cancel() }
    }

    @Test fun oldRetryProofCannotPopulateNewRevision() = scenario {
        val book = tree()
        book.beforeUnits = { if (it == "D") throw EpubException(EpubError.ACCESS) }
        val controller = start(book)
        val paused = PausedUnits("D")
        try {
            controller.toggleExpanded("P")
            controller.toggleRow(chapter("D"))
            controller.awaitReady { it.own["D"]?.statistic?.retryable == true }
            controller.toggleRow(chapter("C"))
            val old = controller.awaitConfirmed()
            controller.setVisible(old.version, listOf(chapter("D")))
            controller.awaitReady { "D" in it.retryTargets().own }
            // Fake chapterUnits captures the old version before invoking the latch.
            book.beforeUnits = paused::hold
            controller.retryVisibleStatistics()
            paused.started.await()
            book.directorySnapshot = book.directorySnapshot.copy(
                version = EpubDirectoryVersion(old.version.sessionId, old.version.revision + 1))
            paused.finish.complete(Unit)
            val fresh = controller.awaitReady { it.version != old.version }
            assertTrue(fresh.own.isEmpty() && fresh.selected.unitIds.isEmpty())
            assertFalse(fresh.retrying)
        } finally { paused.finish.complete(Unit); controller.cancel() }
    }

    private fun EpubSelectionState.check(id: String) = projection().check(index.entries[index.positions.getValue(id)])

    private suspend fun CoroutineScope.start(book: TestBook): PendingEpubImport {
        val controller = PendingEpubImport(this, { book }, Dispatchers.Unconfined, Dispatchers.Unconfined, 0)
        controller.open(phase51Source)
        controller.awaitReady()
        return controller
    }

    private fun tree(pure: Boolean = true, extra: Boolean = false): TestBook =
        TestBook(directoryView(listOf(node("P", "Parent", listOf(node("C"), node("D")), group = pure)) +
            if (extra) listOf(node("E")) else emptyList()))

    private fun treeWithExcludedBranch(): TestBook {
        val branch = node("A", children = (1..18).map { node("A$it") }, group = true)
        return TestBook(directoryView(listOf(node("P", children = listOf(node("C"), branch, node("D")), group = true))))
    }
}

internal val phase51Source = EpubImportSource("content://phase51/book", "sample.epub", "application/epub+zip")

internal class PausedUnits(private val id: String) {
    val started = CompletableDeferred<Unit>()
    val finish = CompletableDeferred<Unit>()

    suspend fun hold(actual: String) {
        if (actual == id && started.complete(Unit)) withContext(NonCancellable) { finish.await() }
    }
}
