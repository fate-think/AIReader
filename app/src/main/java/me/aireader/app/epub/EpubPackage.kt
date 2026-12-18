package me.aireader.app.epub

internal data class EpubPackage(val metadata: EpubMetadata, val manifest: Map<String, EpubManifestItem>,
                               val spine: List<EpubSpineItem>, val tocId: String, val encrypted: Map<String, String>,
                               val warnings: List<EpubWarning>) {
    val directoryCandidates by lazy { buildDirectoryCandidates(this) }
}

private const val CONTAINER = "META-INF/container.xml"
private const val ENCRYPTION = "META-INF/encryption.xml"
private const val OCF = "urn:oasis:names:tc:opendocument:xmlns:container"
private const val OPF = "http://www.idpf.org/2007/opf"
private const val DC = "http://purl.org/dc/elements/1.1/"
private const val PACKAGE_TYPE = "application/oebps-package+xml"
private val fontAlgorithms = setOf("http://www.idpf.org/2008/embedding", "http://ns.adobe.com/pdf/enc#RC")

internal suspend fun loadPackage(archive: EpubArchive, displayName: String, limits: EpubLimits,
                                budget: EpubBudget): EpubPackage {
    val warnings = mutableListOf<EpubWarning>()
    if (CONTAINER !in archive) throw EpubException(EpubError.INVALID_PACKAGE, CONTAINER)
    val inside = if (ENCRYPTION in archive) encryptedResources(readXml(archive, ENCRYPTION, limits, budget)) else emptyMap()
    if (CONTAINER in inside || ENCRYPTION in inside) throw EpubException(EpubError.ENCRYPTED)
    val root = readXml(archive, CONTAINER, limits, budget)
    if (root.name != "container" || root.namespace !in setOf(OCF, "")) {
        throw EpubException(EpubError.INVALID_PACKAGE, CONTAINER)
    }
    val roots = root.child("rootfiles")?.children("rootfile").orEmpty().filter {
        it["media-type"] == PACKAGE_TYPE || it["media-type"].isBlank()
    }.sortedBy { it["media-type"] != PACKAGE_TYPE }
    if (roots.isEmpty()) throw EpubException(EpubError.INVALID_PACKAGE, CONTAINER)
    if (!archive.hasStandardMime(budget)) warnings.add(EpubWarning(EpubWarningCode.NONSTANDARD_MIMETYPE))
    val tried = mutableSetOf<String>()
    var lastFailure: EpubException? = null
    for (candidate in roots) {
        budget.check()
        val path = try {
            val target = xmlTarget(candidate["full-path"], candidate, null)
            if (target.fragmentId != null) throw EpubException(EpubError.INVALID_PACKAGE, CONTAINER)
            target.resourcePath
        }
        catch (failure: EpubException) {
            lastFailure = failure
            continue
        }
        if (!tried.add(path)) continue
        try {
            if (path in inside) throw EpubException(EpubError.ENCRYPTED, path)
            val parsed = parsePackage(readXml(archive, path, limits, budget), path, displayName, archive, inside, budget.check)
            if (roots.size > 1) warnings.add(EpubWarning(EpubWarningCode.ALTERNATE_PACKAGE, path))
            return parsed.copy(warnings = warningsCopy(warnings + parsed.warnings))
        } catch (failure: EpubException) {
            if (failure.code in setOf(EpubError.LIMIT, EpubError.UNSAFE_XML)) throw failure
            lastFailure = failure
        }
    }
    throw lastFailure ?: EpubException(EpubError.INVALID_PACKAGE, CONTAINER)
}

internal suspend fun readXml(archive: EpubArchive, path: String, limits: EpubLimits, budget: EpubBudget) =
    EpubXml.parse(archive.read(path, limits.metadataBytes, budget), path, limits, budget.check)

internal fun xmlTarget(reference: String, node: EpubXmlNode, document: String?): ChapterTarget {
    if (node.usesBase) throw EpubException(EpubError.UNSAFE_PATH, document)
    return EpubPath.resolve(reference, document)
}

private fun encryptedResources(root: EpubXmlNode): Map<String, String> {
    if (root.name != "encryption" || root.namespace !in setOf("", OCF)) {
        throw EpubException(EpubError.INVALID_XML, ENCRYPTION)
    }
    val result = mutableMapOf<String, String>()
    for (entry in root.children) {
        if (entry.name != "EncryptedData") throw EpubException(EpubError.UNSUPPORTED, ENCRYPTION)
        val references = entry.children.filter { it.name == "CipherData" }.flatMap { data ->
            data.children.filter { it.name == "CipherReference" }
        }
        val ref = references.singleOrNull() ?: throw EpubException(EpubError.UNSUPPORTED, ENCRYPTION)
        val target = xmlTarget(ref["URI"], ref, null)
        if (target.fragmentId != null || target.resourcePath in result) throw EpubException(EpubError.INVALID_XML, ENCRYPTION)
        result[target.resourcePath] = entry.children.firstOrNull { it.name == "EncryptionMethod" }?.get("Algorithm").orEmpty()
    }
    return result.toMap()
}

private fun parsePackage(root: EpubXmlNode, path: String, displayName: String, archive: EpubArchive,
                         encrypted: Map<String, String>, check: () -> Unit): EpubPackage {
    if (root.name != "package" || root.namespace !in setOf(OPF, "")) throw EpubException(EpubError.INVALID_PACKAGE, path)
    val version = root["version"]
    if (version.substringBefore('.') !in setOf("2", "3")) throw EpubException(EpubError.UNSUPPORTED, path)
    val meta = root.child("metadata")?.children.orEmpty().filter { it.namespace == DC || it.namespace.isEmpty() }
    fun values(name: String) = meta.filter { it.name == name }.map { it.text.toString().trim() }.filter { it.isNotEmpty() }
    val metadata = EpubMetadata(values("title").firstOrNull() ?: displayName,
        values("creator"), version, values("language").firstOrNull(), displayName)
    val warnings = mutableListOf<EpubWarning>()
    val manifest = linkedMapOf<String, EpubManifestItem>()
    val seen = mutableSetOf<String>()
    val items = root.child("manifest") ?: throw EpubException(EpubError.INVALID_PACKAGE, path)
    for (item in items.children("item")) {
        check()
        val id = item["id"]
        if (id.isBlank() || !seen.add(id)) {
            manifest.remove(id)
            warnings.add(EpubWarning(EpubWarningCode.INVALID_MANIFEST_ITEM, path))
            continue
        }
        try {
            val href = item["href"]
            val target = xmlTarget(href, item, path)
            if (target.fragmentId != null || item["media-type"].isBlank()) throw EpubException(EpubError.INVALID_PACKAGE, path)
            if (target.resourcePath !in archive) warnings.add(EpubWarning(EpubWarningCode.INVALID_MANIFEST_ITEM, target.resourcePath))
            manifest[id] = EpubManifestItem(id, href, target.resourcePath, item["media-type"],
                item["properties"].split(Regex("\\s+")).filter { it.isNotEmpty() }.toSet(),
                item["fallback"].takeIf { it.isNotBlank() })
        } catch (_: EpubException) {
            warnings.add(EpubWarning(EpubWarningCode.INVALID_MANIFEST_ITEM, path))
        }
    }
    val spineElement = root.child("spine") ?: throw EpubException(EpubError.INVALID_PACKAGE, path)
    val fallback = EpubFallbacks(manifest, { it in archive }, encrypted.keys, check)
    val spine = spineElement.children("itemref").mapIndexed { index, item ->
        check()
        val id = item["idref"]
        val outcome = fallback.resolve(id)
        val resource = outcome.item ?: manifest[id]
        if (resource == null || resource.path !in archive) {
            warnings.add(EpubWarning(EpubWarningCode.MISSING_SPINE_ITEM, resource?.path ?: path))
        }
        EpubSpineItem(index, id, resource?.path, resource?.mediaType,
            !item["linear"].equals("no", ignoreCase = true), outcome.problem)
    }
    if (spine.isEmpty()) throw EpubException(EpubError.INVALID_PACKAGE, path)
    spine.groupBy { it.path }.filter { (resource, refs) -> resource != null && refs.size > 1 }.keys.forEach {
        warnings.add(EpubWarning(EpubWarningCode.DUPLICATE_SPINE_RESOURCE, it))
    }
    val resources = manifest.values.groupBy { it.path }
    for ((resource, algorithm) in encrypted) {
        check()
        val types = resources[resource].orEmpty().map { it.mediaType }
        val font = types.isNotEmpty() && types.all { it.startsWith("font/") ||
            it in setOf("application/vnd.ms-opentype", "application/font-sfnt", "application/font-woff",
                "application/x-font-ttf", "application/x-font-opentype") }
        warnings.add(EpubWarning(if (font && algorithm in fontAlgorithms) EpubWarningCode.FONT_OBFUSCATION
            else EpubWarningCode.ENCRYPTED_RESOURCE, resource))
    }
    return EpubPackage(metadata, manifest.toMap(), spine, spineElement["toc"], encrypted, warningsCopy(warnings))
}

internal class EpubFallbacks(private val manifest: Map<String, EpubManifestItem>,
                            private val exists: (String) -> Boolean, private val encrypted: Set<String>,
                            private val check: () -> Unit) {
    data class Outcome(val item: EpubManifestItem? = null, val problem: EpubSpineProblem? = null)
    private val memo = mutableMapOf<String, Outcome>()

    fun resolve(id: String): Outcome {
        check()
        if (id !in manifest) return Outcome(problem = EpubSpineProblem.UNMAPPED_ID)
        val chain = linkedSetOf<String>()
        var cursor = id
        var result: Outcome
        while (true) {
            check()
            val cached = memo[cursor]
            if (cached != null) { result = cached; break }
            if (!chain.add(cursor)) { result = Outcome(problem = EpubSpineProblem.FALLBACK_CYCLE); break }
            val item = manifest.getValue(cursor)
            val supported = item.mediaType in contentTypes
            if (supported && exists(item.path)) {
                result = Outcome(item, EpubSpineProblem.ENCRYPTED.takeIf { item.path in encrypted })
                break
            }
            val next = item.fallback
            if (next == null || next !in manifest) {
                result = Outcome(problem = when {
                    next != null -> EpubSpineProblem.BROKEN_FALLBACK
                    supported -> EpubSpineProblem.MISSING_RESOURCE
                    else -> EpubSpineProblem.UNSUPPORTED_MEDIA
                })
                break
            }
            cursor = next
        }
        for (visited in chain) {
            check()
            memo[visited] = if (visited != cursor && result.problem in setOf(
                    EpubSpineProblem.MISSING_RESOURCE, EpubSpineProblem.UNSUPPORTED_MEDIA)) {
                result.copy(problem = EpubSpineProblem.BROKEN_FALLBACK)
            } else result
        }
        return memo.getValue(id)
    }
}
