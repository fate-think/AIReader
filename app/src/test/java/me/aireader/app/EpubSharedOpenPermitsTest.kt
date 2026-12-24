package me.aireader.app

import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import me.aireader.app.epub.EpubError
import me.aireader.app.epub.EpubException
import org.junit.Assert.*
import org.junit.Test

class EpubSharedOpenPermitsTest {
    @Test fun fourthOpenWaitsAcrossCoordinatorsUntilActualCloseCompletes() = scenario {
        val closeStarted = CompletableDeferred<Unit>()
        val finishClose = CountDownLatch(1)
        val pending = TestBook().apply {
            onClose = {
                closeStarted.complete(Unit)
                finishClose.await()
            }
        }
        val openedAfterClose = CompletableDeferred<Boolean>()
        val next = TestBook()
        val spaces = Workspaces(this, pending) {
            openedAfterClose.complete(pending.closed.isCompleted)
            next
        }
        try {
            spaces.fill()
            spaces.second.open(nextSource)
            spaces.second.assertWaiting(nextSource)
            assertFalse(openedAfterClose.isCompleted)

            spaces.first.cancel()
            closeStarted.await()
            assertEquals(PendingEpubState.Loading(nextSource, EpubLoadingStep.WAITING_FOR_PERMIT),
                spaces.second.state.value)
            assertFalse(pending.closed.isCompleted)
            assertFalse(openedAfterClose.isCompleted)

            finishClose.countDown()
            assertEquals(next.directorySnapshot.version, spaces.second.awaitReady().version)
            assertTrue(openedAfterClose.await())
            assertEquals(1, pending.closes.get())
            assertEquals(0, next.closes.get())
            spaces.assertFormalSourcesOpen()
        } finally {
            finishClose.countDown()
            spaces.cleanup()
        }
    }

    @Test fun cancelledWaiterNeverOpensAndNewRequestUsesReturnedPermit() = scenario {
        val requests = mutableListOf<EpubImportSource>()
        val next = TestBook()
        val spaces = Workspaces(this) { request -> requests.add(request); next }
        try {
            spaces.fill()
            spaces.second.open(cancelledSource)
            spaces.second.assertWaiting(cancelledSource)
            assertTrue(requests.isEmpty())
            spaces.second.cancel()
            spaces.first.cancel()
            spaces.pendingBook.closed.await()
            assertEquals(PendingEpubState.Idle, spaces.second.state.value)

            spaces.second.open(nextSource)
            assertEquals(next.directorySnapshot.version, spaces.second.awaitReady().version)
            assertEquals(listOf(nextSource), requests)
            spaces.assertFormalSourcesOpen()
        } finally {
            spaces.cleanup()
        }
    }

    @Test fun failedOpenReturnsPermitToAnotherCoordinator() = scenario {
        val attempts = mutableListOf<EpubImportSource>()
        val spaces = Workspaces(this) { request ->
            attempts.add(request)
            throw EpubException(EpubError.ACCESS)
        }
        try {
            spaces.keepFormalSources()
            spaces.second.open(nextSource)
            assertEquals(PendingEpubState.Failed(EpubError.ACCESS),
                spaces.second.state.first { it is PendingEpubState.Failed })
            assertEquals(listOf(nextSource), attempts)

            spaces.first.open(pendingSource)
            assertEquals(spaces.pendingBook.directorySnapshot.version, spaces.first.awaitReady().version)
            assertEquals(0, spaces.pendingBook.closes.get())
            spaces.assertFormalSourcesOpen()
        } finally {
            spaces.cleanup()
        }
    }

    @Test fun borrowAtCapacityAndDestroyingOneOwnerPreserveTheOtherFormalSession() = scenario {
        val next = TestBook()
        val spaces = Workspaces(this) { next }
        try {
            spaces.fill()
            val formal = spaces.secondFormal
            spaces.second.resume(formal.source, formal.session, formal.snapshot)
            assertEquals(formal.snapshot.selected, spaces.second.awaitReady().selected)
            spaces.second.cancel()
            spaces.assertFormalSourcesOpen()

            spaces.second.open(nextSource)
            spaces.second.assertWaiting(nextSource)
            spaces.firstOwner.cancel()
            // Like ViewModel.onCleared(), release the formal source after scope cancellation.
            spaces.first.release(spaces.firstFormal.session)
            spaces.firstBook.closed.await()
            spaces.pendingBook.closed.await()
            spaces.firstFormal.session.release()

            assertEquals(next.directorySnapshot.version, spaces.second.awaitReady().version)
            assertEquals(PendingEpubState.Idle, spaces.first.state.value)
            assertEquals(1, spaces.firstBook.closes.get())
            assertEquals(1, spaces.pendingBook.closes.get())
            assertEquals(0, next.closes.get())
            assertEquals(0, spaces.secondBook.closes.get())
            assertTrue(formal.session.isCurrent(formal.snapshot.version))
        } finally {
            spaces.cleanup()
        }
    }

    private class Workspaces(
        scope: CoroutineScope,
        val pendingBook: TestBook = TestBook(),
        openNext: (EpubImportSource) -> EpubSelectionBook
    ) {
        val firstOwner = Job(scope.coroutineContext[Job])
        val firstBook = TestBook()
        val secondBook = TestBook()
        val first = PendingEpubImport(CoroutineScope(scope.coroutineContext + firstOwner), {
            when (it) {
                firstSource -> firstBook
                pendingSource -> pendingBook
                else -> error("Unexpected source: ${it.uri}")
            }
        }, Dispatchers.IO, Dispatchers.Unconfined, 0)
        val second = PendingEpubImport(scope, { if (it == secondSource) secondBook else openNext(it) },
            Dispatchers.Unconfined, Dispatchers.Unconfined, 0)
        lateinit var firstFormal: CommittedEpubSource
            private set
        lateinit var secondFormal: CommittedEpubSource
            private set

        suspend fun keepFormalSources() {
            firstFormal = first.commitSource(firstSource)
            secondFormal = second.commitSource(secondSource)
        }

        suspend fun fill() {
            keepFormalSources()
            first.open(pendingSource)
            assertEquals(pendingBook.directorySnapshot.version, first.awaitReady().version)
            assertFormalSourcesOpen()
        }

        fun assertFormalSourcesOpen() {
            assertEquals(0, firstBook.closes.get())
            assertEquals(0, secondBook.closes.get())
            assertTrue(firstFormal.session.isCurrent(firstFormal.snapshot.version))
            assertTrue(secondFormal.session.isCurrent(secondFormal.snapshot.version))
        }

        suspend fun cleanup() {
            second.cancel()
            first.cancel()
            firstOwner.cancel()
            withContext(NonCancellable) {
                if (::firstFormal.isInitialized) firstFormal.session.release()
                if (::secondFormal.isInitialized) secondFormal.session.release()
                firstOwner.join()
            }
        }

        private suspend fun PendingEpubImport.commitSource(source: EpubImportSource): CommittedEpubSource {
            open(source)
            awaitReady()
            toggleRow(chapter("first"))
            val view = awaitConfirmed()
            val transaction = EpubImportTransaction(DocumentImportTarget(ArticleDocument.plain(), Any()), source)
            var received: ConfirmedEpubSelection? = null
            try {
                assertTrue(confirm(view.selected) { result ->
                    received = result
                    transaction.canAccept(result)
                })
                assertTrue(transaction.accept(checkNotNull(received)))
                return transaction.committed()
            } catch (failure: Throwable) {
                transaction.session?.release()
                throw failure
            } finally {
                received?.release()
            }
        }
    }

    private suspend fun PendingEpubImport.assertWaiting(source: EpubImportSource) {
        assertEquals(PendingEpubState.Loading(source, EpubLoadingStep.WAITING_FOR_PERMIT),
            state.first { it != PendingEpubState.Idle })
    }

    companion object {
        private val firstSource = phase51Source.copy(uri = "content://permits/first")
        private val secondSource = phase51Source.copy(uri = "content://permits/second")
        private val pendingSource = phase51Source.copy(uri = "content://permits/pending")
        private val cancelledSource = phase51Source.copy(uri = "content://permits/cancelled")
        private val nextSource = phase51Source.copy(uri = "content://permits/next")
    }
}
