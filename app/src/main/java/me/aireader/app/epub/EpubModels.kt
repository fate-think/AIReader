package me.aireader.app.epub

import me.aireader.app.DocumentCapacity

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
    INVALID_XML, INVALID_CONTENT, LIMIT, MISSING_RESOURCE, ENCRYPTED, CLOSED
}

class EpubException(val code: EpubError, val resource: String? = null, cause: Throwable? = null) :
    Exception(code.name, cause)

enum class EpubWarningCode {
    NONSTANDARD_MIMETYPE, ALTERNATE_PACKAGE, INVALID_MANIFEST_ITEM, MISSING_SPINE_ITEM,
    DUPLICATE_SPINE_RESOURCE, MULTIPLE_DIRECTORIES, DIRECTORY_FALLBACK, INVALID_DIRECTORY,
    INVALID_TARGET, DUPLICATE_DIRECTORY_ID, MISSING_TITLE, SHARED_START, OUT_OF_ORDER,
    DUPLICATE_ANCHOR, MISSING_ANCHOR, UNSUPPORTED_TARGET, NO_TEXT, UNREADABLE_CONTENT, INFERRED_END,
    FONT_OBFUSCATION, ENCRYPTED_RESOURCE
}

data class EpubWarning(val code: EpubWarningCode, val resource: String? = null, val chapterId: String? = null)

data class EpubMetadata(val title: String, val authors: List<String>, val version: String,
                        val language: String?, val displayName: String)

data class EpubManifestItem(val id: String, val href: String, val path: String, val mediaType: String,
                            val properties: Set<String>, val fallback: String?)

data class EpubSpineItem(val index: Int, val manifestId: String, val path: String?, val mediaType: String?,
                         val linear: Boolean)

enum class EpubDirectory { NAV, NCX, SPINE }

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
    UNRESOLVED, GROUP, AVAILABLE, PARTIAL, INVALID_TARGET, MISSING_RESOURCE, UNSUPPORTED, ENCRYPTED, NO_TEXT
}

sealed interface ChapterLength {
    data object Unknown : ChapterLength
    data object Empty : ChapterLength
    data class Counted(val characters: Long) : ChapterLength
    data class Failed(val status: ChapterStatus) : ChapterLength
}

data class EpubResolvedChapter(val id: String, val title: String, val status: ChapterStatus,
                               val ranges: List<ChapterRange>, val introduction: ChapterRange? = null,
                               val warnings: List<EpubWarning> = emptyList(),
                               val length: ChapterLength = ChapterLength.Unknown)

enum class EpubSelectionStatus { COMPLETE, PARTIAL, NO_TEXT, UNAVAILABLE, TOO_LARGE }

data class EpubResourceSlice(val spineIndex: Int, val start: Int, val endExclusive: Int)
data class EpubSelection(val chapterIds: Set<String>, val slices: List<EpubResourceSlice>,
                         val characters: Long, val status: EpubSelectionStatus,
                         val unavailable: Map<String, ChapterStatus>, val warnings: List<EpubWarning>,
                         val canUseSingleEditor: Boolean)
data class EpubExtraction(val selection: EpubSelection, val text: String?)
data class EpubSupplement(val title: String, val slice: EpubResourceSlice)

internal val contentTypes = setOf("application/xhtml+xml", "text/html")
internal fun warningsCopy(warnings: Collection<EpubWarning>) = warnings.distinct()
