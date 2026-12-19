package me.aireader.app

import java.util.regex.Pattern
import kotlin.math.abs
import kotlin.math.roundToInt

enum class SplitMode { COUNT, TARGET_LENGTH }

enum class SplitIssue { INVALID_NUMBER, TARGET_TOO_LARGE, PART_LIMIT, TOO_LITTLE_CONTENT, TOO_LARGE }

class ArticleSplitException(val issue: SplitIssue) : IllegalArgumentException(issue.name)

class ArticleSplitResult internal constructor(
    val parts: List<String>,
    val totalLength: Int,
    val dividedStructure: Boolean
)

/** All lengths and offsets use String.length, as in the article editor. */
object ArticleSplitter {
    const val MAX_PARTS = 4096
    private val grapheme = Pattern.compile("\\X")
    private val heading = Regex("^(?:#{1,6}(?:\\s|$)|第[零〇一二三四五六七八九十百千万两0-9]+[章节回卷部]|(?:Chapter|Section)\\s+\\d+\\b)", RegexOption.IGNORE_CASE)
    private val listItem = Regex("^(?:[-+*]|\\d{1,9}[.)、])\\s+")
    private val abbreviations = setOf("mr", "mrs", "ms", "dr", "prof", "etc", "vs", "jr", "sr")
    private const val PROTECTED = -2
    private const val INTERNAL_LINE = -1
    private const val CHARACTER = 0
    private const val SENTENCE = 1
    private const val PARAGRAPH = 2
    private const val SECTION = 3

    fun split(text: String, mode: SplitMode, value: Int, checkCancelled: () -> Unit = {}): ArticleSplitResult {
        if (value <= 0) throw ArticleSplitException(SplitIssue.INVALID_NUMBER)
        val count = when (mode) {
            SplitMode.COUNT -> value
            SplitMode.TARGET_LENGTH -> {
                if (value >= text.length) throw ArticleSplitException(SplitIssue.TARGET_TOO_LARGE)
                (text.length.toDouble() / value).roundToInt().coerceAtLeast(2)
            }
        }
        if (count !in 2..MAX_PARTS) throw ArticleSplitException(SplitIssue.PART_LIMIT)
        val ranks = lineBoundaries(text, checkCancelled)
        // One cut per gap between nonblank graphemes. This guarantees that reserving
        // N more gaps also reserves enough real content for all remaining parts.
        val cuts = IntArray(text.length)
        val wideWhitespace = mutableMapOf<Int, IntRange>()
        var size = 0
        var lastContentEnd = -1
        var afterNewline = -1
        val clusters = grapheme.matcher(text)
        var scanned = 0
        while (clusters.find()) {
            if (scanned++ % 1024 == 0) checkCancelled()
            val start = clusters.start()
            val end = clusters.end()
            if ((start until end).all { text[it].isWhitespace() }) {
                if (text[start] == '\n' || text[start] == '\r') afterNewline = end
                continue
            }
            if (lastContentEnd >= 0) {
                val cut = if (afterNewline >= 0) afterNewline else start
                // Retain exceptional whitespace runs so an otherwise balanced
                // article will not get a nearly empty part beside a long blank gap.
                if (start - lastContentEnd >= 16) wideWhitespace[size] = lastContentEnd..start
                cuts[size++] = cut
                if (ranks[cut].toInt() == CHARACTER && endsSentence(text, lastContentEnd, start)) {
                    ranks[cut] = SENTENCE.toByte()
                }
            }
            lastContentEnd = end
            afterNewline = -1
        }
        if (size < count - 1) throw ArticleSplitException(SplitIssue.TOO_LITTLE_CONTENT)
        val parts = ArrayList<String>(count)
        var first = 0
        var offset = 0
        var dividedStructure = false
        for (remaining in count downTo 2) {
            checkCancelled()
            val average = (text.length - offset).toDouble() / remaining
            val ideal = offset + average
            val last = size - remaining + 1
            // Take the closest feasible cut even if whitespace or a large grapheme
            // puts every candidate outside the usual 20% balance window.
            val insertion = lowerBound(cuts, first, last + 1, ideal)
            var best = insertion.coerceAtMost(last)
            if (best > first && abs(cuts[best - 1] - ideal) <= abs(cuts[best] - ideal)) best--
            var i = lowerBound(cuts, first, last + 1, ideal - average * 0.2)
            while (i <= last && cuts[i] <= ideal + average * 0.2) {
                if (i % 1024 == 0) checkCancelled()
                if (ranks[cuts[i]] > ranks[cuts[best]] ||
                    (ranks[cuts[i]] == ranks[cuts[best]] && abs(cuts[i] - ideal) < abs(cuts[best] - ideal))) best = i
                i++
            }
            var end = cuts[best]
            if (abs(end - ideal) > average * 0.2) {
                val middle = ideal.roundToInt()
                for (neighbor in insertion - 1..insertion) {
                    val gap = wideWhitespace[neighbor] ?: continue
                    if (neighbor in first..last && middle in gap) {
                        best = neighbor
                        end = if (text[middle - 1] == '\r' && text[middle] == '\n') middle + 1 else middle
                        break
                    }
                }
            }
            dividedStructure = dividedStructure || ranks[end] < CHARACTER
            parts += text.substring(offset, end)
            first = best + 1
            offset = end
        }
        parts += text.substring(offset)
        return ArticleSplitResult(parts, text.length, dividedStructure)
    }

    private fun lowerBound(cuts: IntArray, from: Int, until: Int, target: Double): Int {
        var low = from
        var high = until
        while (low < high) {
            val mid = low + (high - low) / 2
            if (cuts[mid] < target) low = mid + 1 else high = mid
        }
        return low
    }

    private fun endsSentence(text: String, end: Int, next: Int): Boolean {
        val closers = "”’」』）】》〉\"')]}"
        if (text[next] in closers) return false
        var i = end - 1
        while (i > 0 && text[i] in closers) i--
        if (text[i] in "。！？!?") return true
        if (text[i] != '.' || next == end) return false
        var start = i
        while (start > 0 && i - start < 6 && text[start - 1].isLetter()) start--
        val word = text.substring(start, i)
        return word.length != 1 && word.lowercase() !in abbreviations
    }

    // Read line separators without normalizing them. Inside a Markdown block, a
    // line break is still preferable to cutting a line when the block is oversized.
    private fun lineBoundaries(text: String, checkCancelled: () -> Unit): ByteArray {
        val ranks = ByteArray(text.length + 1)
        var start = 0
        var fence = ""
        var previousBlock = ""
        var previousPlainLine = -1
        var headingNeedsBody = false
        while (start < text.length) {
            checkCancelled()
            var end = start
            while (end < text.length && text[end] != '\r' && text[end] != '\n') {
                if (end % 8192 == 0) checkCancelled()
                end++
            }
            var next = end
            if (next < text.length && text[next] == '\r') next++
            if (next < text.length && text[next] == '\n') next++
            val raw = text.substring(start, end)
            val line = raw.trimStart()
            val marker = line.firstOrNull()
            val run = if (marker == '`' || marker == '~') line.takeWhile { it == marker } else ""
            val insideFence = fence.isNotEmpty()
            val block = when {
                insideFence || run.length >= 3 -> "code"
                line.startsWith('>') -> "quote"
                line.contains('|') -> "table"
                listItem.containsMatchIn(line) || (previousBlock == "list" && raw != line && line.isNotEmpty()) -> "list"
                else -> ""
            }
            val underline = line.trimEnd()
            val setext = previousPlainLine >= 0 && (marker == '=' || marker == '-') && underline.all { it == marker }
            val isHeading = block.isEmpty() && (setext || heading.containsMatchIn(line))
            if (setext) {
                ranks.fill(PROTECTED.toByte(), previousPlainLine, start)
                ranks[previousPlainLine] = SECTION.toByte()
            }
            if (block.isNotEmpty() || isHeading) ranks.fill(PROTECTED.toByte(), start, next)
            ranks[start] = when {
                setext || insideFence || (block.isNotEmpty() && block == previousBlock) || headingNeedsBody -> INTERNAL_LINE
                isHeading -> SECTION
                else -> PARAGRAPH
            }.toByte()
            if (insideFence) {
                if (run.startsWith(fence) && line.substring(run.length).isBlank()) fence = ""
            } else if (run.length >= 3) fence = run
            if (line.isNotEmpty()) headingNeedsBody = isHeading
            previousPlainLine = if (block.isEmpty() && line.isNotBlank() && !isHeading) start else -1
            if (line.isNotEmpty() || previousBlock != "list") previousBlock = block
            start = next
        }
        return ranks
    }
}
