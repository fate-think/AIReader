package me.aireader.app

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

private val Context.fontDataStore by preferencesDataStore("font_settings")

data class ImportedFont(val id: String, val name: String, val sha256: String)
data class FontSnapshot(val fonts: List<ImportedFont> = emptyList(), val activeId: String? = null)

class FontRepository(context: Context) {
    private val app = context.applicationContext
    private val directory = File(app.filesDir, "imported_fonts")
    private val snapshotKey = stringPreferencesKey("font_snapshot_v1")
    private val mutex = Mutex()
    private val cacheLock = Any()
    private val typefaceCache = object : LinkedHashMap<String, CachedTypeface>(2, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedTypeface>?): Boolean = size > 2
    }
    private data class CachedTypeface(val length: Long, val modified: Long,
                                      val sha256: String, val typeface: Typeface)
    val snapshots: Flow<FontSnapshot> = app.fontDataStore.data.map { preferences ->
        decode(preferences[snapshotKey])
    }

    fun file(font: ImportedFont): File {
        require(UUID.fromString(font.id).toString() == font.id)
        return File(directory, "${font.id}.ttf")
    }

    fun load(font: ImportedFont): Typeface? = try {
        val target = file(font)
        synchronized(cacheLock) {
            val length = target.length()
            if (!target.isFile || length !in 12L..MAX_FONT_BYTES) {
                typefaceCache.remove(font.id)
                null
            } else {
                val modified = target.lastModified()
                val cached = typefaceCache[font.id]
                if (cached != null && cached.length == length && cached.modified == modified &&
                    cached.sha256 == font.sha256) cached.typeface
                else Typeface.createFromFile(target).also {
                    typefaceCache[font.id] = CachedTypeface(length, modified, font.sha256, it)
                }
            }
        }
    } catch (_: Exception) {
        synchronized(cacheLock) { typefaceCache.remove(font.id) }
        null
    }

    suspend fun import(uri: Uri): ImportedFont = mutex.withLock {
        withContext(Dispatchers.IO) {
            val (displayName, reportedSize) = queryFileInfo(uri)
            val name = displayName?.take(120)?.ifBlank { "未命名字体.ttf" } ?: "未命名字体.ttf"
            if (reportedSize != null && reportedSize > MAX_FONT_BYTES) error(FONT_TOO_LARGE_MESSAGE)
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("无法创建字体存储目录。")
            directory.listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() }
            val id = UUID.randomUUID().toString()
            val temporary = File(directory, "$id.part")
            val destination = File(directory, "$id.ttf")
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                var count = 0L
                app.contentResolver.openInputStream(uri)?.use { input ->
                    temporary.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue
                            count += read
                            if (count > MAX_FONT_BYTES) error(FONT_TOO_LARGE_MESSAGE)
                            digest.update(buffer, 0, read)
                            output.write(buffer, 0, read)
                        }
                    }
                } ?: error("无法读取选中的文件。")
                if (count < 12 || !isTrueType(temporary)) error("请选择有效的 TTF 字体。")
                val face = try { Typeface.createFromFile(temporary) }
                catch (_: Exception) { error("字体文件无法加载。") }
                currentCoroutineContext().ensureActive()
                val hash = digest.digest().joinToString("") { "%02x".format(it) }
                var imported: ImportedFont? = null
                app.fontDataStore.edit { preferences ->
                    val current = decode(preferences[snapshotKey])
                    if (current.fonts.any { it.sha256 == hash }) error("这款字体已经导入。")
                    if (!temporary.renameTo(destination)) error("无法保存字体文件。")
                    imported = ImportedFont(id, name, hash)
                    preferences[snapshotKey] = encode(current.copy(fonts = current.fonts + imported!!))
                }
                synchronized(cacheLock) {
                    typefaceCache[id] = CachedTypeface(destination.length(), destination.lastModified(), hash, face)
                }
                imported!!
            } catch (error: Exception) {
                temporary.delete()
                destination.delete()
                synchronized(cacheLock) { typefaceCache.remove(id) }
                throw error
            }
        }
    }

    suspend fun activate(id: String?): Boolean = mutex.withLock {
        withContext(Dispatchers.IO) {
            var changed = false
            app.fontDataStore.edit { preferences ->
                val current = decode(preferences[snapshotKey])
                val font = current.fonts.firstOrNull { it.id == id }
                if (id != null && (font == null || load(font) == null)) return@edit
                preferences[snapshotKey] = encode(current.copy(activeId = id))
                changed = true
            }
            changed
        }
    }

    suspend fun delete(id: String): Boolean = mutex.withLock {
        withContext(Dispatchers.IO) {
            var removed = false
            var tombstone: File? = null
            var original: File? = null
            try {
                app.fontDataStore.edit { preferences ->
                    val current = decode(preferences[snapshotKey])
                    val font = current.fonts.firstOrNull { it.id == id } ?: return@edit
                    original = file(font)
                    if (original!!.exists()) {
                        tombstone = File(directory, "${font.id}.deleting")
                        if (!original!!.renameTo(tombstone!!)) error("无法删除字体文件。")
                    }
                    preferences[snapshotKey] = encode(current.copy(
                        fonts = current.fonts.filterNot { it.id == id },
                        activeId = current.activeId.takeUnless { it == id }))
                    removed = true
                }
                tombstone?.delete()
                if (removed) synchronized(cacheLock) { typefaceCache.remove(id) }
                removed
            } catch (error: Exception) {
                if (tombstone?.exists() == true) tombstone?.renameTo(original!!)
                throw error
            }
        }
    }

    private fun queryFileInfo(uri: Uri): Pair<String?, Long?> = try {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null, null, null)?.use {
            if (!it.moveToFirst()) null to null else {
                val nameIndex = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIndex = it.getColumnIndex(OpenableColumns.SIZE)
                val name = if (nameIndex >= 0 && !it.isNull(nameIndex)) it.getString(nameIndex) else null
                val size = if (sizeIndex >= 0 && !it.isNull(sizeIndex)) it.getLong(sizeIndex).takeIf { value -> value >= 0 }
                    else null
                name to size
            }
        } ?: (null to null)
    } catch (_: Exception) { null to null }

    private fun isTrueType(file: File): Boolean = file.inputStream().use { stream ->
        val header = ByteArray(4)
        stream.read(header) == 4 && header.contentEquals(byteArrayOf(0, 1, 0, 0))
    }

    private fun encode(snapshot: FontSnapshot): String = JSONObject().apply {
        put("active", snapshot.activeId ?: JSONObject.NULL)
        put("fonts", JSONArray().apply { snapshot.fonts.forEach { font ->
            put(JSONObject().put("id", font.id).put("name", font.name).put("sha256", font.sha256))
        } })
    }.toString()

    private fun decode(raw: String?): FontSnapshot {
        if (raw == null) return FontSnapshot()
        val json = JSONObject(raw)
        val entries = json.getJSONArray("fonts")
        val fonts = (0 until entries.length()).map { index ->
            val item = entries.getJSONObject(index)
            ImportedFont(item.getString("id"), item.getString("name"), item.getString("sha256"))
        }
        return FontSnapshot(fonts, json.optString("active").takeIf { it.isNotBlank() && it != "null" })
    }

    companion object {
        const val MAX_FONT_BYTES = 100L * 1024 * 1024
        private const val FONT_TOO_LARGE_MESSAGE = "字体文件超过 100 MB。"
    }
}
