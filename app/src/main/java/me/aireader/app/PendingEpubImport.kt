package me.aireader.app

import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.aireader.app.epub.ChapterLength
import me.aireader.app.epub.ChapterStatus
import me.aireader.app.epub.EpubBookSession
import me.aireader.app.epub.EpubDirectorySnapshot
import me.aireader.app.epub.EpubDirectoryVersion
import me.aireader.app.epub.EpubError
import me.aireader.app.epub.EpubException
import me.aireader.app.epub.EpubExtraction
import me.aireader.app.epub.EpubMetadata
import me.aireader.app.epub.EpubResolvedChapter
import me.aireader.app.epub.EpubSelection
import me.aireader.app.epub.EpubSupplementScan
import me.aireader.app.epub.EpubTextUnit
import me.aireader.app.epub.EpubTextUnitId
import me.aireader.app.epub.EpubUnitSelection
import me.aireader.app.epub.EpubWarning
import me.aireader.app.epub.EpubWarningCode

internal data class EpubImportSource(
    val uri: String,
    val displayName: String?,
    val mimeType: String?,
    val sizeBytes: Long? = null
) : DocumentCandidate {
    companion object {
        fun matches(displayName: String?, mimeType: String?): Boolean {
            val extension = displayName.orEmpty().substringAfterLast('.', "")
            if (listOf("txt", "md", "markdown").any { extension.equals(it, ignoreCase = true) }) return false
            return extension.equals("epub", ignoreCase = true) ||
                mimeType?.substringBefore(';')?.trim().equals("application/epub+zip", ignoreCase = true)
        }
    }
}

internal interface EpubSelectionBook : Closeable {
    val directorySnapshot: EpubDirectorySnapshot
    val metadata: EpubMetadata
    val warnings: List<EpubWarning>
    suspend fun validateDirectory(): EpubDirectorySnapshot
    suspend fun chapterUnits(id: String, includeDescendants: Boolean): List<EpubTextUnit>
    suspend fun countChapters(ids: Set<String>): List<EpubResolvedChapter>
    suspend fun countSelection(selection: EpubUnitSelection): EpubSelection
    suspend fun scanSupplements(): EpubSupplementScan
    suspend fun extractSelection(selection: EpubUnitSelection): EpubExtraction
}

internal class SelectionBook(private val session: EpubBookSession) : EpubSelectionBook {
    override val directorySnapshot get() = session.directorySnapshot
    override val metadata get() = session.metadata
    override val warnings get() = session.warnings
    override suspend fun validateDirectory() = session.validateDirectory()
    override suspend fun chapterUnits(id: String, includeDescendants: Boolean) =
        session.chapterUnits(id, includeDescendants)
    override suspend fun countChapters(ids: Set<String>) = session.countChapters(ids)
    override suspend fun countSelection(selection: EpubUnitSelection) = session.countSelection(selection)
    override suspend fun scanSupplements() = session.scanSupplements()
    override suspend fun extractSelection(selection: EpubUnitSelection) = session.extractSelection(selection)
    override fun close() = session.close()
}

/** A first confirmation transfers ownership. Confirmations on a borrowed session transfer only the selection. */
internal class ConfirmedEpubSelection internal constructor(
    val source: EpubImportSource,
    val snapshot: EpubSelectionState,
    val session: EpubImportSession,
    ownsSession: Boolean
) {
    val metadata get() = snapshot.metadata
    val selection get() = snapshot.selected
    val statistics get() = (snapshot.total as EpubTotal.Measured).value
    val version get() = selection.version
    private val released = AtomicBoolean()
    private val owner = AtomicBoolean(ownsSession)
    @Volatile private var accepted = false

    fun markAccepted() { accepted = true }

    fun takeOwnership(): Boolean = accepted && owner.compareAndSet(true, false)

    fun requireAccepted() {
        if (!accepted || released.get()) throw EpubException(EpubError.CLOSED)
    }

    suspend fun extract(): EpubExtraction = session.extract(this)

    suspend fun release() {
        if (released.compareAndSet(false, true) && owner.compareAndSet(true, false)) session.release()
    }
}

/** Serializes whole application operations, including proofs composed of several parser calls. */
internal class EpubImportSession(
    private val book: EpubSelectionBook,
    private val io: CoroutineDispatcher,
    private val returnPermit: () -> Unit
) {
    private val access = Mutex()
    private val closing = AtomicBoolean()
    val directory get() = book.directorySnapshot
    val metadata get() = book.metadata
    val warnings get() = book.warnings

    fun isCurrent(version: EpubDirectoryVersion): Boolean {
        val snapshot = directory
        return !closing.get() && snapshot.validated && snapshot.version == version
    }

    private fun requireCurrent(version: EpubDirectoryVersion) {
        if (closing.get()) throw EpubException(EpubError.CLOSED)
        if (!isCurrent(version)) throw EpubException(EpubError.STALE_SELECTION)
    }

    private suspend fun <T> useBook(work: suspend () -> T): T = access.withLock {
        currentCoroutineContext().ensureActive()
        if (closing.get()) throw EpubException(EpubError.CLOSED)
        work()
    }

    suspend fun validateDirectory() = useBook { book.validateDirectory() }

    suspend fun awaitCurrent(version: EpubDirectoryVersion) = useBook { requireCurrent(version) }

    suspend fun count(selection: EpubUnitSelection) = useBook { book.countSelection(selection) }

    suspend fun scanSupplements() = useBook { book.scanSupplements() }

    suspend fun resolveOwns(view: EpubSelectionState, queries: List<EpubProofQuery>, dispatcher: CoroutineDispatcher) =
        useBook { withContext(dispatcher) { book.resolveOwns(view, queries) } }

    suspend fun browseStats(view: EpubSelectionState, keys: List<EpubRowKey>, discoverOwn: List<String>,
                            dispatcher: CoroutineDispatcher) =
        useBook { withContext(dispatcher) { book.browseStats(view, keys, discoverOwn) } }

    suspend fun extract(confirmed: ConfirmedEpubSelection): EpubExtraction = withContext(io) {
        useBook {
            confirmed.requireAccepted()
            if (confirmed.session !== this@EpubImportSession || !confirmed.statistics.permits(confirmed.selection)) {
                throw EpubException(EpubError.STALE_SELECTION)
            }
            requireCurrent(confirmed.version)
            book.extractSelection(confirmed.selection).also {
                confirmed.requireAccepted()
                requireCurrent(confirmed.version)
            }
        }
    }

    suspend fun release() {
        if (!closing.compareAndSet(false, true)) return
        withContext(NonCancellable) {
            try {
                access.withLock { closeBook(book, io) }
            } finally {
                returnPermit()
            }
        }
    }
}

internal enum class EpubLoadingStep { WAITING_FOR_PERMIT, OPENING, VALIDATING, LOADING_CHAPTERS }

internal sealed interface PendingEpubState {
    data object Idle : PendingEpubState
    data class Loading(val source: EpubImportSource, val step: EpubLoadingStep,
                       val initialDirectory: EpubDirectorySnapshot? = null) : PendingEpubState
    data class Failed(val issue: EpubError) : PendingEpubState
    data class Ready(val selection: EpubSelectionState) : PendingEpubState
}

/** Called from the owner's dispatcher (Main in the app). Parser work and close have their own dispatchers. */
internal class PendingEpubImport(
    private val scope: CoroutineScope,
    private val openBook: suspend (EpubImportSource) -> EpubSelectionBook,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val indexing: CoroutineDispatcher = Dispatchers.Default,
    private val debounceMillis: Long = 180,
    private val waitForDebounce: suspend (Long) -> Unit = { delay(it) }
) {
    private val mutable = MutableStateFlow<PendingEpubState>(PendingEpubState.Idle)
    val state: StateFlow<PendingEpubState> = mutable

    private class Slot(val source: EpubImportSource, val ownsSession: Boolean) {
        var session: EpubImportSession? = null
        var loading: Job? = null
        var lifetime: Job? = null
        var running: Running? = null
        var count: Work.Count? = null
        var waitingCount: Work.Count? = null
        var debounce: Job? = null
        var scanRequested = false
        var retry = EpubRetryTargets()
        var preferred: String? = null
        val attemptedOwn = hashSetOf<String>()
    }

    // Each work instance is a request token, including requests for the same set of unit IDs.
    private sealed interface Work {
        class Choose(val queries: List<EpubProofQuery>) : Work
        class Count(val selection: EpubUnitSelection) : Work
        class Scan : Work
        class Browse(val keys: List<EpubRowKey>, val discoverOwn: List<String>, val retrying: Boolean = false) : Work
    }

    private class Running(val work: Work, val job: Job)

    private var active: Slot? = null
    private val ready get() = (mutable.value as? PendingEpubState.Ready)?.selection

    fun open(source: EpubImportSource) {
        cancel()
        val slot = Slot(source, ownsSession = true)
        if (!activate(slot)) return
        launchLoading(slot) {
            if (!openPermits.tryAcquire()) {
                mutable.value = PendingEpubState.Loading(source, EpubLoadingStep.WAITING_FOR_PERMIT)
                currentCoroutineContext().ensureActive()
                openPermits.acquire()
            }
            var permitTransferred = false
            var unclaimed: EpubSelectionBook? = null
            try {
                currentCoroutineContext().ensureActive()
                if (active !== slot) return@launchLoading
                mutable.value = PendingEpubState.Loading(source, EpubLoadingStep.OPENING)
                // Register the resource inside IO so prompt cancellation can't discard it.
                withContext(io) { unclaimed = openBook(source) }
                currentCoroutineContext().ensureActive()
                if (active === slot) {
                    val session = EpubImportSession(checkNotNull(unclaimed), io, openPermits::release)
                    slot.session = session
                    permitTransferred = true
                    unclaimed = null
                    validate(slot, session, session.directory)
                }
            } finally {
                try {
                    unclaimed?.let { closeBook(it, io) }
                } finally {
                    if (!permitTransferred) openPermits.release()
                }
            }
        }
    }

    fun resume(source: EpubImportSource, session: EpubImportSession, snapshot: EpubSelectionState) {
        cancel()
        val slot = Slot(source, ownsSession = false).apply { this.session = session }
        if (!activate(slot, PendingEpubState.Loading(source, EpubLoadingStep.LOADING_CHAPTERS))) return
        launchLoading(slot) {
            session.awaitCurrent(snapshot.version)
            if (active === slot) publish(snapshot.copy(presentation = Any()))
        }
    }

    private fun activate(slot: Slot, loading: PendingEpubState.Loading? = null): Boolean {
        active = slot
        slot.lifetime = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                // Also release a registered session if the owner cancels its scope before onCleared.
                if (active === slot) cancel()
            }
        }
        if (active === slot && loading != null) mutable.value = loading
        return active === slot
    }

    private fun launchLoading(slot: Slot, action: suspend () -> Unit) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (active === slot) {
                    detach(slot)
                    mutable.value = PendingEpubState.Failed(error.epubError())
                }
            }
        }
        slot.loading = job
        job.start()
    }

    private suspend fun validate(slot: Slot, session: EpubImportSession, initial: EpubDirectorySnapshot,
                                 previous: EpubSelectionState? = null) {
        mutable.value = PendingEpubState.Loading(slot.source, EpubLoadingStep.VALIDATING, initial)
        val snapshot = session.validateDirectory()
        currentCoroutineContext().ensureActive()
        if (active !== slot) return
        if (!snapshot.validated) throw EpubException(EpubError.INVALID_CONTENT)
        mutable.value = PendingEpubState.Loading(slot.source, EpubLoadingStep.LOADING_CHAPTERS, initial)
        val index = withContext(indexing) { EpubDirectoryIndex(snapshot) }
        if (active !== slot) return
        val globalWarning = session.warnings.any { it.chapterId == null && it.code in globalProblemCodes }
        if (previous != null && previous.version != snapshot.version) {
            publish(previous.withDirectory(index, globalWarning))
        } else if (previous != null) {
            val recovered = previous.copy(index = index, selecting = false, choice = null,
                visible = emptyList(), retrying = false, globalWarning = globalWarning)
            updateSelection(slot, recovered, recovered.selected.unitIds)
        } else {
            publish(EpubSelectionState(index, session.metadata,
                fallback = initial.version != snapshot.version ||
                    snapshot.warnings.any { it.code == EpubWarningCode.DIRECTORY_FALLBACK },
                globalWarning = globalWarning))
        }
    }

    fun cancel() {
        active?.let { detach(it) }
        mutable.value = PendingEpubState.Idle
    }

    private fun takeSession(slot: Slot): EpubImportSession? {
        active = null
        slot.lifetime?.cancel()
        slot.loading?.cancel()
        slot.running?.job?.cancel()
        discardCount(slot)
        return slot.session.also { slot.session = null }
    }

    private fun detach(slot: Slot) {
        val session = takeSession(slot)
        if (slot.ownsSession && session != null) release(session)
    }

    fun release(session: EpubImportSession) = dispose { session.release() }

    private fun dispose(action: suspend () -> Unit) {
        // Also runs when the Activity's ViewModel scope has just been cancelled.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { withContext(NonCancellable) { action() } }
    }

    fun setQuery(query: String) {
        ready?.let { publish(it.copy(query = query)) }
    }

    fun toggleOnlySelected() {
        val slot = active ?: return
        val view = ready ?: return
        publish(view.copy(onlySelected = !view.onlySelected))
        if (!view.onlySelected && slot.running?.work is Work.Browse) slot.running?.job?.cancel()
        pump(slot)
    }

    fun toggleExpanded(id: String) {
        val slot = active ?: return
        val view = ready ?: return
        if (id !in view.index.expandable || view.onlySelected || view.searchTerm.isNotEmpty()) return
        val opening = id !in view.expanded
        val expanded = if (opening) view.expanded + id else view.expanded - id
        if (opening) {
            slot.preferred = id
            slot.attemptedOwn.remove(id)
        } else if (slot.preferred == id) {
            slot.preferred = null
        }
        publish(view.copy(expanded = expanded))
        pump(slot)
    }

    fun toggleAllExpanded() {
        val view = ready ?: return
        if (view.onlySelected || view.searchTerm.isNotEmpty()) return
        val all = view.index.expandable
        publish(view.copy(expanded = if (view.expanded.containsAll(all)) emptySet() else all))
    }

    fun setVisible(version: EpubDirectoryVersion, keys: List<EpubRowKey>, presentation: Any? = null) {
        val slot = active ?: return
        val view = ready ?: return
        if (version != view.version || presentation != null && presentation !== view.presentation) return
        val next = keys.distinct().take(VISIBLE_LIMIT)
        if (view.visible == next) return
        publish(view.copy(visible = next))
        val running = slot.running?.work as? Work.Browse
        val chapters = next.mapNotNullTo(hashSetOf()) { (it as? EpubRowKey.Chapter)?.id }
        if (running != null && !running.retrying && running.keys.none { it in next } &&
            running.discoverOwn.none { it in chapters && it in view.expanded } &&
            running.keys.none { it is EpubRowKey.Chapter && it.id == slot.preferred }) {
            slot.running?.job?.cancel()
        }
        pump(slot)
    }

    fun savePosition(presentation: Any, position: EpubScrollPosition) {
        val view = ready ?: return
        if (view.presentation === presentation) publish(view.copy(scroll = position))
    }

    fun toggleRow(key: EpubRowKey) {
        val view = ready ?: return
        fun matches(title: String) = title.contains(view.searchTerm, ignoreCase = true)
        when (key) {
            is EpubRowKey.Chapter -> {
                val position = view.index.positions[key.id] ?: return
                val entry = view.index.entries[position]
                if (!matches(view.titles[key.id] ?: entry.node.title)) return
                if (view.onlySelected) {
                    val id = view.own[key.id]?.id ?: return
                    if (entry.node.children.isEmpty() && id in view.selected.unitIds) {
                        choose(view, EpubChoiceAction.REMOVE, ownPosition = position)
                    }
                } else {
                    choose(view, view.projection().check(entry).clickAction(), roots = listOf(entry))
                }
            }
            is EpubRowKey.Own -> {
                val id = view.own[key.id]?.id ?: return
                val position = view.index.positions.getValue(key.id)
                val node = view.index.entries[position].node
                if (!matches(view.titles[key.id] ?: node.title)) return
                val selected = id in view.selected.unitIds
                if (view.onlySelected && !selected) return
                val wanted = view.choice?.wantsChapter(position, selected) ?: selected
                val action = if (view.onlySelected || wanted) EpubChoiceAction.REMOVE else EpubChoiceAction.ADD
                choose(view, action, ownPosition = position)
            }
            is EpubRowKey.Supplement -> {
                val eligible = (view.supplements as? EpubSupplements.Found)?.entries?.any {
                    it.id == key.id && matches(it.title)
                } == true
                if (!eligible || view.onlySelected && key.id !in view.selected.unitIds) return
                val action = if (view.onlySelected || view.supplementChosen(key.id)) EpubChoiceAction.REMOVE
                    else EpubChoiceAction.ADD
                choose(view, action, supplements = setOf(key.id))
            }
        }
    }

    fun selectAll() {
        val view = ready ?: return
        if (view.onlySelected) return
        val projection = view.projection()
        val chapters = if (view.searchTerm.isEmpty()) view.index.snapshot.chapters.mapTo(hashSetOf()) { it.id }
            else projection.chapterHits
        choose(view, EpubChoiceAction.ADD, roots = view.index.disjointRoots(chapters),
            supplements = projection.visibleSupplements.mapTo(linkedSetOf()) { it.id })
    }

    fun selectSupplements() {
        val view = ready ?: return
        if (view.onlySelected) return
        choose(view, EpubChoiceAction.ADD, supplements = view.projection().visibleSupplements.mapTo(linkedSetOf()) { it.id })
    }

    private fun choose(
        view: EpubSelectionState,
        action: EpubChoiceAction,
        roots: List<EpubDirectoryIndex.Entry> = emptyList(),
        ownPosition: Int? = null,
        supplements: Set<EpubTextUnitId> = emptySet()
    ) {
        val slot = active ?: return
        if (roots.isEmpty() && ownPosition == null && supplements.isEmpty()) return
        val plan = (view.choice ?: EpubChoicePlan(view.index.entries.size))
            .write(view.index, roots, ownPosition, supplements, action)
        advanceChoice(slot, view.copy(choice = plan, notice = null), proofFinished = false)
    }

    private fun advanceChoice(slot: Slot, view: EpubSelectionState, proofFinished: Boolean) {
        val plan = checkNotNull(view.choice)
        if (plan.needsProof(view)) {
            discardCount(slot)
            publish(view.copy(selecting = true))
            val running = slot.running
            val proving = running?.work as? Work.Choose
            if (!proofFinished && proving != null && !plan.needsProofIn(view, proving.queries)) {
                running?.job?.cancel()
            } else {
                interruptForSelection(slot)
            }
            pump(slot)
            return
        }
        val ids = plan.apply(view)
        val excluded = plan.excludedBody(view)
        updateSelection(slot, view.copy(selecting = false, choice = null,
            notice = if (excluded) EpubSelectionNotice.SOME_UNAVAILABLE else null), ids,
            cancelProof = !proofFinished)
    }

    fun clearSelection() {
        val slot = active ?: return
        val view = ready ?: return
        updateSelection(slot, view.copy(selecting = false, choice = null, notice = null),
            emptySet(), cancelProof = true)
    }

    private fun discardCount(slot: Slot) {
        slot.count = null
        slot.waitingCount = null
        slot.debounce?.cancel()
        slot.debounce = null
    }

    private fun interruptForSelection(slot: Slot) {
        val running = slot.running ?: return
        if (running.work is Work.Choose) return
        if (running.work is Work.Scan) slot.scanRequested = true
        running.job.cancel()
    }

    private fun updateSelection(slot: Slot, view: EpubSelectionState, ids: Set<EpubTextUnitId>,
                                cancelProof: Boolean = false) {
        val request = EpubUnitSelection(view.version, ids)
        val oldTotal = view.total
        val nextTotal = when {
            ids.isEmpty() -> EpubTotal.Empty
            oldTotal is EpubTotal.Measured && oldTotal.value.request == request -> oldTotal
            else -> EpubTotal.Counting
        }
        discardCount(slot)
        publish(view.copy(selected = request, total = nextTotal,
            importIssue = view.importIssue.takeIf { request == view.selected }))
        if (nextTotal == EpubTotal.Counting) queueCount(slot, request, debounceMillis)
        val job = slot.running
        if (job != null && (job.work is Work.Choose && cancelProof ||
                job.work is Work.Count && nextTotal != EpubTotal.Counting)) {
            job.job.cancel()
        }
        pump(slot)
    }

    private fun queueCount(slot: Slot, request: EpubUnitSelection, waitMillis: Long) {
        val work = Work.Count(request)
        slot.waitingCount = work
        val job = scope.launch(start = CoroutineStart.LAZY) {
            if (waitMillis > 0) waitForDebounce(waitMillis)
            if (slot.waitingCount !== work) return@launch
            slot.waitingCount = null
            slot.debounce = null
            if (active === slot && ready?.selected == request && ready?.selecting == false) slot.count = work
            pump(slot)
        }
        slot.debounce = job
        interruptForSelection(slot)
        job.start()
    }

    fun retryVisibleStatistics() {
        val slot = active ?: return
        val view = ready ?: return
        val targets = view.retryTargets()
        if (view.retrying || targets.isEmpty) return
        slot.retry = targets
        publish(view.copy(retrying = true))
        pump(slot)
    }

    fun retryTotal() {
        val slot = active ?: return
        val view = ready ?: return
        if (view.total != EpubTotal.Failed || view.selecting || view.selected.unitIds.isEmpty()) return
        publish(view.copy(total = EpubTotal.Counting))
        queueCount(slot, view.selected, 0)
    }

    fun scanSupplements() {
        val slot = active ?: return
        val view = ready ?: return
        if (view.supplements !in listOf(EpubSupplements.Idle, EpubSupplements.Failed)) return
        slot.scanRequested = true
        publish(view.copy(supplements = EpubSupplements.Scanning))
        if (slot.running?.work is Work.Browse) slot.running?.job?.cancel()
        pump(slot)
    }

    // Accept the result before allowing it to transfer first-import ownership.
    // A rejected result can release only the resource the slot owned.
    fun confirm(expected: EpubUnitSelection, receive: ((ConfirmedEpubSelection) -> Boolean)?): Boolean {
        val slot = active ?: return false
        val view = ready ?: return false
        val session = slot.session ?: return false
        if (refreshIfChanged(slot, session, view) || !view.canConfirm || view.selected != expected) return false
        takeSession(slot)
        mutable.value = PendingEpubState.Idle
        val result = ConfirmedEpubSelection(slot.source, view.forReturn(), session, slot.ownsSession)
        val accepted = try { receive?.invoke(result) == true } catch (_: Exception) { false }
        if (accepted) result.markAccepted() else release(result)
        return accepted
    }

    fun release(result: ConfirmedEpubSelection) = dispose { result.release() }

    private fun pump(slot: Slot) {
        val view = ready ?: return
        val session = slot.session ?: return
        if (active !== slot || slot.running != null || refreshIfChanged(slot, session, view)) return
        val work = when {
            view.choice != null -> Work.Choose(view.choice.proofQueries(view))
            slot.waitingCount != null -> return
            slot.count != null -> slot.count
            slot.scanRequested -> Work.Scan()
            else -> browse(slot, view)
        } ?: return
        if (work is Work.Scan) slot.scanRequested = false
        lateinit var running: Running
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                execute(slot, running, view, session)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (current(slot, running, session, view)) {
                    if (error.epubError() == EpubError.CLOSED) failSession(slot, EpubError.CLOSED)
                    else failWork(slot, work, error)
                }
            }
        }
        running = Running(work, job)
        slot.running = running
        if (work is Work.Browse) publish(view.copy(statisticsInProgress = work.keys.toSet()))
        job.invokeOnCompletion {
            scope.launch {
                if (active === slot && slot.running === running) {
                    slot.running = null
                    if (work is Work.Browse) ready?.let { publish(it.copy(statisticsInProgress = emptySet())) }
                    pump(slot)
                }
            }
        }
        job.start()
    }

    private fun browse(slot: Slot, view: EpubSelectionState): Work.Browse? {
        if (!slot.retry.isEmpty) {
            return Work.Browse(slot.retry.statistics.take(CHAPTER_BATCH), slot.retry.own.take(OWN_BATCH), retrying = true)
        }
        if (view.onlySelected) return null
        val order = (listOfNotNull(slot.preferred?.let { EpubRowKey.Chapter(it) }) + view.visible).distinct()
        val keys = order.filter { key ->
            if (key in view.statistics || key is EpubRowKey.Own) return@filter false
            if (key !is EpubRowKey.Chapter) return@filter true
            val start = view.index.positions[key.id] ?: return@filter false
            val entry = view.index.entries[start]
            val alreadyCounted = entry.node.children.isEmpty() && key.id in view.own
            !alreadyCounted && (entry.end - start <= EAGER_SUBTREE_LIMIT || key.id == slot.preferred)
        }.take(CHAPTER_BATCH)
        val discover = order.mapNotNull { (it as? EpubRowKey.Chapter)?.id }.filter {
            it in view.expanded && it in view.index.expandable && it !in view.own && it !in slot.attemptedOwn
        }.take(OWN_BATCH)
        return if (keys.isEmpty() && discover.isEmpty()) null else Work.Browse(keys, discover)
    }

    private suspend fun execute(slot: Slot, running: Running, initial: EpubSelectionState, session: EpubImportSession) {
        when (val work = running.work) {
            is Work.Choose -> {
                val facts = session.resolveOwns(initial, work.queries, indexing)
                if (current(slot, running, session, initial)) {
                    val latest = checkNotNull(ready)
                    advanceChoice(slot, latest.copy(own = latest.own + facts), proofFinished = true)
                }
            }
            is Work.Count -> {
                val total = session.count(work.selection)
                if (current(slot, running, session, initial)) applyCount(slot, work, total)
            }
            is Work.Scan -> {
                val result = session.scanSupplements()
                if (current(slot, running, session, initial)) {
                    if (result.version != initial.version) throw EpubException(EpubError.STALE_SELECTION)
                    val rows = result.entries.mapIndexedNotNull { i, entry ->
                        entry.takeIf { it.unit.hasCandidateBody(initial.version) }?.let {
                            EpubSupplementRow(it.unit.id, it.title.ifBlank { "补充正文 ${i + 1}" })
                        }
                    }
                    publish(checkNotNull(ready).copy(supplements = EpubSupplements.Found(rows, result.complete)))
                }
            }
            is Work.Browse -> {
                val result = session.browseStats(initial, work.keys, work.discoverOwn, indexing)
                if (current(slot, running, session, initial)) {
                    slot.attemptedOwn.addAll(work.discoverOwn)
                    if (slot.preferred?.let(work.discoverOwn::contains) == true) slot.preferred = null
                    val view = checkNotNull(ready)
                    publish(view.copy(own = view.own + result.own,
                        titles = view.titles + result.titles,
                        retrying = finishRetry(slot, work),
                        statistics = mergeStatistics(view, result.statistics)))
                }
            }
        }
    }

    private fun current(slot: Slot, running: Running, session: EpubImportSession, view: EpubSelectionState): Boolean {
        if (active !== slot || slot.running !== running || running.job.isCancelled ||
            ready?.version != view.version || refreshIfChanged(slot, session, view)) return false
        return when (val work = running.work) {
            is Work.Choose -> ready?.choice != null
            is Work.Count -> slot.count === work && ready?.selected == work.selection
            else -> true
        }
    }

    private fun failSession(slot: Slot, error: EpubError) {
        detach(slot)
        mutable.value = PendingEpubState.Failed(error)
    }

    private fun refreshIfChanged(slot: Slot, session: EpubImportSession, view: EpubSelectionState): Boolean {
        if (session.isCurrent(view.version)) return false
        if (!slot.ownsSession) {
            failSession(slot, EpubError.STALE_SELECTION)
            return true
        }
        val snapshot = session.directory
        mutable.value = PendingEpubState.Loading(slot.source, EpubLoadingStep.VALIDATING, snapshot)
        discardCount(slot)
        slot.running?.job?.cancel()
        slot.scanRequested = false
        slot.retry = EpubRetryTargets()
        slot.preferred = null
        slot.attemptedOwn.clear()
        launchLoading(slot) { validate(slot, session, snapshot, previous = view) }
        return true
    }

    private fun applyCount(slot: Slot, work: Work.Count, total: EpubSelection) {
        if (total.request != work.selection || total.version != work.selection.version) {
            throw EpubException(EpubError.STALE_SELECTION)
        }
        val view = checkNotNull(ready)
        slot.count = null
        val invalid = total.unavailable.keys.mapNotNullTo(hashSetOf()) { view.own[it]?.id } intersect work.selection.unitIds
        if (invalid.isEmpty()) {
            publish(view.copy(total = EpubTotal.Measured(total)))
        } else {
            val own = view.own.toMutableMap()
            for ((id, status) in total.unavailable) if (own[id]?.id?.let(invalid::contains) == true) {
                val retryable = status in setOf(ChapterStatus.MISSING_RESOURCE, ChapterStatus.PARTIAL) &&
                    total.failedResources.any { it.canRetry() }
                own[id] = EpubOwnBody(null, EpubRowStatistic(ChapterLength.Failed(status), status,
                    readFailed = retryable, retryable = retryable))
            }
            updateSelection(slot, view.copy(own = own, notice = EpubSelectionNotice.SELECTION_CHANGED),
                work.selection.unitIds - invalid)
        }
    }

    private fun failWork(slot: Slot, work: Work, error: Exception) {
        val view = checkNotNull(ready)
        val stale = error.epubError() == EpubError.STALE_SELECTION
        when (work) {
            is Work.Choose -> {
                updateSelection(slot, view.copy(selecting = false, choice = null, notice = if (stale)
                    EpubSelectionNotice.SELECTION_CHANGED else EpubSelectionNotice.SELECTION_FAILED), view.selected.unitIds)
            }
            is Work.Count -> {
                slot.count = null
                publish(view.copy(total = EpubTotal.Failed,
                    notice = if (stale) EpubSelectionNotice.SELECTION_CHANGED else view.notice))
            }
            is Work.Scan -> publish(view.copy(supplements = EpubSupplements.Failed))
            is Work.Browse -> {
                slot.attemptedOwn.addAll(work.discoverOwn)
                if (slot.preferred?.let(work.discoverOwn::contains) == true) slot.preferred = null
                val failure = error.epubError().rowFailure()
                val failures = work.keys.associateWith { failure }
                val bodyFailures = work.discoverOwn.filter { view.own[it]?.id == null }
                    .associateWith { EpubOwnBody(null, failure) }
                publish(view.copy(statistics = mergeStatistics(view, failures), own = view.own + bodyFailures,
                    retrying = finishRetry(slot, work)))
            }
        }
    }

    private fun finishRetry(slot: Slot, work: Work.Browse): Boolean {
        if (work.retrying) {
            slot.retry = EpubRetryTargets(slot.retry.statistics - work.keys.toSet(),
                slot.retry.own - work.discoverOwn.toSet())
        }
        return !slot.retry.isEmpty
    }

    private fun mergeStatistics(view: EpubSelectionState, updates: Map<EpubRowKey, EpubRowStatistic>) =
        (view.statistics + updates).entries.toList().takeLast(STATISTICS_LIMIT).associate { it.toPair() }

    private fun publish(view: EpubSelectionState) {
        mutable.value = PendingEpubState.Ready(view)
    }

    companion object {
        // Shared across workspaces, including books still opening or closing.
        private val openPermits = Semaphore(3)
        private const val VISIBLE_LIMIT = 24
        private const val EAGER_SUBTREE_LIMIT = 32
        private const val STATISTICS_LIMIT = 512
        private const val OWN_BATCH = 3
        internal const val CHAPTER_BATCH = 8
        private val globalProblemCodes = setOf(
            EpubWarningCode.INVALID_MANIFEST_ITEM, EpubWarningCode.MISSING_SPINE_ITEM,
            EpubWarningCode.ENCRYPTED_RESOURCE, EpubWarningCode.UNREADABLE_CONTENT
        )
        private val unavailableBodyStatuses = setOf(
            ChapterStatus.PARTIAL, ChapterStatus.INVALID_TARGET, ChapterStatus.MISSING_RESOURCE,
            ChapterStatus.UNSUPPORTED, ChapterStatus.ENCRYPTED, ChapterStatus.UNRELIABLE_BOUNDARY
        )
    }
}

private suspend fun closeBook(book: EpubSelectionBook, io: CoroutineDispatcher) {
    withContext(NonCancellable + io) { runCatching { book.close() } }
}

private fun Exception.epubError(): EpubError = when (this) {
    is EpubException -> code
    is SecurityException -> EpubError.ACCESS
    else -> EpubError.INVALID_CONTENT
}
