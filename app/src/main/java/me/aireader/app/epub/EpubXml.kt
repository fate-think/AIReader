package me.aireader.app.epub

import java.io.StringReader
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler

internal class EpubXmlNode(val name: String, val namespace: String, private val attributes: Map<String, String>,
                           val usesBase: Boolean) {
    val children = mutableListOf<EpubXmlNode>()
    val text = StringBuilder()
    fun children(name: String) = children.filter { it.name == name && it.namespace == namespace }
    fun child(name: String) = children.firstOrNull { it.name == name && it.namespace == namespace }
    operator fun get(attribute: String): String = attributes[attribute].orEmpty()
}

internal object EpubXml {
    private val quoted = """(?:"[^"]*"|'[^']*')"""
    private val oldDoctype = Regex(
        """<!DOCTYPE[ \t\r\n]+[A-Za-z_][\w:.-]*(?:[ \t\r\n]+SYSTEM[ \t\r\n]+$quoted|[ \t\r\n]+PUBLIC[ \t\r\n]+$quoted[ \t\r\n]+$quoted)?[ \t\r\n]*>"""
    )

    private fun withoutLegacyDoctype(text: String, path: String, check: () -> Unit): String {
        var offset = 0
        var declaration: IntRange? = null
        fun past(marker: String, start: Int): Int {
            val end = text.indexOf(marker, start)
            if (end < 0) throw EpubException(EpubError.INVALID_XML, path)
            return end + marker.length
        }
        // Only the document prolog can contain a DTD. Leave element data, CDATA and comments intact.
        while (offset < text.length) {
            check()
            when {
                text[offset] in " \t\r\n" -> {
                    do {
                        offset++
                        if (offset % 8192 == 0) check()
                    } while (offset < text.length && text[offset] in " \t\r\n")
                }
                text.startsWith("<!--", offset) -> offset = past("-->", offset + 4)
                text.startsWith("<?", offset) -> offset = past("?>", offset + 2)
                text.startsWith("<!DOCTYPE", offset) -> {
                    if (declaration != null) throw EpubException(EpubError.UNSAFE_XML, path)
                    declaration = oldDoctype.matchAt(text, offset)?.range ?: throw EpubException(EpubError.UNSAFE_XML, path)
                    offset = declaration.last + 1
                }
                else -> break
            }
        }
        return declaration?.let { text.replaceRange(it.first, it.last + 1, " ") } ?: text
    }

    fun parse(bytes: ByteArray, path: String, limits: EpubLimits, check: () -> Unit): EpubXmlNode {
        val text = EpubEncoding.decode(bytes, path, EpubError.INVALID_XML, html = false, check = check)
        val input = withoutLegacyDoctype(text, path, check)
        var root: EpubXmlNode? = null
        val stack = ArrayList<EpubXmlNode>()
        var nodes = 0
        val handler = object : DefaultHandler() {
            override fun startElement(uri: String, localName: String, qName: String, attrs: Attributes) {
                check()
                if (++nodes > limits.nodes || stack.size >= limits.domDepth) throw EpubException(EpubError.LIMIT, path)
                if (uri == "http://www.w3.org/2001/XInclude") throw EpubException(EpubError.UNSAFE_XML, path)
                val values = buildMap {
                    repeat(attrs.length) { i ->
                        val name = attrs.getLocalName(i)
                        if (attrs.getURI(i).isEmpty()) put(name, attrs.getValue(i))
                    }
                }
                val node = EpubXmlNode(localName, uri, values,
                    stack.lastOrNull()?.usesBase == true || attrs.getIndex("http://www.w3.org/XML/1998/namespace", "base") >= 0)
                stack.lastOrNull()?.children?.add(node) ?: run { root = node }
                stack.add(node)
            }
            override fun endElement(uri: String, localName: String, qName: String) {
                stack.removeAt(stack.lastIndex)
            }
            override fun characters(ch: CharArray, start: Int, length: Int) {
                check()
                stack.lastOrNull()?.text?.append(ch, start, length)
            }
            override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
                throw EpubException(EpubError.UNSAFE_XML, path)
            override fun skippedEntity(name: String) { throw EpubException(EpubError.UNSAFE_XML, path) }
            override fun error(e: SAXParseException) { throw e }
            override fun fatalError(e: SAXParseException) { throw e }
        }
        return try {
            val reader = SAXParserFactory.newInstance().apply {
                isNamespaceAware = true
                isValidating = false
                try { isXIncludeAware = false }
                catch (_: UnsupportedOperationException) {
                    // Stock Android SAX does not implement XInclude. A namespace guard also rejects its markup.
                }
            }.newSAXParser().xmlReader
            try {
                for (name in listOf("external-general-entities", "external-parameter-entities")) {
                    val feature = "http://xml.org/sax/features/$name"
                    reader.setFeature(feature, false)
                    if (reader.getFeature(feature)) throw EpubException(EpubError.UNSAFE_XML, path)
                }
            } catch (failure: SAXException) {
                throw EpubException(EpubError.UNSAFE_XML, path, failure)
            }
            reader.entityResolver = handler
            reader.contentHandler = handler
            reader.errorHandler = handler
            reader.parse(InputSource(StringReader(input)))
            root ?: throw EpubException(EpubError.INVALID_XML, path)
        } catch (failure: SAXException) {
            // SAX implementations can wrap exceptions thrown by the handler.
            val epubFailure = generateSequence(failure.cause) { it.cause }
                .filterIsInstance<EpubException>()
                .firstOrNull()
            if (epubFailure != null) throw epubFailure
            throw EpubException(EpubError.INVALID_XML, path, failure)
        } catch (failure: javax.xml.parsers.ParserConfigurationException) {
            throw EpubException(EpubError.UNSAFE_XML, path, failure)
        }
    }
}
