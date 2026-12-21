package me.aireader.app

import me.aireader.app.epub.ChapterStatus
import me.aireader.app.epub.EpubTextUnitId

internal enum class EpubChoiceAction(internal val code: Byte) {
    ADD(1), REMOVE(2)
}

internal fun EpubCheck.clickAction() = if (this == EpubCheck.ON) EpubChoiceAction.REMOVE else EpubChoiceAction.ADD

/** The parser's query root and the ordered positions that need independent proof. */
internal data class EpubProofQuery(
    val rootPosition: Int,
    val includeDescendants: Boolean,
    val targetPositions: List<Int>
)

/**
 * Later clicks overwrite earlier directions only at the positions they cover.
 * One position represents a node's own body. A subtree includes those positions, not its aliases.
 */
internal class EpubChoicePlan private constructor(
    private val chapters: ByteArray,
    private val supplements: Map<EpubTextUnitId, EpubChoiceAction>
) {
    constructor(chapterCount: Int) : this(ByteArray(chapterCount), emptyMap())

    fun write(
        index: EpubDirectoryIndex,
        roots: List<EpubDirectoryIndex.Entry>,
        ownPosition: Int?,
        supplementIds: Set<EpubTextUnitId>,
        action: EpubChoiceAction
    ): EpubChoicePlan {
        val next = if (roots.isEmpty() && ownPosition == null) chapters else chapters.copyOf().apply {
            for (root in roots) fill(action.code, index.positions.getValue(root.node.id), root.end)
            if (ownPosition != null) this[ownPosition] = action.code
        }
        val extra = if (supplementIds.isEmpty()) supplements else supplements + supplementIds.associateWith { action }
        return EpubChoicePlan(next, extra)
    }

    fun wantsChapter(position: Int, selected: Boolean): Boolean = when (chapters[position]) {
        EpubChoiceAction.ADD.code -> true
        EpubChoiceAction.REMOVE.code -> false
        else -> selected
    }

    fun wantsSupplement(id: EpubTextUnitId, selected: Boolean) =
        supplements[id]?.let { it == EpubChoiceAction.ADD } ?: selected

    fun affectsChapter(position: Int) = chapters[position] != 0.toByte()
    fun affectsSupplement(id: EpubTextUnitId) = id in supplements

    private fun needsProof(position: Int, entry: EpubDirectoryIndex.Entry, view: EpubSelectionState) =
        chapters[position] == EpubChoiceAction.ADD.code &&
            entry.node.initialStatus != ChapterStatus.GROUP && entry.node.id !in view.own

    fun needsProof(view: EpubSelectionState): Boolean =
        view.index.entries.indices.any { needsProof(it, view.index.entries[it], view) }

    fun needsProofIn(view: EpubSelectionState, queries: List<EpubProofQuery>): Boolean =
        queries.any { query ->
            query.targetPositions.any { needsProof(it, view.index.entries[it], view) }
        }

    fun proofQueries(view: EpubSelectionState): List<EpubProofQuery> {
        val entries = view.index.entries
        val missing = IntArray(entries.size + 1)
        val outsideAdd = IntArray(entries.size + 1)
        for ((i, entry) in entries.withIndex()) {
            missing[i + 1] = missing[i] + if (needsProof(i, entry, view)) 1 else 0
            outsideAdd[i + 1] = outsideAdd[i] + if (chapters[i] == EpubChoiceAction.ADD.code) 0 else 1
        }
        return buildList {
            var i = 0
            while (i < entries.size) {
                val end = entries[i].end
                when {
                    missing[end] == missing[i] -> i = end
                    outsideAdd[end] == outsideAdd[i] -> {
                        val targets = (i until end).filter { missing[it + 1] != missing[it] }
                        add(EpubProofQuery(i, includeDescendants = true, targetPositions = targets))
                        i = end
                    }
                    else -> {
                        if (missing[i + 1] != missing[i]) {
                            add(EpubProofQuery(i, includeDescendants = false, targetPositions = listOf(i)))
                        }
                        i++
                    }
                }
            }
        }
    }

    fun apply(view: EpubSelectionState): Set<EpubTextUnitId> = view.selected.unitIds.toMutableSet().apply {
        for ((i, entry) in view.index.entries.withIndex()) {
            val id = view.own[entry.node.id]?.id ?: continue
            if (affectsChapter(i)) {
                if (wantsChapter(i, id in this)) add(id) else remove(id)
            }
        }
        for ((id, action) in supplements) {
            if (action == EpubChoiceAction.ADD) add(id) else remove(id)
        }
    }

    fun excludedBody(view: EpubSelectionState): Boolean = view.index.entries.withIndex().any { (i, entry) ->
        chapters[i] == EpubChoiceAction.ADD.code && entry.node.initialStatus != ChapterStatus.GROUP &&
            view.own[entry.node.id]?.id == null
    }
}
