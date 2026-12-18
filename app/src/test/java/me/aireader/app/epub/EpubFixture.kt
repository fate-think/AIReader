package me.aireader.app.epub

import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal const val PACKAGE_PATH = "Book/Setup/story.opf"
internal const val TOC_PATH = "Book/Navigation/contents.html"
internal const val NCX_PATH = "Book/Navigation/toc-custom.ncx"

internal fun packageXml(items: String, spine: String, version: String = "3.0",
                        toc: String = "", title: String = "<meta:title>Book Title</meta:title>") = """
    <p:package xmlns:p="http://www.idpf.org/2007/opf" xmlns:meta="http://purl.org/dc/elements/1.1/" version="$version">
      <p:metadata>$title<meta:creator>A</meta:creator><meta:creator>B</meta:creator><meta:language>zh</meta:language></p:metadata>
      <p:manifest>$items</p:manifest>
      <p:spine $toc>$spine</p:spine>
    </p:package>
""".trimIndent()

internal fun item(id: String, href: String, type: String = "application/xhtml+xml", extra: String = "") =
    """<p:item id="$id" href="$href" media-type="$type" $extra/>"""
internal fun ref(id: String, linear: Boolean = true) =
    """<p:itemref idref="$id" linear="${if (linear) "yes" else "no"}"/>"""
internal fun html(body: String, title: String = "") = "<html><head><title>$title</title></head><body>$body</body></html>"
internal fun nav(body: String) = html(
    """<nav xmlns:x="http://www.idpf.org/2007/ops" x:type="page-list"><ol><li><a href="wrong.html">Page</a></li></ol></nav>
       <nav xmlns:x="http://www.idpf.org/2007/ops" x:type="landmarks"><ol><li><a href="other.html">Landmark</a></li></ol></nav>
       <nav xmlns:x="http://www.idpf.org/2007/ops" x:type="toc"><ol>$body</ol></nav>""")
internal fun link(target: String, title: String, children: String = "") =
    """<li><a href="$target">$title</a>${if (children.isEmpty()) "" else "<ol>$children</ol>"}</li>"""
internal fun group(title: String, children: String) = "<li><span>$title</span><ol>$children</ol></li>"
internal fun ncx(body: String) = """
    <!DOCTYPE ncx PUBLIC "-//NISO//DTD ncx 2005-1//EN" "urn:example:ncx.dtd">
    <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/"><navMap>$body</navMap>
    <pageList><pageTarget><content src="page.xhtml"/></pageTarget></pageList></ncx>
""".trimIndent()
internal fun point(id: String, title: String, target: String? = null, children: String = "") =
    """<navPoint id="$id"><navLabel><text>$title</text></navLabel>${target?.let { "<content src=\"$it\"/>" }.orEmpty()}$children</navPoint>"""

internal fun fixture(file: File, opf: String, resources: Map<String, String>,
                     rootfiles: List<String>? = listOf(PACKAGE_PATH), storeMime: Boolean = true,
                     raw: Map<String, ByteArray> = emptyMap()): File {
    val container = rootfiles?.joinToString("", prefix = """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles>""",
        postfix = "</rootfiles></container>") { """<rootfile full-path="$it" media-type="application/oebps-package+xml"/>""" }
    val entries = linkedMapOf("mimetype" to "application/epub+zip")
    container?.let { entries["META-INF/container.xml"] = it }
    entries[PACKAGE_PATH] = opf
    entries.putAll(resources)
    return zipBytes(file, entries.mapValues { it.value.toByteArray() } + raw, storeMime)
}

internal fun zip(file: File, entries: Map<String, String>, storeMime: Boolean = true): File =
    zipBytes(file, entries.mapValues { it.value.toByteArray() }, storeMime)

internal suspend fun EpubBookSession.selectChapters(ids: Set<String>): EpubUnitSelection {
    val directory = validateDirectory()
    val units = ids.flatMap { chapterUnits(it) }
    return EpubUnitSelection(directory.version, units.mapTo(linkedSetOf()) { it.id })
}

internal suspend fun EpubBookSession.extractChapters(ids: Set<String>) = extractSelection(selectChapters(ids))

internal suspend fun EpubBookSession.countSelectedChapters(ids: Set<String>) = countSelection(selectChapters(ids))

private fun zipBytes(file: File, entries: Map<String, ByteArray>, storeMime: Boolean): File {
    ZipOutputStream(file.outputStream()).use { zip ->
        for ((name, bytes) in entries) {
            val entry = ZipEntry(name)
            if (name == "mimetype" && storeMime) {
                entry.method = ZipEntry.STORED
                entry.size = bytes.size.toLong()
                entry.crc = CRC32().apply { update(bytes) }.value
            }
            zip.putNextEntry(entry)
            zip.write(bytes)
            zip.closeEntry()
        }
    }
    return file
}
