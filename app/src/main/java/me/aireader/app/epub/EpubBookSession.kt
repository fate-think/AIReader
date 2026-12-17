package me.aireader.app.epub

import java.io.Closeable
import java.util.TreeMap
import java.util.TreeSet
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
    val manifest = book.manifest
    val spine = book.spine
    val directorySource = directory.source
    val chapters = directory.nodes
    val warnings = warningsCopy(book.warnings + directory.warnings)
    private val mutex = Mutex()
    private val cache = LinkedHashMap<String, IndexedEpubText>(16, 0.75f, true)
    private var cacheWeight = 0L
    private val closeLock = Any()
    @Volatile private var closed = false
    private val flat = linkedMapOf<String, Entry>()
    private val bySpine = TreeMap<Int, MutableList<Entry>>()
    private val ordered: List<Entry>

    private class Entry(val node: EpubChapterNode, val order: Int, val spineIndex: Int?) {
        var subtreeEnd = order + 1
    }

    init {
        val indices = spine.filter { it.path != null }.groupBy { it.path }
        fun add(node: EpubChapterNode) {
            val index = if (directorySource == EpubDirectory.SPINE) node.id.substringAfter(':').toInt()
                else indices[node.target?.resourcePath]?.singleOrNull()?.index
            val entry = Entry(node, flat.size, index)
            flat[node.id] = entry
            if (index != null && node.initialStatus == ChapterStatus.UNRESOLVED) {
                bySpine.getOrPut(index) { mutableListOf() }.add(entry)
            }
            node.children.forEach(::add)
            entry.subtreeEnd = flat.size
        }
        chapters.forEach(::add)
        ordered = flat.values.toList()
    }

    /** Resolves anchors and range metadata. Null requests the full directory; a subset stays lazy. */
    suspend fun resolveChapters(ids: Set<String>? = null): List<EpubResolvedChapter> {
        if (ids != null && ids.size > limits.chapters) throw EpubException(EpubError.LIMIT)
        val selection = ids?.toSet() ?: flat.keys
        return task { work ->
            selection.map { id ->
                flat[id]?.let { work.resolve(it) }
                    ?: EpubResolvedChapter(id, id, ChapterStatus.INVALID_TARGET, emptyList(),
                        warnings = listOf(EpubWarning(EpubWarningCode.INVALID_TARGET, chapterId = id)),
                        length = ChapterLength.Failed(ChapterStatus.INVALID_TARGET))
            }
        }
    }

    suspend fun countChapter(id: String): EpubResolvedChapter = task { work ->
        val entry = flat[id] ?: return@task EpubResolvedChapter(id, id, ChapterStatus.INVALID_TARGET, emptyList(),
            length = ChapterLength.Failed(ChapterStatus.INVALID_TARGET))
        val resolved = work.resolve(entry)
        val count = work.selection(setOf(id), buildText = false).selection
        resolved.copy(status = when (count.status) {
            EpubSelectionStatus.PARTIAL -> ChapterStatus.PARTIAL
            EpubSelectionStatus.NO_TEXT -> ChapterStatus.NO_TEXT
            EpubSelectionStatus.UNAVAILABLE -> count.unavailable[id] ?: resolved.status
            else -> resolved.status
        }, warnings = count.warnings, length = when (count.status) {
            EpubSelectionStatus.NO_TEXT -> ChapterLength.Empty
            EpubSelectionStatus.UNAVAILABLE -> ChapterLength.Failed(count.unavailable[id] ?: resolved.status)
            else -> ChapterLength.Counted(count.characters)
        })
    }

    suspend fun countSelection(ids: Set<String>): EpubSelection = select(ids, buildText = false).selection

    suspend fun extractSelection(ids: Set<String>): EpubExtraction = select(ids, buildText = true)

    private suspend fun select(ids: Set<String>, buildText: Boolean): EpubExtraction {
        if (ids.size > limits.chapters) throw EpubException(EpubError.LIMIT)
        val selection = ids.toSet()
        return task { it.selection(selection, buildText) }
    }

    /** Gap entries are separate from the publisher's directory. They use the same offset model. */
    suspend fun uncoveredLinearText(): List<EpubSupplement> = task { work ->
        val resolved = flat.values.flatMap { work.resolve(it).ranges }.filter { it.linearOnly }
        val covered = work.expand(resolved)
        val supplements = mutableListOf<EpubSupplement>()
        for (item in spine) {
            if (!item.linear) continue
            val indexed = work.tryIndex(item.index) ?: continue
            var offset = 0
            for ((start, end) in covered[item.index].orEmpty()) {
                val boundedStart = start.coerceAtMost(indexed.text.length)
                if (offset < boundedStart) supplements.add(EpubSupplement(indexed.title ?: item.path.orEmpty(),
                    EpubResourceSlice(item.index, offset, boundedStart)))
                offset = end.coerceAtMost(indexed.text.length)
            }
            if (offset < indexed.text.length) supplements.add(EpubSupplement(indexed.title ?: item.path.orEmpty(),
                EpubResourceSlice(item.index, offset, indexed.text.length)))
        }
        supplements
    }

    /** Statistics and extraction for separate entries returned by uncoveredLinearText. */
    suspend fun extractSupplement(supplement: EpubSupplement): EpubExtraction = task { work ->
        val slice = supplement.slice
        val indexed = work.tryIndex(slice.spineIndex)
        if (indexed == null || slice.start < 0 || slice.endExclusive > indexed.text.length ||
            slice.start >= slice.endExclusive || !codePointBoundary(indexed.text, slice.start) ||
            !codePointBoundary(indexed.text, slice.endExclusive)) throw EpubException(EpubError.INVALID_CONTENT)
        val length = (slice.endExclusive - slice.start).toLong()
        val oversized = length > limits.selectionChars
        EpubExtraction(EpubSelection(emptySet(), listOf(slice), length,
            if (oversized) EpubSelectionStatus.TOO_LARGE else EpubSelectionStatus.COMPLETE,
            emptyMap(), warnings, DocumentCapacity.fitsEditor(length)),
            if (oversized) null else indexed.text.substring(slice.start, slice.endExclusive))
    }

    override fun close() {
        synchronized(closeLock) {
            if (closed) return
            closed = true
            cache.clear()
            cacheWeight = 0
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
            try { run(Work(budget)).also { budget.check() } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (closed) throw EpubException(EpubError.CLOSED)
                throw failure
            }
        }
    }

    private fun weight(indexed: IndexedEpubText): Long = indexed.text.length.toLong() +
        indexed.anchors.keys.sumOf { it.length + 32L } + indexed.ambiguous.sumOf { it.length + 32L }

    private suspend fun index(spineIndex: Int, budget: EpubBudget): IndexedEpubText {
        budget.check()
        val item = spine.getOrNull(spineIndex) ?: throw EpubException(EpubError.MISSING_RESOURCE)
        val path = item.path ?: throw EpubException(EpubError.MISSING_RESOURCE)
        if (path in book.encrypted) throw EpubException(EpubError.ENCRYPTED, path)
        if (item.mediaType !in contentTypes) throw EpubException(EpubError.UNSUPPORTED, path)
        synchronized(closeLock) { cache[path] }?.let { return it }
        val indexed = indexEpubText(archive.read(path, limits.contentBytes, budget), path, limits, budget.check)
        synchronized(closeLock) {
            budget.check()
            val size = weight(indexed)
            if (size <= limits.cacheWeight && limits.cacheEntries > 0) {
                cache[path] = indexed
                cacheWeight += size
                while (cacheWeight > limits.cacheWeight || cache.size > limits.cacheEntries) {
                    val oldest = cache.entries.iterator()
                    cacheWeight -= weight(oldest.next().value)
                    oldest.remove()
                }
            }
        }
        return indexed
    }

    private data class Location(val start: BookPosition?, val status: ChapterStatus,
                                val warning: EpubWarningCode? = null, val title: String? = null,
                                val resourceEnd: Int? = null)
    private data class Boundary(val firstOrder: Int, val lastOrder: Int, val chapters: Int)
    private data class LocalSpan(val start: Int, val end: Int)

    private inner class Work(private val budget: EpubBudget) {
        private val locations = mutableMapOf<String, Location>()
        private val resolved = mutableMapOf<String, EpubResolvedChapter>()
        private val failures = mutableMapOf<Int, ChapterStatus>()
        private val boundaries = mutableMapOf<Int, TreeMap<Int, Boundary>>()

        suspend fun tryIndex(index: Int): IndexedEpubText? {
            if (index in failures) return null
            return try { this@EpubBookSession.index(index, budget) }
            catch (failure: EpubException) {
                if (failure.code == EpubError.CLOSED || failure.code == EpubError.LIMIT && failure.resource == null) throw failure
                failures[index] = when (failure.code) {
                    EpubError.MISSING_RESOURCE -> ChapterStatus.MISSING_RESOURCE
                    EpubError.ENCRYPTED -> ChapterStatus.ENCRYPTED
                    EpubError.UNSUPPORTED -> ChapterStatus.UNSUPPORTED
                    else -> ChapterStatus.INVALID_TARGET
                }
                null
            }
        }

        private suspend fun locate(entry: Entry): Location {
            locations[entry.node.id]?.let { return it }
            val index = entry.spineIndex
            val initial = entry.node.initialStatus
            val result = if (index == null || initial != ChapterStatus.UNRESOLVED) Location(null, initial)
            else {
                val resource = tryIndex(index)
                val fragment = entry.node.target?.fragmentId
                when {
                    resource == null -> Location(null, failures.getValue(index), EpubWarningCode.UNREADABLE_CONTENT)
                    fragment == null -> Location(BookPosition(index, 0), ChapterStatus.AVAILABLE,
                        title = resource.title, resourceEnd = resource.text.length)
                    fragment in resource.ambiguous -> Location(null, ChapterStatus.INVALID_TARGET, EpubWarningCode.DUPLICATE_ANCHOR)
                    fragment !in resource.anchors -> Location(null, ChapterStatus.INVALID_TARGET, EpubWarningCode.MISSING_ANCHOR)
                    else -> Location(BookPosition(index, resource.anchors.getValue(fragment)), ChapterStatus.AVAILABLE,
                        resourceEnd = resource.text.length)
                }
            }
            locations[entry.node.id] = result
            return result
        }

        private suspend fun boundariesAt(index: Int): TreeMap<Int, Boundary> {
            boundaries[index]?.let { return it }
            val positions = TreeMap<Int, Boundary>()
            for (entry in bySpine[index].orEmpty()) {
                budget.check()
                val offset = locate(entry).start?.textOffset ?: continue
                val previous = positions[offset]
                positions[offset] = if (previous == null) Boundary(entry.order, entry.order, 1)
                    else Boundary(previous.firstOrder, entry.order, previous.chapters + 1)
            }
            return positions.also { boundaries[index] = it }
        }

        private suspend fun nextOutsideSubtree(entry: Entry, start: BookPosition): BookPosition? {
            val linear = spine[start.spineIndex].linear
            for (index in bySpine.tailMap(start.spineIndex, true).keys) {
                budget.check()
                if (!linear && index != start.spineIndex) break
                if (spine[index].linear != linear) continue
                val positions = boundariesAt(index)
                val later = if (index == start.spineIndex) positions.tailMap(start.textOffset, false) else positions
                for ((offset, boundary) in later) {
                    if (boundary.firstOrder < entry.order || boundary.lastOrder >= entry.subtreeEnd) {
                        return BookPosition(index, offset)
                    }
                }
            }
            return null
        }

        suspend fun resolve(entry: Entry): EpubResolvedChapter {
            budget.check()
            val id = entry.node.id
            resolved[id]?.let { return it }
            val origin = locate(entry)
            val start = origin.start
            val notes = mutableListOf<EpubWarning>()
            val ownPath = entry.node.target?.resourcePath
            origin.warning?.let { notes.add(EpubWarning(it, ownPath, id)) }
            var introduction: ChapterRange? = null
            var status = origin.status
            val ranges: List<ChapterRange>
            if (start == null) {
                val usableChildren = entry.node.children.map { resolve(flat.getValue(it.id)) }
                ranges = mergeRanges(usableChildren.flatMap { it.ranges })
                notes.addAll(usableChildren.flatMap { it.warnings })
                status = when {
                    ranges.isEmpty() && status == ChapterStatus.GROUP &&
                        usableChildren.all { it.status == ChapterStatus.NO_TEXT } -> ChapterStatus.NO_TEXT
                    ranges.isEmpty() && status == ChapterStatus.GROUP -> ChapterStatus.INVALID_TARGET
                    ranges.isEmpty() -> status
                    status == ChapterStatus.GROUP && usableChildren.all { it.status == ChapterStatus.AVAILABLE } -> ChapterStatus.AVAILABLE
                    else -> ChapterStatus.PARTIAL
                }
            } else {
                val linear = spine[start.spineIndex].linear
                val fallback = directorySource == EpubDirectory.SPINE
                val end = if (fallback || !linear) {
                    val localEnd = BookPosition(start.spineIndex, requireNotNull(origin.resourceEnd))
                    if (fallback) localEnd else nextOutsideSubtree(entry, start) ?: localEnd
                } else nextOutsideSubtree(entry, start) ?: BookPosition(spine.size, 0)
                if (end.spineIndex == spine.size) notes.add(EpubWarning(EpubWarningCode.INFERRED_END, ownPath, id))
                val descendants = ArrayList<BookPosition>()
                var incomplete = false
                fun inspectChildren(parent: Entry): List<Entry> {
                    val children = parent.node.children.map { flat.getValue(it.id) }
                    return children + children.flatMap(::inspectChildren)
                }
                for (child in inspectChildren(entry)) {
                    budget.check()
                    val childStart = locate(child).start
                    if (childStart == null && child.node.initialStatus != ChapterStatus.GROUP) {
                        incomplete = true
                        notes.add(EpubWarning(locate(child).warning ?: EpubWarningCode.INVALID_TARGET,
                            child.node.target?.resourcePath, child.node.id))
                    } else if (childStart != null) descendants.add(childStart)
                }
                if ((boundariesAt(start.spineIndex)[start.textOffset]?.chapters ?: 0) > 1) {
                    notes.add(EpubWarning(EpubWarningCode.SHARED_START, ownPath, id))
                }
                val prior = ordered.getOrNull(entry.order - 1)
                if (prior != null && prior.subtreeEnd <= entry.order &&
                    prior.spineIndex != null && prior.spineIndex >= start.spineIndex &&
                    spine[prior.spineIndex].linear == linear &&
                    locate(prior).start?.let { it > start } == true) {
                    notes.add(EpubWarning(EpubWarningCode.OUT_OF_ORDER, ownPath, id))
                }
                val compatible = descendants.filter { spine[it.spineIndex].linear == linear }
                val conflicting = compatible.any { it < start || it >= end }
                if (conflicting) {
                    notes.add(EpubWarning(EpubWarningCode.OUT_OF_ORDER, ownPath, id))
                    val children = entry.node.children.map { resolve(flat.getValue(it.id)) }
                    notes.addAll(children.flatMap { it.warnings })
                    ranges = mergeRanges(children.flatMap { it.ranges })
                    status = if (ranges.isEmpty()) ChapterStatus.INVALID_TARGET else ChapterStatus.PARTIAL
                } else {
                    val distinctChild = compatible.minOrNull()
                    if (distinctChild != null && distinctChild > start) introduction = ChapterRange(start, distinctChild, linear)
                    val allRanges = mutableListOf<ChapterRange>()
                    if (end > start) allRanges.add(ChapterRange(start, end, linear))
                    // Explicit auxiliary children have their own ranges and cannot silently expand a linear interval.
                    if (descendants.size != compatible.size) {
                        allRanges.addAll(entry.node.children.flatMap { resolve(flat.getValue(it.id)).ranges })
                    }
                    ranges = mergeRanges(allRanges)
                    status = when {
                        ranges.isEmpty() -> ChapterStatus.NO_TEXT
                        incomplete -> ChapterStatus.PARTIAL
                        else -> ChapterStatus.AVAILABLE
                    }
                }
            }
            if (status == ChapterStatus.NO_TEXT) notes.add(EpubWarning(EpubWarningCode.NO_TEXT, ownPath, id))
            return EpubResolvedChapter(id, if (directorySource == EpubDirectory.SPINE) origin.title ?: entry.node.title
                else entry.node.title, status, ranges, introduction, warningsCopy(notes), when (status) {
                    ChapterStatus.AVAILABLE, ChapterStatus.PARTIAL -> ChapterLength.Unknown
                    ChapterStatus.NO_TEXT -> ChapterLength.Empty
                    else -> ChapterLength.Failed(status)
                }).also { resolved[id] = it }
        }

        fun expand(ranges: List<ChapterRange>): Map<Int, List<Pair<Int, Int>>> {
            val slices = TreeMap<Int, MutableList<LocalSpan>>()
            for (range in mergeRanges(ranges)) {
                val last = if (range.endExclusive.textOffset == 0) range.endExclusive.spineIndex - 1
                    else range.endExclusive.spineIndex
                for (i in range.start.spineIndex..minOf(last, spine.lastIndex)) {
                    budget.check()
                    if (range.linearOnly && !spine[i].linear) continue
                    val start = if (i == range.start.spineIndex) range.start.textOffset else 0
                    val end = if (i == range.endExclusive.spineIndex) range.endExclusive.textOffset else Int.MAX_VALUE
                    if (end > start) slices.getOrPut(i) { mutableListOf() }.add(LocalSpan(start, end))
                }
            }
            return slices.mapValues { (_, spans) ->
                val joined = ArrayList<LocalSpan>()
                for (span in spans.sortedBy { it.start }) {
                    val previous = joined.lastOrNull()
                    if (previous != null && span.start <= previous.end) {
                        joined[joined.lastIndex] = LocalSpan(previous.start, maxOf(span.end, previous.end))
                    } else joined.add(span)
                }
                joined.map { it.start to it.end }
            }
        }

        suspend fun selection(ids: Set<String>, buildText: Boolean): EpubExtraction {
            val unavailable = linkedMapOf<String, ChapterStatus>()
            val notes = warnings.toMutableList()
            val chapters = ids.mapNotNull { id ->
                val entry = flat[id]
                if (entry == null) {
                    unavailable[id] = ChapterStatus.INVALID_TARGET
                    notes.add(EpubWarning(EpubWarningCode.INVALID_TARGET, chapterId = id))
                    null
                } else resolve(entry)
            }
            for (chapter in chapters) {
                notes.addAll(chapter.warnings)
                if (chapter.status != ChapterStatus.AVAILABLE) unavailable[chapter.id] = chapter.status
            }
            val requested = expand(chapters.flatMap { it.ranges })
            val slices = ArrayList<EpubResourceSlice>()
            val failedLinear = TreeSet<Int>()
            val failedAuxiliary = TreeSet<Int>()
            var output = if (buildText) StringBuilder() else null
            var count = 0L
            var trailing = 0
            for ((index, spans) in requested) {
                val source = tryIndex(index)
                if (source == null) {
                    (if (spine[index].linear) failedLinear else failedAuxiliary).add(index)
                    notes.add(EpubWarning(EpubWarningCode.UNREADABLE_CONTENT, spine[index].path))
                    continue
                }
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
            val outputSpine = slices.map { it.spineIndex }.toCollection(TreeSet())
            for (chapter in chapters) {
                for (range in chapter.ranges) {
                    val first = range.start.spineIndex
                    val end = range.endExclusive
                    fun inside(index: Int?): Boolean = index != null &&
                        (index < end.spineIndex || index == end.spineIndex && end.textOffset != 0)
                    val failed = if (range.linearOnly) failedLinear.ceiling(first) else failedAuxiliary.ceiling(first)
                    if (inside(failed)) unavailable[chapter.id] = if (inside(outputSpine.ceiling(first))) ChapterStatus.PARTIAL
                        else failures.getValue(requireNotNull(failed))
                }
            }
            val status = when {
                count > limits.selectionChars -> EpubSelectionStatus.TOO_LARGE
                count == 0L && unavailable.values.any { it != ChapterStatus.NO_TEXT } -> EpubSelectionStatus.UNAVAILABLE
                count == 0L -> EpubSelectionStatus.NO_TEXT
                unavailable.isNotEmpty() -> EpubSelectionStatus.PARTIAL
                else -> EpubSelectionStatus.COMPLETE
            }
            val selection = EpubSelection(ids.toSet(), slices, count, status, unavailable, warningsCopy(notes),
                count > 0 && DocumentCapacity.fitsEditor(count) && count <= limits.selectionChars)
            return EpubExtraction(selection, output?.takeIf { count > 0 }?.toString())
        }
    }
}

private fun codePointBoundary(text: String, offset: Int): Boolean =
    offset == 0 || offset == text.length || !Character.isLowSurrogate(text[offset]) ||
        !Character.isHighSurrogate(text[offset - 1])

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
