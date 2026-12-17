package me.aireader.app.epub

import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.Locale
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser

internal val Element.epubTag: String get() = tagName().substringAfter(':').lowercase(Locale.ROOT)

internal fun parseEpubHtml(bytes: ByteArray, path: String, limits: EpubLimits, check: () -> Unit): Document {
    check()
    // Bound markup density before building the DOM. A second pass checks actual nodes and depth.
    var markup = 0
    for (i in bytes.indices) {
        if (i % 8192 == 0) check()
        if (bytes[i] == 0x3c.toByte() && ++markup > limits.nodes) throw EpubException(EpubError.LIMIT, path)
    }
    val parser = Parser.htmlParser().setMaxDepth(limits.domDepth + 16)
    val document = try {
        ByteArrayInputStream(bytes).use { Jsoup.parse(it, EpubXml.encoding(bytes), "", parser) }
    } catch (failure: IOException) {
        throw EpubException(EpubError.INVALID_CONTENT, path, failure)
    } catch (failure: IllegalArgumentException) {
        throw EpubException(EpubError.INVALID_CONTENT, path, failure)
    }
    var node: Node = document
    var depth = 0
    var count = 0
    while (true) {
        check()
        if (++count > limits.nodes || depth > limits.domDepth) throw EpubException(EpubError.LIMIT, path)
        if (node.childNodeSize() > 0) {
            node = node.childNode(0)
            depth++
        } else {
            while (node !== document && node.nextSibling() == null) {
                node = node.parentNode() ?: throw EpubException(EpubError.INVALID_CONTENT, path)
                depth--
            }
            if (node === document) break
            node = requireNotNull(node.nextSibling())
        }
    }
    return document
}

internal data class IndexedEpubText(val text: String, val anchors: Map<String, Int>, val ambiguous: Set<String>,
                                   val title: String?)

private val blocks = setOf("address", "article", "aside", "caption", "dd", "details", "div", "dl", "dt", "figcaption",
    "figure", "footer", "header", "main", "nav", "p", "section", "summary", "h1", "h2", "h3", "h4", "h5", "h6")
private val headings = setOf("h1", "h2", "h3", "h4", "h5", "h6")
private val ignored = setOf("head", "title", "script", "style", "link", "iframe", "object", "embed", "audio", "video",
    "svg", "template", "noscript", "annotation", "annotation-xml", "input", "select", "textarea")

internal fun indexEpubText(bytes: ByteArray, path: String, limits: EpubLimits, check: () -> Unit): IndexedEpubText {
    val dom = parseEpubHtml(bytes, path, limits, check)
    val body = dom.body()
    return EpubTextBuilder(path, limits, check).build(body, dom.title())
}

private class EpubTextBuilder(private val path: String, private val limits: EpubLimits, private val check: () -> Unit) {
    private val text = StringBuilder()
    private val seen = mutableSetOf<String>()
    private val offsets = linkedMapOf<String, Int>()
    private val ambiguous = mutableSetOf<String>()
    private val pending = mutableListOf<String>()
    private var lineBreaks = 0
    private var trailingBreaks = 0
    private var space = false
    private var firstHeading: String? = null

    fun build(body: Element, title: String): IndexedEpubText {
        body.parent()?.let { rememberAnchors(it) }
        visit(body, Format())
        bindAnchors()
        return IndexedEpubText(text.toString(), offsets.toMap(), ambiguous.toSet(),
            firstHeading ?: title.trim().takeIf { it.isNotEmpty() })
    }

    private data class Format(val pre: Boolean = false, val quotes: Int = 0, val listDepth: Int = 0,
                              val inCell: Boolean = false, val caption: String? = null)

    private fun visit(node: Node, format: Format) {
        check()
        when (node) {
            is TextNode -> if (format.pre) verbatim(node.wholeText, format) else words(node.wholeText, format)
            is Element -> {
                if (hidden(node)) return
                val tag = node.epubTag
                val block = tag in blocks || tag in setOf("pre", "blockquote", "ol", "ul", "table")
                if (block) breakLine(2, format)
                rememberAnchors(node)
                if (tag in headings && firstHeading == null) firstHeading = node.text().trim().takeIf { it.isNotEmpty() }
                when (tag) {
                    "br" -> if (format.pre) verbatim("\n", format) else breakLine(minOf(2, lineBreaks + 1), format)
                    "hr" -> { verbatim("——", format); breakLine(2, format) }
                    "pre" -> children(node, format.copy(pre = true))
                    "blockquote" -> children(node, format.copy(quotes = format.quotes + 1))
                    "ol", "ul" -> list(node, format)
                    "tr" -> row(node, format)
                    "img" -> node.attr("alt").trim().takeIf { it.isNotEmpty() && it != format.caption }?.let { words(it, format) }
                    "figure" -> {
                        val caption = node.children().firstOrNull { it.epubTag == "figcaption" && !hidden(it) }?.text()
                        children(node, format.copy(caption = caption))
                    }
                    else -> children(node, format)
                }
                if (block) breakLine(2, format)
            }
        }
    }

    private fun children(node: Element, format: Format) = node.childNodes().forEach { visit(it, format) }

    private fun list(node: Element, format: Format) {
        var number = node.attr("start").toIntOrNull()?.toLong() ?: 1L
        val itemFormat = format.copy(listDepth = format.listDepth + 1)
        for (item in node.children()) {
            if (hidden(item)) continue
            if (item.epubTag != "li") {
                visit(item, itemFormat)
                continue
            }
            breakLine(1, format)
            rememberAnchors(item)
            number = item.attr("value").toIntOrNull()?.toLong() ?: number
            val marker = if (node.epubTag == "ol") "${number++}. " else "- "
            verbatim("  ".repeat(format.listDepth) + marker, format)
            children(item, itemFormat)
        }
    }

    private fun row(node: Element, format: Format) {
        breakLine(1, format)
        var first = true
        val cellFormat = format.copy(inCell = true)
        for (cell in node.children()) {
            if (hidden(cell)) continue
            if (cell.epubTag !in setOf("th", "td")) {
                visit(cell, cellFormat)
                continue
            }
            if (!first) verbatim(" | ", format)
            first = false
            rememberAnchors(cell)
            children(cell, cellFormat)
        }
        breakLine(1, format)
    }

    private fun hidden(node: Element): Boolean = node.epubTag in ignored || node.hasAttr("hidden") ||
        node.attr("aria-hidden").equals("true", ignoreCase = true)

    private fun rememberAnchors(el: Element) {
        val names = listOfNotNull(el.attr("id").takeIf(String::isNotEmpty),
            el.attr("xml:id").takeIf(String::isNotEmpty),
            el.attr("name").takeIf { el.epubTag == "a" && it.isNotEmpty() }).distinct()
        for (name in names) {
            if (name.length > 2048) throw EpubException(EpubError.LIMIT, path)
            if (!seen.add(name)) {
                ambiguous.add(name)
                offsets.remove(name)
            } else {
                if (seen.size > limits.anchors) throw EpubException(EpubError.LIMIT, path)
                pending.add(name)
            }
        }
    }

    private fun bindAnchors() {
        pending.forEach { if (it !in ambiguous) offsets[it] = text.length }
        pending.clear()
    }

    private fun breakLine(count: Int, format: Format) {
        if (format.inCell) space = true else { lineBreaks = maxOf(lineBreaks, count); space = false }
    }

    private fun beforeText(format: Format) {
        if (text.isNotEmpty()) {
            if (lineBreaks > 0) repeat((lineBreaks - trailingBreaks).coerceAtLeast(0)) { append("\n") }
            else if (space && trailingBreaks == 0 && !text.last().isWhitespace()) append(" ")
        }
        lineBreaks = 0
        space = false
        if (format.quotes > 0 && (text.isEmpty() || trailingBreaks > 0)) append("> ".repeat(format.quotes))
        bindAnchors()
    }

    private fun words(value: String, format: Format) {
        var start = 0
        while (start < value.length) {
            if (start % 1024 == 0) check()
            var end = start
            if (value[end] in " \t\n\r\u000C") {
                space = true
                start++
            } else {
                while (end < value.length && value[end] !in " \t\n\r\u000C") end++
                beforeText(format)
                append(value, start, end)
                start = end
            }
        }
    }

    private fun verbatim(value: String, format: Format) {
        if (value.isEmpty()) return
        beforeText(format)
        append(value)
    }

    private fun append(value: String, start: Int = 0, end: Int = value.length) {
        if (end - start > limits.indexChars - text.length) throw EpubException(EpubError.LIMIT, path)
        text.append(value, start, end)
        for (i in end - 1 downTo start) {
            if (value[i] != '\n') { trailingBreaks = end - i - 1; return }
        }
        trailingBreaks += end - start
    }
}
