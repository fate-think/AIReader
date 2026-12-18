package me.aireader.app.epub

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

internal object EpubEncoding {
    private val xmlDeclaration = Regex(
        """<\?xml[ \t\r\n]+version[ \t\r\n]*=[ \t\r\n]*(['"])1\.[01]\1(?:[ \t\r\n]+encoding[ \t\r\n]*=[ \t\r\n]*(['"])([A-Za-z][A-Za-z0-9._-]*)\2)?(?:[ \t\r\n]+standalone[ \t\r\n]*=[ \t\r\n]*(['"])(?:yes|no)\4)?[ \t\r\n]*\?>"""
    )
    private val htmlTag = Regex("""</?([a-z][a-z0-9:-]*)(?=\s|/?>)""", RegexOption.IGNORE_CASE)
    private val attribute = Regex("""([^\s=/<>]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+)))?""")
    private val contentCharset = Regex("""(?:^|;)\s*charset\s*=\s*['"]?([^\s;'"]+)""", RegexOption.IGNORE_CASE)

    fun decode(bytes: ByteArray, path: String, error: EpubError, html: Boolean, check: () -> Unit): String {
        check()
        try {
            val signature = signature(bytes)
            val skip = signature?.skip ?: 0
            val probeCharset = signature?.charset ?: Charsets.ISO_8859_1
            fun probe(size: Int) = String(bytes, skip, minOf(bytes.size - skip, size), probeCharset)
            val declarations = if (html) htmlDeclarations(probe(1024), check) else {
                val head = probe(256)
                if (!head.startsWith("<?xml") || head.getOrNull(5)?.isWhitespace() != true) emptyList()
                else listOfNotNull(readXmlDeclaration(if ("?>" in head) head else probe(bytes.size)))
            }
            val declared = declarations.map { Charset.forName(it) }
            val selected = signature?.charset ?: declared.firstOrNull() ?: Charsets.UTF_8
            val utf16 = selected == Charsets.UTF_16BE || selected == Charsets.UTF_16LE
            if (declared.any { it != selected && !(utf16 && it == Charsets.UTF_16) } ||
                (signature == null && selected.name().startsWith("UTF-16"))) {
                throw EpubException(error, path)
            }
            val value = selected.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, skip, bytes.size - skip)).toString()
            if ('\u0000' in value) throw EpubException(error, path)
            check()
            return value
        } catch (failure: CharacterCodingException) {
            throw EpubException(error, path, failure)
        } catch (failure: IllegalArgumentException) {
            throw EpubException(error, path, failure)
        }
    }

    private fun readXmlDeclaration(probe: String): String? {
        val end = probe.indexOf("?>", 5)
        if (end < 0) throw IllegalArgumentException("Unterminated XML declaration")
        val match = xmlDeclaration.matchEntire(probe.substring(0, end + 2))
            ?: throw IllegalArgumentException("Invalid XML declaration")
        return match.groups[3]?.value
    }

    // HTML compatibility resources use early metadata. XHTML uses the XML declaration instead.
    private fun htmlDeclarations(probe: String, check: () -> Unit): List<String> {
        val declarations = mutableListOf<String>()
        var offset = 0
        while (offset < probe.length) {
            check()
            val start = probe.indexOf('<', offset)
            if (start < 0) break
            if (probe.startsWith("<!--", start)) {
                val end = probe.indexOf("-->", start + 4)
                if (end < 0) break
                offset = end + 3
                continue
            }
            if (probe.startsWith("<?", start)) {
                val end = probe.indexOf("?>", start + 2)
                if (end < 0) break
                offset = end + 2
                continue
            }
            val tag = htmlTag.matchAt(probe, start)
            val end = tagEnd(probe, tag?.range?.last?.plus(1) ?: start + 1)
            if (end < 0) break
            offset = end + 1
            if (tag == null) continue
            val name = tag.groupValues[1].lowercase()
            if (name == "body" || name == "head" && probe[start + 1] == '/') break
            if (name in setOf("script", "style", "title", "textarea")) {
                val close = probe.indexOf("</$name", offset, ignoreCase = true)
                if (close < 0) break
                val closeEnd = probe.indexOf('>', close)
                if (closeEnd < 0) break
                offset = closeEnd + 1
            }
            if (name != "meta" || probe[start + 1] == '/') continue
            val attributes = linkedMapOf<String, String>()
            for (match in attribute.findAll(probe.substring(tag.range.last + 1, end))) {
                attributes.putIfAbsent(match.groupValues[1].lowercase(),
                    (2..4).firstNotNullOfOrNull { match.groups[it]?.value }.orEmpty())
            }
            attributes["charset"]?.let { declarations.add(it.trim()) }
            if (attributes["http-equiv"].equals("content-type", ignoreCase = true)) {
                contentCharset.find(attributes["content"].orEmpty())?.groupValues?.get(1)?.let(declarations::add)
            }
        }
        return declarations
    }

    private fun tagEnd(text: String, start: Int): Int {
        var quote = '\u0000'
        for (i in start until text.length) {
            val c = text[i]
            if (quote != '\u0000') {
                if (c == quote) quote = '\u0000'
            } else if (c == '"' || c == '\'') {
                quote = c
            } else if (c == '>') return i
        }
        return -1
    }

    private data class Signature(val charset: Charset, val skip: Int)

    private fun signature(bytes: ByteArray): Signature? {
        fun byte(i: Int) = bytes.getOrNull(i)?.toInt()?.and(255) ?: -1
        return when {
            byte(0) == 0xff && byte(1) == 0xfe && byte(2) == 0 && byte(3) == 0 ->
                throw IllegalArgumentException("Unsupported UTF-32 BOM")
            byte(0) == 0xef && byte(1) == 0xbb && byte(2) == 0xbf -> Signature(Charsets.UTF_8, 3)
            byte(0) == 0xff && byte(1) == 0xfe -> Signature(Charsets.UTF_16LE, 2)
            byte(0) == 0xfe && byte(1) == 0xff -> Signature(Charsets.UTF_16BE, 2)
            byte(1) == 0 && byte(0) in xmlLeadBytes && byte(3) == 0 -> Signature(Charsets.UTF_16LE, 0)
            byte(0) == 0 && byte(1) in xmlLeadBytes && byte(2) == 0 -> Signature(Charsets.UTF_16BE, 0)
            else -> null
        }
    }

    private val xmlLeadBytes = "< \t\r\n".map(Char::code).toSet()
}
