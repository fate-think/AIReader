package me.aireader.app.epub

import java.io.Closeable
import java.util.Collections
import java.util.TreeMap
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.aireader.app.DocumentCapacity

class EpubBookSession internal constructor(private val archive: EpubArchive, private val book: EpubPackage,
                                           directory: InitialDirectory, private val limits: EpubLimits) : Closeable {
    val metadata = book.metadata
    val manifest: Map<String, EpubManifestItem> = Collections.unmodifiableMap(book.manifest)
    val spine: List<EpubSpineItem> = Collections.unmodifiableList(book.spine)
    val directorySource get() = directorySnapshot.source
    val chapters get() = directorySnapshot.chapters
    val warnings get() = warningsCopy(book.warnings + directoryState.initial.warnings)
    val directorySnapshot: EpubDirectorySnapshot get() = directoryState.snapshot()

    private val mutex = Mutex()
    private val closeLock = Any()
    @Volatile private var closed = false
    private val cache = LinkedHashMap<ContentKey, CachedText>(16, 0.75f, true)
    private var cacheWeight = 0L
    private var contentReads = 0
    private var boundaryBuilds = 0
    private val sessionId = UUID.randomUUID()
    private val indices = spine.filter { it.path != null }.groupBy { it.path }
    private val linearPositions = spine.count { it.linear }
    @Volatile private var directoryState = DirectoryState(directory, 0)

    private data class ContentKey(val path: String, val html: Boolean)
    private data class CachedText(val indexed: IndexedEpubText, val weight: Long)

    private class Entry(val node: EpubChapterNode, val order: Int, val spineIndex: Int?, val ambiguous: Boolean) {
        var subtreeEnd = order + 1
    }

    private data class Location(val boundary: EpubBoundary, val status: ChapterStatus,
                                val warning: EpubWarningCode? = null) {
        val start get() = boundary.position
    }
    private data class AnchorOrders(val first: Int, val last: Int)
    private data class ResourceLocations(val entries: Map<String, Location>, val positions: TreeMap<Int, AnchorOrders>,
                                         val bad: TreeMap<Int, Location>, val length: Int, val title: String?,
                                         val failure: EpubResourceFailure?)
    private data class RangeEnd(val boundary: EpubBoundary, val safeEnd: BookPosition?, val warning: EpubWarning? = null)
    private data class Resolution(val chapter: EpubResolvedChapter, val own: List<ChapterRange>,
                                  val uncertain: List<ChapterRange>, val ownStatus: ChapterStatus)

    private inner class DirectoryState(val initial: InitialDirectory, revision: Int) {
        val version = EpubDirectoryVersion(sessionId, revision)
        @Volatile var validated = initial.source == EpubDirectory.SPINE
        val flat = linkedMapOf<String, Entry>()
        val bySpine = TreeMap<Int, MutableList<Entry>>()
        val unplaced = TreeMap<Int, Entry>()
        val ordered: List<Entry>
        // One compact table per referenced Spine position, with one location per directory node.
        val locations = mutableMapOf<Int, ResourceLocations>()
        var supplements: EpubSupplementScan? = null
        val supplementUnits = mutableMapOf<EpubTextUnitId, EpubTextUnit>()

        init {
            fun add(node: EpubChapterNode) {
                val refs = indices[node.target?.resourcePath].orEmpty()
                val index = if (initial.source == EpubDirectory.SPINE) node.id.substringAfter(':').toInt()
                    else refs.firstOrNull()?.index
                val entry = Entry(node, flat.size, index, initial.source != EpubDirectory.SPINE && refs.size > 1)
                flat[node.id] = entry
                if (index != null) bySpine.getOrPut(index) { mutableListOf() }.add(entry)
                val unknownPosition = node.initialStatus != ChapterStatus.GROUP &&
                    (node.target == null || node.initialStatus == ChapterStatus.MISSING_RESOURCE ||
                        node.initialStatus == ChapterStatus.ENCRYPTED)
                if (entry.ambiguous || index == null && unknownPosition && initial.source != EpubDirectory.SPINE) {
                    unplaced[entry.order] = entry
                }
                node.children.forEach(::add)
                entry.subtreeEnd = flat.size
            }
            initial.nodes.forEach(::add)
            ordered = flat.values.toList()
        }

        fun snapshot() = EpubDirectorySnapshot(version, initial.source, initial.nodes, validated)
    }

    /** Check the provisional directory before retaining UI selections or chapter statistics. */
    suspend fun validateDirectory(): EpubDirectorySnapshot = task { it.directory.snapshot() }

    suspend fun resolveChapters(ids: Set<String>? = null): List<EpubResolvedChapter> {
        val requested = ids?.boundedChapterIds()
        return task { work ->
            (requested ?: work.directory.flat.keys).map { work.chapter(it) }
        }
    }

    suspend fun countChapter(id: String): EpubResolvedChapter = countChapters(setOf(id)).single()

    suspend fun countChapters(ids: Set<String>): List<EpubResolvedChapter> {
        val requested = ids.boundedChapterIds()
        return task { work ->
            requested.sortedBy { work.directory.flat[it]?.spineIndex ?: Int.MAX_VALUE }
                .associateWith { work.countChapter(it) }.let { counts -> requested.map(counts::getValue) }
        }
    }

    /** Units reached by toggling a chapter on. Passing false returns its independent unit only. */
    suspend fun chapterUnits(chapterId: String, includeDescendants: Boolean = true): List<EpubTextUnit> =
        task { it.units(chapterId, includeDescendants) }

    suspend fun countSelection(ids: Set<String>): EpubSelection {
        val requested = ids.boundedChapterIds()
        return task { it.fromChapters(requested, false).selection }
    }

    suspend fun extractSelection(ids: Set<String>): EpubExtraction {
        val requested = ids.boundedChapterIds()
        return task { it.fromChapters(requested, true) }
    }

    suspend fun countSelection(selection: EpubUnitSelection): EpubSelection = select(selection, false).selection

    suspend fun extractSelection(selection: EpubUnitSelection): EpubExtraction = select(selection, true)

    private suspend fun select(selection: EpubUnitSelection, buildText: Boolean): EpubExtraction {
        if (selection.unitIds.size > spine.size + 3 * limits.chapters) throw EpubException(EpubError.LIMIT)
        val snapshot = selection.copy(unitIds = selection.unitIds.toSet())
        return task { it.fromUnits(snapshot, buildText) }
    }

    suspend fun scanSupplements(): EpubSupplementScan = task { it.scanSupplements() }

    suspend fun uncoveredLinearText(): List<EpubSupplement> = scanSupplements().entries

    suspend fun extractSupplement(supplement: EpubSupplement): EpubExtraction =
        extractSelection(EpubUnitSelection(supplement.unit.id.version, setOf(supplement.unit.id)))

    private fun Set<String>.boundedChapterIds(): Set<String> {
        if (size > limits.chapters) throw EpubException(EpubError.LIMIT)
        return toSet()
    }

    internal data class Workload(val contentReads: Int, val boundaryBuilds: Int, val cachedContent: Int,
                                 val cachedWeight: Long, val cachedBoundaryTables: Int)
    internal fun workload(): Workload = synchronized(closeLock) {
        Workload(contentReads, boundaryBuilds, cache.size, cacheWeight, directoryState.locations.size)
    }

    override fun close() {
        synchronized(closeLock) {
            if (closed) return
            closed = true
            cache.clear()
            cacheWeight = 0
            directoryState.locations.clear()
            directoryState.supplements = null
            directoryState.supplementUnits.clear()
            archive.close()
        }
    }

    private suspend fun <T> task(run: suspend (Work) -> T): T = withContext(Dispatchers.Default) {
        val context = currentCoroutineContext()
        val budget = EpubBudget(limits.taskBytes) {
            context.ensureActive()
            if (closed) throw EpubException(EpubError.CLOSED)
        }
        mutex.withLock {
            budget.check()
            try {
                var work = Work(budget, directoryState)
                while (!work.directory.validated) {
                    val previous = work.directory
                    if (work.hasSelectableChapter()) {
                        synchronized(closeLock) {
                            budget.check()
                            previous.validated = true
                        }
                        break
                    }
                    val next = loadDirectory(archive, book, limits, budget, previous.initial)
                    val replacement = DirectoryState(next, previous.version.revision + 1)
                    synchronized(closeLock) {
                        budget.check()
                        previous.locations.clear()
                        directoryState = replacement
                    }
                    work = Work(budget, replacement)
                }
                run(work).also { budget.check() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (closed) throw EpubException(EpubError.CLOSED)
                throw failure
            }
        }
    }

    private suspend fun index(spineIndex: Int, budget: EpubBudget): IndexedEpubText {
        budget.check()
        val item = spine[spineIndex]
        val path = item.path ?: throw EpubException(EpubError.MISSING_RESOURCE)
        if (item.problem == EpubSpineProblem.MISSING_RESOURCE) throw EpubException(EpubError.MISSING_RESOURCE, path)
        if (path in book.encrypted) throw EpubException(EpubError.ENCRYPTED, path)
        if (item.problem != null || item.mediaType !in contentTypes) throw EpubException(EpubError.UNSUPPORTED, path)
        val key = ContentKey(path, item.mediaType == "text/html")
        synchronized(closeLock) { cache[key] }?.let { return it.indexed }
        val raw = archive.read(path, limits.contentBytes, budget)
        synchronized(closeLock) { contentReads++ }
        val indexed = indexEpubText(raw, path, limits, key.html, budget.check)
        synchronized(closeLock) {
            budget.check()
            val size = indexed.cacheWeight(path)
            if (size <= limits.cacheWeight && limits.cacheEntries > 0) {
                cache.put(key, CachedText(indexed, size))?.let { cacheWeight -= it.weight }
                cacheWeight += size
                while (cacheWeight > limits.cacheWeight || cache.size > limits.cacheEntries) {
                    val oldest = cache.entries.iterator()
                    cacheWeight -= oldest.next().value.weight
                    oldest.remove()
                }
            }
        }
        return indexed
    }

    private inner class Work(private val budget: EpubBudget, val directory: DirectoryState) {
        private val resolutions = mutableMapOf<String, Resolution>()
        private val failures = mutableMapOf<Int, EpubResourceFailure>()
        // Retain one working resource even when it exceeds the long-lived LRU budget.
        private var previousKey: ContentKey? = null
        private var previousIndex: IndexedEpubText? = null

        private suspend fun tryIndex(index: Int): IndexedEpubText? {
            budget.check()
            if (index in failures) return null
            val known = synchronized(closeLock) { directory.locations[index]?.failure }
            if (known != null) {
                failures[index] = known
                return null
            }
            val item = spine[index]
            val key = item.path?.let { ContentKey(it, item.mediaType == "text/html") }
            if (item.problem == null && key != null && key == previousKey) return previousIndex
            return try {
                this@EpubBookSession.index(index, budget).also {
                    previousKey = key
                    previousIndex = it
                }
            } catch (failure: EpubException) {
                if (failure.code == EpubError.CLOSED || failure.code == EpubError.LIMIT && failure.resource == null) throw failure
                failures[index] = EpubResourceFailure(index, item.path, failure.code, item.problem)
                null
            }
        }

        private fun chapterStatusFor(error: EpubError) = when (error) {
            EpubError.MISSING_RESOURCE -> ChapterStatus.MISSING_RESOURCE
            EpubError.ENCRYPTED -> ChapterStatus.ENCRYPTED
            EpubError.UNSUPPORTED -> ChapterStatus.UNSUPPORTED
            else -> ChapterStatus.INVALID_TARGET
        }

        private fun invalid(entry: Entry, status: ChapterStatus, warning: EpubWarningCode? = null): Location {
            val kind = when {
                warning == EpubWarningCode.MISSING_ANCHOR -> EpubBoundaryKind.MISSING_ANCHOR
                warning == EpubWarningCode.DUPLICATE_ANCHOR -> EpubBoundaryKind.DUPLICATE_ANCHOR
                status == ChapterStatus.MISSING_RESOURCE -> EpubBoundaryKind.MISSING_RESOURCE
                status == ChapterStatus.ENCRYPTED -> EpubBoundaryKind.ENCRYPTED
                status == ChapterStatus.UNSUPPORTED -> EpubBoundaryKind.UNSUPPORTED
                else -> EpubBoundaryKind.UNKNOWN
            }
            return Location(EpubBoundary(kind, chapterId = entry.node.id), status, warning)
        }

        private suspend fun locationsAt(index: Int): ResourceLocations {
            synchronized(closeLock) { directory.locations[index] }?.let { return it }
            val indexed = if (directory.bySpine[index].orEmpty().any { it.node.initialStatus == ChapterStatus.UNRESOLVED }) {
                tryIndex(index)
            } else null
            val locations = mutableMapOf<String, Location>()
            val positions = TreeMap<Int, AnchorOrders>()
            val bad = TreeMap<Int, Location>()
            for (entry in directory.bySpine[index].orEmpty()) {
                budget.check()
                val fragment = entry.node.target?.fragmentId
                val location = when {
                    entry.node.initialStatus != ChapterStatus.UNRESOLVED -> invalid(entry, entry.node.initialStatus)
                    indexed == null -> invalid(entry, chapterStatusFor(failures.getValue(index).error), EpubWarningCode.UNREADABLE_CONTENT)
                    fragment != null && fragment in indexed.ambiguous ->
                        invalid(entry, ChapterStatus.INVALID_TARGET, EpubWarningCode.DUPLICATE_ANCHOR)
                    fragment != null && fragment !in indexed.anchors ->
                        invalid(entry, ChapterStatus.INVALID_TARGET, EpubWarningCode.MISSING_ANCHOR)
                    else -> {
                        val offset = fragment?.let(indexed.anchors::getValue) ?: 0
                        positions[offset] = AnchorOrders(positions[offset]?.first ?: entry.order, entry.order)
                        Location(EpubBoundary(EpubBoundaryKind.EXACT, BookPosition(index, offset), entry.node.id),
                            ChapterStatus.AVAILABLE)
                    }
                }
                locations[entry.node.id] = location
                if (location.start == null) bad[entry.order] = location
            }
            val title = indexed?.title?.let(::boundedTitle).takeIf { directory.initial.source == EpubDirectory.SPINE }
            val table = ResourceLocations(locations, positions, bad, indexed?.text?.length ?: 0, title, failures[index])
            synchronized(closeLock) {
                budget.check()
                directory.locations[index] = table
                boundaryBuilds++
            }
            return table
        }

        private suspend fun locate(entry: Entry): Location = entry.spineIndex?.let { locationsAt(it).entries.getValue(entry.node.id) }
            ?: invalid(entry, entry.node.initialStatus)

        private fun warning(location: Location, chapterId: String): EpubWarning {
            val culprit = location.boundary.chapterId?.let { directory.flat[it] }
            return EpubWarning(location.warning ?: EpubWarningCode.UNRELIABLE_BOUNDARY,
                culprit?.node?.target?.resourcePath, chapterId, location.boundary.chapterId?.takeUnless { it == chapterId })
        }

        private fun uncertainEnd(entry: Entry, start: BookPosition, index: Int?, location: Location): RangeEnd {
            val cut = index?.takeIf { it > start.spineIndex }?.let { BookPosition(it, 0) }
            return RangeEnd(location.boundary, cut, warning(location, entry.node.id))
        }

        private suspend fun endOf(entry: Entry, start: BookPosition): RangeEnd {
            val linear = spine[start.spineIndex].linear
            val localEnd = BookPosition(start.spineIndex, locationsAt(start.spineIndex).length)
            if (directory.initial.source == EpubDirectory.SPINE) {
                return RangeEnd(EpubBoundary(EpubBoundaryKind.INFERRED, localEnd), localEnd)
            }

            val unplaced = directory.unplaced.ceilingEntry(entry.subtreeEnd)
            for ((index, _) in directory.bySpine.tailMap(start.spineIndex, true)) {
                budget.check()
                if (!linear && index != start.spineIndex) break
                if (spine[index].linear != linear) continue
                val table = locationsAt(index)
                val positions = if (index == start.spineIndex) table.positions.tailMap(start.textOffset, false)
                    else table.positions
                val exact = positions.entries.firstOrNull { (_, orders) ->
                    budget.check()
                    orders.first < entry.order || orders.last >= entry.subtreeEnd
                }
                val badAfter = table.bad.ceilingEntry(entry.subtreeEnd)
                val badBefore = if (index != start.spineIndex || exact != null && exact.value.last < entry.order) {
                    table.bad.firstEntry()?.takeIf { it.key < entry.order }
                } else {
                    val aliasStart = table.positions[start.textOffset]?.first ?: entry.order
                    table.bad.higherEntry(aliasStart)?.takeIf { it.key < entry.order }
                }
                val bad = badBefore ?: badAfter
                if (unplaced != null && (exact == null || unplaced.key < exact.value.last) &&
                    (bad == null || unplaced.key < bad.key)) {
                    // Before crossing into another file, the next placed directory node can still
                    // establish an earlier end. An unplaced target cannot establish a safe prefix.
                    if (exact != null || index != start.spineIndex || linear && directory.bySpine.higherKey(index) == null) {
                        return uncertainEnd(entry, start, null, invalid(unplaced.value, unplaced.value.node.initialStatus))
                    }
                }
                if (bad != null && (badBefore != null || exact == null || bad.key < exact.value.last ||
                        exact.value.last < entry.order)) {
                    val culprit = directory.ordered[bad.key]
                    return uncertainEnd(entry, start, index.takeUnless { culprit.ambiguous }, bad.value)
                }
                if (exact != null) {
                    val position = BookPosition(index, exact.key)
                    val outsideOrder = if (exact.value.first < entry.order) exact.value.first else exact.value.last
                    return RangeEnd(EpubBoundary(EpubBoundaryKind.EXACT, position,
                        directory.ordered[outsideOrder].node.id), position)
                }
            }
            if (unplaced != null) return uncertainEnd(entry, start, null, invalid(unplaced.value, unplaced.value.node.initialStatus))
            val end = if (linear) BookPosition(spine.size, 0) else localEnd
            return RangeEnd(EpubBoundary(if (linear) EpubBoundaryKind.BOOK_END else EpubBoundaryKind.INFERRED, end), end)
        }

        suspend fun hasSelectableChapter(): Boolean {
            // Look for a safe leaf first. A linked parent can still qualify via independent text.
            for (entry in directory.ordered.asSequence().filter { it.node.children.isEmpty() } +
                directory.ordered.asSequence().filter { it.node.children.isNotEmpty() }) {
                budget.check()
                if (entry.node.initialStatus != ChapterStatus.UNRESOLVED) continue
                val start = locate(entry).start ?: continue
                val end = endOf(entry, start).safeEnd ?: continue
                val ranges = if (entry.node.children.isEmpty() && start < end) {
                    listOf(ChapterRange(start, end, spine[start.spineIndex].linear))
                } else resolve(entry).own
                for (range in ranges) {
                    val last = range.endExclusive.spineIndex - if (range.endExclusive.textOffset == 0) 1 else 0
                    for (i in range.start.spineIndex..minOf(last, spine.lastIndex)) {
                        budget.check()
                        if (range.linearOnly && !spine[i].linear) continue
                        val length = tryIndex(i)?.text?.length ?: continue
                        val from = if (i == range.start.spineIndex) range.start.textOffset else 0
                        val to = if (i == range.endExclusive.spineIndex) range.endExclusive.textOffset else length
                        if (minOf(to, length) > from) return true
                    }
                }
            }
            return false
        }

        private suspend fun resolve(entry: Entry): Resolution {
            budget.check()
            val id = entry.node.id
            resolutions[id]?.let { return it }
            val origin = locate(entry)
            val start = origin.start
            val ownPath = entry.node.target?.resourcePath
            val notes = mutableListOf<EpubWarning>()
            origin.warning?.let { notes.add(warning(origin, id)) }
            val children = entry.node.children.map { resolve(directory.flat.getValue(it.id)) }
            val childRanges = mergeRanges(children.flatMap { it.chapter.ranges })
            notes.addAll(children.flatMap { it.chapter.warnings })
            val uncertain = children.flatMap { it.uncertain }.toMutableList()
            var own = emptyList<ChapterRange>()
            var introduction: ChapterRange? = null
            var end: RangeEnd? = null
            var state = origin.status
            var ownStatus = origin.status
            if (start != null) {
                val linear = spine[start.spineIndex].linear
                val limit = endOf(entry, start)
                end = limit
                limit.warning?.let(notes::add)
                if (limit.boundary.kind == EpubBoundaryKind.BOOK_END) {
                    notes.add(EpubWarning(EpubWarningCode.INFERRED_END, ownPath, id))
                }
                val table = locationsAt(start.spineIndex)
                val orders = table.positions[start.textOffset]
                if (orders != null && orders.first != orders.last) notes.add(EpubWarning(EpubWarningCode.SHARED_START, ownPath, id))
                val prior = directory.ordered.getOrNull(entry.order - 1)
                if (prior != null && prior.subtreeEnd <= entry.order && prior.spineIndex != null &&
                    prior.spineIndex >= start.spineIndex && spine[prior.spineIndex].linear == linear &&
                    locate(prior).start?.let { it > start } == true) {
                    notes.add(EpubWarning(EpubWarningCode.OUT_OF_ORDER, ownPath, id))
                }

                val stop = limit.safeEnd
                val compatible = childRanges.filter { it.linearOnly == linear && (linear || it.start.spineIndex == start.spineIndex) }
                val conflicts = compatible.any { it.start < start || limit.warning == null && stop != null && it.endExclusive > stop }
                val missingChild = children.any { it.chapter.status !in setOf(ChapterStatus.AVAILABLE, ChapterStatus.NO_TEXT) }
                if (conflicts) notes.add(EpubWarning(EpubWarningCode.OUT_OF_ORDER, ownPath, id))
                if (stop != null && start < stop && !conflicts) {
                    val trusted = if (missingChild) {
                        // A broken descendant can own any part after its earliest possible start.
                        minOf(stop, firstPossibleChild(entry, start, linear, stop))
                    } else stop
                    if (trusted > start) own = subtractChildRanges(ChapterRange(start, trusted, linear), compatible)
                    if (trusted < stop) uncertain.add(ChapterRange(trusted, stop, linear))
                    if (children.isNotEmpty() && compatible.any { it.start > start }) {
                        introduction = own.firstOrNull { it.start == start }
                    }
                }
                if (limit.warning != null || conflicts) {
                    val from = if (conflicts) start else stop ?: start
                    val until = if (linear) BookPosition(spine.size, 0) else BookPosition(start.spineIndex, table.length)
                    if (from < until) uncertain.add(ChapterRange(from, until, linear))
                }
                ownStatus = when {
                    limit.warning != null || missingChild || conflicts ->
                        if (own.isEmpty()) ChapterStatus.UNRELIABLE_BOUNDARY else if (limit.warning != null) ChapterStatus.PARTIAL
                        else ChapterStatus.AVAILABLE
                    own.isEmpty() -> ChapterStatus.NO_TEXT
                    else -> ChapterStatus.AVAILABLE
                }
                state = when {
                    limit.warning != null || missingChild || conflicts ->
                        if (own.isEmpty() && childRanges.isEmpty()) ChapterStatus.UNRELIABLE_BOUNDARY else ChapterStatus.PARTIAL
                    own.isEmpty() && childRanges.isEmpty() -> ChapterStatus.NO_TEXT
                    else -> ChapterStatus.AVAILABLE
                }
            } else if (origin.status == ChapterStatus.GROUP) {
                state = when {
                    children.all { it.chapter.status == ChapterStatus.NO_TEXT } -> ChapterStatus.NO_TEXT
                    children.all { it.chapter.status in setOf(ChapterStatus.AVAILABLE, ChapterStatus.NO_TEXT) } ->
                        ChapterStatus.AVAILABLE
                    childRanges.isEmpty() -> ChapterStatus.INVALID_TARGET
                    else -> ChapterStatus.PARTIAL
                }
            } else if (childRanges.isNotEmpty()) {
                state = ChapterStatus.PARTIAL
            }
            if (state == ChapterStatus.NO_TEXT) notes.add(EpubWarning(EpubWarningCode.NO_TEXT, ownPath, id))
            val ranges = mergeRanges(own + childRanges)
            val title = if (directory.initial.source == EpubDirectory.SPINE && entry.spineIndex != null) {
                locationsAt(entry.spineIndex).title ?: entry.node.title
            } else entry.node.title
            val chapter = EpubResolvedChapter(id, title, state, ranges, introduction, warningsCopy(notes), when (state) {
                ChapterStatus.AVAILABLE, ChapterStatus.PARTIAL -> ChapterLength.Unknown
                ChapterStatus.NO_TEXT -> ChapterLength.Empty
                else -> ChapterLength.Failed(state)
            }, origin.boundary.takeUnless { origin.status == ChapterStatus.GROUP }, end?.boundary,
                version = directory.version,
                failedResources = entry.spineIndex?.let { knownFailure(it) }?.let { listOf(it) }.orEmpty())
            return Resolution(chapter, own, mergeRanges(uncertain), ownStatus).also { resolutions[id] = it }
        }

        private suspend fun firstPossibleChild(entry: Entry, start: BookPosition, linear: Boolean, end: BookPosition): BookPosition {
            var earliest = end
            for (i in entry.order + 1 until entry.subtreeEnd) {
                budget.check()
                val child = directory.ordered[i]
                if (child.node.initialStatus == ChapterStatus.GROUP) continue
                val at = child.spineIndex
                if (at != null && spine[at].linear != linear) continue
                val position = locate(child).start ?: when {
                    at == null || child.ambiguous -> start
                    else -> BookPosition(at, 0).coerceAtLeast(start)
                }
                if (position <= start) return start
                earliest = minOf(earliest, position)
            }
            return earliest
        }

        suspend fun chapter(id: String): EpubResolvedChapter = directory.flat[id]?.let { resolve(it).chapter }
            ?: EpubResolvedChapter(id, id, ChapterStatus.INVALID_TARGET, emptyList(),
                warnings = listOf(EpubWarning(EpubWarningCode.INVALID_TARGET, chapterId = id)),
                length = ChapterLength.Failed(ChapterStatus.INVALID_TARGET), version = directory.version)

        suspend fun countChapter(id: String): EpubResolvedChapter {
            val resolved = chapter(id)
            val count = fromChapters(setOf(id), false).selection
            val status = when (count.completeness) {
                EpubCompleteness.COMPLETE -> ChapterStatus.AVAILABLE
                EpubCompleteness.PARTIAL -> ChapterStatus.PARTIAL
                EpubCompleteness.NO_TEXT -> ChapterStatus.NO_TEXT
                EpubCompleteness.UNRELIABLE_BOUNDARY -> ChapterStatus.UNRELIABLE_BOUNDARY
                EpubCompleteness.UNAVAILABLE -> if (count.unavailable[id] == ChapterStatus.PARTIAL) {
                    count.failedResources.firstOrNull()?.let { chapterStatusFor(it.error) } ?: ChapterStatus.INVALID_TARGET
                } else count.unavailable[id] ?: resolved.status
            }
            return resolved.copy(status = status, warnings = count.warnings, capacity = count.capacity,
                failedResources = count.failedResources, length = when (status) {
                ChapterStatus.NO_TEXT -> ChapterLength.Empty
                ChapterStatus.PARTIAL -> ChapterLength.Partial(count.length)
                ChapterStatus.AVAILABLE -> ChapterLength.Counted(count.utf16Length, count.displayCharacterCount)
                else -> ChapterLength.Failed(status)
            })
        }

        private suspend fun unit(entry: Entry): EpubTextUnit? {
            val (chapter, own, _, status) = resolve(entry)
            if (own.isEmpty() && (status == ChapterStatus.GROUP ||
                    status == ChapterStatus.NO_TEXT && entry.node.children.isNotEmpty())) return null
            return EpubTextUnit(EpubTextUnitId(directory.version, entry.node.id), entry.node.id, own,
                status, chapter.warnings.filter { it.chapterId == entry.node.id },
                chapter.warnings.any { it.chapterId == entry.node.id && it.code == EpubWarningCode.SHARED_START })
        }

        suspend fun units(id: String, descendants: Boolean): List<EpubTextUnit> {
            val entry = directory.flat[id] ?: throw EpubException(EpubError.STALE_SELECTION)
            val end = if (descendants) entry.subtreeEnd else entry.order + 1
            return (entry.order until end)
                .mapNotNull { unit(directory.ordered[it]) }
        }

        suspend fun fromUnits(request: EpubUnitSelection, buildText: Boolean): EpubExtraction {
            if (request.version != directory.version) throw EpubException(EpubError.STALE_SELECTION)
            val units = request.unitIds.map { id ->
                budget.check()
                if (id.version != request.version) throw EpubException(EpubError.STALE_SELECTION)
                val supplemental = synchronized(closeLock) { directory.supplementUnits[id] }
                supplemental ?: directory.flat[id.key]?.let { unit(it) } ?: throw EpubException(EpubError.STALE_SELECTION)
            }
            return selection(units.mapNotNull { it.chapterId }.toSet(), units, emptyMap(), buildText)
        }

        suspend fun fromChapters(ids: Set<String>, buildText: Boolean): EpubExtraction {
            val units = linkedMapOf<EpubTextUnitId, EpubTextUnit>()
            val unavailable = linkedMapOf<String, ChapterStatus>()
            // Normalize overlapping subtrees before expanding their units.
            var through = -1
            for (id in ids.sortedBy { directory.flat[it]?.order ?: Int.MAX_VALUE }) {
                val entry = directory.flat[id]
                if (entry == null) { unavailable[id] = ChapterStatus.INVALID_TARGET; continue }
                val resolved = resolve(entry).chapter
                if (resolved.status !in setOf(ChapterStatus.AVAILABLE, ChapterStatus.NO_TEXT)) unavailable[id] = resolved.status
                for (i in maxOf(entry.order, through) until entry.subtreeEnd) {
                    unit(directory.ordered[i])?.let { units[it.id] = it }
                }
                through = maxOf(through, entry.subtreeEnd)
            }
            return selection(ids, units.values, unavailable, buildText, rollUpChapters = true)
        }

        suspend fun scanSupplements(): EpubSupplementScan {
            synchronized(closeLock) { directory.supplements }?.let { return it }
            val chapters = directory.ordered.map { resolve(it) }
            val covered = expand(chapters.flatMap { it.chapter.ranges }.filter { it.linearOnly })
            val unknown = expand(chapters.flatMap { it.uncertain }.filter { it.linearOnly }).keys.toMutableSet()
            val badPaths = mutableSetOf<String>()
            var unplacedTarget = false
            for (entry in directory.ordered) {
                budget.check()
                val loc = locate(entry)
                if (loc.start != null || loc.status == ChapterStatus.GROUP) continue
                if (entry.spineIndex == null && entry.order in directory.unplaced) {
                    unplacedTarget = true
                    break
                }
                entry.node.target?.resourcePath?.let(badPaths::add)
            }
            // A target with no reliable placement cannot authorize any uncovered gaps.
            if (unplacedTarget) spine.filter { it.linear }.mapTo(unknown) { it.index }
            else for (path in badPaths) for (item in indices[path].orEmpty()) if (item.linear) unknown.add(item.index)
            val supplements = mutableListOf<EpubSupplement>()
            for (item in spine) {
                budget.check()
                if (!item.linear) continue
                val indexed = tryIndex(item.index) ?: continue
                if (item.index in unknown) continue
                var offset = 0
                fun add(end: Int) {
                    if (offset >= end) return
                    val slice = EpubResourceSlice(item.index, offset, end)
                    val range = ChapterRange(BookPosition(item.index, offset), BookPosition(item.index, end))
                    val id = EpubTextUnitId(directory.version, "supplement:${item.index}:$offset:$end")
                    val unit = EpubTextUnit(id, null, listOf(range), ChapterStatus.AVAILABLE, emptyList())
                    supplements.add(EpubSupplement(indexed.title?.let(::boundedTitle) ?: item.path.orEmpty(), slice, unit))
                }
                for ((start, end) in covered[item.index].orEmpty()) {
                    add(start.coerceAtMost(indexed.text.length))
                    offset = end.coerceAtMost(indexed.text.length)
                }
                add(indexed.text.length)
            }
            val failed = failures.values.filter { spine[it.spineIndex].linear }.sortedBy { it.spineIndex }
            val result = EpubSupplementScan(directory.version, supplements.toList(), failed.isEmpty() && unknown.isEmpty(),
                failed, unknown.toSet(), warningsCopy(book.warnings + directory.initial.warnings +
                    chapters.flatMap { it.chapter.warnings } + failed.map { EpubWarning(EpubWarningCode.UNREADABLE_CONTENT, it.path) }))
            synchronized(closeLock) {
                budget.check()
                supplements.forEach { directory.supplementUnits[it.unit.id] = it.unit }
                directory.supplements = result
            }
            return result
        }

        private fun expand(ranges: List<ChapterRange>): Map<Int, List<Pair<Int, Int>>> {
            val slices = TreeMap<Int, MutableList<Pair<Int, Int>>>()
            for (range in mergeRanges(ranges)) {
                val last = range.endExclusive.spineIndex - if (range.endExclusive.textOffset == 0) 1 else 0
                for (i in range.start.spineIndex..minOf(last, spine.lastIndex)) {
                    budget.check()
                    if (range.linearOnly && !spine[i].linear) continue
                    val start = if (i == range.start.spineIndex) range.start.textOffset else 0
                    val end = if (i == range.endExclusive.spineIndex) range.endExclusive.textOffset else Int.MAX_VALUE
                    if (end > start) slices.getOrPut(i) { mutableListOf() }.add(start to end)
                }
            }
            return slices.mapValues { (_, spans) ->
                val joined = ArrayList<Pair<Int, Int>>()
                for (span in spans.sortedBy { it.first }) {
                    val previous = joined.lastOrNull()
                    if (previous != null && span.first <= previous.second) {
                        joined[joined.lastIndex] = previous.first to maxOf(span.second, previous.second)
                    } else joined.add(span)
                }
                joined
            }
        }

        private suspend fun selection(ids: Set<String>, units: Collection<EpubTextUnit>,
                                      problems: Map<String, ChapterStatus>, buildText: Boolean,
                                      rollUpChapters: Boolean = false): EpubExtraction {
            val unavailable = problems.toMutableMap()
            val notes = (book.warnings + directory.initial.warnings).toMutableList()
            for ((id, reason) in problems) {
                if (reason == ChapterStatus.INVALID_TARGET && id !in directory.flat) {
                    notes.add(EpubWarning(EpubWarningCode.INVALID_TARGET, chapterId = id))
                }
            }
            for (unit in units) {
                notes.addAll(unit.warnings)
                if (unit.status !in setOf(ChapterStatus.AVAILABLE, ChapterStatus.NO_TEXT)) {
                    unit.chapterId?.let { unavailable.putIfAbsent(it, unit.status) }
                }
            }
            val requested = expand(units.flatMap { it.ranges })
            val slices = ArrayList<EpubResourceSlice>()
            val failed = TreeMap<Int, EpubResourceFailure>()
            var output = if (buildText) StringBuilder() else null
            var count = 0L
            var trailing = 0
            var wholeLinear = if (directory.initial.source == EpubDirectory.SPINE) units.count { unit ->
                val index = unit.chapterId?.let { directory.flat[it]?.spineIndex }
                unit.status == ChapterStatus.NO_TEXT && index != null && spine[index].linear
            } else 0
            for ((index, spans) in requested) {
                val source = tryIndex(index)
                if (source == null) {
                    failed[index] = failures.getValue(index)
                    notes.add(EpubWarning(EpubWarningCode.UNREADABLE_CONTENT, spine[index].path))
                    continue
                }
                if (spine[index].linear && spans.size == 1 && spans[0].first == 0 &&
                    spans[0].second >= source.text.length) wholeLinear++
                for ((start, bound) in spans) {
                    budget.check()
                    val end = if (bound == Int.MAX_VALUE) source.text.length else bound
                    if (start == end) continue
                    if (end > source.text.length || start > end || !codePointBoundary(source.text, start) ||
                        !codePointBoundary(source.text, end)) throw EpubException(EpubError.INVALID_CONTENT, spine[index].path)
                    val leading = (start until minOf(end, start + 2)).takeWhile { source.text[it] == '\n' }.size
                    val separator = if (count == 0L) 0 else (2 - trailing - leading).coerceAtLeast(0)
                    count += separator + (end - start).toLong()
                    if (count > limits.selectionChars) output = null
                    output?.let {
                        repeat(separator) { _ -> it.append('\n') }
                        it.append(source.text, start, end)
                    }
                    trailing = (maxOf(start, end - 2) until end).reversed().takeWhile { source.text[it] == '\n' }.size
                    slices.add(EpubResourceSlice(index, start, end))
                }
            }
            val failedLinear = TreeMap(failed.filterKeys { spine[it].linear })
            val failedAuxiliary = TreeMap(failed.filterKeys { !spine[it].linear })
            for (unit in units) {
                val id = unit.chapterId ?: continue
                for (range in unit.ranges) {
                    val source = if (range.linearOnly) failedLinear else failedAuxiliary
                    val failure = source.ceilingEntry(range.start.spineIndex) ?: continue
                    if (BookPosition(failure.key, 0) < range.endExclusive) unavailable[id] = ChapterStatus.PARTIAL
                }
                val entry = directory.flat.getValue(id)
                val index = entry.spineIndex ?: continue
                val failure = failures[index] ?: knownFailure(index)
                if (unit.status !in setOf(ChapterStatus.AVAILABLE, ChapterStatus.NO_TEXT) && failure != null) {
                    failed[index] = failure
                }
            }
            for (id in ids.takeIf { rollUpChapters }.orEmpty()) {
                val entry = directory.flat[id] ?: continue
                val ranges = resolve(entry).chapter.ranges
                if (ranges.any { range ->
                        val hit = (if (range.linearOnly) failedLinear else failedAuxiliary)
                            .ceilingKey(range.start.spineIndex)
                        hit != null && BookPosition(hit, 0) < range.endExclusive
                    }) unavailable[id] = ChapterStatus.PARTIAL
            }
            for (note in notes) {
                val index = note.relatedChapterId?.let { directory.flat[it]?.spineIndex } ?: continue
                (failures[index] ?: knownFailure(index))?.let { failed[index] = it }
            }
            val unreliable = unavailable.values.any { it == ChapterStatus.UNRELIABLE_BOUNDARY }
            val incomplete = unavailable.isNotEmpty() || failed.isNotEmpty()
            val completeness = when {
                count > 0L && incomplete -> EpubCompleteness.PARTIAL
                count > 0L -> EpubCompleteness.COMPLETE
                unreliable -> EpubCompleteness.UNRELIABLE_BOUNDARY
                incomplete -> EpubCompleteness.UNAVAILABLE
                else -> EpubCompleteness.NO_TEXT
            }
            val capacity = when {
                count > limits.selectionChars -> EpubCapacity.EXCEEDS_TOTAL
                incomplete -> EpubCapacity.UNKNOWN
                !DocumentCapacity.fitsEditor(count) -> EpubCapacity.NEEDS_SPLIT
                else -> EpubCapacity.FITS_EDITOR
            }
            val status = when (completeness) {
                EpubCompleteness.PARTIAL -> EpubSelectionStatus.PARTIAL
                EpubCompleteness.NO_TEXT -> EpubSelectionStatus.NO_TEXT
                EpubCompleteness.UNAVAILABLE, EpubCompleteness.UNRELIABLE_BOUNDARY -> EpubSelectionStatus.UNAVAILABLE
                EpubCompleteness.COMPLETE -> if (capacity == EpubCapacity.EXCEEDS_TOTAL) EpubSelectionStatus.TOO_LARGE
                    else EpubSelectionStatus.COMPLETE
            }
            return EpubExtraction(EpubSelection(ids, slices, EpubTextLength(count, count), status, unavailable,
                warningsCopy(notes), completeness, capacity, failed.values.toList(), directory.version,
                linearPositions > 0 && wholeLinear == linearPositions && !incomplete),
                output?.takeIf { count > 0 }?.toString())
        }

        private fun knownFailure(index: Int): EpubResourceFailure? {
            synchronized(closeLock) { directory.locations[index]?.failure }?.let { return it }
            val item = spine[index]
            val error = when (item.problem) {
                EpubSpineProblem.UNMAPPED_ID, EpubSpineProblem.MISSING_RESOURCE -> EpubError.MISSING_RESOURCE
                EpubSpineProblem.ENCRYPTED -> EpubError.ENCRYPTED
                EpubSpineProblem.UNSUPPORTED_MEDIA, EpubSpineProblem.BROKEN_FALLBACK,
                EpubSpineProblem.FALLBACK_CYCLE -> EpubError.UNSUPPORTED
                null -> return null
            }
            return EpubResourceFailure(index, item.path, error, item.problem)
        }
    }
}

private fun codePointBoundary(text: String, offset: Int): Boolean =
    offset == 0 || offset == text.length || !Character.isLowSurrogate(text[offset]) ||
        !Character.isHighSurrogate(text[offset - 1])

private fun boundedTitle(title: String): String {
    val limit = 256
    if (title.length <= limit) return title
    return title.take(if (codePointBoundary(title, limit)) limit else limit - 1)
}

internal fun subtractChildRanges(range: ChapterRange, covered: List<ChapterRange>): List<ChapterRange> {
    val result = mutableListOf<ChapterRange>()
    var position = range.start
    for (child in covered) {
        if (child.endExclusive <= position) continue
        val end = minOf(child.start, range.endExclusive)
        if (position < end) result.add(ChapterRange(position, end, range.linearOnly))
        position = maxOf(position, child.endExclusive)
        if (position >= range.endExclusive) return result
    }
    if (position < range.endExclusive) result.add(ChapterRange(position, range.endExclusive, range.linearOnly))
    return result
}

internal fun IndexedEpubText.cacheWeight(path: String): Long = 64L + path.length + text.length +
    (title?.length ?: 0) + anchors.keys.sumOf { it.length + 32L } + ambiguous.sumOf { it.length + 32L }

internal fun mergeRanges(ranges: List<ChapterRange>): List<ChapterRange> {
    val merged = ArrayList<ChapterRange>()
    for (group in ranges.groupBy { it.linearOnly }.values) {
        var previous: ChapterRange? = null
        for (range in group.sortedBy { it.start }) {
            val pending = previous
            // Distinct auxiliary resources never form a continuous range.
            previous = if (pending != null && range.start <= pending.endExclusive &&
                (range.linearOnly || pending.start.spineIndex == range.start.spineIndex)) {
                pending.copy(endExclusive = maxOf(pending.endExclusive, range.endExclusive))
            } else {
                if (pending != null) merged.add(pending)
                range
            }
        }
        previous?.let { merged.add(it) }
    }
    return merged.sortedBy { it.start }
}
