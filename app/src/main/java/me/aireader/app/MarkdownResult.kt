package me.aireader.app

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.ClickableText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.em
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text as MarkdownText
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.Parser
import java.net.URI

object MarkdownDocument {
    private val parser = Parser.builder().extensions(listOf(TablesExtension.create())).build()

    fun blocks(markdown: String): List<Node> = children(parser.parse(markdown))

    fun streamingChunks(content: String, maxChars: Int = 2000): List<String> {
        require(maxChars > 1)
        val chunks = ArrayList<String>()
        var start = 0
        while (start < content.length) {
            var end = minOf(start + maxChars, content.length)
            if (end < content.length && Character.isHighSurrogate(content[end - 1]) &&
                Character.isLowSurrogate(content[end])) end--
            chunks += content.substring(start, end)
            start = end
        }
        return chunks
    }

    fun children(node: Node): List<Node> {
        val result = ArrayList<Node>()
        var child = node.firstChild
        while (child != null) {
            result += child
            child = child.next
        }
        return result
    }

    fun orderedNumber(list: OrderedList, index: Int): Int = list.startNumber + index

    fun safeLink(destination: String): String? = try {
        URI(destination).takeIf {
            val scheme = it.scheme?.lowercase()
            scheme in setOf("http", "https", "mailto") &&
                (scheme == "mailto" || !it.host.isNullOrBlank())
        }?.toString()
    } catch (_: Exception) { null }
}

// The shared block renderer also serves chat, which keeps its Material typography.
private val LocalReadingMetrics = compositionLocalOf<MarkdownReadingMetrics?> { null }
private const val BASE_READING_FONT_SIZE_PX = 24f

private class MarkdownReadingMetrics(private val fontScale: Float, bodyEm: Dp) {
    val paragraphGap = bodyEm * 0.8f
    val listItemGap = bodyEm * 0.5f

    fun style(base: TextStyle, lineHeight: Float = BodyLineHeight): TextStyle =
        base.scaledReadingStyle(fontScale, lineHeight)

    companion object {
        const val BodyLineHeight = 1.6f // paragraphs and list items
        const val HeadingLineHeight = 1.3f
        const val CodeAndTableLineHeight = 1.5f
    }
}

private fun TextStyle.scaledReadingStyle(fontScale: Float, lineHeight: Float): TextStyle =
    copy(fontSize = fontSize * fontScale, lineHeight = lineHeight.em)

@Composable
internal fun PlainTextReading(content: String, scrollState: ScrollState, fontSizePx: Int) {
    val text = remember(content) { spacedPlainText(content) }
    Text(text, modifier = Modifier.fillMaxSize().verticalScroll(scrollState)
        .padding(horizontal = 16.dp, vertical = 12.dp),
        style = MaterialTheme.typography.bodyMedium.scaledReadingStyle(
            fontSizePx / BASE_READING_FONT_SIZE_PX, MarkdownReadingMetrics.BodyLineHeight))
}

private fun spacedPlainText(content: String): AnnotatedString = buildAnnotatedString {
    append(content)
    val paragraph = ParagraphStyle()
    var paragraphStart = 0
    var lineStart = 0
    var previousLineHasText = false
    while (lineStart < content.length) {
        val newline = content.indexOf('\n', lineStart)
        val lineEnd = if (newline == -1) content.length else newline
        val lineHasText = (lineStart until lineEnd).any { !content[it].isWhitespace() }
        if (previousLineHasText && lineHasText) {
            // A layout paragraph ending in LF includes a trailing empty line. Use it as
            // the gap only when the original text has no blank line at this boundary.
            addStyle(paragraph, paragraphStart, lineStart)
            paragraphStart = lineStart
        }
        previousLineHasText = lineHasText
        lineStart = lineEnd + 1
    }
}

@Composable
private fun markdownStyle(style: TextStyle, lineHeight: Float = MarkdownReadingMetrics.BodyLineHeight): TextStyle =
    LocalReadingMetrics.current?.style(style, lineHeight) ?: style

@Composable
fun MarkdownResult(content: String, listState: LazyListState, streaming: Boolean,
                   fontSizePx: Int, modifier: Modifier = Modifier, header: (@Composable () -> Unit)? = null) {
    val scale = fontSizePx / BASE_READING_FONT_SIZE_PX
    val bodySize = MaterialTheme.typography.bodyMedium.fontSize * scale
    val bodyEm = with(LocalDensity.current) { bodySize.toDp() }
    val metrics = remember(scale, bodyEm) { MarkdownReadingMetrics(scale, bodyEm) }
    CompositionLocalProvider(LocalReadingMetrics provides metrics) {
        if (streaming) {
            val chunks = remember(content) { MarkdownDocument.streamingChunks(content) }
            LazyColumn(modifier = modifier.fillMaxSize(), state = listState,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
                if (header != null) item { header() }
                items(chunks) { Text(it, style = markdownStyle(MaterialTheme.typography.bodyMedium)) }
            }
        } else {
            val blocks = remember(content) {
                try { MarkdownDocument.blocks(content) } catch (_: Exception) { null }
            }
            LazyColumn(modifier = modifier.fillMaxSize(), state = listState,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(metrics.paragraphGap)) {
                if (header != null) item { header() }
                if (blocks == null) item { Text(content, style = markdownStyle(MaterialTheme.typography.bodyMedium)) }
                else items(blocks) { MarkdownBlock(it) }
            }
        }
    }
}

@Composable
fun MarkdownMessage(content: String, modifier: Modifier = Modifier) {
    val blocks = remember(content) {
        try { MarkdownDocument.blocks(content) } catch (_: Exception) { null }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (blocks == null) Text(content, style = MaterialTheme.typography.bodyMedium)
        else blocks.forEach { MarkdownBlock(it) }
    }
}

@Composable
private fun MarkdownBlock(node: Node) {
    when (node) {
        is Heading -> InlineMarkdown(node, when (node.level) {
            1 -> MaterialTheme.typography.headlineMedium
            2 -> MaterialTheme.typography.headlineSmall
            3 -> MaterialTheme.typography.titleLarge
            4 -> MaterialTheme.typography.titleMedium
            5 -> MaterialTheme.typography.titleSmall
            else -> MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold)
        }, lineHeight = MarkdownReadingMetrics.HeadingLineHeight)
        is Paragraph -> InlineMarkdown(node, MaterialTheme.typography.bodyMedium)
        is FencedCodeBlock -> CodeBlock(node.literal)
        is IndentedCodeBlock -> CodeBlock(node.literal)
        is BlockQuote -> Surface(color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.small) {
            Column(Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(LocalReadingMetrics.current?.paragraphGap ?: 6.dp)) {
                MarkdownDocument.children(node).forEach { MarkdownBlock(it) }
            }
        }
        is BulletList -> MarkdownList(node, ordered = false)
        is OrderedList -> MarkdownList(node, ordered = true)
        is TableBlock -> MarkdownTable(node)
        is ThematicBreak -> HorizontalDivider()
        is HtmlBlock -> Text(node.literal, style = markdownStyle(MaterialTheme.typography.bodyMedium))
        else -> MarkdownDocument.children(node).forEach { MarkdownBlock(it) }
    }
}

@Composable
private fun MarkdownList(node: Node, ordered: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(LocalReadingMetrics.current?.listItemGap ?: 6.dp)) {
        MarkdownDocument.children(node).filterIsInstance<ListItem>().forEachIndexed { index, item ->
            Row(Modifier.fillMaxWidth()) {
                Text(if (ordered) "${MarkdownDocument.orderedNumber(node as OrderedList, index)}."
                    else "•", modifier = Modifier.width(28.dp),
                    style = markdownStyle(MaterialTheme.typography.bodyMedium))
                Column(Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(LocalReadingMetrics.current?.paragraphGap ?: 4.dp)) {
                    MarkdownDocument.children(item).forEach { MarkdownBlock(it) }
                }
            }
        }
    }
}

@Composable
private fun CodeBlock(value: String) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
        Text(value.trimEnd('\n'), modifier = Modifier.horizontalScroll(rememberScrollState()).padding(12.dp),
            style = markdownStyle(MaterialTheme.typography.bodySmall, MarkdownReadingMetrics.CodeAndTableLineHeight),
            fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun MarkdownTable(node: TableBlock) {
    val rows = remember(node) {
        MarkdownDocument.children(node).flatMap { MarkdownDocument.children(it) }
            .map { MarkdownDocument.children(it).filterIsInstance<TableCell>() }
    }
    Column(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        rows.forEachIndexed { rowIndex, cells ->
            Row(Modifier.background(if (rowIndex == 0) MaterialTheme.colorScheme.surfaceVariant
                else MaterialTheme.colorScheme.surface)) {
                cells.forEach { cell ->
                    InlineMarkdown(cell, MaterialTheme.typography.bodySmall.copy(
                        fontWeight = if (rowIndex == 0) FontWeight.Bold else FontWeight.Normal),
                        Modifier.width(170.dp).border(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            .padding(8.dp), lineHeight = MarkdownReadingMetrics.CodeAndTableLineHeight)
                }
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun InlineMarkdown(node: Node, style: TextStyle, modifier: Modifier = Modifier,
                           lineHeight: Float = MarkdownReadingMetrics.BodyLineHeight) {
    val uriHandler = LocalUriHandler.current
    val linkColor = MaterialTheme.colorScheme.primary
    val codeBackground = MaterialTheme.colorScheme.surfaceVariant
    val text = remember(node, linkColor, codeBackground) {
        annotatedInline(node, linkColor, codeBackground)
    }
    ClickableText(text = text, modifier = modifier,
        style = markdownStyle(style, lineHeight).copy(color = MaterialTheme.colorScheme.onSurface)) {
        text.getStringAnnotations("url", it, it).firstOrNull()?.item?.let { url ->
            try { uriHandler.openUri(url) } catch (_: Exception) { /* No suitable app for this link. */ }
        }
    }
}

private fun annotatedInline(node: Node, linkColor: androidx.compose.ui.graphics.Color,
                            codeBackground: androidx.compose.ui.graphics.Color): AnnotatedString =
    buildAnnotatedString {
        fun appendNode(current: Node) {
            when (current) {
                is MarkdownText -> append(current.literal)
                is Code -> {
                    pushStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBackground))
                    append(current.literal)
                    pop()
                }
                is Emphasis -> {
                    pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                    MarkdownDocument.children(current).forEach(::appendNode)
                    pop()
                }
                is StrongEmphasis -> {
                    pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                    MarkdownDocument.children(current).forEach(::appendNode)
                    pop()
                }
                is Link -> {
                    val safe = MarkdownDocument.safeLink(current.destination)
                    if (safe != null) {
                        pushStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
                        pushStringAnnotation("url", safe)
                    }
                    MarkdownDocument.children(current).forEach(::appendNode)
                    if (safe != null) { pop(); pop() }
                }
                is Image -> MarkdownDocument.children(current).forEach(::appendNode)
                is SoftLineBreak -> append(' ')
                is HardLineBreak -> append('\n')
                is HtmlInline -> append(current.literal)
                else -> MarkdownDocument.children(current).forEach(::appendNode)
            }
        }
        MarkdownDocument.children(node).forEach(::appendNode)
    }
