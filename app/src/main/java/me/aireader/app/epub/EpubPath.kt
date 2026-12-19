package me.aireader.app.epub

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

internal object EpubPath {
    private const val MAX_PATH = 2048
    private val scheme = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

    fun archiveName(name: String): String = normalize(name, emptyList(), allowParent = false)

    fun resolve(ref: String, document: String? = null): ChapterTarget {
        if (ref.isBlank() || ref.length > MAX_PATH || '?' in ref.substringBefore('#')) unsafe(ref)
        val path = unescape(ref.substringBefore('#'), path = true)
        val anchor = ref.substringAfter('#', "").takeIf { it.isNotEmpty() }?.let { unescape(it, path = false) }
        val resource = if (path.isEmpty()) document ?: unsafe(ref)
        else normalize(path, document?.split('/')?.dropLast(1).orEmpty(), allowParent = true)
        return ChapterTarget(resource, anchor)
    }

    private fun normalize(path: String, base: List<String>, allowParent: Boolean): String {
        if (path.length > MAX_PATH || path.startsWith('/') || scheme.containsMatchIn(path) ||
            path.any { it == '\\' || it.isISOControl() }) unsafe(path)
        val parts = ArrayList(base)
        for (segment in path.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (!allowParent || parts.isEmpty()) unsafe(path) else parts.removeAt(parts.lastIndex)
                else -> parts.add(segment)
            }
        }
        val result = parts.joinToString("/")
        if (result.isEmpty() || result.length > MAX_PATH || scheme.containsMatchIn(result)) unsafe(path)
        return result
    }

    private fun unescape(value: String, path: Boolean): String = buildString {
        var i = 0
        while (i < value.length) {
            if (value[i] != '%') {
                append(value[i++])
                continue
            }
            val bytes = ByteArrayOutputStream()
            while (i < value.length && value[i] == '%') {
                if (i + 2 >= value.length) unsafe(value)
                val hi = value[i + 1].digitToIntOrNull(16) ?: unsafe(value)
                val lo = value[i + 2].digitToIntOrNull(16) ?: unsafe(value)
                bytes.write(hi * 16 + lo)
                i += 3
            }
            val decoded = try {
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray()))
            } catch (_: java.nio.charset.CharacterCodingException) {
                unsafe(value)
            }
            if (decoded.any { it.isISOControl() || path && (it == '/' || it == '\\') }) unsafe(value)
            append(decoded)
        }
    }.also { if (it.any(Char::isISOControl)) unsafe(value) }

    private fun unsafe(path: String): Nothing = throw EpubException(EpubError.UNSAFE_PATH, path.take(MAX_PATH))
}
