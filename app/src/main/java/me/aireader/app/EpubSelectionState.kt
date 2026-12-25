package me.aireader.app

import me.aireader.app.epub.ChapterLength
import me.aireader.app.epub.ChapterStatus
import me.aireader.app.epub.EpubCapacity
import me.aireader.app.epub.EpubChapterNode
import me.aireader.app.epub.EpubCompleteness
import me.aireader.app.epub.EpubDirectorySnapshot
import me.aireader.app.epub.EpubDirectoryVersion
import me.aireader.app.epub.EpubError
import me.aireader.app.epub.EpubMetadata
import me.aireader.app.epub.EpubSelection
import me.aireader.app.epub.EpubResourceFailure
import me.aireader.app.epub.EpubTextUnit
import me.aireader.app.epub.EpubTextUnitId
import me.aireader.app.epub.EpubUnitSelection

internal class EpubDirectoryIndex(val snapshot: EpubDirectorySnapshot) {
    data class Entry(val node: EpubChapterNode, val depth: Int, val parent: Int, val end: Int)

    val entries: List<Entry> = buildList {
        fun addNode(node: EpubChapterNode, depth: Int, parent: Int) {
            val index = size
            add(Entry(node, depth, parent, index + 1))
            node.children.forEach { addNode(it, depth + 1, index) }
            this[index] = this[index].copy(end = size)
        }
        snapshot.chapters.forEach { addNode(it, 0, -1) }
    }
    val positions = entries.mapIndexed { i, entry -> entry.node.id to i }.toMap()
    val expandable = entries.filter { it.node.children.isNotEmpty() }.mapTo(linkedSetOf()) { it.node.id }

    /** A preorder interval represents a subtree. Each node is stored only once. */
    fun disjointRoots(ids: Set<String>): List<Entry> {
        var end = 0
        return entries.filterIndexed { i, entry ->
            (i >= end && entry.node.id in ids).also { if (it) end = entry.end }
        }
    }

    fun subtree(entry: Entry): List<Entry> = entries.subList(positions.getValue(entry.node.id), entry.end)
}

internal sealed interface EpubRowKey {
    data class Chapter(val id: String) : EpubRowKey
    data class Own(val id: String) : EpubRowKey
    data class Supplement(val id: EpubTextUnitId) : EpubRowKey

    fun stableKey(version: EpubDirectoryVersion): String {
        val row = when (this) {
            is Chapter -> "chapter:$id"
            is Own -> "own:$id"
            is Supplement -> "supplement:${id.key}"
        }
        return "${version.sessionId}/${version.revision}/$row"
    }
}

internal enum class EpubCheck { OFF, PARTIAL, ON }

internal enum class EpubCapacityHint { SUGGEST_SPLIT, NEEDS_SPLIT, EXCEEDS_TOTAL }

internal fun EpubSelection.capacityHint(): EpubCapacityHint? = when (capacity) {
    EpubCapacity.FITS_EDITOR -> EpubCapacityHint.SUGGEST_SPLIT.takeIf { utf16Length > DocumentCapacity.SUGGEST_SPLIT }
    EpubCapacity.NEEDS_SPLIT -> EpubCapacityHint.NEEDS_SPLIT
    EpubCapacity.EXCEEDS_TOTAL -> EpubCapacityHint.EXCEEDS_TOTAL
    EpubCapacity.UNKNOWN -> null
}

internal data class EpubRowStatistic(
    val length: ChapterLength = ChapterLength.Unknown,
    val status: ChapterStatus = ChapterStatus.UNRESOLVED,
    val readFailed: Boolean = false,
    val sharedStart: Boolean = false,
    val boundaryWarning: Boolean = false,
    val retryable: Boolean = readFailed && status in setOf(ChapterStatus.MISSING_RESOURCE, ChapterStatus.PARTIAL)
)

internal data class EpubOwnBody(val id: EpubTextUnitId?, val statistic: EpubRowStatistic)

internal data class EpubDirectoryRow(
    val key: EpubRowKey,
    val title: String,
    val depth: Int,
    val check: EpubCheck,
    val selectable: Boolean,
    val expanded: Boolean = false,
    val canExpand: Boolean = false,
    val contextOnly: Boolean = false,
    val resolving: Boolean = false,
    val statistic: EpubRowStatistic = EpubRowStatistic()
)

internal data class EpubSupplementRow(val id: EpubTextUnitId, val title: String)

internal sealed interface EpubSupplements {
    data object Idle : EpubSupplements
    data object Scanning : EpubSupplements
    data object Failed : EpubSupplements
    data class Found(val entries: List<EpubSupplementRow>, val complete: Boolean) : EpubSupplements
}

internal sealed interface EpubTotal {
    data object Empty : EpubTotal
    data object Counting : EpubTotal
    data object Failed : EpubTotal
    data class Measured(val value: EpubSelection) : EpubTotal
}

internal enum class EpubSelectionNotice { SOME_UNAVAILABLE, SELECTION_FAILED, SELECTION_CHANGED }

internal data class EpubScrollPosition(
    val directoryIndex: Int = 0,
    val directoryOffset: Int = 0,
    val actionsIndex: Int = 0,
    val actionsOffset: Int = 0
)

internal data class EpubSelectionState(
    val index: EpubDirectoryIndex,
    val metadata: EpubMetadata,
    val fallback: Boolean,
    val globalWarning: Boolean,
    val expanded: Set<String> = emptySet(),
    val query: String = "",
    val onlySelected: Boolean = false,
    val selected: EpubUnitSelection = EpubUnitSelection(index.snapshot.version, emptySet()),
    val selecting: Boolean = false,
    val choice: EpubChoicePlan? = null,
    val visible: List<EpubRowKey> = emptyList(),
    val retrying: Boolean = false,
    val own: Map<String, EpubOwnBody> = emptyMap(),
    val titles: Map<String, String> = emptyMap(),
    val statistics: Map<EpubRowKey, EpubRowStatistic> = emptyMap(),
    val statisticsInProgress: Set<EpubRowKey> = emptySet(),
    val supplements: EpubSupplements = EpubSupplements.Idle,
    val total: EpubTotal = EpubTotal.Empty,
    val notice: EpubSelectionNotice? = null,
    val committed: EpubUnitSelection? = null,
    val scroll: EpubScrollPosition = EpubScrollPosition(),
    val importIssue: DocumentImportIssue? = null,
    val presentation: Any = Any()
) {
    val version get() = index.snapshot.version
    val searchTerm get() = query.trim()
    val canConfirm get() = index.snapshot.validated && !selecting && selected.version == version &&
        !matchesCommitted && selected.unitIds.isNotEmpty() &&
        (total as? EpubTotal.Measured)?.value?.permits(selected) == true
    val matchesCommitted get() = !selecting && selected == committed

    fun forReturn() = copy(
        visible = emptyList(), statisticsInProgress = emptySet(), retrying = false,
        supplements = if (supplements == EpubSupplements.Scanning) EpubSupplements.Idle else supplements,
        notice = null, importIssue = null
    )

    fun forReselection() = forReturn().copy(
        query = "", onlySelected = false, scroll = EpubScrollPosition(), committed = selected
    )

    fun projection() = EpubDirectoryProjection(this)

    fun supplementChosen(id: EpubTextUnitId): Boolean =
        choice?.wantsSupplement(id, id in selected.unitIds) ?: (id in selected.unitIds)

    fun canSelectShownSupplements(visible: List<EpubSupplementRow>): Boolean =
        !onlySelected && visible.any { !supplementChosen(it.id) }

    fun retryTargets(): EpubRetryTargets {
        if (onlySelected) return EpubRetryTargets()
        val rowStats = linkedSetOf<EpubRowKey>()
        val bodies = linkedSetOf<String>()
        val visibleSupplements = (supplements as? EpubSupplements.Found)?.entries.orEmpty()
        for (key in visible) {
            when (key) {
                is EpubRowKey.Chapter -> {
                    val position = index.positions[key.id] ?: continue
                    val entry = index.entries[position]
                    if (!isRetryChapterVisible(entry)) continue
                    if (own[key.id]?.let { it.id == null && it.statistic.retryable } == true) bodies.add(key.id)
                }
                is EpubRowKey.Supplement -> {
                    if (statistics[key]?.retryable != true) continue
                    if (visibleSupplements.none { it.id == key.id && it.title.contains(searchTerm, ignoreCase = true) }) continue
                }
                is EpubRowKey.Own -> continue // Its parent is the retry target when proof fails.
            }
            if (statistics[key]?.retryable == true) rowStats.add(key)
        }
        return EpubRetryTargets(rowStats, bodies)
    }

    private fun isRetryChapterVisible(entry: EpubDirectoryIndex.Entry): Boolean {
        if (searchTerm.isNotEmpty()) {
            return (titles[entry.node.id] ?: entry.node.title).contains(searchTerm, ignoreCase = true)
        }
        var parent = entry.parent
        while (parent >= 0) {
            val ancestor = index.entries[parent]
            if (ancestor.node.id !in expanded) return false
            parent = ancestor.parent
        }
        return true
    }

    fun withDirectory(newIndex: EpubDirectoryIndex, hasGlobalWarning: Boolean): EpubSelectionState =
        if (newIndex.snapshot.version == version) this else EpubSelectionState(
            newIndex, metadata, fallback = true, globalWarning = hasGlobalWarning
        )
}

internal data class EpubRetryTargets(
    val statistics: Set<EpubRowKey> = emptySet(),
    val own: Set<String> = emptySet()
) {
    val isEmpty get() = statistics.isEmpty() && own.isEmpty()
}

internal fun EpubResourceFailure.canRetry() = spineProblem == null &&
    error in setOf(EpubError.ACCESS, EpubError.INVALID_ARCHIVE, EpubError.MISSING_RESOURCE, EpubError.LIMIT)

internal fun EpubTextUnit.hasCandidateBody(version: EpubDirectoryVersion) =
    id.version == version && status == ChapterStatus.AVAILABLE && ranges.isNotEmpty()

internal fun EpubSelection.permits(request: EpubUnitSelection) =
    version == request.version && this.request == request && utf16Length > 0L &&
        completeness == EpubCompleteness.COMPLETE &&
        capacity in setOf(EpubCapacity.FITS_EDITOR, EpubCapacity.NEEDS_SPLIT)

internal fun EpubSelection.lengthStatistic() = EpubRowStatistic(
    length = when (completeness) {
        EpubCompleteness.COMPLETE -> ChapterLength.Counted(utf16Length, displayCharacterCount)
        EpubCompleteness.PARTIAL -> ChapterLength.Partial(length)
        EpubCompleteness.NO_TEXT -> ChapterLength.Empty
        EpubCompleteness.UNRELIABLE_BOUNDARY -> ChapterLength.Failed(ChapterStatus.UNRELIABLE_BOUNDARY)
        EpubCompleteness.UNAVAILABLE -> ChapterLength.Failed(ChapterStatus.MISSING_RESOURCE)
    },
    status = when (completeness) {
        EpubCompleteness.COMPLETE -> ChapterStatus.AVAILABLE
        EpubCompleteness.PARTIAL -> ChapterStatus.PARTIAL
        EpubCompleteness.NO_TEXT -> ChapterStatus.NO_TEXT
        EpubCompleteness.UNRELIABLE_BOUNDARY -> ChapterStatus.UNRELIABLE_BOUNDARY
        EpubCompleteness.UNAVAILABLE -> ChapterStatus.MISSING_RESOURCE
    },
    readFailed = failedResources.isNotEmpty(),
    retryable = completeness in setOf(EpubCompleteness.PARTIAL, EpubCompleteness.UNAVAILABLE) &&
        unavailable.values.none { it == ChapterStatus.UNRELIABLE_BOUNDARY } &&
        failedResources.any { it.canRetry() }
)

/** Prefix counts let parents share the same index for selection state, even in deep directories. */
internal class EpubDirectoryProjection(private val state: EpubSelectionState) {
    private val entries = state.index.entries
    private val available = IntArray(entries.size + 1)
    private val checked = IntArray(entries.size + 1)
    private val unknown = IntArray(entries.size + 1)
    private val pending = state.choice?.let { IntArray(entries.size + 1) }
    private val visiblePath = BooleanArray(entries.size)
    private val direct = BooleanArray(entries.size)
    private val visibleChild = BooleanArray(entries.size)
    private val searching = state.searchTerm.isNotEmpty()
    private val filtering = searching || state.onlySelected
    private val selected = state.selected.unitIds

    val chapterHits = linkedSetOf<String>()
    val visibleSupplements: List<EpubSupplementRow> =
        (state.supplements as? EpubSupplements.Found)?.entries.orEmpty().filter {
            matches(it.title) && (!state.onlySelected || it.id in selected)
        }

    init {
        entries.forEachIndexed { i, entry ->
            val own = state.own[entry.node.id]
            val chosen = own?.id?.let(selected::contains) == true
            val unproved = entry.node.initialStatus != ChapterStatus.GROUP &&
                (own == null || own.id == null && own.statistic.retryable)
            val potential = own?.id != null || unproved
            val wanted = potential && (state.choice?.wantsChapter(i, chosen) ?: chosen)
            available[i + 1] = available[i] + if (own?.id != null) 1 else 0
            checked[i + 1] = checked[i] + if (wanted) 1 else 0
            unknown[i + 1] = unknown[i] + if (unproved) 1 else 0
            if (pending != null) {
                pending[i + 1] = pending[i] + if (state.choice?.affectsChapter(i) == true) 1 else 0
            }
            val hit = matches(title(entry))
            if (searching && hit) chapterHits.add(entry.node.id)
            direct[i] = hit && (!state.onlySelected || chosen)
        }
        for (i in entries.indices.reversed()) {
            visiblePath[i] = direct[i] || visibleChild[i]
            val parent = entries[i].parent
            if (visiblePath[i] && parent >= 0) visibleChild[parent] = true
        }
    }

    private fun title(entry: EpubDirectoryIndex.Entry) = state.titles[entry.node.id] ?: entry.node.title
    private fun matches(title: String) = !searching || title.contains(state.searchTerm, ignoreCase = true)

    fun check(entry: EpubDirectoryIndex.Entry): EpubCheck {
        val start = state.index.positions.getValue(entry.node.id)
        val count = checked[entry.end] - checked[start]
        return when {
            count == 0 -> EpubCheck.OFF
            count == available[entry.end] - available[start] + unknown[entry.end] - unknown[start] -> EpubCheck.ON
            else -> EpubCheck.PARTIAL
        }
    }

    fun rows(): List<EpubDirectoryRow> = buildList {
        var i = 0
        while (i < entries.size) {
            val entry = entries[i]
            if (filtering && !visiblePath[i]) {
                i = entry.end
                continue
            }
            val node = entry.node
            val own = state.own[node.id]
            val ownSelected = own?.id?.let(selected::contains) == true
            val open = if (filtering) visibleChild[i] || node.id in state.expanded ||
                (state.onlySelected && ownSelected && node.children.isNotEmpty()) else node.id in state.expanded
            val key = EpubRowKey.Chapter(node.id)
            val statistic = own?.statistic?.takeIf { node.children.isEmpty() } ?: state.statistics[key]
                ?: EpubRowStatistic(status = node.initialStatus)
            val contextOnly = filtering && !direct[i]
            val canSelect = if (state.onlySelected) ownSelected else
                available[entry.end] > available[i] || unknown[entry.end] > unknown[i]
            val onlyOwn = state.onlySelected && node.children.isEmpty()
            add(EpubDirectoryRow(
                key, title(entry), entry.depth,
                check(entry),
                selectable = !contextOnly && canSelect && (!state.onlySelected || onlyOwn) &&
                    (node.children.isNotEmpty() || own?.id != null || statistic.status !in unavailableLeafStatuses),
                expanded = open,
                canExpand = node.children.isNotEmpty() && !filtering,
                contextOnly = contextOnly,
                resolving = pending != null && pending[entry.end] != pending[i],
                statistic = statistic
            ))
            if (open && node.children.isNotEmpty() && own?.id != null && direct[i]) {
                add(EpubDirectoryRow(
                    EpubRowKey.Own(node.id), "本级正文", entry.depth + 1,
                    if (state.choice?.wantsChapter(i, ownSelected) ?: ownSelected) EpubCheck.ON else EpubCheck.OFF,
                    selectable = true,
                    resolving = state.choice?.affectsChapter(i) == true,
                    statistic = own.statistic
                ))
            }
            i = if (open || filtering) i + 1 else entry.end
        }
    }
}

private val unavailableLeafStatuses = setOf(
    ChapterStatus.NO_TEXT, ChapterStatus.INVALID_TARGET, ChapterStatus.PARTIAL, ChapterStatus.MISSING_RESOURCE,
    ChapterStatus.UNSUPPORTED, ChapterStatus.ENCRYPTED, ChapterStatus.UNRELIABLE_BOUNDARY
)
