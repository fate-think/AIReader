package me.aireader.app.epub

import me.aireader.app.DocumentCapacity
import java.util.Collections
import java.util.UUID

data class EpubLimits(
    val archiveBytes: Long = 100L * 1024 * 1024,
    val entries: Int = 20_000,
    val centralDirectoryBytes: Int = 12 * 1024 * 1024,
    val metadataBytes: Int = 2 * 1024 * 1024,
    val contentBytes: Int = 4 * 1024 * 1024,
    val taskBytes: Long = 128L * 1024 * 1024,
    val chapters: Int = 10_000,
    val directoryDepth: Int = 64,
    val nodes: Int = 100_000,
    val domDepth: Int = 128,
    val anchors: Int = 16_000,
    val indexChars: Int = 4_000_000,
    val cacheWeight: Long = 4_000_000,
    val cacheEntries: Int = 32,
    val selectionChars: Int = DocumentCapacity.MAX_TEXT_LENGTH
) {
    init {
        require(archiveBytes in 1..100L * 1024 * 1024 && entries in 1..20_000)
        require(centralDirectoryBytes in 1..12 * 1024 * 1024)
        require(metadataBytes in 1..2 * 1024 * 1024 && contentBytes in 1..4 * 1024 * 1024)
        require(taskBytes in 1..128L * 1024 * 1024 && chapters in 1..10_000)
        require(directoryDepth in 1..64 && domDepth in 1..128 && nodes in 1..100_000)
        require(anchors in 1..16_000 && indexChars in 1..4_000_000 && cacheWeight in 0..4_000_000)
        require(cacheEntries in 0..32 && selectionChars in 1..DocumentCapacity.MAX_TEXT_LENGTH)
    }
}

enum class EpubError {
    ACCESS, INVALID_ARCHIVE, INVALID_PACKAGE, UNSUPPORTED, UNSAFE_PATH, UNSAFE_XML,
    INVALID_XML, INVALID_CONTENT, LIMIT, MISSING_RESOURCE, ENCRYPTED, CLOSED, STALE_SELECTION
}

class EpubException(val code: EpubError, val resource: String? = null, cause: Throwable? = null) :
    Exception(code.name, cause)

enum class EpubWarningCode {
    NONSTANDARD_MIMETYPE, ALTERNATE_PACKAGE, INVALID_MANIFEST_ITEM, MISSING_SPINE_ITEM,
    DUPLICATE_SPINE_RESOURCE, MULTIPLE_DIRECTORIES, DIRECTORY_FALLBACK, INVALID_DIRECTORY,
    INVALID_TARGET, DUPLICATE_DIRECTORY_ID, MISSING_TITLE, SHARED_START, OUT_OF_ORDER,
    DUPLICATE_ANCHOR, MISSING_ANCHOR, UNSUPPORTED_TARGET, NO_TEXT, UNREADABLE_CONTENT, INFERRED_END,
    FONT_OBFUSCATION, ENCRYPTED_RESOURCE, UNRELIABLE_BOUNDARY
}

data class EpubWarning(val code: EpubWarningCode, val resource: String? = null, val chapterId: String? = null,
                       val relatedChapterId: String? = null)

data class EpubMetadata(val title: String, val authors: List<String>, val version: String,
                        val language: String?, val displayName: String)

data class EpubManifestItem(val id: String, val href: String, val path: String, val mediaType: String,
                            val properties: Set<String>, val fallback: String?)

data class EpubSpineItem(val index: Int, val manifestId: String, val path: String?, val mediaType: String?,
                         val linear: Boolean, val problem: EpubSpineProblem? = null)

enum class EpubSpineProblem { UNMAPPED_ID, MISSING_RESOURCE, UNSUPPORTED_MEDIA, BROKEN_FALLBACK, FALLBACK_CYCLE, ENCRYPTED }

enum class EpubDirectory { NAV, NCX, SPINE }

@ConsistentCopyVisibility
data class EpubDirectoryVersion internal constructor(val sessionId: UUID, val revision: Int)
data class EpubDirectorySnapshot(val version: EpubDirectoryVersion, val source: EpubDirectory,
                                 val chapters: List<EpubChapterNode>, val validated: Boolean,
                                 val warnings: List<EpubWarning>)

data class ChapterTarget(val resourcePath: String, val fragmentId: String? = null)

data class EpubChapterNode(val id: String, val title: String, val target: ChapterTarget?,
                           val children: List<EpubChapterNode>, val initialStatus: ChapterStatus)

data class BookPosition(val spineIndex: Int, val textOffset: Int) : Comparable<BookPosition> {
    init { require(spineIndex >= 0 && textOffset >= 0) }
    override fun compareTo(other: BookPosition): Int =
        spineIndex.compareTo(other.spineIndex).takeUnless { it == 0 } ?: textOffset.compareTo(other.textOffset)
}

data class ChapterRange(val start: BookPosition, val endExclusive: BookPosition, val linearOnly: Boolean = true) {
    init { require(start < endExclusive) }
}

enum class ChapterStatus {
    UNRESOLVED, GROUP, AVAILABLE, PARTIAL, INVALID_TARGET, MISSING_RESOURCE, UNSUPPORTED, ENCRYPTED, NO_TEXT,
    UNRELIABLE_BOUNDARY
}

enum class EpubBoundaryKind {
    EXACT, INFERRED, BOOK_END, MISSING_ANCHOR, DUPLICATE_ANCHOR, MISSING_RESOURCE, UNSUPPORTED, ENCRYPTED, UNKNOWN
}

data class EpubBoundary(val kind: EpubBoundaryKind, val position: BookPosition? = null,
                        val chapterId: String? = null)

data class EpubTextLength(val utf16Length: Long, val displayCharacterCount: Long)

sealed interface ChapterLength {
    data object Unknown : ChapterLength
    data object Empty : ChapterLength
    data class Counted(val utf16Length: Long, val displayCharacterCount: Long = utf16Length) : ChapterLength
    data class Partial(val known: EpubTextLength) : ChapterLength
    data class Failed(val status: ChapterStatus) : ChapterLength
}

data class EpubResolvedChapter(val id: String, val title: String, val status: ChapterStatus,
                               val ranges: List<ChapterRange>, val introduction: ChapterRange? = null,
                               val warnings: List<EpubWarning> = emptyList(),
                               val length: ChapterLength = ChapterLength.Unknown,
                               val startBoundary: EpubBoundary? = null, val endBoundary: EpubBoundary? = null,
                               val capacity: EpubCapacity? = null, val version: EpubDirectoryVersion? = null,
                               val failedResources: List<EpubResourceFailure> = emptyList())

enum class EpubSelectionStatus { COMPLETE, PARTIAL, NO_TEXT, UNAVAILABLE, TOO_LARGE }
enum class EpubCompleteness { COMPLETE, PARTIAL, NO_TEXT, UNAVAILABLE, UNRELIABLE_BOUNDARY }
enum class EpubCapacity { FITS_EDITOR, NEEDS_SPLIT, EXCEEDS_TOTAL, UNKNOWN }

data class EpubResourceFailure(val spineIndex: Int, val path: String?, val error: EpubError,
                               val spineProblem: EpubSpineProblem? = null)

@ConsistentCopyVisibility
data class EpubTextUnitId internal constructor(val version: EpubDirectoryVersion, internal val key: String)
/** Ranges describe a parser-issued unit. Selection requests pass its ID back to the session. */
data class EpubTextUnit(val id: EpubTextUnitId, val chapterId: String?, val ranges: List<ChapterRange>,
                       val status: ChapterStatus, val warnings: List<EpubWarning>,
                       val sharesStart: Boolean = false)
/** Captures the selection when it is constructed, including when a caller passes a mutable set. */
class EpubUnitSelection(val version: EpubDirectoryVersion, unitIds: Set<EpubTextUnitId>) {
    val unitIds: Set<EpubTextUnitId> = immutableSet(unitIds)

    fun copy(version: EpubDirectoryVersion = this.version, unitIds: Set<EpubTextUnitId> = this.unitIds) =
        EpubUnitSelection(version, unitIds)

    override fun equals(other: Any?): Boolean =
        other is EpubUnitSelection && version == other.version && unitIds == other.unitIds

    override fun hashCode(): Int = 31 * version.hashCode() + unitIds.hashCode()
}

data class EpubResourceSlice(val spineIndex: Int, val start: Int, val endExclusive: Int)
/** Length counts the known output, including separators. Check completeness before treating it as a total. */
data class EpubSelection(val chapterIds: Set<String>, val slices: List<EpubResourceSlice>,
                         val length: EpubTextLength, val status: EpubSelectionStatus,
                         val unavailable: Map<String, ChapterStatus>, val warnings: List<EpubWarning>,
                         val completeness: EpubCompleteness, val capacity: EpubCapacity,
                         val failedResources: List<EpubResourceFailure>, val version: EpubDirectoryVersion,
                         val coversAllLinearPositions: Boolean, val request: EpubUnitSelection) {
    val utf16Length get() = length.utf16Length
    val displayCharacterCount get() = length.displayCharacterCount
    val characters get() = utf16Length
    val canUseSingleEditor get() = completeness == EpubCompleteness.COMPLETE && capacity == EpubCapacity.FITS_EDITOR
}
/** Result snapshot, valid as a value after the session closes. The preview can contain safe partial text. */
data class EpubExtraction(val selection: EpubSelection, val text: String?) {
    val completeText get() = text?.takeIf {
        it.isNotEmpty() && selection.completeness == EpubCompleteness.COMPLETE &&
            (selection.capacity == EpubCapacity.FITS_EDITOR || selection.capacity == EpubCapacity.NEEDS_SPLIT) &&
            it.length.toLong() == selection.utf16Length
    }
}
data class EpubSupplement(val title: String, val slice: EpubResourceSlice, val unit: EpubTextUnit)
data class EpubSupplementScan(val version: EpubDirectoryVersion, val entries: List<EpubSupplement>,
                              val complete: Boolean, val failedResources: List<EpubResourceFailure>,
                              val uncertainSpineIndices: Set<Int>, val warnings: List<EpubWarning>)

internal val contentTypes = setOf("application/xhtml+xml", "text/html")
internal fun warningsCopy(warnings: Collection<EpubWarning>) = warnings.distinct()
internal fun <T> immutableList(values: Collection<T>): List<T> = Collections.unmodifiableList(ArrayList(values))
internal fun <T> immutableSet(values: Collection<T>): Set<T> = Collections.unmodifiableSet(LinkedHashSet(values))
