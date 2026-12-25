package me.aireader.app

import java.util.UUID

data class ArticlePartSource(val session: String, val index: Int, val count: Int)

/** Immutable in-memory draft. A document instance is also the revision of a preview. */
class ArticleDocument private constructor(
    val parts: List<String>,
    val index: Int,
    val totalLength: Long,
    val session: String,
    val editorKey: Any,
    val currentHasContent: Boolean,
    private val nonBlankParts: Int,
    val documentSource: DocumentSource?
) {
    val current: String get() = parts[index]
    val hasContent: Boolean get() = nonBlankParts > 0
    val segmented: Boolean get() = parts.size > 1
    val canGoBack: Boolean get() = index > 0
    val canGoForward: Boolean get() = index < parts.lastIndex
    val workItemId: String get() = if (segmented) "$session/$index" else session
    val source: ArticlePartSource? get() = if (segmented) ArticlePartSource(session, index, parts.size) else null

    fun edit(key: Any, text: String): ArticleDocument {
        if (key !== editorKey || text == current) return this
        val updated = parts.toMutableList().apply { set(index, text) }
        val hasText = text.isNotBlank()
        val count = when {
            currentHasContent == hasText -> nonBlankParts
            hasText -> nonBlankParts + 1
            else -> nonBlankParts - 1
        }
        return ArticleDocument(updated, index, totalLength - current.length + text.length,
            session, editorKey, hasText, count, documentSource?.copy(edited = true))
    }

    fun select(position: Int): ArticleDocument {
        if (position !in parts.indices || position == index) return this
        val hasText = nonBlankParts == parts.size || (hasContent && parts[position].isNotBlank())
        return ArticleDocument(parts, position, totalLength, session, Any(), hasText, nonBlankParts, documentSource)
    }

    fun fullText(): String {
        if (totalLength >= Int.MAX_VALUE) throw ArticleSplitException(SplitIssue.TOO_LARGE)
        return if (segmented) buildString(totalLength.toInt()) { parts.forEach { append(it) } } else current
    }

    fun withSplit(result: ArticleSplitResult): ArticleDocument {
        require(result.totalLength.toLong() == totalLength)
        return fromSplit(result, documentSource)
    }

    internal fun withDocumentSource(source: DocumentSource): ArticleDocument =
        ArticleDocument(parts, index, totalLength, session, editorKey, currentHasContent, nonBlankParts, source)

    // Reserve space for the merged UTF-16 text, editor layout and intermediate
    // buffers. This is a heap guard, not a device-independent TextField capacity.
    fun restore(availableHeapBytes: Long): ArticleDocument {
        if (!DocumentCapacity.fitsEditor(totalLength) || totalLength > availableHeapBytes / 32) throw ArticleSplitException(SplitIssue.TOO_LARGE)
        return plain(fullText(), documentSource)
    }

    companion object {
        private fun newSession() = UUID.randomUUID().toString()
        internal fun fromSplit(result: ArticleSplitResult, source: DocumentSource?): ArticleDocument =
            ArticleDocument(result.parts, 0, result.totalLength.toLong(), newSession(), Any(), true, result.parts.size, source)

        fun plain(text: String = "", source: DocumentSource? = null): ArticleDocument {
            val hasText = text.isNotBlank()
            return ArticleDocument(listOf(text), 0, text.length.toLong(), newSession(), Any(), hasText, if (hasText) 1 else 0, source)
        }
    }
}
