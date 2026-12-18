package me.aireader.app.epub

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EpubContainerTest {
    @get:Rule val temp = TemporaryFolder()
    private val opf = packageXml(item("book", "main.xhtml"), ref("book"))
    private val contents = mapOf("Book/Setup/main.xhtml" to html("<h1>Heading</h1><p>正文</p>", "Document"))

    @Test fun supportsPackageLocationsMetadataAndSpineFallback() = runBlocking {
        val file = fixture(temp.newFile(), opf, contents, rootfiles = listOf("Missing.opf", PACKAGE_PATH), storeMime = false)
        EpubParser().openFile(file).use { book ->
            assertEquals(EpubMetadata("Book Title", listOf("A", "B"), "3.0", "zh", file.name), book.metadata)
            assertEquals(EpubDirectory.SPINE, book.directorySource)
            assertEquals("Heading", book.resolveChapters().single().title)
            assertEquals("Heading\n\n正文", book.extractChapters(setOf(book.chapters.single().id)).text)
            assertTrue(book.warnings.any { it.code == EpubWarningCode.NONSTANDARD_MIMETYPE })
            assertTrue(book.warnings.any { it.code == EpubWarningCode.ALTERNATE_PACKAGE })
        }
        val unnamed = fixture(temp.newFile(), packageXml(item("book", "main.xhtml"), ref("book"), title = ""), contents)
        EpubParser().openFile(unnamed, "fallback.epub").use { assertEquals("fallback.epub", it.metadata.title) }
        assertTrue(file.isFile)
    }

    @Test fun navigationalPreferenceAndFallbackFollowPackageVersion() = runBlocking {
        val items = item("nav", "../Navigation/contents.html", extra = "properties='scripted nav'") +
            item("ncx", "../Navigation/toc-custom.ncx", "application/x-dtbncx+xml") + item("book", "main.xhtml")
        val navigation = nav(group("Part", link("../Setup/main.xhtml", "Nav")))
        val legacy = ncx(point("one", "NCX", "../Setup/main.xhtml"))
        for ((version, expected) in listOf("3.0" to EpubDirectory.NAV, "2.0" to EpubDirectory.NCX)) {
            val opf = packageXml(items, ref("book"), version, "toc='ncx'")
            val file = fixture(temp.newFile(), opf, contents + mapOf(TOC_PATH to navigation, NCX_PATH to legacy))
            EpubParser().openFile(file).use { book ->
                assertEquals(expected, book.directorySource)
                if (expected == EpubDirectory.NAV) {
                    assertEquals("Part", book.chapters.single().title)
                    assertEquals("Nav", book.chapters.single().children.single().title)
                }
            }
        }
        val epub3 = packageXml(items, ref("book"))
        val broken = fixture(temp.newFile(), epub3, contents + mapOf(TOC_PATH to "<nav><a href='absent'>Unusable</a></nav>",
            NCX_PATH to legacy))
        EpubParser().openFile(broken).use { assertEquals(EpubDirectory.NCX, it.directorySource) }
        val epub2 = packageXml(items, ref("book"), "2.0", "toc='ncx'")
        val noNcx = fixture(temp.newFile(), epub2, contents + mapOf(TOC_PATH to navigation, NCX_PATH to "<broken>"))
        EpubParser().openFile(noNcx).use { assertEquals(EpubDirectory.NAV, it.directorySource) }
    }

    @Test fun rejectsInvalidAndAmbiguousContainersAndLimits() = runBlocking {
        expect(EpubError.INVALID_ARCHIVE) { EpubParser().openFile(temp.newFile().apply { writeText("not a ZIP") }) }
        expect(EpubError.INVALID_PACKAGE) { EpubParser().openFile(zip(temp.newFile(), mapOf("example.txt" to "Text"))) }
        expect(EpubError.MISSING_RESOURCE) {
            EpubParser().openFile(fixture(temp.newFile(), opf, contents, rootfiles = listOf("missing.opf")))
        }
        expect(EpubError.INVALID_XML) {
            EpubParser().openFile(fixture(temp.newFile(), opf, contents + mapOf("META-INF/container.xml" to "<container>")))
        }
        expect(EpubError.INVALID_ARCHIVE) {
            EpubParser().openFile(fixture(temp.newFile(), opf, contents + mapOf("Book/Setup/./main.xhtml" to "collision")))
        }
        val file = fixture(temp.newFile(), opf, contents)
        expect(EpubError.LIMIT) { EpubParser(EpubLimits(archiveBytes = 8)).openFile(file) }
        expect(EpubError.LIMIT) { EpubParser(EpubLimits(entries = 2)).openFile(file) }
        expect(EpubError.LIMIT) { EpubParser(EpubLimits(centralDirectoryBytes = 32)).openFile(file) }
        expect(EpubError.LIMIT) { EpubParser(EpubLimits(metadataBytes = 32)).openFile(file) }
        expect(EpubError.LIMIT) { EpubParser(EpubLimits(taskBytes = 128)).openFile(file) }
        EpubParser(EpubLimits(selectionChars = 2)).openFile(file).use { book ->
            val result = book.extractChapters(setOf(book.chapters.single().id))
            assertEquals(EpubSelectionStatus.TOO_LARGE, result.selection.status)
            assertNull(result.text)
            assertEquals("Heading\n\n正文".length.toLong(), result.selection.characters)
        }
    }

    @Test fun encryptionDistinguishesFontsAndAvoidsProtectedText() = runBlocking {
        val opf = packageXml(item("book", "main.xhtml") +
            item("font", "font.otf", "font/otf") + item("notes", "notes.xhtml"), ref("book") + ref("notes"))
        val encrypted = """
            <encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container"
              xmlns:e="http://www.w3.org/2001/04/xmlenc#">
              <e:EncryptedData><e:EncryptionMethod Algorithm="http://www.idpf.org/2008/embedding"/>
                <e:CipherData><e:CipherReference URI="Book/Setup/font.otf"/></e:CipherData></e:EncryptedData>
              <e:EncryptedData><e:EncryptionMethod Algorithm="http://www.idpf.org/2008/embedding"/>
                <e:CipherData><e:CipherReference URI="Book/Setup/notes.xhtml"/></e:CipherData></e:EncryptedData>
            </encryption>
        """.trimIndent()
        val file = fixture(temp.newFile(), opf, contents + mapOf("Book/Setup/notes.xhtml" to "protected",
            "Book/Setup/font.otf" to "font", "META-INF/encryption.xml" to encrypted))
        EpubParser().openFile(file).use { book ->
            val result = book.extractChapters(book.chapters.map { it.id }.toSet())
            assertEquals("Heading\n\n正文", result.text)
            assertEquals(EpubSelectionStatus.PARTIAL, result.selection.status)
            assertEquals(ChapterStatus.ENCRYPTED, result.selection.unavailable[book.chapters.last().id])
            assertTrue(book.warnings.any { it.code == EpubWarningCode.FONT_OBFUSCATION })
        }
        expect(EpubError.INVALID_XML) {
            EpubParser().openFile(fixture(temp.newFile(), opf, contents + mapOf("META-INF/encryption.xml" to "<broken>")))
        }
    }

    @Test fun anEncryptedNavCanFallBackToNcxWhileAnEncryptedPackageCannotOpen() = runBlocking {
        val items = item("nav", "../Navigation/contents.html", extra = "properties='nav'") +
            item("ncx", "../Navigation/toc-custom.ncx", "application/x-dtbncx+xml") + item("book", "main.xhtml")
        val opf = packageXml(items, ref("book"))
        fun encryption(path: String) = """<encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
            <EncryptedData><CipherData><CipherReference URI="$path"/></CipherData></EncryptedData>
            </encryption>"""
        val resources = contents + mapOf(TOC_PATH to "protected", NCX_PATH to ncx(point("id", "Chapter", "../Setup/main.xhtml")))
        val fallback = fixture(temp.newFile(), opf, resources + mapOf("META-INF/encryption.xml" to encryption(TOC_PATH)))
        EpubParser().openFile(fallback).use { book ->
            assertEquals(EpubDirectory.NCX, book.directorySource)
            assertEquals("Heading\n\n正文", book.extractChapters(setOf(book.chapters.single().id)).text)
        }
        expect(EpubError.ENCRYPTED) {
            EpubParser().openFile(fixture(temp.newFile(), opf, resources +
                mapOf("META-INF/encryption.xml" to encryption(PACKAGE_PATH))))
        }
    }

    @Test fun cacheOwnershipAndClosedSessionChecksSurviveFailures() = runBlocking {
        val directory = temp.newFolder()
        val file = fixture(temp.newFile(), opf, contents)
        val parser = EpubParser(EpubLimits(cacheEntries = 0))
        val live = parser.openStream(directory, "Test.epub") { file.inputStream() }
        val other = parser.openStream(directory, "Other.epub") { file.inputStream() }
        assertEquals(2, directory.listFiles()!!.size)
        val ids = live.chapters.map { it.id }.toSet()
        val request = live.selectChapters(ids)
        val first = live.extractSelection(request)
        assertEquals(first, live.extractSelection(request))
        live.close()
        live.close()
        assertEquals(1, directory.listFiles()!!.size)
        expect(EpubError.CLOSED) { live.countSelection(request) }
        assertEquals(first.text, other.extractChapters(ids).text)
        other.close()
        expect(EpubError.ACCESS) {
            parser.openStream(directory, "Unreadable") { object : InputStream() {
                override fun read(): Int = throw IOException()
            } }
        }
        expect(EpubError.LIMIT) {
            EpubParser(EpubLimits(archiveBytes = 32)).openStream(directory, "Limited") { ByteArrayInputStream(ByteArray(33)) }
        }
        var closedInput = false
        val cancelled = runCatching {
            parser.openStream(directory, "Cancelled") {
                object : InputStream() {
                    private var sent = false
                    override fun read() = throw AssertionError("The parser reads in bounded blocks")
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        if (sent) throw CancellationException()
                        sent = true
                        buffer[offset] = 0
                        return 1
                    }
                    override fun close() { closedInput = true }
                }
            }
        }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
        assertTrue(closedInput)
        assertEquals(0, directory.listFiles()!!.size)
        assertTrue(file.isFile)
    }

    private suspend fun expect(code: EpubError, action: suspend () -> Unit) {
        val error = runCatching { action() }.exceptionOrNull() as? EpubException
        assertNotNull(error)
        assertEquals(code, error?.code)
    }
}
