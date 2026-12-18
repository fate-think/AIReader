package me.aireader.app.epub

import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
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
    private val declaration = Regex("""^<\?xml\s+[^?]{0,500}\bencoding\s*=\s*['"]([A-Za-z][\w.-]*)['"]""")
    private val quoted = """(?:"[^"<>\[\]]*"|'[^'<>\[\]]*')"""
    private val oldDoctype = Regex(
        """<!DOCTYPE\s+[A-Za-z_][\w:.-]*(?:\s+SYSTEM\s+$quoted|\s+PUBLIC\s+$quoted\s+$quoted)?\s*>"""
    )

    fun encoding(bytes: ByteArray): String? {
        if (bytes.size >= 2) {
            val a = bytes[0].toInt() and 255
            val b = bytes[1].toInt() and 255
            if (a == 255 && b == 254 || a == 60 && b == 0) return "UTF-16LE"
            if (a == 254 && b == 255 || a == 0 && b == 60) return "UTF-16BE"
        }
        if (bytes.size >= 3 && bytes[0] == 0xef.toByte() && bytes[1] == 0xbb.toByte() &&
            bytes[2] == 0xbf.toByte()) return "UTF-8"
        return declaration.find(String(bytes, 0, minOf(bytes.size, 512), Charsets.ISO_8859_1))?.groupValues?.get(1)
    }

    fun parse(bytes: ByteArray, path: String, limits: EpubLimits, check: () -> Unit): EpubXmlNode {
        val text = try {
            Charset.forName(encoding(bytes) ?: "UTF-8").newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        } catch (failure: CharacterCodingException) {
            throw EpubException(EpubError.INVALID_XML, path, failure)
        } catch (failure: IllegalArgumentException) {
            throw EpubException(EpubError.INVALID_XML, path, failure)
        }

        // SAX only receives characters after removing a simple legacy declaration.
        // With no DTD or schema, built-in and numeric XML references need no resolver.
        val marker = text.indexOf("<!DOCTYPE")
        val input = if (marker < 0) text else {
            val match = oldDoctype.matchAt(text, marker) ?: throw EpubException(EpubError.UNSAFE_XML, path)
            if (text.indexOf("<!DOCTYPE", match.range.last + 1) >= 0) throw EpubException(EpubError.UNSAFE_XML, path)
            text.replaceRange(match.range.first, match.range.last + 1, " ")
        }
        if ("<!DOCTYPE" in input) throw EpubException(EpubError.UNSAFE_XML, path)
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
