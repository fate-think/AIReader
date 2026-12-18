package me.aireader.app.epub

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EpubPathAndXmlTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun relativePathsAndFragmentsDecodeExactlyOnce() {
        val base = "Book/Navigation/toc.ncx"
        assertEquals(ChapterTarget("Book/Navigation/toc.ncx", "单/节"), EpubPath.resolve("#单%2F节", base))
        assertEquals(ChapterTarget("Book/Text/Chapter 1.xhtml", "章二"),
            EpubPath.resolve("../Text/./Chapter%201.xhtml#%E7%AB%A0%E4%BA%8C", base))
        assertEquals("Book/Navigation/sub/第一章.xhtml", EpubPath.resolve("sub/第一章.xhtml", base).resourcePath)
        assertEquals("Book/Navigation/a+b.xhtml", EpubPath.resolve("a+b.xhtml", base).resourcePath)
        assertEquals("Book/Navigation/%20.xhtml", EpubPath.resolve("%2520.xhtml", base).resourcePath)
        for (value in listOf("/absolute.txt", "unsupported:resource", "https://example.invalid/chap.xhtml",
            "file:placeholder", "../outside.xhtml", "back\\slash.xhtml", "broken%xx.xhtml",
            "escaped%2Fsegment.xhtml", "%2e%2e/outside.xhtml")) {
            assertEquals(EpubError.UNSAFE_PATH,
                assertThrows(EpubException::class.java) { EpubPath.resolve(value) }.code)
        }
    }

    @Test fun strictXmlAcceptsLegacyDeclarationWithoutUsingItAndRejectsUnsupportedForms() {
        val legacy = """<!DOCTYPE example SYSTEM "urn:example:epub-test"><example>Text &amp; text</example>"""
        val node = EpubXml.parse(legacy.toByteArray(), "test.xml", EpubLimits()) {}
        assertEquals("Text & text", node.text.toString())
        val subset = "<!DOCTYPE example []><example>Text</example>"
        assertEquals(EpubError.UNSAFE_XML,
            assertThrows(EpubException::class.java) { EpubXml.parse(subset.toByteArray(), "test.xml", EpubLimits()) {} }.code)
        val deeplyNested = "<a>".repeat(10) + "text" + "</a>".repeat(10)
        assertEquals(EpubError.LIMIT, assertThrows(EpubException::class.java) {
            EpubXml.parse(deeplyNested.toByteArray(), "test.xml", EpubLimits(domDepth = 5)) {}
        }.code)
    }

    @Test fun explicitXmlBaseAndRepeatedSpinePathsDoNotResolveAmbiguously() = runBlocking {
        val content = "Book/Setup/a.xhtml"
        val opf = packageXml(item("nav", "../Navigation/contents.html", extra = "properties='nav'") +
            item("one", "a.xhtml") + item("two", "b.xhtml"), ref("one") + ref("one") + ref("two"))
        val file = fixture(temp.newFile(), opf, mapOf(content to "<p id='intro'>Duplicate</p>",
            "Book/Setup/b.xhtml" to "<p>Safe</p>", TOC_PATH to nav(
                link("../Setup/a.xhtml#intro", "Ambiguous") +
                    "<li xml:base='../Other/'><a href='b.xhtml'>Unsupported base</a></li>" +
                    link("../Setup/b.xhtml", "Safe"))))
        EpubParser().openFile(file).use { book ->
            assertEquals(3, book.spine.size)
            assertEquals(ChapterStatus.INVALID_TARGET, book.chapters[0].initialStatus)
            assertEquals(ChapterStatus.INVALID_TARGET, book.chapters[1].initialStatus)
            assertEquals("Safe", book.extractSelection(setOf(book.chapters.last().id)).text)
            assertTrue(book.warnings.any { it.code == EpubWarningCode.DUPLICATE_SPINE_RESOURCE })
            val scan = book.scanSupplements()
            assertFalse(scan.complete)
            assertTrue(scan.entries.isEmpty())
            assertTrue(scan.uncertainSpineIndices.containsAll(listOf(0, 1)))
        }
    }

    @Test fun directoryLimitsFallBackAndLargeFlatDirectoriesKeepStableIds() = runBlocking {
        val opf = packageXml(item("nav", "../Navigation/contents.html", extra = "properties='nav'") +
            item("body", "a.xhtml"), ref("body"))
        val links = (1..750).joinToString("") { link("../Setup/a.xhtml#c$it", "Chapter $it") }
        val text = (1..750).joinToString("") { "<p id='c$it'>Text $it</p>" }
        val file = fixture(temp.newFile(), opf, mapOf(TOC_PATH to nav(links), "Book/Setup/a.xhtml" to html(text)))
        EpubParser(EpubLimits(chapters = 50)).openFile(file).use { book ->
            assertEquals(EpubDirectory.SPINE, book.directorySource)
        }
        EpubParser().openFile(file).use { book ->
            assertEquals(750, book.chapters.map { it.id }.toSet().size)
            val id = book.chapters.last().id
            assertEquals("Text 750", book.extractSelection(setOf(id)).text)
            assertEquals(id, book.resolveChapters(setOf(id)).single().id)
        }
    }
}
