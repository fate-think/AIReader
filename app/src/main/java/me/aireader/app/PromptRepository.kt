package me.aireader.app

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

data class ReadingMode(
    val id: String,
    val name: String,
    val prompt: String,
    val builtIn: Boolean,
    val assetName: String? = null,
    val createdOrder: Long = 0
)

data class PromptCatalog(val modes: List<ReadingMode>, val selectedModeId: String)

class PromptRepository(
    private val dataStore: DataStore<Preferences>,
    private val readAsset: (String) -> String
) {
    companion object {
        const val FIRST_BUILT_IN_ID = "builtin.keypoints.v1"
        val builtIns = listOf(
            FIRST_BUILT_IN_ID to "信息点提取V1.md",
            "builtin.keypoints.v2" to "信息点提取V2.md",
            "builtin.keypoints.v3" to "信息点提取V3.md",
            "builtin.full_analysis.v1" to "全文分析总结V1.md",
            "builtin.full_analysis.v2" to "全文分析总结V2.md",
            "builtin.info_rescue.v1" to "信息抢救.md",
            "builtin.external_keypoints.v1" to "外接-信息点提取V1.md",
            "builtin.external_keypoints.v2" to "外接-信息点提取V2.md",
            "builtin.external_keypoints.v3" to "外接-信息点提取V3.md",
            "builtin.extract_without_loss.v1" to "信息提取-删除后不会损失信息.md",
            "builtin.extract_novel_recommendation.v1" to "信息提取-小说-推荐.md",
            "builtin.extract_future_reader_questions.v1" to "信息提取-未来读者提问.md"
        ) + AdvancedPromptRegistry.entries.map { it.id to it.assetName }

        private val retiredBuiltInIds = setOf(
            "builtin.extract_rescue_concise.v1",
            "builtin.external_extract_rescue_concise.v1"
        )

        // Basic defaults used to be persisted verbatim, even without user edits.
        private val previousDefaultHashes = mapOf(
            FIRST_BUILT_IN_ID to setOf(
                "0c7448b5f20ed2c726f2d79be2124fe108ddb9c7b7a447569fbac3c165f30a2b",
                "129211edde31176329368be7db4c0b19e4167a65c3c561aba8f4907c67bdfc9b",
                "28e830e0a95442ee88f405663e401c240410008674df2c9dd7ca2a30c1ab98ed",
                "80ce12ae0be8092a5d188e088db24095a1a5a653e5bce00adaec286bd7f8bb22",
            ),
            "builtin.keypoints.v2" to setOf(
                "0c7448b5f20ed2c726f2d79be2124fe108ddb9c7b7a447569fbac3c165f30a2b",
                "28e830e0a95442ee88f405663e401c240410008674df2c9dd7ca2a30c1ab98ed",
                "cc7abaf07fd0460ad11c321da12d1a76c38fc601353b715edf0af9907de12102",
            ),
            "builtin.external_keypoints.v1" to setOf(
                "09c25fb4e1e931f70035d39846fe316b6f59eacfefeb81753cddd6afff305efc",
            ),
            "builtin.external_keypoints.v2" to setOf(
                "c0b700a05cd09e94f3c6b0d0ee8da10df3a0b20707beccf1545ed7bb686c7058",
            ),
        )
    }

    private val catalogKey = stringPreferencesKey("prompt_catalog_v2")
    private val legacyModesKey = stringPreferencesKey("modes")
    private val defaultCache = mutableMapOf<String, String?>()
    private val assetErrors = mutableSetOf<String>()
    private var selectionWarning: String? = null

    suspend fun warmDefaults() = withContext(Dispatchers.IO) {
        builtIns.forEach { (_, asset) -> defaultText(asset) }
    }

    fun assetWarnings(): List<String> = synchronized(defaultCache) {
        assetErrors.toList() + listOfNotNull(selectionWarning)
    }

    private fun defaultText(asset: String): String? = synchronized(defaultCache) {
        if (asset !in defaultCache) {
            defaultCache[asset] = try { readAsset(asset).takeIf { it.isNotBlank() } }
                catch (_: Exception) { null }
            if (defaultCache[asset] == null) assetErrors.add(asset)
        }
        defaultCache[asset]
    }

    val catalogs: Flow<PromptCatalog> = dataStore.data.map { decode(it) }

    suspend fun migrateIfNeeded() {
        dataStore.edit { preferences ->
            val catalog = decode(preferences)
            if (assetWarnings().isNotEmpty()) return@edit
            val encoded = encode(catalog)
            if (preferences[catalogKey] != encoded) preferences[catalogKey] = encoded
        }
    }

    suspend fun select(id: String): PromptCatalog = update { current ->
        require(current.modes.any { it.id == id }) { "Reading mode does not exist" }
        current.copy(selectedModeId = id)
    }

    suspend fun add(name: String, prompt: String, id: String = UUID.randomUUID().toString()): PromptCatalog = update { current ->
        validate(name, prompt)
        require(id.isNotBlank() && current.modes.none { it.id == id }) { "Reading mode ID already exists" }
        val order = (current.modes.maxOfOrNull { it.createdOrder } ?: 3L) + 1
        current.copy(modes = current.modes + ReadingMode(
            id, name.trim(), prompt, false, createdOrder = order))
    }

    suspend fun save(id: String, name: String, prompt: String): PromptCatalog = update { current ->
        validate(name, prompt)
        require(current.modes.any { it.id == id }) { "Reading mode does not exist" }
        current.copy(modes = current.modes.map { mode ->
            if (mode.id == id) mode.copy(name = name.trim(), prompt = prompt) else mode
        })
    }

    suspend fun delete(id: String): PromptCatalog = update { current ->
        val mode = current.modes.firstOrNull { it.id == id }
            ?: throw IllegalArgumentException("Reading mode does not exist")
        require(!mode.builtIn) { "Built-in mode cannot be deleted" }
        current.copy(
            modes = current.modes.filterNot { it.id == id },
            selectedModeId = if (current.selectedModeId == id) FIRST_BUILT_IN_ID else current.selectedModeId
        )
    }

    suspend fun restoreDefault(id: String): PromptCatalog = update { current ->
        val asset = builtIns.firstOrNull { it.first == id }?.second
            ?: throw IllegalArgumentException("Not a built-in mode")
        val original = defaultText(asset) ?: throw IllegalStateException("内置提示词资源无法读取：$asset")
        current.copy(modes = current.modes.map { mode ->
            if (mode.id == id) mode.copy(name = asset.substringAfterLast('/').removeSuffix(".md"),
                prompt = original) else mode
        })
    }

    private suspend fun update(transform: (PromptCatalog) -> PromptCatalog): PromptCatalog {
        var result: PromptCatalog? = null
        dataStore.edit { preferences ->
            val current = decode(preferences)
            check(synchronized(defaultCache) { assetErrors.isEmpty() }) {
                "内置提示词资源缺失，已停止写入以保护原有数据。"
            }
            val next = transform(current)
            preferences[catalogKey] = encode(next)
            result = next
        }
        return requireNotNull(result)
    }

    private fun validate(name: String, prompt: String) {
        require(name.isNotBlank()) { "Mode name cannot be empty" }
        require(prompt.isNotBlank()) { "Prompt cannot be empty" }
    }

    private fun decode(preferences: Preferences): PromptCatalog {
        val modern = preferences[catalogKey]
        val saved = if (modern != null) decodeModern(modern) else decodeLegacy(preferences[legacyModesKey])
        require(saved.modes.none { !it.builtIn && AdvancedPromptRegistry.isAdvanced(it.id) }) {
            "Custom reading mode ID conflicts with an advanced built-in ID"
        }
        val byId = saved.modes.associateBy { it.id }
        require(byId.size == saved.modes.size) { "Duplicate reading mode ID" }
        val defaults = builtIns.mapIndexedNotNull { index, (id, asset) ->
            byId[id]?.let { mode ->
                val oldHashes = previousDefaultHashes[id]
                val prompt = if (mode.builtIn && oldHashes != null && promptHash(mode.prompt) in oldHashes)
                    defaultText(asset) ?: mode.prompt else mode.prompt
                mode.copy(prompt = prompt, builtIn = true, assetName = asset, createdOrder = index.toLong())
            }
                ?: defaultText(asset)?.let { ReadingMode(id, asset.substringAfterLast('/').removeSuffix(".md"),
                    it, true, asset, index.toLong()) }
        }
        val custom = saved.modes.filter { mode ->
            !(mode.builtIn && mode.id in retiredBuiltInIds) && builtIns.none { it.first == mode.id }
        }
            .map { it.copy(builtIn = false, assetName = null) }
            .sortedBy { it.createdOrder }
        val modes = defaults + custom
        synchronized(defaultCache) {
            selectionWarning = if (saved.selectedModeId !in retiredBuiltInIds &&
                modes.none { it.id == saved.selectedModeId })
                "当前选择不存在：${saved.selectedModeId}" else null
        }
        val selected = saved.selectedModeId.takeIf { id -> modes.any { it.id == id } }
            ?: modes.firstOrNull()?.id ?: FIRST_BUILT_IN_ID
        return PromptCatalog(modes, selected)
    }

    private fun promptHash(prompt: String): String = MessageDigest.getInstance("SHA-256")
        .digest(prompt.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun decodeModern(raw: String): PromptCatalog {
        val root = JSONObject(raw)
        require(root.getInt("schemaVersion") == 2) { "Unsupported prompt data version" }
        val modes = root.getJSONArray("modes")
        return PromptCatalog((0 until modes.length()).mapNotNull { index ->
            val item = modes.getJSONObject(index)
            val id = item.getString("id")
            val advanced = AdvancedPromptRegistry.find(id)
            val name = item.getString("name").ifBlank { advanced?.defaultName ?: "" }
            val prompt = item.getString("prompt").ifBlank {
                advanced?.let { defaultText(it.assetName) } ?: ""
            }
            if (advanced != null && (name.isBlank() || prompt.isBlank()))
                return@mapNotNull null // Keep the stored override untouched until its asset is available.
            ReadingMode(
                id = id, name = name,
                prompt = prompt, builtIn = item.getBoolean("builtIn"),
                assetName = item.optString("assetName").ifBlank { null },
                createdOrder = item.getLong("createdOrder")
            ).also { validateMode(it) }
        }, root.getString("selectedModeId"))
    }

    private fun decodeLegacy(raw: String?): PromptCatalog {
        if (raw == null) return PromptCatalog(emptyList(), FIRST_BUILT_IN_ID)
        val modes = JSONArray(raw)
        return PromptCatalog((0 until modes.length()).map { index ->
            val item = modes.getJSONObject(index)
            ReadingMode(
                id = item.getString("id"), name = item.getString("name"),
                prompt = item.getString("prompt"), builtIn = item.getBoolean("builtIn"),
                assetName = item.optString("assetName").ifBlank { null },
                createdOrder = index.toLong() + 4
            ).also { validateMode(it) }
        }, FIRST_BUILT_IN_ID)
    }

    private fun validateMode(mode: ReadingMode) {
        require(mode.id.isNotBlank()) { "Reading mode ID is empty" }
        validate(mode.name, mode.prompt)
    }

    private fun encode(catalog: PromptCatalog): String {
        val array = JSONArray()
        catalog.modes.forEach { mode ->
            val advanced = AdvancedPromptRegistry.find(mode.id)
            val defaultPrompt = advanced?.let { defaultText(it.assetName) }
            val storedName = if (advanced != null && mode.name == advanced.defaultName) "" else mode.name
            val storedPrompt = if (defaultPrompt != null && mode.prompt == defaultPrompt) "" else mode.prompt
            if (advanced != null && storedName.isEmpty() && storedPrompt.isEmpty()) return@forEach
            array.put(JSONObject()
                .put("id", mode.id).put("name", storedName).put("prompt", storedPrompt)
                .put("builtIn", mode.builtIn).put("assetName", mode.assetName ?: "")
                .put("createdOrder", mode.createdOrder))
        }
        return JSONObject().put("schemaVersion", 2).put("selectedModeId", catalog.selectedModeId)
            .put("modes", array).toString()
    }
}
