package me.aireader.app.epub

import org.junit.Assert.*
import org.junit.Test

class EpubTextTest {
    @Test fun preservesStructuredTextAndAnchorsAtTheFinalUtf16Offsets() {
        val raw = html("""
            <h1 id="start">Book</h1>
            <div><section><p id="p">中文<strong>连贯</strong> English <em>text</em> &amp; <a href="https://example.invalid">link</a><br>New line</p></section></div>
            <p>前半段<a name="alias"></a> <span id="内部" xml:id="extra">😀 e&#769;</span></p>
            <blockquote><p>Quoted</p><p>Second</p></blockquote>
            <ol start="3"><li>Outer<ul><li>Inner</li></ul></li><li>Last</li></ol>
            <pre><code>  let x = 1;
                next</code></pre>
            <table><caption>Caption</caption><thead><tr><th>A</th><th>B</th></tr></thead>
            <tbody><tr><td>1</td><td>2</td></tr></tbody></table>
            <figure><img alt="Picture" src="https://example.invalid/image"><figcaption>Picture</figcaption></figure>
            <aside>Footnote <math><mi>x</mi><mo>+</mo><mn>1</mn></math></aside>
            <script>ignored</script><style>ignored</style><iframe src="https://example.invalid/frame">ignored</iframe>
            <p hidden>invisible</p><a id="end"></a>
        """.trimIndent())
        val expected = "Book\n\n中文连贯 English text & link\nNew line\n\n前半段 😀 e\u0301\n\n" +
            "> Quoted\n\n> Second\n\n3. Outer\n\n  - Inner\n\n4. Last\n\n" +
            "  let x = 1;\n    next\n\nCaption\n\nA | B\n1 | 2\n\nPicture\n\nFootnote x+1"
        val indexed = indexEpubText(raw.toByteArray(), "content.xhtml", EpubLimits()) {}
        assertEquals(expected, indexed.text)
        assertEquals(0, indexed.anchors["start"])
        assertEquals(expected.indexOf("中文"), indexed.anchors["p"])
        for (key in listOf("alias", "内部", "extra")) assertEquals(expected.indexOf("😀"), indexed.anchors[key])
        assertEquals(expected.length, indexed.anchors["end"])
        assertEquals("Book", indexed.title)
    }

    @Test fun duplicateIdsRemainAmbiguousAndInvisibleNodesDoNotSupplyAnchors() {
        val document = "<p id='duplicate'>First</p><p id='duplicate'>Second</p>" +
            "<p aria-hidden='true' id='hidden'>Hidden</p><p><img alt='Descriptive alt'></p>"
        val indexed = indexEpubText(document.toByteArray(), "content.xhtml", EpubLimits()) {}
        assertEquals("First\n\nSecond\n\nDescriptive alt", indexed.text)
        assertEquals(setOf("duplicate"), indexed.ambiguous)
        assertFalse("duplicate" in indexed.anchors)
        assertFalse("hidden" in indexed.anchors)
    }

    @Test fun xhtmlReadsUtf16BomAndXmlDeclaration() {
        val raw = """<?xml version="1.0" encoding="UTF-16LE"?><html><body><h1 id="章">张</h1><p>Emoji 🌱</p></body></html>"""
        val expected = "张\n\nEmoji 🌱"
        assertEquals(expected, indexEpubText(raw.toByteArray(Charsets.UTF_16LE), "doc.xhtml", EpubLimits()) {}.text)
        assertEquals(expected, indexEpubText(("\uFEFF" + raw).toByteArray(Charsets.UTF_16LE),
            "doc.xhtml", EpubLimits()) {}.text)
    }

    @Test fun limitsApplyBeforeAndDuringMarkupAndTextProcessing() {
        for ((body, limits) in listOf(
            "<span>".repeat(24) + "content" + "</span>".repeat(24) to EpubLimits(domDepth = 12),
            "<span>word</span>".repeat(31) to EpubLimits(nodes = 30),
            "<p>1234567890123456789</p>" to EpubLimits(indexChars = 12),
            "<p id='a'>first</p><p id='b'>second</p>" to EpubLimits(anchors = 1)
        )) {
            val failure = assertThrows(EpubException::class.java) {
                indexEpubText(body.toByteArray(), "doc.xhtml", limits) {}
            }
            assertEquals(EpubError.LIMIT, failure.code)
        }
        var checks = 0
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            indexEpubText("<p>Test</p>".repeat(20).toByteArray(), "doc.xhtml", EpubLimits()) {
                if (++checks > 8) throw java.util.concurrent.CancellationException()
            }
        }
    }
}
