package me.aireader.app.epub

import org.jsoup.nodes.Element

private const val NCX = "application/x-dtbncx+xml"
private const val EPUB_NS = "http://www.idpf.org/2007/ops"

internal data class InitialDirectory(val source: EpubDirectory, val nodes: List<EpubChapterNode>,
                                     val warnings: List<EpubWarning>)

internal suspend fun loadDirectory(archive: EpubArchive, book: EpubPackage, limits: EpubLimits,
                                  budget: EpubBudget): InitialDirectory {
    val warnings = mutableListOf<EpubWarning>()
    val explicit = book.manifest[book.tocId]?.takeIf { it.mediaType == NCX }
    val ncx = (listOfNotNull(explicit) + book.manifest.values.filter { it.mediaType == NCX }).distinct()
    val nav = book.manifest.values.filter { "nav" in it.properties && it.mediaType in contentTypes }
    val navFirst = book.metadata.version.startsWith("3")
    val candidates = if (navFirst) listOf(EpubDirectory.NAV to nav, EpubDirectory.NCX to ncx)
        else listOf(EpubDirectory.NCX to ncx, EpubDirectory.NAV to nav)
    for ((kind, items) in candidates) {
        if (items.size > 1) warnings.add(EpubWarning(EpubWarningCode.MULTIPLE_DIRECTORIES, items.first().path))
        for (item in items) {
            budget.check()
            try {
                if (item.path in book.encrypted) throw EpubException(EpubError.ENCRYPTED, item.path)
                val builder = DirectoryBuilder(archive, book, item.path, kind, limits, budget.check)
                val nodes = if (kind == EpubDirectory.NCX) {
                    builder.ncx(readXml(archive, item.path, limits, budget))
                } else {
                    val dom = parseEpubHtml(archive.read(item.path, limits.metadataBytes, budget), item.path, limits, budget.check)
                    builder.nav(dom)
                }
                warnings.addAll(builder.warnings)
                if (builder.usable == 0) throw EpubException(EpubError.INVALID_CONTENT, item.path)
                if (kind != candidates.first().first) warnings.add(EpubWarning(EpubWarningCode.DIRECTORY_FALLBACK, item.path))
                return InitialDirectory(kind, nodes, warningsCopy(warnings))
            } catch (failure: EpubException) {
                if (failure.code == EpubError.LIMIT && failure.resource == null) throw failure
                warnings.add(EpubWarning(EpubWarningCode.INVALID_DIRECTORY, item.path))
            }
        }
    }
    warnings.add(EpubWarning(EpubWarningCode.DIRECTORY_FALLBACK))
    val resources = book.spine.filter { it.path != null && it.mediaType in contentTypes }
    val linear = resources.filter { it.linear }
    val fallback = linear.ifEmpty { resources }
    if (fallback.size > limits.chapters) throw EpubException(EpubError.LIMIT)
    val nodes = fallback.map { item ->
        val path = requireNotNull(item.path)
        EpubChapterNode("spine:${item.index}", path.substringAfterLast('/'), ChapterTarget(path), emptyList(),
            when {
                path in book.encrypted -> ChapterStatus.ENCRYPTED
                path !in archive -> ChapterStatus.MISSING_RESOURCE
                else -> ChapterStatus.UNRESOLVED
            })
    }
    return InitialDirectory(EpubDirectory.SPINE, nodes, warningsCopy(warnings))
}

private class DirectoryBuilder(private val archive: EpubArchive, book: EpubPackage, private val path: String,
                               private val kind: EpubDirectory, private val limits: EpubLimits, private val check: () -> Unit) {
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
        return "${kind.name.lowercase()}:$count"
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
        return EpubChapterNode(id, title, target, children, state)
    }
}
