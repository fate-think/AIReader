package me.aireader.app

import java.io.Closeable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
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

internal data class EpubImportSource(val uri: String, val displayName: String?, val mimeType: String?) {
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

/** A confirmed result owns the same live session until its receiver calls release(). */
internal class ConfirmedEpubSelection internal constructor(
    val source: EpubImportSource,
    val metadata: EpubMetadata,
    val selection: EpubUnitSelection,
    val statistics: EpubSelection,
    private val book: EpubSelectionBook,
    private val io: CoroutineDispatcher
) {
    val version get() = selection.version
    private val released = java.util.concurrent.atomic.AtomicBoolean()

    suspend fun extract(): EpubExtraction {
        if (released.get()) throw EpubException(EpubError.CLOSED)
        return book.extractSelection(selection)
    }

    suspend fun release() {
        if (released.compareAndSet(false, true)) closeBook(book, io)
    }
}

internal enum class EpubLoadingStep { OPENING, VALIDATING, LOADING_CHAPTERS }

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
    private val debounceMillis: Long = 180
) {
    private val mutable = MutableStateFlow<PendingEpubState>(PendingEpubState.Idle)
    val state: StateFlow<PendingEpubState> = mutable

    private class Slot(val source: EpubImportSource) {
        var book: EpubSelectionBook? = null
        var loading: Job? = null
        var running: Running? = null
        var choice: Work.Choose? = null
        var count: Work.Count? = null
        var debounce: Job? = null
        var scanRequested = false
        var visible = emptyList<EpubRowKey>()
        var preferred: String? = null
        val attemptedOwn = hashSetOf<String>()
    }

    private data class Intent(
        val roots: List<EpubDirectoryIndex.Entry>,
        val supplements: Set<EpubTextUnitId> = emptySet(),
        val toggle: Boolean = false
    )

    // Each work instance is a request token, including requests for the same set of unit IDs.
    private sealed interface Work {
        class Choose(val intents: List<Intent>, val roots: List<EpubDirectoryIndex.Entry>) : Work
        class Count(val selection: EpubUnitSelection) : Work
        class Scan : Work
        class Browse(val keys: List<EpubRowKey>, val discoverOwn: List<String>) : Work
    }

    private class Running(val work: Work, val job: Job)

    private var active: Slot? = null
    private val ready get() = (mutable.value as? PendingEpubState.Ready)?.selection

    fun open(source: EpubImportSource) {
        cancel()
        val slot = Slot(source)
        active = slot
        mutable.value = PendingEpubState.Loading(source, EpubLoadingStep.OPENING)
        launchLoading(slot) {
            var unclaimed: EpubSelectionBook? = null
            try {
                val book = openBook(source)
                unclaimed = book
                currentCoroutineContext().ensureActive()
                if (active === slot) {
                    slot.book = book
                    unclaimed = null
                    validate(slot, book, book.directorySnapshot)
                }
            } finally {
                unclaimed?.let { closeBook(it, io) }
            }
        }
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

    private suspend fun validate(slot: Slot, book: EpubSelectionBook, initial: EpubDirectorySnapshot,
                                 previous: EpubSelectionState? = null) {
        mutable.value = PendingEpubState.Loading(slot.source, EpubLoadingStep.VALIDATING, initial)
        val snapshot = book.validateDirectory()
        currentCoroutineContext().ensureActive()
        if (active !== slot) return
        if (!snapshot.validated) throw EpubException(EpubError.INVALID_CONTENT)
        mutable.value = PendingEpubState.Loading(slot.source, EpubLoadingStep.LOADING_CHAPTERS, initial)
        val index = withContext(indexing) { EpubDirectoryIndex(snapshot) }
        if (active !== slot) return
        val globalWarning = book.warnings.any { it.chapterId == null && it.code in globalProblemCodes }
        if (previous != null && previous.version != snapshot.version) {
            publish(previous.withDirectory(index, globalWarning))
        } else if (previous != null) {
            val recovered = previous.copy(index = index, selecting = false, pendingChapters = emptySet(), globalWarning = globalWarning)
            updateSelection(slot, recovered, recovered.selected.unitIds)
        } else {
            publish(EpubSelectionState(index, book.metadata,
                fallback = initial.version != snapshot.version ||
                    snapshot.warnings.any { it.code == EpubWarningCode.DIRECTORY_FALLBACK },
                globalWarning = globalWarning))
        }
    }

    fun cancel() {
        active?.let { detach(it) }
        mutable.value = PendingEpubState.Idle
    }

    private fun takeBook(slot: Slot): EpubSelectionBook? {
        active = null
        slot.loading?.cancel()
        slot.running?.job?.cancel()
        slot.debounce?.cancel()
        return slot.book.also { slot.book = null }
    }

    private fun detach(slot: Slot) {
        takeBook(slot)?.let { book -> dispose { closeBook(book, io) } }
    }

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

    fun setVisible(version: EpubDirectoryVersion, keys: List<EpubRowKey>) {
        val slot = active ?: return
        val view = ready ?: return
        if (version != view.version) return
        val next = keys.distinct().take(VISIBLE_LIMIT)
        if (slot.visible == next) return
        slot.visible = next
        val running = slot.running?.work as? Work.Browse
        val chapters = next.mapNotNullTo(hashSetOf()) { (it as? EpubRowKey.Chapter)?.id }
        if (running != null && running.keys.none { it in next } &&
            running.discoverOwn.none { it in chapters && it in view.expanded } &&
            running.keys.none { it is EpubRowKey.Chapter && it.id == slot.preferred }) {
            slot.running?.job?.cancel()
        }
        pump(slot)
    }

    fun toggleRow(key: EpubRowKey) {
        val view = ready ?: return
        fun matches(title: String) = title.contains(view.searchTerm, ignoreCase = true)
        val entry = when (key) {
            is EpubRowKey.Chapter -> view.index.positions[key.id]?.let(view.index.entries::get)
            is EpubRowKey.Own -> {
                val id = view.own[key.id]?.id ?: return
                val node = view.index.entries[view.index.positions.getValue(key.id)].node
                if (matches(view.titles[key.id] ?: node.title) &&
                    (!view.onlySelected || id in view.selected.unitIds)) toggleUnit(id)
                return
            }
            is EpubRowKey.Supplement -> {
                val eligible = (view.supplements as? EpubSupplements.Found)?.entries?.any {
                    it.id == key.id && matches(it.title)
                } == true
                if (eligible && (!view.onlySelected || key.id in view.selected.unitIds)) toggleUnit(key.id)
                return
            }
        } ?: return
        if (!matches(view.titles[entry.node.id] ?: entry.node.title)) return
        if (view.onlySelected) {
            val id = view.own[entry.node.id]?.id ?: return
            if (entry.node.children.isEmpty() && id in view.selected.unitIds) toggleUnit(id)
        } else {
            choose(Intent(listOf(entry), toggle = true))
        }
    }

    private fun toggleUnit(id: EpubTextUnitId) = choose(Intent(emptyList(), setOf(id), toggle = true))

    fun selectAll() {
        val view = ready ?: return
        if (view.onlySelected) return
        val projection = view.projection()
        val chapters = if (view.searchTerm.isEmpty()) view.index.snapshot.chapters.mapTo(hashSetOf()) { it.id }
            else projection.chapterHits
        choose(Intent(view.index.disjointRoots(chapters), projection.visibleSupplements.mapTo(linkedSetOf()) { it.id }))
    }

    fun selectSupplements() {
        val view = ready ?: return
        if (view.onlySelected) return
        choose(Intent(emptyList(), view.projection().visibleSupplements.mapTo(linkedSetOf()) { it.id }))
    }

    private fun choose(intent: Intent) {
        val slot = active ?: return
        val view = ready ?: return
        if (intent.roots.isEmpty() && intent.supplements.isEmpty()) return
        val before = slot.choice?.intents.orEmpty()
        val same = before.indexOfLast { it == intent }
        val withoutDuplicate = before.filterIndexed { index, _ -> index != same }
        val intents = if (same >= 0 && intent.toggle) withoutDuplicate else withoutDuplicate + intent
        val chapters = intents.flatMap { it.roots }.mapTo(linkedSetOf()) { it.node.id }
        val roots = view.index.disjointRoots(chapters)
        val unknown = roots.any { root ->
            view.index.subtree(root).any { it.node.id !in view.own && it.node.initialStatus != ChapterStatus.GROUP }
        }
        cancelSelectionWork(slot)
        if (!unknown) {
            applyChoice(slot, view, intents, emptyMap())
            return
        }
        // Resolve only the latest combined intent. A new click may cancel the pending toggle
        // for that row, without discarding independent selections still being resolved.
        slot.choice = Work.Choose(intents, roots)
        publish(view.copy(selecting = true, pendingChapters = chapters, notice = null))
        pump(slot)
    }

    private fun cancelSelectionWork(slot: Slot) {
        slot.choice = null
        slot.count = null
        slot.debounce?.cancel()
        val running = slot.running?.work
        if (running != null && running !is Work.Scan) slot.running?.job?.cancel()
        if (running is Work.Scan) {
            slot.scanRequested = true
            slot.running?.job?.cancel()
        }
    }

    private fun applyChoice(slot: Slot, view: EpubSelectionState, intents: List<Intent>,
                            facts: Map<String, EpubOwnBody>) {
        val own = view.own + facts
        val selected = view.selected.unitIds.toMutableSet()
        var excluded = false
        for (intent in intents) {
            val ids = intent.supplements.toMutableSet()
            for (root in intent.roots) {
                for (entry in view.index.subtree(root)) {
                    val body = own[entry.node.id]
                    body?.id?.let(ids::add)
                    if (body?.statistic?.status in unavailableBodyStatuses) excluded = true
                }
            }
            if (ids.isEmpty()) excluded = true
            if (intent.toggle && selected.containsAll(ids)) selected.removeAll(ids) else selected.addAll(ids)
        }
        updateSelection(slot, view.copy(own = own, selecting = false, pendingChapters = emptySet(), notice =
            if (excluded) EpubSelectionNotice.SOME_UNAVAILABLE else null), selected)
    }

    fun clearSelection() {
        val slot = active ?: return
        val view = ready ?: return
        cancelSelectionWork(slot)
        updateSelection(slot, view.copy(selecting = false, pendingChapters = emptySet(), notice = null), emptySet())
    }

    private fun updateSelection(slot: Slot, view: EpubSelectionState, ids: Set<EpubTextUnitId>) {
        val request = EpubUnitSelection(view.version, ids)
        val oldTotal = view.total
        val nextTotal = when {
            ids.isEmpty() -> EpubTotal.Empty
            oldTotal is EpubTotal.Measured && oldTotal.value.request == request -> oldTotal
            else -> EpubTotal.Counting
        }
        publish(view.copy(selected = request, total = nextTotal))
        if (nextTotal == EpubTotal.Counting) queueCount(slot, request, debounceMillis)
        pump(slot)
    }

    private fun queueCount(slot: Slot, request: EpubUnitSelection, waitMillis: Long) {
        val work = Work.Count(request)
        slot.debounce?.cancel()
        slot.debounce = scope.launch {
            if (waitMillis > 0) delay(waitMillis)
            if (active !== slot || ready?.selected != request || ready?.selecting != false) return@launch
            slot.count = work
            when (slot.running?.work) {
                is Work.Scan -> {
                    slot.scanRequested = true
                    slot.running?.job?.cancel()
                }
                is Work.Browse -> slot.running?.job?.cancel()
                else -> Unit
            }
            pump(slot)
        }
    }

    fun retryVisibleStatistics() {
        val slot = active ?: return
        val view = ready ?: return
        val failed = slot.visible.filter { key ->
            view.statistics[key]?.readFailed == true ||
                key is EpubRowKey.Chapter && view.own[key.id]?.statistic?.readFailed == true
        }
        val ids = failed.mapNotNull { (it as? EpubRowKey.Chapter)?.id }.filterTo(hashSetOf()) {
            view.own[it]?.id == null && view.own[it]?.statistic?.readFailed == true
        }
        slot.attemptedOwn.removeAll(ids)
        publish(view.copy(statistics = view.statistics - failed.toSet(), own = view.own - ids))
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

    // The receiver synchronously accepts ownership by returning true.
    // Rejecting, throwing, or omitting the receiver releases the session here.
    fun confirm(expected: EpubUnitSelection, receive: ((ConfirmedEpubSelection) -> Boolean)?): Boolean {
        val slot = active ?: return false
        val view = ready ?: return false
        val book = slot.book ?: return false
        if (refreshIfChanged(slot, book, view) || !view.canConfirm || view.selected != expected) return false
        val statistics = (view.total as EpubTotal.Measured).value
        val owned = takeBook(slot) ?: return false
        mutable.value = PendingEpubState.Idle
        val result = ConfirmedEpubSelection(slot.source, view.metadata, expected, statistics, owned, io)
        val accepted = try { receive?.invoke(result) == true } catch (_: Exception) { false }
        if (!accepted) dispose { result.release() }
        return accepted
    }

    private fun pump(slot: Slot) {
        val view = ready ?: return
        val book = slot.book ?: return
        if (active !== slot || slot.running != null || refreshIfChanged(slot, book, view)) return
        val work = slot.choice ?: slot.count ?: if (slot.scanRequested) Work.Scan() else browse(slot, view)
        if (work == null) return
        if (work is Work.Scan) slot.scanRequested = false
        lateinit var running: Running
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                execute(slot, running, view, book)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (current(slot, running, book, view)) failWork(slot, work, error)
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
        if (view.onlySelected) return null
        val order = (listOfNotNull(slot.preferred?.let { EpubRowKey.Chapter(it) }) + slot.visible).distinct()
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

    private suspend fun execute(slot: Slot, running: Running, initial: EpubSelectionState, book: EpubSelectionBook) {
        when (val work = running.work) {
            is Work.Choose -> {
                val facts = withContext(indexing) { book.resolveOwns(initial, work.roots) }
                if (current(slot, running, book, initial)) {
                    slot.choice = null
                    applyChoice(slot, checkNotNull(ready), work.intents, facts)
                }
            }
            is Work.Count -> {
                val total = book.countSelection(work.selection)
                if (current(slot, running, book, initial)) applyCount(slot, work, total)
            }
            is Work.Scan -> {
                val result = book.scanSupplements()
                if (current(slot, running, book, initial)) {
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
                val result = withContext(indexing) { book.browseStats(initial, work.keys, work.discoverOwn) }
                if (current(slot, running, book, initial)) {
                    slot.attemptedOwn.addAll(work.discoverOwn)
                    if (slot.preferred?.let(work.discoverOwn::contains) == true) slot.preferred = null
                    val view = checkNotNull(ready)
                    publish(view.copy(own = view.own + result.own,
                        titles = view.titles + result.titles,
                        statistics = mergeStatistics(view, result.statistics)))
                }
            }
        }
    }

    private fun current(slot: Slot, running: Running, book: EpubSelectionBook, view: EpubSelectionState): Boolean {
        if (active !== slot || slot.running !== running || running.job.isCancelled ||
            ready?.version != view.version || refreshIfChanged(slot, book, view)) return false
        return when (val work = running.work) {
            is Work.Choose -> slot.choice === work
            is Work.Count -> slot.count === work && ready?.selected == work.selection
            else -> true
        }
    }

    private fun refreshIfChanged(slot: Slot, book: EpubSelectionBook, view: EpubSelectionState): Boolean {
        val snapshot = book.directorySnapshot
        if (snapshot.version == view.version && snapshot.validated) return false
        slot.choice = null
        slot.count = null
        slot.debounce?.cancel()
        slot.running?.job?.cancel()
        slot.scanRequested = false
        slot.visible = emptyList()
        slot.preferred = null
        slot.attemptedOwn.clear()
        launchLoading(slot) { validate(slot, book, snapshot, previous = view) }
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
                own[id] = EpubOwnBody(null, EpubRowStatistic(ChapterLength.Failed(status), status))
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
                slot.choice = null
                updateSelection(slot, view.copy(selecting = false, pendingChapters = emptySet(), notice = if (stale)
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
                val failures = work.keys.associateWith {
                    EpubRowStatistic(ChapterLength.Failed(ChapterStatus.MISSING_RESOURCE), readFailed = true)
                }
                publish(view.copy(statistics = mergeStatistics(view, failures)))
            }
        }
    }

    private fun mergeStatistics(view: EpubSelectionState, updates: Map<EpubRowKey, EpubRowStatistic>) =
        (view.statistics + updates).entries.toList().takeLast(STATISTICS_LIMIT).associate { it.toPair() }

    private fun publish(view: EpubSelectionState) {
        mutable.value = PendingEpubState.Ready(view)
    }

    companion object {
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
