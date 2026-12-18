package me.aireader.app.epub

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EpubCapacityRegressionTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun defaultCapacityBoundariesAreBasedOnUtf16Units() = runBlocking {
        val lengths = listOf(65_535, 65_536, 65_537, 1_999_999, 2_000_000, 2_000_001)
        val expected = listOf(EpubCapacity.FITS_EDITOR, EpubCapacity.FITS_EDITOR, EpubCapacity.NEEDS_SPLIT,
            EpubCapacity.NEEDS_SPLIT, EpubCapacity.NEEDS_SPLIT, EpubCapacity.EXCEEDS_TOTAL)
        for ((length, capacity) in lengths.zip(expected)) {
            val text = "😀" + "x".repeat(length - 2)
            val file = fixture(temp.newFile(), packageXml(item("a", "a.xhtml"), ref("a")),
                mapOf("Book/Setup/a.xhtml" to "<p>$text</p>"))
            EpubParser().openFile(file).use { book ->
                val id = book.chapters.single().id
                val result = book.extractChapters(setOf(id))
                assertEquals(capacity, result.selection.capacity)
                assertEquals(EpubCompleteness.COMPLETE, result.selection.completeness)
                assertEquals(length.toLong(), result.selection.utf16Length)
                assertEquals(length.toLong(), result.selection.displayCharacterCount)
                assertEquals(text.takeUnless { capacity == EpubCapacity.EXCEEDS_TOTAL }, result.completeText)
                assertEquals(result.selection, book.countSelectedChapters(setOf(id)))
            }
        }
    }

    @Test fun separatorCountsAgainstTotalButShortChaptersRemainAvailable() = runBlocking {
        val opf = packageXml(item("a", "a.xhtml") + item("b", "b.xhtml") + item("empty", "empty.xhtml"),
            ref("a") + ref("b") + ref("empty"))
        val file = fixture(temp.newFile(), opf, mapOf("Book/Setup/a.xhtml" to "<p>ab</p>",
            "Book/Setup/b.xhtml" to "<p>cd</p>", "Book/Setup/empty.xhtml" to "<p> </p>"))
        for ((limit, expected) in listOf(5 to EpubCapacity.EXCEEDS_TOTAL, 6 to EpubCapacity.FITS_EDITOR)) {
            EpubParser(EpubLimits(selectionChars = limit)).openFile(file).use { book ->
                val (a, b, empty) = book.chapters.map { it.id }
                assertEquals(ChapterLength.Unknown, book.resolveChapters(setOf(a)).single().length)
                assertEquals(ChapterLength.Empty, book.countChapter(empty).length)
                assertEquals(0L, book.countSelectedChapters(setOf(empty)).utf16Length)
                assertEquals("ab", book.extractChapters(setOf(a)).completeText)
                val all = book.extractChapters(setOf(a, b, empty))
                assertEquals(6L, all.selection.utf16Length)
                assertEquals(expected, all.selection.capacity)
                assertEquals(if (limit == 6) "ab\n\ncd" else null, all.completeText)
            }
        }
    }

    @Test fun subtractingChildCoverageCanKeepMultipleIndependentParentIntervals() {
        fun span(start: Int, end: Int) = ChapterRange(BookPosition(0, start), BookPosition(0, end))
        assertEquals(listOf(span(0, 5), span(10, 15), span(20, 25)),
            subtractChildRanges(span(0, 25), listOf(span(5, 10), span(15, 20))))
    }
}
