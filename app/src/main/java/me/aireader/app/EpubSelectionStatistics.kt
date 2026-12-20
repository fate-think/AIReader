package me.aireader.app

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.aireader.app.epub.ChapterLength
import me.aireader.app.epub.ChapterStatus
import me.aireader.app.epub.EpubDirectoryVersion
import me.aireader.app.epub.EpubError
import me.aireader.app.epub.EpubException
import me.aireader.app.epub.EpubResolvedChapter
import me.aireader.app.epub.EpubTextUnit
import me.aireader.app.epub.EpubTextUnitId
import me.aireader.app.epub.EpubUnitSelection
import me.aireader.app.epub.EpubWarningCode

internal data class EpubBrowseStats(
    val statistics: Map<EpubRowKey, EpubRowStatistic>,
    val own: Map<String, EpubOwnBody>,
    val titles: Map<String, String>
)

internal suspend fun EpubSelectionBook.browseStats(
    state: EpubSelectionState,
    keys: List<EpubRowKey>,
    discoverOwn: List<String>
): EpubBrowseStats {
    val statistics = linkedMapOf<EpubRowKey, EpubRowStatistic>()
    val titles = linkedMapOf<String, String>()
    val own = linkedMapOf<String, EpubOwnBody>()
    val chapters = keys.filterIsInstance<EpubRowKey.Chapter>().mapTo(linkedSetOf()) { it.id }
    val results = countBatch(chapters, state.version)
    for ((id, statistic) in results) {
        val node = state.index.entries[state.index.positions.getValue(id)].node
        statistics[EpubRowKey.Chapter(id)] = statistic?.rowStatistic() ?: unreadable
        if (statistic != null && node.title != statistic.title) titles[id] = statistic.title
    }
    for (id in discoverOwn) {
        own[id] = ownBody(id, state.version)
    }
    for (key in keys.filterIsInstance<EpubRowKey.Supplement>()) {
        statistics[key] = singleStatistic(key.id)
    }
    return EpubBrowseStats(statistics, own, titles)
}

internal suspend fun EpubSelectionBook.resolveOwns(
    state: EpubSelectionState,
    roots: List<EpubDirectoryIndex.Entry>
): Map<String, EpubOwnBody> {
    val version = state.version
    val updated = linkedMapOf<String, EpubOwnBody>()
    val leaves = linkedMapOf<String, EpubTextUnit>()

    suspend fun collect(entry: EpubDirectoryIndex.Entry) {
        currentCoroutineContext().ensureActive()
        val subtree = state.index.subtree(entry)
        if (subtree.all { it.node.id in state.own || it.node.initialStatus == ChapterStatus.GROUP }) return
        val units = try {
            chapterUnits(entry.node.id, includeDescendants = true)
        } catch (error: EpubException) {
            if (!error.code.rowFailure().retryable) throw error
            // A subtree read failure must not hide readable siblings or descendants.
            val id = entry.node.id
            if (id !in state.own) updated[id] = ownBody(id, version)
            for (child in entry.node.children) {
                collect(state.index.entries[state.index.positions.getValue(child.id)])
            }
            return
        }
        if (units.any { it.id.version != version }) throw EpubException(EpubError.STALE_SELECTION)
        val byChapter = units.associateBy { it.chapterId }
        for (item in subtree) {
            currentCoroutineContext().ensureActive()
            val id = item.node.id
            if (id in state.own) continue
            val unit = byChapter[id]
            if (unit == null || !unit.hasCandidateBody(version)) {
                updated[id] = unit.withoutBody()
            } else if (item.node.children.isEmpty()) {
                leaves[id] = unit
            } else {
                updated[id] = certify(unit)
            }
        }
    }

    roots.forEach { collect(it) }
    for (batch in leaves.keys.chunked(PendingEpubImport.CHAPTER_BATCH)) {
        currentCoroutineContext().ensureActive()
        val results = countBatch(batch.toSet(), version)
        for ((id, counted) in results) {
            val unit = leaves.getValue(id)
            val stats = counted?.rowStatistic() ?: unreadable
            updated[id] = if (stats.isCompleteBody()) EpubOwnBody(unit.id, stats)
                else if (stats.status == ChapterStatus.NO_TEXT) EpubOwnBody(null, stats)
                else certify(unit)
        }
    }
    return updated
}

private suspend fun EpubSelectionBook.ownBody(id: String, version: EpubDirectoryVersion): EpubOwnBody = try {
    val unit = chapterUnits(id, includeDescendants = false).singleOrNull()
    if (unit != null && unit.id.version != version) throw EpubException(EpubError.STALE_SELECTION)
    if (unit != null && unit.hasCandidateBody(version)) certify(unit) else unit.withoutBody()
} catch (error: EpubException) {
    val failure = error.code.rowFailure()
    if (!failure.retryable) throw error
    EpubOwnBody(null, failure)
}

private suspend fun EpubSelectionBook.certify(unit: EpubTextUnit): EpubOwnBody {
    val stat = singleStatistic(unit.id).copy(sharedStart = unit.sharesStart)
    return EpubOwnBody(unit.id.takeIf { stat.isCompleteBody() }, stat)
}

private fun EpubRowStatistic.isCompleteBody() =
    status == ChapterStatus.AVAILABLE && ((length as? ChapterLength.Counted)?.utf16Length ?: 0L) > 0L

private fun EpubTextUnit?.withoutBody(): EpubOwnBody {
    val status = this?.status ?: ChapterStatus.NO_TEXT
    val statistic = when (status) {
        ChapterStatus.GROUP, ChapterStatus.NO_TEXT -> EpubRowStatistic(ChapterLength.Empty, ChapterStatus.NO_TEXT)
        else -> EpubRowStatistic(ChapterLength.Failed(status), status, sharedStart = this?.sharesStart == true)
    }
    return EpubOwnBody(null, statistic)
}

private suspend fun EpubSelectionBook.countBatch(
    ids: Set<String>, version: EpubDirectoryVersion
): Map<String, EpubResolvedChapter?> {
    if (ids.isEmpty()) return emptyMap()
    val results = try {
        countChapters(ids)
    } catch (error: EpubException) {
        if (!error.code.rowFailure().retryable) throw error
        if (ids.size == 1) return mapOf(ids.single() to null)
        val ordered = ids.toList()
        val middle = ordered.size / 2
        return countBatch(ordered.take(middle).toSet(), version) + countBatch(ordered.drop(middle).toSet(), version)
    }
    if (results.any { it.version != version } || results.mapTo(hashSetOf()) { it.id } != ids) {
        throw EpubException(EpubError.STALE_SELECTION)
    }
    return results.associateBy { it.id }
}

private suspend fun EpubSelectionBook.singleStatistic(id: EpubTextUnitId): EpubRowStatistic {
    val request = EpubUnitSelection(id.version, setOf(id))
    val result = try {
        countSelection(request)
    } catch (error: EpubException) {
        val failure = error.code.rowFailure()
        if (!failure.retryable) throw error
        return failure
    }
    if (result.request != request || result.version != id.version) throw EpubException(EpubError.STALE_SELECTION)
    return result.lengthStatistic()
}

private fun EpubResolvedChapter.rowStatistic() = EpubRowStatistic(
    length, status, readFailed = failedResources.isNotEmpty(),
    sharedStart = warnings.any { it.chapterId == id && it.code == EpubWarningCode.SHARED_START },
    boundaryWarning = warnings.any { it.chapterId == id && it.code in boundaryWarnings },
    retryable = status !in setOf(ChapterStatus.NO_TEXT, ChapterStatus.UNSUPPORTED, ChapterStatus.ENCRYPTED,
        ChapterStatus.UNRELIABLE_BOUNDARY) && failedResources.any { it.canRetry() } &&
        warnings.none { it.chapterId == id && it.code in invalidAnchorWarnings }
)

internal fun EpubError.rowFailure(): EpubRowStatistic {
    val retryable = this in setOf(EpubError.ACCESS, EpubError.INVALID_ARCHIVE, EpubError.MISSING_RESOURCE, EpubError.LIMIT)
    val status = when (this) {
        EpubError.ENCRYPTED -> ChapterStatus.ENCRYPTED
        EpubError.UNSUPPORTED -> ChapterStatus.UNSUPPORTED
        else -> if (retryable) ChapterStatus.MISSING_RESOURCE else ChapterStatus.INVALID_TARGET
    }
    return EpubRowStatistic(ChapterLength.Failed(status), status, readFailed = retryable, retryable = retryable)
}

private val unreadable = EpubError.LIMIT.rowFailure()

private val invalidAnchorWarnings = setOf(EpubWarningCode.MISSING_ANCHOR, EpubWarningCode.DUPLICATE_ANCHOR,
    EpubWarningCode.UNRELIABLE_BOUNDARY)

private val boundaryWarnings = setOf(
    EpubWarningCode.OUT_OF_ORDER, EpubWarningCode.UNRELIABLE_BOUNDARY,
    EpubWarningCode.MISSING_ANCHOR, EpubWarningCode.DUPLICATE_ANCHOR
)
