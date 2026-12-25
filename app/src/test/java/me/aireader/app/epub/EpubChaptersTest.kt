package me.aireader.app.epub

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EpubChaptersTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun sameResourceChaptersUseExactOffsetsAndKeepLegitimateRepeatedText() = runBlocking {
        val body = "<p>Unlisted intro</p><h1 id='a'>First</h1><p>Same text</p>" +
            "<h1 id='b'>Second</h1><p>Excluded</p><h1 id='c'>Third</h1><p>Same text</p>"
        val file = fixture(temp.newFile(), packageXml(item("nav", "../Navigation/contents.html", extra = "properties='nav'") +
            item("a", "../Text/doc.xhtml"), ref("a")),
            mapOf(TOC_PATH to nav(link("../Text/doc.xhtml#a", "First") + link("../Text/doc.xhtml#b", "Second") +
                link("../Text/doc.xhtml#c", "Third")), "Book/Text/doc.xhtml" to html(body)))
        EpubParser().openFile(file).use { book ->
            assertEquals(listOf("First", "Second", "Third"), book.chapters.map { it.title })
            assertTrue(book.chapters.all { it.initialStatus == ChapterStatus.UNRESOLVED })
            val ids = book.chapters.map { it.id }
            assertEquals("Second\n\nExcluded\n\n", book.extractChapters(setOf(ids[1])).text)
            val selected = linkedSetOf(ids[2], ids[0])
            val result = book.extractChapters(selected)
            assertEquals("First\n\nSame text\n\nThird\n\nSame text", result.text)
            assertEquals(result.text!!.length.toLong(), book.countSelectedChapters(selected).characters)
            assertEquals(result.text, book.extractChapters(linkedSetOf(ids[0], ids[2])).text)
            assertEquals(ChapterLength.Counted("Second\n\nExcluded\n\n".length.toLong()), book.countChapter(ids[1]).length)
            val supplement = book.uncoveredLinearText().single()
            assertEquals("Unlisted intro\n\n", book.extractSupplement(supplement).text)
        }
    }

    @Test fun parentIncludesIntroductionAndCrossFileRangeAndDeduplicatesChildren() = runBlocking {
        val items = item("third", "../Text/third.xhtml") + item("a", "../Text/a.xhtml") +
            item("notes", "../Text/notes.xhtml") + item("middle", "../Text/middle.xhtml") +
            item("nav", "../Navigation/contents.html", extra = "properties='nav'")
        val opf = packageXml(items, ref("a") + ref("notes", false) + ref("middle") + ref("third"))
        val children = link("../Text/a.xhtml#child", "Child") + link("../Text/third.xhtml#end", "Second")
        val toc = link("../Text/a.xhtml", "Part", children) +
            link("../Text/third.xhtml#next", "Next") + link("../Text/notes.xhtml", "Notes")
        val file = fixture(temp.newFile(), opf, linkedMapOf("Book/Text/third.xhtml" to html("<p>File prefix</p><p id='end'>Child B</p><p id='next'>Next</p>"),
            "Book/Text/middle.xhtml" to html("<p>Middle</p>"), TOC_PATH to nav(toc),
            "Book/Text/a.xhtml" to html("<p>Intro</p><p id='child'>Child A</p>"),
            "Book/Text/notes.xhtml" to html("Auxiliary")))
        EpubParser().openFile(file).use { book ->
            val part = book.chapters.first()
            val a = part.children.first()
            val second = part.children.last()
            val extracted = book.extractChapters(setOf(part.id, a.id, second.id))
            val expected = "Intro\n\nChild A\n\nMiddle\n\nFile prefix\n\nChild B\n\n"
            assertEquals(expected, extracted.text)
            assertEquals(expected.length.toLong(), book.countSelectedChapters(setOf(part.id)).characters)
            assertEquals("Child A\n\nMiddle\n\nFile prefix\n\n", book.extractChapters(setOf(a.id)).text)
            assertEquals(ChapterRange(BookPosition(0, 0), BookPosition(0, 7)), book.resolveChapters(setOf(part.id)).single().introduction)
            assertEquals("Auxiliary", book.extractChapters(setOf(book.chapters.last().id)).text)
            assertEquals(listOf(0, 2, 3), extracted.selection.slices.map { it.spineIndex })
        }
    }

    @Test fun groupingUsesAUnionAndAliasesShareTheSameStart() = runBlocking {
        val file = fixture(temp.newFile(), packageXml(item("ncx", "../Navigation/toc-custom.ncx", NCX_TEST) +
            item("body", "../Text/a.xhtml") + item("tail", "../Text/tail.xhtml"), ref("body") + ref("tail"),
            version = "2.0", toc = "toc='ncx'"),
            mapOf(NCX_PATH to ncx(
                point("duplicate", "Section", children = point("duplicate", "Same label", "../Text/a.xhtml#a",
                    point("", "", "../Text/a.xhtml#a")) + point("last", "Same label", "../Text/a.xhtml#c")) +
                    point("middle", "Middle", "../Text/a.xhtml#b") + point("missing", "Missing", "../Text/tail.xhtml#missing")),
                "Book/Text/a.xhtml" to html("<p id='a'>Alpha</p><p id='b'>Beta</p><p id='c'>Gamma</p>"),
                "Book/Text/tail.xhtml" to html("<p>Unknown tail</p>")))
        EpubParser().openFile(file).use { book ->
            val section = book.chapters[0]
            val alias = section.children[0].children.single()
            assertEquals(ChapterStatus.GROUP, section.initialStatus)
            assertNotEquals(alias.id, section.children[0].id)
            assertEquals("Alpha\n\nGamma", book.extractChapters(setOf(section.id, alias.id)).text)
            assertEquals("Alpha\n\n", book.extractChapters(setOf(alias.id)).text)
            val missing = book.chapters.last()
            val partial = book.extractChapters(setOf(section.id, missing.id))
            assertEquals(EpubSelectionStatus.PARTIAL, partial.selection.status)
            assertEquals(ChapterStatus.INVALID_TARGET, partial.selection.unavailable[missing.id])
            assertTrue(partial.selection.warnings.any { it.code == EpubWarningCode.MISSING_ANCHOR })
            val version = partial.selection.version
            assertEpubError(EpubError.STALE_SELECTION) {
                book.extractSelection(EpubUnitSelection(version, setOf(EpubTextUnitId(version, "unknown"))))
            }
            assertTrue(book.warnings.any { it.code == EpubWarningCode.DUPLICATE_DIRECTORY_ID })
        }
    }

    @Test fun unsupportedAndMissingSpineResourcesStayVisibleAsPartialExtraction() = runBlocking {
        val file = fixture(temp.newFile(), packageXml(item("nav", "../Navigation/contents.html", extra = "properties='nav'") +
            item("a", "a.xhtml") + item("gap", "missing.xhtml") + item("b", "b.xhtml") + item("outside", "out.xhtml"),
            ref("a") + ref("gap") + ref("b")), mapOf(TOC_PATH to nav(link("../Setup/a.xhtml", "A") +
            link("../Setup/b.xhtml", "B") + link("../Setup/out.xhtml", "Outside")),
            "Book/Setup/a.xhtml" to "<p>Alpha</p>", "Book/Setup/b.xhtml" to "<p>Beta</p>", "Book/Setup/out.xhtml" to "<p>Extra</p>"))
        EpubParser().openFile(file).use { book ->
            assertEquals(ChapterStatus.UNSUPPORTED, book.chapters.last().initialStatus)
            val first = book.extractChapters(setOf(book.chapters.first().id))
            assertEquals("Alpha", first.text)
            assertEquals(EpubSelectionStatus.PARTIAL, first.selection.status)
            assertEquals(ChapterStatus.PARTIAL, first.selection.unavailable.values.single())
        }
    }

    @Test fun inconsistentParentBoundariesDoNotExpandAnUnreliableRange() = runBlocking {
        val opf = packageXml(item("nav", "../Navigation/contents.html", extra = "properties='nav'") +
            item("a", "a.xhtml"), ref("a"))
        val file = fixture(temp.newFile(), opf, mapOf(
            TOC_PATH to nav(link("../Setup/a.xhtml#parent", "Parent", link("../Setup/a.xhtml#child", "Child")) +
                link("../Setup/a.xhtml#other", "Other")),
            "Book/Setup/a.xhtml" to "<p id='child'>Child</p><p id='other'>Other</p><p id='parent'>Late parent</p>"))
        EpubParser().openFile(file).use { book ->
            val parent = book.chapters.first()
            val result = book.extractChapters(setOf(parent.id))
            assertEquals("Child\n\n", result.text)
            assertEquals(EpubSelectionStatus.PARTIAL, result.selection.status)
            assertTrue(result.selection.warnings.any { it.code == EpubWarningCode.OUT_OF_ORDER && it.chapterId == parent.id })
            assertEquals(listOf("Parent", "Other"), book.chapters.map { it.title })
        }
    }

    @Test fun fallbackRetainsRepeatedSpineOccurrencesAndReportsEmptyText() = runBlocking {
        val opf = packageXml(item("a", "a.xhtml") + item("empty", "empty.xhtml"), ref("a") + ref("a") + ref("empty"))
        val file = fixture(temp.newFile(), opf, mapOf("Book/Setup/a.xhtml" to "<p>Repeat</p>",
            "Book/Setup/empty.xhtml" to "<img alt='' src='cover.png'>"))
        EpubParser().openFile(file).use { book ->
            val ids = book.chapters.map { it.id }
            assertEquals("Repeat\n\nRepeat", book.extractChapters(ids.take(2).toSet()).text)
            assertEquals(EpubSelectionStatus.NO_TEXT, book.extractChapters(setOf(ids.last())).selection.status)
            assertEquals(ChapterLength.Empty, book.countChapter(ids.last()).length)
        }
    }

    private companion object { const val NCX_TEST = "application/x-dtbncx+xml" }
}
