package me.aireader.app.epub

import java.util.Collections
import org.jsoup.nodes.Element

private const val NCX = "application/x-dtbncx+xml"
private const val EPUB_NS = "http://www.idpf.org/2007/ops"

internal data class InitialDirectory(val source: EpubDirectory, val nodes: List<EpubChapterNode>,
                                     val warnings: List<EpubWarning>, val candidate: Int = 0,
                                     val resource: String? = null)

internal data class DirectoryCandidate(val source: EpubDirectory, val item: EpubManifestItem,
                                       val multiple: Boolean, val firstOfSource: Boolean)

internal fun buildDirectoryCandidates(book: EpubPackage): List<DirectoryCandidate> {
    val explicit = book.manifest[book.tocId]?.takeIf { it.mediaType == NCX }
    val ncx = (listOfNotNull(explicit) + book.manifest.values.filter { it.mediaType == NCX }).distinct()
    val nav = book.manifest.values.filter { "nav" in it.properties && it.mediaType in contentTypes }
    val navFirst = book.metadata.version.startsWith("3")
    val candidates = if (navFirst) listOf(EpubDirectory.NAV to nav, EpubDirectory.NCX to ncx)
        else listOf(EpubDirectory.NCX to ncx, EpubDirectory.NAV to nav)
    return candidates.flatMap { (kind, items) ->
        items.mapIndexed { index, item -> DirectoryCandidate(kind, item, items.size > 1, index == 0) }
    }
}

internal suspend fun loadDirectory(archive: EpubArchive, book: EpubPackage, limits: EpubLimits,
                                  budget: EpubBudget, after: InitialDirectory? = null): InitialDirectory {
    val warnings = after?.warnings.orEmpty().toMutableList()
    if (after != null) warnings.add(EpubWarning(EpubWarningCode.INVALID_DIRECTORY, after.resource))
    val preferred = if (book.metadata.version.startsWith("3")) EpubDirectory.NAV else EpubDirectory.NCX
    val candidates = book.directoryCandidates
    for (index in (after?.candidate ?: 0) until candidates.size) {
        budget.check()
        val (kind, item, multiple, firstOfSource) = candidates[index]
        if (multiple && firstOfSource) warnings.add(EpubWarning(EpubWarningCode.MULTIPLE_DIRECTORIES, item.path))
        val candidate = index + 1
        try {
            if (item.path in book.encrypted) throw EpubException(EpubError.ENCRYPTED, item.path)
            val builder = DirectoryBuilder(archive, book, item.path, kind, candidate, limits, budget.check)
            val nodes = if (kind == EpubDirectory.NCX) {
                builder.ncx(readXml(archive, item.path, limits, budget))
            } else {
                val dom = parseEpubHtml(archive.read(item.path, limits.metadataBytes, budget), item.path, limits,
                    item.mediaType == "text/html", budget.check)
                builder.nav(dom)
            }
            warnings.addAll(builder.warnings)
            if (builder.usable == 0) throw EpubException(EpubError.INVALID_CONTENT, item.path)
            if (candidate > 1 || kind != preferred) warnings.add(EpubWarning(EpubWarningCode.DIRECTORY_FALLBACK, item.path))
            return InitialDirectory(kind, Collections.unmodifiableList(nodes), warningsCopy(warnings), candidate, item.path)
        } catch (failure: EpubException) {
            if (failure.code == EpubError.LIMIT && failure.resource == null) throw failure
            warnings.add(EpubWarning(EpubWarningCode.INVALID_DIRECTORY, item.path))
        }
    }
    warnings.add(EpubWarning(EpubWarningCode.DIRECTORY_FALLBACK))
    val linear = book.spine.filter { it.linear }
    val fallback = linear.ifEmpty { book.spine.filter { it.path != null && it.mediaType in contentTypes } }
    if (fallback.size > limits.chapters) throw EpubException(EpubError.LIMIT)
    val nodes = fallback.map { item ->
        budget.check()
        val path = item.path
        val id = "spine:${item.index}"
        val status = when {
            item.problem == EpubSpineProblem.ENCRYPTED -> ChapterStatus.ENCRYPTED
            path == null || item.problem == EpubSpineProblem.MISSING_RESOURCE -> ChapterStatus.MISSING_RESOURCE
            item.problem != null -> ChapterStatus.UNSUPPORTED
            else -> ChapterStatus.UNRESOLVED
        }
        if (status != ChapterStatus.UNRESOLVED) warnings.add(EpubWarning(EpubWarningCode.UNREADABLE_CONTENT, path, id))
        EpubChapterNode(id, path?.substringAfterLast('/') ?: item.manifestId.ifBlank { id },
            path?.let { ChapterTarget(it) }, emptyList(), status)
    }
    return InitialDirectory(EpubDirectory.SPINE, Collections.unmodifiableList(nodes), warningsCopy(warnings))
}

private class DirectoryBuilder(private val archive: EpubArchive, book: EpubPackage, private val path: String,
                               private val kind: EpubDirectory, private val candidate: Int,
                               private val limits: EpubLimits, private val check: () -> Unit) {
    private val spine = book.spine.filter { it.path != null }.groupBy { it.path }
    private val encrypted = book.encrypted
    private val ids = mutableSetOf<String>()
    private var count = 0
    var usable = 0
        private set
    val warnings = mutableListOf<EpubWarning>()

    fun ncx(root: EpubXmlNode): List<EpubChapterNode> {
        val map = root.takeIf { it.name == "ncx" && it.namespace in setOf("", "http://www.daisy.org/z3986/2005/ncx/") }
            ?.child("navMap") ?: throw EpubException(EpubError.INVALID_XML, path)
        return map.children("navPoint").map { ncxPoint(it, 1) }
    }

    private fun ncxPoint(point: EpubXmlNode, depth: Int): EpubChapterNode {
        val id = allocate(depth)
        val rawId = point["id"]
        if (rawId.isNotEmpty() && !ids.add(rawId)) warnings.add(EpubWarning(EpubWarningCode.DUPLICATE_DIRECTORY_ID, path, id))
        val label = point.child("navLabel")?.child("text")?.text?.toString().orEmpty()
        val link = point.child("content")
        return node(id, label, link?.get("src"), link?.usesBase == true, point.children("navPoint").map { ncxPoint(it, depth + 1) })
    }

    fun nav(root: Element): List<EpubChapterNode> {
        val elements = root.getAllElements()
        val usesHtmlBase = elements.any { it.epubTag == "base" && it.hasAttr("href") }
        val toc = elements.firstOrNull { it.epubTag == "nav" && isToc(it) }
            ?: throw EpubException(EpubError.INVALID_CONTENT, path)
        return toc.children().filter { it.epubTag in setOf("ol", "ul") }.flatMap { navList(it, 1, usesHtmlBase) }
    }

    private fun navList(list: Element, depth: Int, usesHtmlBase: Boolean): List<EpubChapterNode> =
        list.children().filter { it.epubTag == "li" }.map { entry ->
            val id = allocate(depth)
            val label = entry.children().firstOrNull { it.epubTag in setOf("a", "span") }
            val link = label?.takeIf { it.epubTag == "a" && it.hasAttr("href") }?.attr("href")
            val children = entry.children().filter { it.epubTag in setOf("ol", "ul") }
                .flatMap { navList(it, depth + 1, usesHtmlBase) }
            val title = label?.text() ?: entry.ownText()
            node(id, title, link, usesHtmlBase || label?.parents()?.any { it.hasAttr("xml:base") } == true ||
                label?.hasAttr("xml:base") == true, children)
        }

    private fun isToc(el: Element): Boolean = el.attributes().any { attribute ->
        val prefix = attribute.key.substringBefore(':', "")
        if (prefix.isEmpty() || attribute.key.substringAfter(':') != "type" ||
            !attribute.value.split(Regex("\\s+")).contains("toc")) return@any false
        val key = "xmlns:$prefix"
        val namespace = sequenceOf(el).plus(el.parents().asSequence()).firstOrNull { it.hasAttr(key) }?.attr(key)
        namespace == EPUB_NS || (namespace == null && prefix == "epub")
    }

    private fun allocate(depth: Int): String {
        check()
        if (depth > limits.directoryDepth || ++count > limits.chapters) throw EpubException(EpubError.LIMIT, path)
        return "${kind.name.lowercase()}:$candidate:$count"
    }

    private fun node(id: String, label: String, href: String?, base: Boolean, children: List<EpubChapterNode>): EpubChapterNode {
        val target = try {
            if (href == null || base) null else EpubPath.resolve(href, path)
        } catch (_: EpubException) { null }
        val refs = target?.let { spine[it.resourcePath] }.orEmpty()
        val state = when {
            target == null -> if (href == null && children.isNotEmpty()) ChapterStatus.GROUP else ChapterStatus.INVALID_TARGET
            target.resourcePath in encrypted -> ChapterStatus.ENCRYPTED
            target.resourcePath !in archive -> ChapterStatus.MISSING_RESOURCE
            refs.size > 1 -> ChapterStatus.INVALID_TARGET
            refs.none { it.mediaType in contentTypes } -> ChapterStatus.UNSUPPORTED
            else -> ChapterStatus.UNRESOLVED
        }
        if (state == ChapterStatus.UNRESOLVED) usable++
        else if (state != ChapterStatus.GROUP) warnings.add(EpubWarning(
            if (state == ChapterStatus.UNSUPPORTED) EpubWarningCode.UNSUPPORTED_TARGET else EpubWarningCode.INVALID_TARGET,
            target?.resourcePath ?: path, id))
        val title = label.trim().takeIf { it.isNotEmpty() } ?: run {
            warnings.add(EpubWarning(EpubWarningCode.MISSING_TITLE, path, id))
            target?.resourcePath?.substringAfterLast('/') ?: id
        }
        return EpubChapterNode(id, title, target, Collections.unmodifiableList(children), state)
    }
}
