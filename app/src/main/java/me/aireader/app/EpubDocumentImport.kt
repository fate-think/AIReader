package me.aireader.app

import me.aireader.app.epub.EpubCapacity
import me.aireader.app.epub.EpubCompleteness
import me.aireader.app.epub.EpubExtraction
import me.aireader.app.epub.EpubSelection

internal class CommittedEpubSource(
    val source: EpubImportSource,
    val session: EpubImportSession,
    val snapshot: EpubSelectionState
)

/** Lives on Main. A new import owns its session after confirmation. Reselection borrows the committed session. */
internal class EpubImportTransaction(
    val target: DocumentImportTarget,
    val source: EpubImportSource,
    val previous: CommittedEpubSource? = null
) {
    var session: EpubImportSession? = previous?.session
        private set
    var snapshot: EpubSelectionState? = null
        private set

    fun canAccept(result: ConfirmedEpubSelection): Boolean =
        result.source == source && result.session.isCurrent(result.version) &&
            (session == null || session === result.session) && previous?.snapshot?.selected != result.selection

    fun accept(result: ConfirmedEpubSelection): Boolean {
        if (!canAccept(result)) return false
        val current = session
        if (current == null) {
            if (!result.takeOwnership()) return false
            session = result.session
        }
        snapshot = result.snapshot
        return true
    }

    fun prepared(result: ConfirmedEpubSelection, extraction: EpubExtraction): PreparedDocument {
        val text = verifiedEpubText(result.statistics, extraction)
        return PreparedDocument(DocumentSource(source.displayName, DocumentFormat.EPUB, source.uri, source.mimeType,
            source.sizeBytes, epubVersion = result.version, epubAvailable = true), text)
    }

    fun committed(): CommittedEpubSource = CommittedEpubSource(source, checkNotNull(session),
        checkNotNull(snapshot).forReselection())

    fun isCurrent(): Boolean = snapshot?.let { session?.isCurrent(it.version) } == true
}

internal fun verifiedEpubText(statistics: EpubSelection, extraction: EpubExtraction): String {
    val actual = extraction.selection
    fun fail(issue: DocumentImportIssue): Nothing = throw DocumentImportException(issue)

    if (actual.request != statistics.request || actual.version != statistics.version) {
        fail(DocumentImportIssue.EPUB_MISMATCH)
    }
    if (actual.completeness == EpubCompleteness.NO_TEXT) fail(DocumentImportIssue.EPUB_EMPTY)
    if (actual.completeness != EpubCompleteness.COMPLETE) fail(DocumentImportIssue.EPUB_INCOMPLETE)
    if (actual.utf16Length == 0L) fail(DocumentImportIssue.EPUB_EMPTY)
    if (actual.capacity == EpubCapacity.EXCEEDS_TOTAL || !DocumentCapacity.fitsDocument(actual.utf16Length)) {
        fail(DocumentImportIssue.EPUB_TOO_LARGE)
    }
    val text = extraction.completeText ?: fail(DocumentImportIssue.EPUB_MISMATCH)
    val capacity = if (DocumentCapacity.fitsEditor(text.length.toLong())) EpubCapacity.FITS_EDITOR else EpubCapacity.NEEDS_SPLIT
    // The frozen parser measures displayed characters in UTF-16 units, including inserted separators.
    if (!statistics.permits(statistics.request) || actual.slices != statistics.slices ||
        actual.length != statistics.length || actual.displayCharacterCount != text.length.toLong() ||
        actual.capacity != capacity || statistics.capacity != capacity) {
        fail(DocumentImportIssue.EPUB_MISMATCH)
    }
    return text
}

internal fun ArticleSplitResult.matchesImportedText(text: String, checkCancelled: () -> Unit): Boolean {
    if (totalLength != text.length || parts.size !in 2..ArticleSplitter.MAX_PARTS) return false
    var offset = 0
    for (part in parts) {
        checkCancelled()
        if (part.isBlank() || !DocumentCapacity.fitsEditor(part.length.toLong()) ||
            !text.regionMatches(offset, part, 0, part.length)) return false
        offset += part.length
    }
    return offset == text.length
}
