package me.aireader.app.epub

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class EpubBudget(private val limit: Long, val check: () -> Unit) {
    private var read = 0L
    fun charge(bytes: Int) {
        if (bytes > limit - read) throw EpubException(EpubError.LIMIT)
        read += bytes
    }
    fun allowance(): Long = limit - read
}

private fun copyBounded(input: InputStream, output: OutputStream, limit: Long,
                        budget: EpubBudget, crc: CRC32? = null): Long {
    val buffer = ByteArray(16 * 1024)
    var total = 0L
    while (true) {
        budget.check()
        val allowed = minOf(limit - total, budget.allowance())
        val count = input.read(buffer, 0, minOf(buffer.size.toLong(), allowed + 1).toInt())
        if (count < 0) return total
        if (count == 0) throw IOException("Input stream made no progress")
        if (count > allowed) throw EpubException(EpubError.LIMIT)
        budget.charge(count)
        output.write(buffer, 0, count)
        crc?.update(buffer, 0, count)
        total += count
    }
}

internal class EpubArchive private constructor(private val zip: ZipFile, private val owned: File?,
                                               private val entries: Map<String, ZipEntry>,
                                               private val standardMimeEntry: Boolean) : Closeable {
    operator fun contains(path: String): Boolean = path in entries

    suspend fun read(path: String, maxBytes: Int, budget: EpubBudget): ByteArray = withContext(Dispatchers.IO) {
        budget.check()
        val entry = entries[path] ?: throw EpubException(EpubError.MISSING_RESOURCE, path)
        if (entry.size > maxBytes) throw EpubException(EpubError.LIMIT, path)
        if (entry.size > budget.allowance()) throw EpubException(EpubError.LIMIT)
        if (entry.method != ZipEntry.STORED && entry.method != ZipEntry.DEFLATED) {
            throw EpubException(EpubError.UNSUPPORTED, path)
        }
        try {
            val output = ByteArrayOutputStream()
            val crc = CRC32()
            val stream = zip.getInputStream(entry) ?: throw EpubException(EpubError.MISSING_RESOURCE, path)
            val count = stream.use { copyBounded(it, output, maxBytes.toLong(), budget, crc) }
            if ((entry.size >= 0 && entry.size != count) || (entry.crc >= 0 && entry.crc != crc.value)) {
                throw EpubException(EpubError.INVALID_ARCHIVE, path)
            }
            output.toByteArray()
        } catch (failure: IOException) {
            throw EpubException(EpubError.INVALID_ARCHIVE, path, failure)
        }
    }

    suspend fun hasStandardMime(budget: EpubBudget): Boolean =
        "mimetype" in this && read("mimetype", 256, budget).contentEquals("application/epub+zip".toByteArray()) &&
            standardMimeEntry

    override fun close() {
        try { zip.close() } finally { owned?.let(EpubCache::release) }
    }

    companion object {
        fun open(file: File, owned: Boolean, limits: EpubLimits, check: () -> Unit): EpubArchive {
            check()
            if (file.length() > limits.archiveBytes) throw EpubException(EpubError.LIMIT)
            val zip = try {
                val firstIsAtStart = inspectCentralDirectory(file, limits, check)
                ZipFile(file) to firstIsAtStart
            } catch (error: IOException) {
                throw EpubException(EpubError.INVALID_ARCHIVE, cause = error)
            }
            val (reader, firstIsAtStart) = zip
            try {
                if (reader.size() > limits.entries) throw EpubException(EpubError.LIMIT)
                val paths = mutableSetOf<String>()
                val entries = linkedMapOf<String, ZipEntry>()
                val iterator = reader.entries()
                var standardMime = false
                while (iterator.hasMoreElements()) {
                    check()
                    val entry = iterator.nextElement()
                    val path = EpubPath.archiveName(entry.name)
                    if (!paths.add(path)) throw EpubException(EpubError.INVALID_ARCHIVE, path)
                    if (entry.compressedSize > file.length()) throw EpubException(EpubError.INVALID_ARCHIVE, path)
                    if (paths.size == 1) standardMime = firstIsAtStart && entry.name == "mimetype" && entry.method == ZipEntry.STORED
                    if (!entry.isDirectory) entries[path] = entry
                }
                return EpubArchive(reader, file.takeIf { owned }, entries, standardMime)
            } catch (failure: Throwable) {
                reader.close()
                throw failure
            }
        }
    }
}

// Check central-directory size and the actual number of records before ZipFile allocates its index.
private fun inspectCentralDirectory(file: File, limits: EpubLimits, check: () -> Unit): Boolean =
    RandomAccessFile(file, "r").use { input ->
        val length = input.length()
        if (length > limits.archiveBytes) throw EpubException(EpubError.LIMIT)
        val trailer = ByteArray(minOf(length, 65_557).toInt())
        input.seek(length - trailer.size)
        input.readFully(trailer)
        val eocd = (trailer.size - 22 downTo 0).firstOrNull { offset ->
            trailer.number(offset, 4) == 0x06054b50L && trailer.number(offset + 20, 2) == trailer.size - offset - 22L
        } ?: throw EpubException(EpubError.INVALID_ARCHIVE)
        val entries = trailer.number(eocd + 10, 2)
        val directorySize = trailer.number(eocd + 12, 4)
        val directoryStart = trailer.number(eocd + 16, 4)
        if (trailer.number(eocd + 4, 4) != 0L || trailer.number(eocd + 8, 2) != entries ||
            entries == 0xffffL || directoryStart == 0xffffffffL || directorySize == 0xffffffffL) {
            throw EpubException(EpubError.UNSUPPORTED)
        }
        if (entries > limits.entries || directorySize > limits.centralDirectoryBytes) throw EpubException(EpubError.LIMIT)
        val end = directoryStart + directorySize
        if (end != length - trailer.size + eocd) throw EpubException(EpubError.INVALID_ARCHIVE)
        var offset = directoryStart
        var count = 0
        var firstAtStart = false
        val header = ByteArray(46)
        while (offset < end) {
            check()
            if (++count > limits.entries) throw EpubException(EpubError.LIMIT)
            if (end - offset < header.size) throw EpubException(EpubError.INVALID_ARCHIVE)
            input.seek(offset)
            input.readFully(header)
            if (header.number(0, 4) != 0x02014b50L) throw EpubException(EpubError.INVALID_ARCHIVE)
            if (header.number(34, 2) != 0L || header.number(42, 4) >= directoryStart) {
                throw EpubException(EpubError.INVALID_ARCHIVE)
            }
            if (count == 1) firstAtStart = header.number(42, 4) == 0L
            offset += header.size + header.number(28, 2) + header.number(30, 2) + header.number(32, 2)
        }
        if (offset != end || count.toLong() != entries) throw EpubException(EpubError.INVALID_ARCHIVE)
        firstAtStart
    }

private fun ByteArray.number(start: Int, bytes: Int): Long {
    var value = 0L
    for (i in 0 until bytes) value = value or ((this[start + i].toLong() and 255L) shl (8 * i))
    return value
}

internal object EpubCache {
    private const val STALE_MILLIS = 24 * 60 * 60 * 1000L
    private val active = mutableSetOf<File>()

    @Synchronized
    fun reserve(directory: File): File {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw EpubException(EpubError.ACCESS)
        }
        val root = directory.canonicalFile
        val cutoff = System.currentTimeMillis() - STALE_MILLIS
        root.listFiles()?.forEach { file ->
            if (file.name.startsWith("aireader-epub-") && file.name.endsWith(".tmp") &&
                file !in active && file.lastModified() < cutoff) file.delete()
        }
        return File.createTempFile("aireader-epub-", ".tmp", root).also { active.add(it) }
    }

    fun copy(file: File, limits: EpubLimits, check: () -> Unit, open: () -> InputStream) {
        open().use { input ->
            file.outputStream().use { output ->
                copyBounded(input, output, limits.archiveBytes, EpubBudget(limits.archiveBytes, check))
            }
        }
    }

    @Synchronized
    fun release(file: File) {
        active.remove(file)
        file.delete()
    }
}
