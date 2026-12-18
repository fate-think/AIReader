package me.aireader.app.epub

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EpubFormatRegressionTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun doctypeIsRecognizedOnlyInTheProlog() {
        val source = """
            <?xml version='1.0'?>
            <!-- <!DOCTYPE in a comment []> -->
            <?example <!DOCTYPE in a PI>?>
            <!DOCTYPE example
              SYSTEM 'urn:unused:[example]>'>
            <example><![CDATA[示例 <!DOCTYPE book>]]><!-- <!DOCTYPE ignored> --> &lt;!DOCTYPE marker&gt;</example>
        """.trimIndent()
        val expected = "示例 <!DOCTYPE book> <!DOCTYPE marker>"
        for (charset in listOf(Charsets.UTF_8, Charsets.UTF_16LE, Charsets.UTF_16BE)) {
            val bytes = ("\uFEFF" + source).toByteArray(charset)
            assertEquals(expected, EpubXml.parse(bytes, "test.xml", EpubLimits()) {}.text.toString())
        }
        assertEquals("<!DOCTYPE book>", EpubXml.parse(
            "<example><![CDATA[<!DOCTYPE book>]]></example>".toByteArray(), "xml", EpubLimits()) {}.text.toString())
        for ((xml, error) in listOf(
            "<!DOCTYPE example [<!ENTITY e 'invalid'>]><example>&e;</example>" to EpubError.UNSAFE_XML,
            "<!DOCTYPE example><!DOCTYPE other><example/>" to EpubError.UNSAFE_XML,
            "<example>bad" to EpubError.INVALID_XML,
            "<example><include xmlns='http://www.w3.org/2001/XInclude'/></example>" to EpubError.UNSAFE_XML,
            "<example><b/><c/></example>" to EpubError.LIMIT
        )) {
            assertEquals(error, assertThrows(EpubException::class.java) {
                EpubXml.parse(xml.toByteArray(), "test.xml", EpubLimits(nodes = 2)) {}
            }.code)
        }
    }

    @Test fun strictEncodingSeparatesXmlDeclarationsFromHtmlMeta() {
        val xml = "<?xml version='1.0' encoding='ISO-8859-1'?><p>Café</p>"
        assertEquals("Café", indexEpubText(xml.toByteArray(Charsets.ISO_8859_1), "x.xhtml", EpubLimits()) {}.text)
        val document = "<!-- <meta charset='not-real'> -->" +
            "<meta http-equiv='Content-Type' content='text/html; charset=ISO-8859-1'><p>Voilà</p>"
        assertEquals("Voilà", indexEpubText(document.toByteArray(Charsets.ISO_8859_1),
            "x.html", EpubLimits(), html = true) {}.text)
        assertEquals("Valid �", indexEpubText("<p>Valid �</p>".toByteArray(),
            "x.xhtml", EpubLimits()) {}.text)
        val utf16 = "<?xml version='1.0' encoding='UTF-16'?><p>你好</p>"
        for (charset in listOf(Charsets.UTF_16LE, Charsets.UTF_16BE)) {
            assertEquals("你好", indexEpubText(utf16.toByteArray(charset), "x.xhtml", EpubLimits()) {}.text)
        }
        for ((bytes, html) in listOf(
            xml.replace("ISO-8859-1", "unknown-codec").toByteArray() to false,
            ("\uFEFF" + xml).toByteArray() to false,
            byteArrayOf(0xc3.toByte(), 0x28) to false,
            "<meta charset='unknown-codec'><p>Text</p>".toByteArray() to true,
            "\uFEFF<meta charset='ISO-8859-1'><p>Text</p>".toByteArray() to true,
            "<meta charset='utf-8'><meta charset='ISO-8859-1'><p>Text</p>".toByteArray() to true
        )) {
            assertEquals(EpubError.INVALID_CONTENT, assertThrows(EpubException::class.java) {
                indexEpubText(bytes, "doc", EpubLimits(), html) {}
            }.code)
        }
    }

    @Test fun packageNavNcxAndBodyReadTheirDeclaredByteEncodings() = runBlocking {
        val navItem = item("nav", "../Navigation/contents.html", "text/html", "properties='nav'")
        val ncxItem = item("ncx", "../Navigation/toc-custom.ncx", "application/x-dtbncx+xml")
        val opf = "<?xml version='1.0' encoding='ISO-8859-1'?>" + packageXml(navItem + ncxItem + item("a", "a.xhtml"),
            ref("a"), title = "<meta:title>Café</meta:title>")
        val nav = "<meta charset='ISO-8859-1'>" + nav(link("../Setup/a.xhtml#a", "Début"))
        val ncx = "<?xml version='1.0' encoding='UTF-16'?>" + ncx(point("a", "旧目录", "../Setup/a.xhtml#a"))
        val body = "<?xml version='1.0' encoding='UTF-16'?>" + html("<p id='a'>正文 �</p>")
        val raw = mapOf(PACKAGE_PATH to opf.toByteArray(Charsets.ISO_8859_1),
            TOC_PATH to nav.toByteArray(Charsets.ISO_8859_1), NCX_PATH to ("\uFEFF" + ncx).toByteArray(Charsets.UTF_16BE),
            "Book/Setup/a.xhtml" to ("\uFEFF" + body).toByteArray(Charsets.UTF_16LE))
        val file = fixture(temp.newFile(), opf, emptyMap(), raw = raw)
        EpubParser().openFile(file).use { book ->
            assertEquals("Café", book.metadata.title)
            assertEquals(EpubDirectory.NAV, book.validateDirectory().source)
            val chapter = book.chapters.single()
            assertEquals("Début", chapter.title)
            assertEquals("正文 �", book.extractChapters(setOf(chapter.id)).completeText)
        }
        val fallback = fixture(temp.newFile(), opf, emptyMap(),
            raw = raw + (TOC_PATH to ("\uFEFF" + nav).toByteArray()))
        EpubParser().openFile(fallback).use { book ->
            assertEquals(EpubDirectory.NCX, book.validateDirectory().source)
            assertEquals("旧目录", book.chapters.single().title)
            assertEquals("正文 �", book.extractChapters(setOf(book.chapters.single().id)).completeText)
            assertTrue(book.warnings.any { it.code == EpubWarningCode.INVALID_DIRECTORY && it.resource == TOC_PATH })
        }
    }

    @Test fun quoteAndListMarkersStayWithTheirStartAnchors() {
        val markup = "<p>A</p><blockquote id='quote'><p id='first'>B<span id='inline'>😀</span></p>" +
            "<blockquote><p id='nested'>C</p></blockquote><p id='second'>D</p></blockquote>" +
            "<ol><li id='list'>E</li></ol><a id='end'></a>"
        val expected = "A\n\n> B😀\n\n> > C\n\n> D\n\n1. E"
        val result = indexEpubText(markup.toByteArray(), "text.xhtml", EpubLimits()) {}
        assertEquals(expected, result.text)
        assertEquals(mapOf("quote" to expected.indexOf("> B"), "first" to expected.indexOf("> B"),
            "inline" to expected.indexOf("😀"), "nested" to expected.indexOf("> > C"),
            "second" to expected.indexOf("> D"), "list" to expected.indexOf("1. E"),
            "end" to expected.length), result.anchors)
    }

    @Test fun reusedResourceUsesTheEncodingPolicyOfEachSpineOccurrence() = runBlocking {
        val opf = packageXml(item("html", "same.xhtml", "text/html") + item("xml", "same.xhtml"), ref("html") + ref("xml"))
        val payload = "<meta charset='ISO-8859-1'><p>Café</p>".toByteArray(Charsets.ISO_8859_1)
        val file = fixture(temp.newFile(), opf, emptyMap(), raw = mapOf("Book/Setup/same.xhtml" to payload))
        EpubParser().openFile(file).use { book ->
            val (html, xml) = book.chapters.map { it.id }
            assertEquals("Café", book.extractChapters(setOf(html)).completeText)
            val result = book.extractChapters(setOf(html, xml))
            assertEquals("Café", result.text)
            assertNull(result.completeText)
            assertEquals(EpubCompleteness.PARTIAL, result.selection.completeness)
            assertEquals(EpubError.INVALID_CONTENT, result.selection.failedResources.single().error)
            assertEquals(1, result.selection.failedResources.single().spineIndex)
        }
    }

    @Test fun xmlDeclarationVersionIsCheckedBeforeParsingTheProlog() {
        for (header in listOf("", "<?xml version='1.0'?>\n", "<?xml-stylesheet type='text/css' href='book.css'?>")) {
            val xml = header + "<root><!-- comment --><![CDATA[Text]]><?example ready?></root>"
            assertEquals("Text", EpubXml.parse(xml.toByteArray(), "root.xml", EpubLimits()) {}.text.toString())
        }
        val badVersions = listOf(
            "<?xml version='1.1'?>\n<root/>",
            "<?xml version='1.1'?>\u0085\u2028<root/>",
            "<?xml\u0085version='1.1'?><root/>",
            "<?xml version='1.1'?>\n<!DOCTYPE root []><root/>",
            "<?xml version='1.2'?><root/>",
            "<?xml version='invalid'?><root/>"
        )
        for (source in badVersions) {
            for (charset in listOf(Charsets.UTF_8, Charsets.UTF_16LE, Charsets.UTF_16BE)) {
                val bytes = ("\uFEFF" + source).toByteArray(charset)
                val failure = assertThrows(EpubException::class.java) {
                    EpubXml.parse(bytes, "root.xml", EpubLimits()) {}
                }
                assertEquals(EpubError.INVALID_XML, failure.code)
                assertEquals("root.xml", failure.resource)
            }
        }
        assertEquals("Text", indexEpubText("<?xml version='1.1'?><p>Text</p>".toByteArray(),
            "compat.html", EpubLimits(), html = true) {}.text)
    }

    @Test fun versionOneOneMetadataIsRejectedOrFallsBackByResourceRole() = runBlocking {
        val xml11 = "<?xml version='1.1'?>\n"
        val navItem = item("nav", "../Navigation/contents.html", extra = "properties='nav'")
        val ncxItem = item("ncx", "../Navigation/toc-custom.ncx", "application/x-dtbncx+xml")
        val opf = packageXml(navItem + ncxItem + item("a", "a.xhtml"), ref("a"))
        val bodyPath = "Book/Setup/a.xhtml"
        val toc = nav(link("../Setup/a.xhtml#a", "Nav"))
        val legacy = ncx(point("a", "Legacy", "../Setup/a.xhtml#a"))
        val resources = mapOf(TOC_PATH to toc, NCX_PATH to legacy, bodyPath to "<p id='a'>Text</p>")
        val invalidMetadata = mapOf(
            "META-INF/container.xml" to xml11 + "<container/>",
            PACKAGE_PATH to xml11 + opf,
            "META-INF/encryption.xml" to xml11 + "<encryption/>"
        )
        for ((path, xml) in invalidMetadata) {
            val file = fixture(temp.newFile(), opf, resources, raw = mapOf(path to xml.toByteArray()))
            val failure = runCatching { EpubParser().openFile(file).close() }.exceptionOrNull() as? EpubException
            assertEquals(EpubError.INVALID_XML, failure?.code)
            assertEquals(path, failure?.resource)
        }
        for (validNcx in listOf(true, false)) {
            val ncxText = if (validNcx) legacy else xml11 + legacy
            val file = fixture(temp.newFile(), opf, resources + (TOC_PATH to xml11 + toc) + (NCX_PATH to ncxText))
            EpubParser().openFile(file).use { book ->
                val snapshot = book.validateDirectory()
                assertEquals(if (validNcx) EpubDirectory.NCX else EpubDirectory.SPINE, snapshot.source)
                val invalid = snapshot.warnings.filter { it.code == EpubWarningCode.INVALID_DIRECTORY }.map { it.resource }
                assertEquals(if (validNcx) listOf(TOC_PATH) else listOf(TOC_PATH, NCX_PATH), invalid)
                assertEquals("Text", book.extractChapters(setOf(snapshot.chapters.single().id)).completeText)
                assertTrue(book.scanSupplements().complete)
            }
        }
        val invalidBody = fixture(temp.newFile(), opf, resources + (bodyPath to xml11 + resources.getValue(bodyPath)))
        EpubParser().openFile(invalidBody).use { book ->
            val directory = book.validateDirectory()
            assertEquals(EpubDirectory.SPINE, directory.source)
            val result = book.extractChapters(setOf(directory.chapters.single().id))
            assertEquals(EpubCompleteness.UNAVAILABLE, result.selection.completeness)
            assertEquals(listOf(EpubResourceFailure(0, bodyPath, EpubError.INVALID_CONTENT)), result.selection.failedResources)
            assertNull(result.completeText)
        }
    }

    @Test fun htmlCharsetScanSkipsRawTextUntilACompleteMatchingEndTag() {
        for (tag in listOf("script", "style", "title", "textarea")) {
            for (suffix in listOf(">", " \t>", "/>", " data-value='>'>")) {
                val html = "<head><!-- <meta charset='comment-codec'> -->" +
                    "<$tag>Raw</${tag}Example><meta charset='fake-codec'></${tag.uppercase()}$suffix" +
                    "<meta charset='ISO-8859-1'></head><body><p>Café</p></body>"
                val bytes = html.toByteArray(Charsets.ISO_8859_1)
                assertEquals(html, EpubEncoding.decode(bytes, "compat.html", EpubError.INVALID_CONTENT, html = true) {})
                assertEquals("Café", indexEpubText(bytes, "compat.html", EpubLimits(), html = true) {}.text)
            }
        }
    }

    @Test fun htmlCharsetScanRequiresTheEndDelimiterWithinTheProbeWindow() {
        val meta = "<meta charset='ISO-8859-1'>"
        val end = "</script>$meta"
        fun prefix(length: Int) = "<script>" + "x".repeat(length - "<script>".length)
        val recognized = prefix(1024 - end.length) + end + "<p>Café</p>"
        assertEquals(recognized, EpubEncoding.decode(recognized.toByteArray(Charsets.ISO_8859_1),
            "compat.html", EpubError.INVALID_CONTENT, html = true) {})
        for (suffix in listOf(end, "</scriptExample>$meta</script>", "</script data-value='>'>$meta")) {
            val truncated = prefix(1021) + suffix + "<p>Café</p>"
            assertEquals(truncated, EpubEncoding.decode(truncated.toByteArray(), "compat.html", EpubError.INVALID_CONTENT,
                html = true) {})
        }
        val truncatedMeta = prefix(1025 - end.length) + end + "<p>Café</p>"
        assertEquals(truncatedMeta, EpubEncoding.decode(truncatedMeta.toByteArray(), "compat.html", EpubError.INVALID_CONTENT,
            html = true) {})
    }
}
