package me.aireader.app

import java.util.concurrent.CancellationException
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class ArticleSplitterTest {
    private fun split(text: String, value: Int, mode: SplitMode = SplitMode.COUNT): ArticleSplitResult {
        val result = ArticleSplitter.split(text, mode, value)
        assertEquals(text, result.parts.joinToString(""))
        assertEquals(text.length, result.totalLength)
        assertTrue(result.parts.all { it.isNotBlank() })
        if (mode == SplitMode.COUNT) assertEquals(value, result.parts.size)
        return result
    }

    @Test fun invalidArgumentsAndImpossibleCounts() {
        for ((input, n) in listOf("" to 2, " \n\t" to 2, " 甲 " to 2, " 甲 乙 " to 3,
            "甲乙" to -1, "甲乙" to 0, "甲乙" to 1, "甲乙" to ArticleSplitter.MAX_PARTS + 1)) {
            assertTrue(runCatching { ArticleSplitter.split(input, SplitMode.COUNT, n) }.exceptionOrNull() is ArticleSplitException)
        }
        for (target in listOf(-1, 0, 2, 3)) {
            assertTrue(runCatching { ArticleSplitter.split("甲乙", SplitMode.TARGET_LENGTH, target) }.exceptionOrNull() is ArticleSplitException)
        }
    }

    @Test fun preservesChineseEnglishAndMixedTextIncludingOriginalLineEndings() {
        for (paragraph in listOf("中文自然段。", "English paragraph!", "混合段落 (English 3.14).")) {
            val text = "  \r\n" + (paragraph + "  \r\n\r\n\t").repeat(80) + "\n "
            for (n in listOf(2, 3, 5, 10)) split(text, n)
        }
    }

    @Test fun keepsHeadingWithBodyAndIndentationInNextSection() {
        val sections = listOf("# 一级", "## 二级", "### 三级").map { "  $it\r\n\r\n" + "正文。".repeat(24) + "\r\n" }
        assertEquals(sections, split(sections.joinToString(""), 3).parts)
    }

    @Test fun prefersBoundariesAroundMarkdownBlocks() {
        val blocks = listOf("````kt\nval n = 3\n```\nval m = n\n````", "~~~\ncode\n~~~",
            "| A | B |\n|---|---|\n| 1 | 2 |", "- item one\n- item two\n  continued",
            "> quote one\n> quote two")
        for (block in blocks) {
            val text = "前".repeat(100) + "\n" + block + "\n" + "后".repeat(100)
            assertTrue(split(text, 2).parts.any { block in it })
        }
        val oversized = "```\n" + "code line\n".repeat(400) + "```"
        assertTrue(split(oversized, 5).dividedStructure)
    }

    @Test fun prefersSentenceEndIncludingClosingQuotes() {
        val sentence = "（他说：“" + "甲".repeat(80) + "。”）"
        assertEquals(listOf(sentence, sentence), split(sentence + sentence, 2).parts)
        val english = "Dr. Brown measured 3.14 meters. "
        assertEquals(listOf(english, english), split(english.repeat(2), 2).parts)
    }

    @Test fun safeFallbackPreservesExtendedGraphemesEvenAtMaximumFeasibleCount() {
        val units = listOf("👩🏽‍💻", "e\u0301", "🇨🇳", "1️⃣", "👨‍👩‍👧‍👦", "汉", "𠀀")
        assertEquals(units, split(units.joinToString(""), units.size).parts)
        val rare = " ".repeat(3000) + "👩🏽‍💻\r\n🇨🇳   e\u0301\n"
        split(rare, 3)
    }

    @Test fun aWideWhitespaceGapCanBeBalancedWithoutBreakingCrlf() {
        val text = "a" + "\r\n".repeat(1000) + "b"
        val result = split(text, 2)
        assertTrue(result.parts.all { it.length in 1000..1002 })
        assertFalse(result.parts.first().endsWith("\r"))
    }

    @Test fun targetLengthRebalancesTheTailAndReportsRealLengths() {
        val text = "a".repeat(32000)
        val result = split(text, 10000, SplitMode.TARGET_LENGTH)
        assertEquals(3, result.parts.size)
        assertTrue(result.parts.all { it.length in 10666..10667 })
        assertEquals(2, split("123456", 5, SplitMode.TARGET_LENGTH).parts.size)
    }

    @Test fun deterministicRandomLosslessRoundTrips() {
        val random = Random(46)
        val atoms = listOf("甲", "x", "\r\n", "\n", " ", "👩‍💻", "e\u0301", "\t", "#", "。")
        repeat(100) {
            val text = buildString { repeat(400) { append(atoms.random(random)) } }
            split(text, random.nextInt(2, 50))
        }
    }

    @Test(timeout = 60_000) fun millionCharacterArticleAtMaximumPartCount() {
        val text = "甲乙丙丁。".repeat(200_000)
        split(text, ArticleSplitter.MAX_PARTS)
    }

    @Test fun largePreviewCooperativelyCancels() {
        var checks = 0
        val failure = runCatching {
            ArticleSplitter.split("甲".repeat(100_000), SplitMode.COUNT, 2) {
                if (++checks == 5) throw CancellationException()
            }
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
    }
}
