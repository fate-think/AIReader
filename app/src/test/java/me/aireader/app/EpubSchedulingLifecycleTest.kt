package me.aireader.app

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import me.aireader.app.epub.*
import org.junit.Assert.*
import org.junit.Test

class EpubSchedulingLifecycleTest {
    @Test fun debounceReservesSlotBeforeScanCanRestartAndLatestCountRunsFirst() = scenario {
        val book = TestBook()
        val debounce = ManualDebounce()
        val controller = readyBook(book, debounce)
        val initial = prime(controller, debounce)
        val events = mutableListOf<String>()
        val scanStarted = CompletableDeferred<Unit>()
        val scanCancelled = CompletableDeferred<Unit>()
        val scanResumed = CompletableDeferred<Unit>()
        val countStarted = CompletableDeferred<EpubUnitSelection>()
        val finishCount = CompletableDeferred<Unit>()
        val scans = book.scanCalls
        book.beforeScan = {
            if (book.scanCalls == scans + 1) {
                events.add("scan")
                scanStarted.complete(Unit)
                try { awaitCancellation() } finally {
                    events.add("scan cancelled")
                    scanCancelled.complete(Unit)
                }
            } else {
                events.add("scan resumed")
                scanResumed.complete(Unit)
            }
        }
        book.count = { request ->
            events.add("count")
            countStarted.complete(request)
            finishCount.await()
            measured(request, 32)
        }
        try {
            controller.scanSupplements()
            scanStarted.await()
            controller.toggleRow(chapter("first"))
            val discarded = debounce.next()
            scanCancelled.await()
            yield()
            assertEquals(listOf("scan", "scan cancelled"), events)
            assertFalse(countStarted.isCompleted)

            // The second click restores the same IDs as the most recent completed count, but the
            // intermediate selection invalidated that visible result. Only the latest wait may run.
            controller.toggleRow(chapter("first"))
            val latest = debounce.next()
            discarded.complete(Unit)
            yield()
            assertEquals(scans + 1, book.scanCalls)
            assertFalse(countStarted.isCompleted)
            latest.complete(Unit)
            assertEquals(initial.selected, countStarted.await())
            assertEquals(listOf("scan", "scan cancelled", "count"), events)
            finishCount.complete(Unit)
            scanResumed.await()
            assertEquals(listOf("scan", "scan cancelled", "count", "scan resumed"), events)
            assertEquals(scans + 2, book.scanCalls)
        } finally { finishCount.complete(Unit); controller.cancel() }
    }

    @Test fun browsingResumesOnlyAfterLatestCountEvenWhenCountFails() = scenario {
        val book = TestBook()
        val debounce = ManualDebounce()
        val controller = readyBook(book, debounce)
        val initial = prime(controller, debounce)
        val events = mutableListOf<String>()
        val browseStarted = CompletableDeferred<Unit>()
        val browseCancelled = CompletableDeferred<Unit>()
        val browseResumed = CompletableDeferred<Unit>()
        val countStarted = CompletableDeferred<Unit>()
        val finishCount = CompletableDeferred<Unit>()
        var attempts = 0
        book.beforeChapterCount = { ids ->
            if (ids == setOf("other")) {
                attempts++
                if (attempts == 1) {
                    events.add("browse")
                    browseStarted.complete(Unit)
                    try { awaitCancellation() } finally {
                        events.add("browse cancelled")
                        browseCancelled.complete(Unit)
                    }
                } else {
                    events.add("browse resumed")
                    browseResumed.complete(Unit)
                }
            }
        }
        book.count = {
            events.add("count")
            countStarted.complete(Unit)
            finishCount.await()
            throw EpubException(EpubError.ACCESS)
        }
        try {
            controller.setVisible(initial.version, listOf(chapter("other")))
            browseStarted.await()
            controller.toggleRow(chapter("first"))
            val wait = debounce.next()
            browseCancelled.await()
            yield()
            assertEquals(1, attempts)
            wait.complete(Unit)
            countStarted.await()
            assertEquals(1, attempts)
            finishCount.complete(Unit)
            browseResumed.await()
            val failed = controller.awaitReady { it.total == EpubTotal.Failed && chapter("other") in it.statistics }
            assertEquals(setOf("parent", "leaf"), failed.selected.keys())
            assertFalse(failed.canConfirm)
            assertEquals(listOf("browse", "browse cancelled", "count", "browse resumed"), events)
        } finally { finishCount.complete(Unit); controller.cancel() }
    }

    @Test fun clearingChoiceReleasesReservationWithoutExecutingOldCount() = scenario {
        val book = TestBook()
        val debounce = ManualDebounce()
        val controller = readyBook(book, debounce)
        prime(controller, debounce)
        var counts = 0
        book.count = { counts++; measured(it, 32) }
        try {
            controller.toggleRow(chapter("first"))
            val waiting = debounce.next()
            controller.scanSupplements()
            yield()
            assertEquals(0, book.scanCalls)
            controller.clearSelection()
            controller.awaitReady { it.supplements is EpubSupplements.Found }
            waiting.complete(Unit)
            yield()
            assertEquals(0, counts)
            assertEquals(EpubTotal.Empty, controller.awaitReady().total)
            assertTrue(controller.awaitReady().selected.unitIds.isEmpty())
        } finally { controller.cancel() }
    }

    @Test fun revisionChangeOrBookReplacementReleasesOldDebounceAndLetsNewSessionCount() = scenario {
        for (replace in listOf(false, true)) {
            val oldBook = TestBook()
            val newBook = TestBook()
            val debounce = ManualDebounce()
            val controller = PendingEpubImport(this, { source ->
                if (source == phase51Source) oldBook else newBook
            }, Dispatchers.Unconfined, Dispatchers.Unconfined, waitForDebounce = debounce::hold)
            try {
                controller.open(phase51Source)
                controller.awaitReady()
                val old = prime(controller, debounce)
                controller.toggleRow(chapter("first"))
                val obsolete = debounce.next()
                if (replace) {
                    controller.open(phase51Source.copy(uri = "content://phase51/replacement"))
                } else {
                    oldBook.directorySnapshot = oldBook.directorySnapshot.copy(version =
                        EpubDirectoryVersion(old.version.sessionId, old.version.revision + 1))
                    controller.setVisible(old.version, listOf(chapter("other")))
                }
                val fresh = controller.awaitReady { it.version != old.version }
                obsolete.complete(Unit)
                assertTrue(fresh.selected.unitIds.isEmpty())
                controller.toggleRow(chapter("first"))
                debounce.next().complete(Unit)
                val chosen = controller.awaitConfirmed()
                assertEquals(setOf("first"), chosen.selected.keys())
                assertEquals(fresh.version, chosen.selected.version)
                assertEquals(fresh.version, (chosen.total as EpubTotal.Measured).value.version)
            } finally { controller.cancel() }
        }
    }

    @Test fun equivalentCompletedCountIsReusedWithoutBlockingScan() = scenario {
        val book = TestBook()
        val debounce = ManualDebounce()
        val controller = readyBook(book, debounce)
        val initial = prime(controller, debounce)
        try {
            val calls = debounce.calls
            controller.selectAll()
            // Prime selects Parent. The first full-book action also proves and selects Other.
            val enlarged = debounce.next()
            enlarged.complete(Unit)
            val ready = controller.awaitConfirmed()
            val afterNewCount = debounce.calls
            assertTrue(afterNewCount > calls)
            assertTrue(ready.selected.unitIds.containsAll(initial.selected.unitIds))
            controller.selectAll()
            controller.scanSupplements()
            val final = controller.awaitReady { it.supplements is EpubSupplements.Found }
            assertEquals(afterNewCount, debounce.calls)
            assertSame(ready.total, final.total)
        } finally { controller.cancel() }
    }

    @Test fun cancelledA1CannotPublishWhenA2HasTheSameSelection() = scenario {
        val book = TestBook()
        val controller = PendingEpubImport(this, { book }, Dispatchers.Unconfined, Dispatchers.Unconfined, 0)
        val firstStarted = CompletableDeferred<Unit>()
        val returnFirst = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<EpubUnitSelection>()
        val returnSecond = CompletableDeferred<Unit>()
        try {
            controller.open(phase51Source)
            controller.awaitReady()
            controller.toggleRow(chapter("first"))
            controller.awaitConfirmed()
            controller.toggleRow(chapter("leaf"))
            controller.awaitConfirmed()
            controller.clearSelection()

            var aRuns = 0
            book.count = { request ->
                assertEquals(setOf("first"), request.keys())
                if (++aRuns == 1) {
                    firstStarted.complete(Unit)
                    withContext(NonCancellable) { returnFirst.await() }
                    measured(request, 11)
                } else {
                    secondStarted.complete(request)
                    returnSecond.await()
                    measured(request, 22)
                }
            }
            controller.toggleRow(chapter("first")) // A1
            firstStarted.await()
            controller.toggleRow(chapter("leaf")) // B
            assertEquals(setOf("first", "leaf"), controller.awaitReady().selected.keys())
            controller.toggleRow(chapter("leaf")) // A2
            returnFirst.complete(Unit)
            val a2 = secondStarted.await()
            val waiting = controller.awaitReady()
            assertEquals(a2, waiting.selected)
            assertEquals(EpubTotal.Counting, waiting.total)
            assertFalse(waiting.canConfirm)
            returnSecond.complete(Unit)
            val result = controller.awaitConfirmed().total as EpubTotal.Measured
            assertEquals(a2, result.value.request)
            assertEquals(22L, result.value.utf16Length)
            assertEquals(2, aRuns)
        } finally {
            returnFirst.complete(Unit)
            returnSecond.complete(Unit)
            controller.cancel()
        }
    }

    @Test fun replacingReadyBookDuringProofClosesOnlyOldBookAndRejectsLateResult() = scenario {
        val pause = PausedUnits("first")
        val old = TestBook().apply { beforeUnits = pause::hold }
        val fresh = TestBook()
        val controller = PendingEpubImport(this, { if (it == phase51Source) old else fresh },
            Dispatchers.Unconfined, Dispatchers.Unconfined, 0)
        try {
            controller.open(phase51Source)
            controller.awaitReady()
            controller.toggleRow(chapter("first"))
            pause.started.await()
            controller.open(phase51Source.copy(uri = "content://phase51/new"))
            assertEquals(fresh.directorySnapshot.version, controller.awaitReady().version)
            assertEquals(0, old.closes.get())

            controller.toggleRow(chapter("other"))
            val chosen = controller.awaitConfirmed()
            assertEquals(fresh.directorySnapshot.version, chosen.version)
            assertEquals(setOf("other"), chosen.selected.keys())

            pause.finish.complete(Unit)
            old.closed.await()
            assertEquals(chosen.selected, controller.awaitReady().selected)
            assertEquals(1, old.closes.get())
            assertEquals(0, fresh.closes.get())
        } finally { pause.finish.complete(Unit); controller.cancel() }
    }

    @Test fun ioOpenResultIsClosedIfOwnerIsCancelledBeforeResumingFromDispatcher() = scenario {
        val ioThread = AtomicReference<Thread>()
        val executor = Executors.newSingleThreadExecutor { task ->
            Thread(task, "epub-open-io").also(ioThread::set)
        }
        executor.asCoroutineDispatcher().use { io ->
            val created = CompletableDeferred<Unit>()
            val allowReturn = CompletableDeferred<Unit>()
            val returnedOnIo = CountDownLatch(1)
            val book = TestBook()
            val openThread = CompletableDeferred<Thread>()
            val closeThread = CompletableDeferred<Thread>()
            book.onClose = { closeThread.complete(Thread.currentThread()) }
            val controller = PendingEpubImport(this, {
                openThread.complete(Thread.currentThread())
                created.complete(Unit)
                allowReturn.await()
                book
            }, io, Dispatchers.Unconfined, 0)
            try {
                controller.open(phase51Source)
                created.await()
                allowReturn.complete(Unit)
                // FIFO marker runs after the IO coroutine has posted its continuation to this owner.
                // The owner has not yielded, so it still cannot register the resource.
                executor.execute { returnedOnIo.countDown() }
                assertTrue(returnedOnIo.await(2, TimeUnit.SECONDS))
                assertTrue(controller.state.value is PendingEpubState.Loading)
                controller.cancel()
                assertSame(ioThread.get(), openThread.await())
                assertSame(ioThread.get(), closeThread.await())
                assertEquals(PendingEpubState.Idle, controller.state.value)
                assertEquals(1, book.closes.get())
            } finally {
                allowReturn.complete(Unit)
                controller.cancel()
            }
        }
    }

    @Test fun cancellingOwningScopeDuringValidationCleansRegisteredBookExactlyOnce() = scenario {
        val validation = CompletableDeferred<Unit>()
        val returnValidation = CompletableDeferred<Unit>()
        val owner = Job(coroutineContext[Job])
        val book = TestBook().apply {
            validate = {
                validation.complete(Unit)
                withContext(NonCancellable) { returnValidation.await() }
                directorySnapshot
            }
        }
        val controller = PendingEpubImport(CoroutineScope(coroutineContext + owner), { book },
            Dispatchers.IO, Dispatchers.Unconfined, 0)
        try {
            controller.open(phase51Source)
            validation.await()
            owner.cancel()
            controller.state.first { it == PendingEpubState.Idle }
            assertEquals(0, book.closes.get())

            returnValidation.complete(Unit)
            book.closed.await() // Scope cancellation alone releases the book after validation returns.
            owner.join()
            assertEquals(PendingEpubState.Idle, controller.state.value)
            controller.cancel()
            assertEquals(1, book.closes.get())
        } finally {
            returnValidation.complete(Unit)
            controller.cancel()
            owner.cancel()
        }
    }

    private suspend fun CoroutineScope.readyBook(book: TestBook, debounce: ManualDebounce): PendingEpubImport {
        val controller = PendingEpubImport(this, { book }, Dispatchers.Unconfined, Dispatchers.Unconfined,
            waitForDebounce = debounce::hold)
        controller.open(phase51Source)
        controller.awaitReady()
        return controller
    }

    private suspend fun prime(controller: PendingEpubImport, debounce: ManualDebounce): EpubSelectionState {
        controller.toggleRow(chapter("parent"))
        debounce.next().complete(Unit)
        return controller.awaitConfirmed()
    }
}

private class ManualDebounce {
    private val waiting = Channel<CompletableDeferred<Unit>>(Channel.UNLIMITED)
    var calls = 0
        private set

    suspend fun hold(millis: Long) {
        assertEquals(180L, millis)
        calls++
        val wait = CompletableDeferred<Unit>()
        waiting.send(wait)
        wait.await()
    }

    suspend fun next() = waiting.receive()
}
