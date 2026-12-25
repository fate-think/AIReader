package me.aireader.app

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.aireader.app.epub.AndroidEpubSource
import me.aireader.app.epub.EpubError
import me.aireader.app.epub.EpubException
import me.aireader.app.epub.EpubUnitSelection
import okhttp3.Call

internal val Context.dataStore by preferencesDataStore("reader_settings")

enum class ReadingStatus { Idle, Loading, WaitingResponse, Thinking, WaitingForRetry, Retrying, Streaming, Completed,
    Cancelled, Interrupted, RetryExhausted, Error }

data class ApiSettings(
    val baseUrl: String = "",
    val modelId: String = "",
    val temperature: String = "1.0",
    val sendTemperature: Boolean = true,
    val hasApiKey: Boolean = false,
    val keyNeedsReentry: Boolean = false
)

data class ReaderState(
    val modes: List<ReadingMode> = emptyList(),
    val selectedModeId: String? = null,
    val document: ArticleDocument = ArticleDocument.plain(),
    val reportPart: ArticlePartSource? = null,
    val documentImport: DocumentImportState = DocumentImportState.Idle,
    val preprocessOptions: PreprocessOptions = PreprocessOptions(),
    val historyOptions: HistorySaveOptions = HistorySaveOptions(),
    val settings: ApiSettings = ApiSettings(),
    val globalApiSettings: GlobalApiSettings = GlobalApiSettings(),
    val globalApiSettingsReady: Boolean = false,
    val globalApiSettingsMessage: String? = null,
    val apiProfiles: List<ApiProfile> = emptyList(),
    val selectedApiProfileId: String? = null,
    val apiProfilesError: String? = null,
    val result: String = "",
    val completedReport: Boolean = false,
    val thinking: String = "",
    val markdownSource: MarkdownSource = MarkdownSource.NONE,
    val markdownViewMode: MarkdownViewMode = MarkdownViewMode.EDIT,
    val status: ReadingStatus = ReadingStatus.Idle,
    val readingError: String? = null,
    val retryMessage: String? = null,
    val settingsMessage: String? = null,
    val resultActionMessage: String? = null,
    val historySaveMessage: String? = null,
    val htmlFontSizePx: Int = 24,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val languageMode: LanguageMode? = null,
    val themeMessage: String? = null,
    val testingConnection: Boolean = false,
    val storageError: String? = null,
    val loaded: Boolean = false
) {
    val article: String get() = document.current
    val readingActive: Boolean get() = when (status) {
        ReadingStatus.Loading, ReadingStatus.WaitingResponse, ReadingStatus.Thinking, ReadingStatus.WaitingForRetry,
        ReadingStatus.Retrying, ReadingStatus.Streaming -> true
        else -> false
    }

    internal fun changeDocument(expected: ArticleDocument, updated: ArticleDocument): ReaderState =
        if (readingActive || document !== expected || document === updated) this else copy(document = updated)
}

data class FinalRequestPreview(
    val modeName: String,
    val prompt: String,
    val processedArticle: String,
    val userMessage: String
) {
    fun followupOrigin(requestId: String, document: ArticleDocument) =
        ReadingFollowupOrigin(requestId, document.workItemId, prompt, processedArticle)
}

internal fun ReaderState.buildReadingPreview(): FinalRequestPreview? {
    val mode = modes.firstOrNull { it.id == selectedModeId } ?: return null
    val processed = ArticlePreprocessor.process(article, preprocessOptions)
    return FinalRequestPreview(mode.name, mode.prompt, processed, buildUserMessage(mode.prompt, processed))
}

data class ReadingFollowupOrigin(val sourceId: String, val workItemId: String,
    val prompt: String, val articleSent: String)

private data class HtmlCacheEntry(
    val markdown: String,
    val fontSizePx: Int,
    val theme: HtmlDocumentTheme,
    val html: String
)

class ReaderViewModel internal constructor(
    application: Application,
    openEpubBook: (suspend (EpubImportSource) -> EpubSelectionBook)?
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, null)

    private val context = application.applicationContext
    private val preprocessSettings = PreprocessSettingsStore(context.dataStore)
    private val htmlSettings = HtmlSettingsStore(context.dataStore)
    private val themeSettings = ThemeSettingsStore(context.dataStore)
    private val globalApiSettingsStore = GlobalApiSettingsStore(context.dataStore)
    private val languageSettings = LanguageSettingsStore(context.dataStore)
    private val historySettings = HistorySettingsStore(context.dataStore)
    private val historyRepository by lazy { ReadingHistoryRepository(ReadingHistoryDatabase.get(context).historyDao()) }
    private val themeSaveMutex = Mutex()
    private val languageSaveMutex = Mutex()
    private val historySaveMutex = Mutex()
    private val htmlConverter = MarkdownHtmlConverter()
    private val promptRepository = PromptRepository(context.dataStore) { file ->
        context.assets.open("prompts/$file").bufferedReader(Charsets.UTF_8).use { it.readText() }
    }
    private val apiProfilesRepository = ApiProfilesRepository(context.dataStore, AndroidKeystoreApiKeyCipher())
    private val client = OpenAiCompatibleClient()
    private val _state = MutableStateFlow(ReaderState())
    val state: StateFlow<ReaderState> = _state
    private val apiNoticeChannel = Channel<String>(Channel.BUFFERED)
    val apiNotices = apiNoticeChannel.receiveAsFlow()
    private var selectedApiKey: String? = null
    private var readingJob: Job? = null
    private var documentImportJob: Job? = null
    private val documentReader = SafDocumentReader(context.contentResolver)
    private val epubSource = AndroidEpubSource(context)
    internal val epubImport = PendingEpubImport(viewModelScope, openBook = { source ->
        openEpubBook?.invoke(source) ?: SelectionBook(epubSource.open(Uri.parse(source.uri)))
    })
    private var committedEpub: CommittedEpubSource? = null
    private var markdownRevision = Any()
    private val documentImportNoticeChannel = Channel<DocumentImportNotice>(Channel.CONFLATED)
    internal val documentImportNotices = documentImportNoticeChannel.receiveAsFlow()
    private var followupOrigin: ReadingFollowupOrigin? = null
    @Volatile private var readingCall: Call? = null
    private var testJob: Job? = null
    @Volatile private var testCall: Call? = null
    private val requestGeneration = RequestGeneration()
    private var accumulated = StringBuilder()
    private var accumulatedThinking = StringBuilder()
    private var pendingExport: String? = null
    private var pendingHtmlExport: String? = null
    private var cachedHtml: HtmlCacheEntry? = null

    init {
        viewModelScope.launch { load() }
        viewModelScope.launch {
            epubImport.state.collect { selection ->
                val pending = _state.value.documentImport as? DocumentImportState.EpubPending
                if (pending?.transaction?.session != null && selection is PendingEpubState.Failed &&
                    epubImport.state.value === selection) {
                    failEpubSession(pending.transaction)
                }
            }
        }
    }

    private suspend fun load() {
        try {
            try {
                apiProfilesRepository.migrateIfNeeded()
                applyApiCatalog(apiProfilesRepository.catalogs.first())
                viewModelScope.launch {
                    try { apiProfilesRepository.catalogs.collectLatest(::applyApiCatalog) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) {
                        _state.value = _state.value.copy(apiProfilesError = "API 配置数据无法读取，原数据未被覆盖。")
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                _state.value = _state.value.copy(apiProfilesError = "API 配置迁移或读取失败，原数据未被覆盖。")
            }
            val options = preprocessSettings.options.first()
            val globalApiSettings = try {
                globalApiSettingsStore.initializeIfNeeded()
                globalApiSettingsStore.settings.first()
            } catch (error: Exception) {
                _state.value = _state.value.copy(globalApiSettingsMessage =
                    "全局 API 参数读取失败，原数据未被覆盖。")
                throw error
            }
            val htmlFontSize = htmlSettings.fontSizePx.first()
            val themeMode = themeSettings.mode.first()
            val languageMode = languageSettings.language.first()
            val historyOptions = historySettings.options.first()
            promptRepository.warmDefaults()
            promptRepository.migrateIfNeeded()
            _state.value = _state.value.copy(preprocessOptions = options,
                globalApiSettings = globalApiSettings, globalApiSettingsReady = true,
                htmlFontSizePx = htmlFontSize, themeMode = themeMode, languageMode = languageMode,
                historyOptions = historyOptions)
            promptRepository.catalogs.collect { catalog ->
                _state.value = _state.value.copy(
                    modes = catalog.modes, selectedModeId = catalog.selectedModeId, loaded = true,
                    storageError = promptRepository.assetWarnings().takeIf { it.isNotEmpty() }?.let {
                        "提示词资源或当前选择异常：${it.joinToString()}。原有数据未被覆盖。"
                    }
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            _state.value = _state.value.copy(
                storageError = "无法读取已保存数据，请检查应用数据。不会覆盖现有提示词。", loaded = true
            )
        }
    }

    private suspend fun applyApiCatalog(catalog: ApiProfileCatalog) {
        val profile = catalog.selected
        val key = withContext(Dispatchers.IO) { apiProfilesRepository.loadKey(profile.id) }
        selectedApiKey = key.value
        _state.value = _state.value.copy(apiProfiles = catalog.profiles,
            selectedApiProfileId = profile.id,
            settings = toUiSettings(profile.config, key.value != null, key.needsReentry),
            apiProfilesError = null)
    }

    private fun toUiSettings(config: ApiConfig, hasKey: Boolean, keyNeedsReentry: Boolean): ApiSettings = ApiSettings(
        baseUrl = config.baseUrl,
        modelId = config.modelId,
        temperature = config.temperature.toString(),
        sendTemperature = config.sendTemperature,
        hasApiKey = hasKey,
        keyNeedsReentry = keyNeedsReentry
    )

    private fun configFrom(settings: ApiSettings): ApiConfig {
        val parsedTemperature = settings.temperature.toDoubleOrNull()?.takeIf { it.isFinite() }
        val temperature = parsedTemperature
            ?: if (settings.sendTemperature) throw ApiException("Temperature 必须是有效数字。") else 1.0
        if (settings.sendTemperature && temperature !in 0.0..2.0) {
            throw ApiException("Temperature 应在 0 到 2 之间。")
        }
        return ApiConfig(baseUrl = settings.baseUrl.trim(), modelId = settings.modelId.trim(),
            temperature = temperature, sendTemperature = settings.sendTemperature)
    }

    fun clearStorageError() { _state.value = _state.value.copy(storageError = null) }
    fun setLanguageMode(mode: LanguageMode) {
        val previous = _state.value.languageMode
        _state.value = _state.value.copy(languageMode = mode, settingsMessage = null)
        viewModelScope.launch {
            try { languageSaveMutex.withLock {
                if (_state.value.languageMode == mode) languageSettings.save(mode)
            } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (_state.value.languageMode == mode) _state.value = _state.value.copy(
                languageMode = previous, settingsMessage = "语言设置保存失败，请重试。") }
        }
    }
    fun setThemeMode(mode: ThemeMode) {
        _state.value = _state.value.copy(themeMode = mode, themeMessage = null)
        viewModelScope.launch {
            try {
                themeSaveMutex.withLock {
                    if (_state.value.themeMode == mode) themeSettings.save(mode)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (_state.value.themeMode == mode) {
                    _state.value = _state.value.copy(themeMessage = "主题设置保存失败，请重试。")
                }
            }
        }
    }
    fun selectMode(id: String, onComplete: (Boolean) -> Unit = {}) = viewModelScope.launch {
        val saved = try {
            promptRepository.select(id)
            true
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            _state.value = _state.value.copy(storageError = "无法保存阅读模式选择。")
            false
        }
        onComplete(saved)
    }
    fun setArticle(editorKey: Any, value: String) {
        val current = _state.value
        _state.value = current.copy(document = current.document.edit(editorKey, value))
    }

    // All document commits run on Main. Reject stale sheets, confirmations, IME
    // callbacks and background merges, even if they finish after another edit.
    private fun changeDocument(expected: ArticleDocument, updated: ArticleDocument): Boolean {
        val current = _state.value
        if (readingJob?.isActive == true) return false
        val next = current.changeDocument(expected, updated)
        if (next === current) return false
        _state.value = next
        return true
    }

    fun confirmSplit(expected: ArticleDocument, result: ArticleSplitResult): Boolean =
        DocumentCapacity.fitsDocument(expected.totalLength) && DocumentCapacity.oversizedPart(result) == null &&
            changeDocument(expected, expected.withSplit(result))

    fun selectPart(expected: ArticleDocument, position: Int) {
        changeDocument(expected, expected.select(position))
    }

    suspend fun restoreArticle(expected: ArticleDocument): Boolean {
        if (!expected.segmented || _state.value.document !== expected) return false
        val restored = withContext(Dispatchers.Default) {
            val runtime = Runtime.getRuntime()
            expected.restore(runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory()))
        }
        return changeDocument(expected, restored)
    }

    fun clearArticle(expected: ArticleDocument) {
        if (_state.value.document !== expected || expected.segmented && !canCommitDocumentImport(expected)) return
        cancelDocumentImport()
        val old = committedEpub
        committedEpub = null
        _state.value = _state.value.copy(document = ArticleDocument.plain())
        old?.let { epubImport.release(it.session) }
    }

    fun followupSource(): ReadingFollowupOrigin? = followupOrigin?.takeIf {
        _state.value.result.isNotBlank() && _state.value.markdownSource in
            setOf(MarkdownSource.AI, MarkdownSource.EDITED_AI)
    }

    fun chatRequestSnapshot(): Pair<ApiConfig, String> {
        if (readingJob?.isActive == true) throw ApiException("请先结束当前阅读生成。")
        val snapshot = _state.value
        if (!snapshot.globalApiSettingsReady) throw ApiException("全局 API 参数尚未载入。")
        val key = selectedApiKey?.takeIf { it.isNotBlank() }
            ?: throw ApiException("请先为当前 API 配置填写 API Key。")
        val config = snapshot.globalApiSettings.applyTo(configFrom(snapshot.settings))
        client.validate(config, key)
        return config to key
    }

    fun setReasoningEffortQuick(effort: ReasoningEffort) {
        val current = _state.value.globalApiSettings
        if (!_state.value.globalApiSettingsReady || current.reasoning.reasoningEffort == effort) return
        saveGlobalApiSettings(current.copy(reasoning = current.reasoning.copy(reasoningEffort = effort))) { }
    }
    fun processedArticle(): String = ArticlePreprocessor.process(_state.value.article, _state.value.preprocessOptions)

    fun savePreprocessOptions(options: PreprocessOptions) {
        _state.value = _state.value.copy(preprocessOptions = options)
        viewModelScope.launch { preprocessSettings.save(options) }
    }

    fun saveHistoryOptions(options: HistorySaveOptions) {
        _state.value = _state.value.copy(historyOptions = options, settingsMessage = null)
        viewModelScope.launch {
            try { historySaveMutex.withLock {
                if (_state.value.historyOptions == options) historySettings.save(options)
            } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (_state.value.historyOptions == options) {
                    val persisted = try { historySettings.options.first() }
                        catch (_: Exception) { options }
                    _state.value = _state.value.copy(historyOptions = persisted,
                        settingsMessage = "阅读历史设置保存失败，请重试。")
                }
            }
        }
    }

    fun finalRequestPreview(): FinalRequestPreview? = _state.value.buildReadingPreview()

    fun setMarkdown(text: String) {
        val current = _state.value
        if (readingJob?.isActive == true || current.result == text) return
        cachedHtml = null
        markdownRevision = Any()
        _state.value = current.withEditedMarkdown(text)
    }

    fun setMarkdownViewMode(mode: MarkdownViewMode) {
        if (readingJob?.isActive == true) return
        _state.value = _state.value.copy(markdownViewMode = mode)
    }

    fun startReading(confirmedOverwrite: Boolean = false) {
        if (readingJob?.isActive == true) return
        val snapshot = _state.value
        if (!snapshot.globalApiSettingsReady) { readingError("全局 API 参数尚未载入。"); return }
        if (!confirmedOverwrite && MarkdownWorkspace.requiresOverwriteConfirmation(
                snapshot.result, snapshot.markdownSource)) return
        if (snapshot.article.isBlank()) { readingError("请先输入文章。"); return }
        val request = snapshot.buildReadingPreview() ?: run { readingError("请选择有效的阅读模式。"); return }
        val key = selectedApiKey?.takeIf { it.isNotBlank() }
            ?: run { readingError("请先为当前 API 配置填写 API Key。"); return }
        val config = try { snapshot.globalApiSettings.applyTo(configFrom(snapshot.settings)) }
        catch (error: Exception) { readingError(ApiErrorMapper.message(error)); return }
        try { client.validate(config, key) }
        catch (error: Exception) { readingError(ApiErrorMapper.message(error)); return }

        val mode = snapshot.modes.first { it.id == snapshot.selectedModeId }
        val apiName = snapshot.apiProfiles.firstOrNull { it.id == snapshot.selectedApiProfileId }?.name.orEmpty()
        val historyCapture = HistoryCapture.start(snapshot.article, mode, config.modelId,
            apiName, snapshot.historyOptions, request.userMessage)
        val origin = request.followupOrigin(historyCapture.requestId, snapshot.document)
        followupOrigin = null
        val generation = requestGeneration.next()
        accumulated = StringBuilder()
        accumulatedThinking = StringBuilder()
        cachedHtml = null
        cancelDocumentImport()
        markdownRevision = Any()
        _state.value = _state.value.withMarkdownGenerationStarted()
        readingJob = viewModelScope.launch {
            var lastUpdate = 0L
            try {
                client.complete(config, key, request.userMessage, onCallCreated = { call ->
                    if (requestGeneration.isCurrent(generation)) readingCall = call else call.cancel()
                }).collect { event ->
                    if (!requestGeneration.isCurrent(generation)) return@collect
                    when (event) {
                        ReadingEvent.Connected -> _state.value = _state.value.copy(status = ReadingStatus.WaitingResponse)
                        is ReadingEvent.Thinking -> {
                            accumulatedThinking.append(event.value)
                            _state.value = _state.value.copy(thinking = accumulatedThinking.toString(),
                                status = if (accumulated.isNotEmpty()) ReadingStatus.Streaming else ReadingStatus.Thinking)
                        }
                        is ReadingEvent.Text -> {
                            accumulated.append(event.value)
                            if (_state.value.status != ReadingStatus.Streaming) {
                                _state.value = _state.value.copy(status = ReadingStatus.Streaming)
                            }
                            val now = System.nanoTime()
                            if (now - lastUpdate >= 50_000_000L) {
                                _state.value = _state.value.withGeneratedMarkdown(
                                    accumulated.toString(), ReadingStatus.Streaming)
                                lastUpdate = now
                            }
                        }
                        is ReadingEvent.RetryWaiting -> _state.value = _state.value.copy(
                            status = ReadingStatus.WaitingForRetry,
                            retryMessage = "服务器繁忙，约 ${event.seconds} 秒后重试（第 ${event.attempt}/${event.maxRetries} 次）。")
                        is ReadingEvent.Retrying -> _state.value = _state.value.copy(
                            status = ReadingStatus.Retrying,
                            retryMessage = "正在重试（第 ${event.attempt}/${event.maxRetries} 次）…")
                        ReadingEvent.RetryExhausted -> _state.value = _state.value.copy(
                            status = ReadingStatus.RetryExhausted, retryMessage = null)
                        ReadingEvent.Finished -> {
                            val finishedReport = accumulated.toString()
                            _state.value = _state.value.withGeneratedMarkdown(
                                finishedReport, ReadingStatus.Completed)
                            followupOrigin = origin
                            historyCapture.onEvent(event, finishedReport)?.let { record ->
                                viewModelScope.launch(Dispatchers.IO) {
                                    try { historyRepository.insertOnce(record) }
                                    catch (cancelled: CancellationException) { throw cancelled }
                                    catch (_: Exception) {
                                        withContext(Dispatchers.Main) {
                                            if (requestGeneration.isCurrent(generation)) {
                                                _state.value = _state.value.withHistorySaveFailure()
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                if (requestGeneration.isCurrent(generation)) {
                    _state.value = _state.value.withGeneratedMarkdown(
                        accumulated.toString(), ReadingStatus.Cancelled)
                }
            } catch (error: Exception) {
                if (requestGeneration.isCurrent(generation)) {
                    val status = when {
                        accumulated.isNotEmpty() -> ReadingStatus.Interrupted
                        _state.value.status == ReadingStatus.RetryExhausted -> ReadingStatus.RetryExhausted
                        else -> ReadingStatus.Error
                    }
                    _state.value = _state.value.withGeneratedMarkdown(
                        accumulated.toString(), status).copy(readingError = ApiErrorMapper.message(error))
                }
            } finally {
                if (requestGeneration.isCurrent(generation)) {
                    readingCall = null
                    readingJob = null
                }
            }
        }
    }

    private fun readingError(message: String) {
        _state.value = _state.value.copy(status = ReadingStatus.Error,
            completedReport = false, readingError = message)
    }

    fun stopReading() {
        if (readingJob?.isActive != true) return
        requestGeneration.invalidate()
        readingCall?.cancel()
        readingJob?.cancel()
        readingCall = null
        readingJob = null
        _state.value = _state.value.withGeneratedMarkdown(
            accumulated.toString(), ReadingStatus.Cancelled).copy(readingError = null)
    }

    fun clearResult() {
        if (readingJob?.isActive == true) return
        requestGeneration.invalidate()
        accumulated = StringBuilder()
        accumulatedThinking = StringBuilder()
        cachedHtml = null
        followupOrigin = null
        markdownRevision = Any()
        _state.value = _state.value.withClearedMarkdown()
    }

    internal fun beginDocumentSelection(): Boolean {
        val current = _state.value
        if (current.documentImport.busy || current.readingActive || readingJob?.isActive == true) return false
        _state.value = current.copy(documentImport = DocumentImportState.Selecting(
            DocumentImportTarget(current.document, markdownRevision)))
        return true
    }

    internal fun failDocumentSelection() {
        if (_state.value.documentImport is DocumentImportState.Selecting) {
            updateDocumentImport(DocumentImportState.Failed(DocumentImportIssue.READ))
        }
    }

    internal fun completeDocumentSelection(uri: Uri?, read: suspend (Uri) -> DocumentCandidate = documentReader::readImport) {
        val selection = _state.value.documentImport
        if (selection === DocumentImportState.DiscardPickerResult) {
            updateDocumentImport(DocumentImportState.Idle)
            return
        }
        if (selection !is DocumentImportState.Selecting) return
        if (uri == null) {
            updateDocumentImport(DocumentImportState.Idle)
            return
        }
        val target = selection.target
        loadDocument(target) {
            when (val candidate = read(uri)) {
                is EpubImportSource -> DocumentImportState.EpubPending(EpubImportTransaction(target, candidate))
                is DocumentFile -> try {
                    nextDocumentStep(target, decodeDocument(candidate, null))
                } catch (failure: DocumentImportException) {
                    if (failure.issue != DocumentImportIssue.ENCODING) throw failure
                    DocumentImportState.ChoosingEncoding(target, candidate, null, failure.issue)
                }
            }
        }
    }

    internal fun beginDocumentReread(expected: ArticleDocument, read: suspend (Uri) -> DocumentFile = documentReader::read) {
        val source = expected.documentSource ?: return
        if (source.format == DocumentFormat.EPUB) return
        if (_state.value.documentImport.busy || !canCommitDocumentImport(expected)) return
        val target = DocumentImportTarget(expected, markdownRevision, reread = true)
        loadDocument(target) {
            val file = read(Uri.parse(source.uri))
            DocumentImportState.ChoosingEncoding(target, file, source.encoding)
        }
    }

    internal fun applyDocumentEncoding(choice: DocumentImportState.ChoosingEncoding, selection: TextEncoding?,
                                       previewEncoding: TextEncoding) {
        if (_state.value.documentImport !== choice) return
        val target = choice.target
        if (!canCommitDocumentImport(target)) {
            updateDocumentImport(DocumentImportState.Failed(DocumentImportIssue.CHANGED))
            return
        }
        if (target.reread && target.expected.documentSource?.encoding == selection) {
            updateDocumentImport(DocumentImportState.Idle)
            return
        }
        loadDocument(target) {
            try {
                val decoded = decodeDocument(choice.file, selection)
                if (decoded.source.encoding != previewEncoding) {
                    DocumentImportState.ChoosingEncoding(target, choice.file, decoded.source.encoding,
                        DocumentImportIssue.CHANGED)
                } else if (target.reread && target.expected.documentSource?.encoding == decoded.source.encoding) {
                    DocumentImportState.Idle
                } else {
                    nextDocumentStep(target, decoded)
                }
            } catch (failure: DocumentImportException) {
                if (failure.issue != DocumentImportIssue.ENCODING) throw failure
                DocumentImportState.ChoosingEncoding(target, choice.file, selection, failure.issue)
            }
        }
    }

    private suspend fun decodeDocument(file: DocumentFile, selection: TextEncoding?): PreparedDocument =
        withContext(Dispatchers.Default) {
            val decoded = DocumentDecoder.decode(file.bytes, selection) { ensureActive() }
            PreparedDocument(file.source.copy(encoding = decoded.encoding, edited = false), decoded.text)
        }

    private fun nextDocumentStep(target: DocumentImportTarget, prepared: PreparedDocument): DocumentImportState =
        if (prepared.text.length > DocumentCapacity.SUGGEST_SPLIT) {
            DocumentImportState.LongDocument(target, prepared)
        } else {
            DocumentImportState.Confirming(target, ArticleDocument.plain(prepared.text, prepared.source))
        }

    private fun loadDocument(target: DocumentImportTarget, prepare: suspend () -> DocumentImportState) {
        val loading = DocumentImportState.Loading()
        updateDocumentImport(loading)
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val next = prepare()
                if (_state.value.documentImport !== loading) return@launch
                if (!canCommitDocumentImport(target)) {
                    updateDocumentImport(DocumentImportState.Failed(DocumentImportIssue.CHANGED))
                } else if (next is DocumentImportState.Confirming) {
                    offerDocumentReplacement(target, next.replacement)
                } else {
                    updateDocumentImport(next)
                    if (next is DocumentImportState.EpubPending) epubImport.open(next.transaction.source)
                }
            } catch (cancelled: CancellationException) {
                if (_state.value.documentImport === loading) updateDocumentImport(DocumentImportState.Idle)
                throw cancelled
            } catch (failure: Exception) {
                if (_state.value.documentImport !== loading) return@launch
                val issue = when {
                    failure is DocumentImportException && !(target.reread &&
                        failure.issue in setOf(DocumentImportIssue.ACCESS, DocumentImportIssue.READ)) -> failure.issue
                    target.reread -> DocumentImportIssue.REREAD
                    failure is SecurityException -> DocumentImportIssue.ACCESS
                    else -> DocumentImportIssue.READ
                }
                updateDocumentImport(DocumentImportState.Failed(issue))
            } finally {
                if (documentImportJob === coroutineContext[Job]) documentImportJob = null
            }
        }
        documentImportJob = job
        job.start()
    }

    internal fun splitImportedDocument(pending: DocumentImportState.LongDocument) {
        if (_state.value.documentImport === pending && !pending.splitting) {
            updateDocumentImport(DocumentImportState.LongDocument(pending.target, pending.prepared, splitting = true))
        }
    }

    internal fun importLongDocumentDirectly(pending: DocumentImportState.LongDocument) {
        if (_state.value.documentImport !== pending || pending.splitting ||
            !DocumentCapacity.fitsEditor(pending.prepared.text.length.toLong())) return
        offerDocumentReplacement(pending.target, ArticleDocument.plain(pending.prepared.text, pending.prepared.source))
    }

    internal fun importSplitDocument(pending: DocumentImportState.LongDocument, split: ArticleSplitResult) {
        if (_state.value.documentImport !== pending || !pending.splitting || pending.validating) return
        val transaction = pending.epub
        if (transaction == null) {
            if (split.totalLength != pending.prepared.text.length || DocumentCapacity.oversizedPart(split) != null) return
            offerDocumentReplacement(pending.target, ArticleDocument.fromSplit(split, pending.prepared.source))
            return
        }
        val settings = checkNotNull(pending.settings)
        if (settings.preview !== split) return
        val validation = pending.splitStep(validating = true)
        updateDocumentImport(validation)
        runEpubOperation {
            val valid = withContext(Dispatchers.Default) {
                split.matchesImportedText(pending.prepared.text) { ensureActive() }
            }
            if (_state.value.documentImport !== validation) return@runEpubOperation
            if (!valid) {
                settings.preview = null
                settings.error = R.string.split_failed
                updateDocumentImport(pending.splitStep())
            } else {
                offerDocumentReplacement(pending.target, ArticleDocument.fromSplit(split, pending.prepared.source),
                    transaction, pending)
            }
        }
    }

    private fun offerDocumentReplacement(target: DocumentImportTarget, replacement: ArticleDocument,
                                         epub: EpubImportTransaction? = null,
                                         returnToSplit: DocumentImportState.LongDocument? = null) {
        val expected = target.expected
        val replacesArticle = expected.segmented || when {
            target.reread -> expected.documentSource?.edited == true
            epub != null -> expected.totalLength > 0 || expected.documentSource?.edited == true
            else -> expected.current.isNotEmpty()
        }
        val current = _state.value
        val replacesMarkdown = current.result.isNotEmpty() || current.thinking.isNotEmpty() || current.completedReport
        if (!canCommitDocumentImport(target)) {
            cancelDocumentImport()
            updateDocumentImport(DocumentImportState.Failed(DocumentImportIssue.CHANGED))
        } else if (epub != null && !epub.isCurrent()) {
            failEpubSession(epub)
        } else if (replacesArticle || epub != null && replacesMarkdown) {
            updateDocumentImport(DocumentImportState.Confirming(target, replacement, epub, returnToSplit, replacesMarkdown))
        } else {
            commitDocumentImport(target, replacement, epub)
        }
    }

    internal fun confirmDocumentImport(confirmation: DocumentImportState.Confirming) {
        if (_state.value.documentImport === confirmation) {
            commitDocumentImport(confirmation.target, confirmation.replacement, confirmation.epub)
        }
    }

    internal fun dismissDocumentReplacement(confirmation: DocumentImportState.Confirming) {
        if (_state.value.documentImport !== confirmation) return
        val transaction = confirmation.epub
        when {
            transaction == null -> cancelDocumentImport()
            confirmation.returnToSplit != null -> updateDocumentImport(confirmation.returnToSplit.splitStep())
            else -> returnToEpubSelection(transaction)
        }
    }

    internal fun dismissImportedSplit(pending: DocumentImportState.LongDocument) {
        if (_state.value.documentImport !== pending) return
        val transaction = pending.epub
        when {
            transaction == null -> cancelDocumentImport()
            pending.validating -> {
                updateDocumentImport(pending.splitStep())
                documentImportJob?.cancel()
            }
            else -> returnToEpubSelection(transaction)
        }
    }

    internal fun cancelDocumentImport() {
        val current = _state.value.documentImport
        val next = when (current) {
            DocumentImportState.Idle, DocumentImportState.DiscardPickerResult -> return
            // OpenDocument returns no request token. Consume its reply before opening another picker.
            is DocumentImportState.Selecting -> DocumentImportState.DiscardPickerResult
            else -> DocumentImportState.Idle
        }
        updateDocumentImport(next)
        documentImportJob?.cancel()
        documentImportJob = null
        val epub = when (current) {
            is DocumentImportState.EpubPending -> current.transaction
            is DocumentImportState.EpubExtracting -> current.transaction
            is DocumentImportState.LongDocument -> current.epub
            is DocumentImportState.Confirming -> current.epub
            else -> null
        }
        if (epub != null) {
            epubImport.cancel()
            if (epub.previous == null) epub.session?.let { epubImport.release(it) }
        }
    }

    internal fun beginEpubReselection(expected: ArticleDocument) {
        val source = expected.documentSource ?: return
        val committed = committedEpub ?: return
        if (_state.value.documentImport.busy || !canCommitDocumentImport(expected) ||
            !source.epubAvailable || source.epubVersion != committed.snapshot.version) return
        val transaction = EpubImportTransaction(DocumentImportTarget(expected, markdownRevision), committed.source, committed)
        returnToEpubSelection(transaction)
    }

    private fun returnToEpubSelection(transaction: EpubImportTransaction, issue: DocumentImportIssue? = null) {
        val session = checkNotNull(transaction.session)
        val snapshot = checkNotNull(transaction.snapshot ?: transaction.previous?.snapshot)
        if (!session.isCurrent(snapshot.version)) {
            failEpubSession(transaction)
            return
        }
        updateDocumentImport(DocumentImportState.EpubPending(transaction))
        epubImport.resume(transaction.source, session, snapshot.copy(importIssue = issue))
    }

    internal fun cancelEpubImport(pending: DocumentImportState.EpubPending): Boolean {
        if (_state.value.documentImport !== pending) return false
        cancelDocumentImport()
        return true
    }

    internal fun confirmEpubSelection(pending: DocumentImportState.EpubPending, selection: EpubUnitSelection): Boolean {
        if (_state.value.documentImport !== pending) return false
        val transaction = pending.transaction
        if (!canCommitDocumentImport(transaction.target)) {
            cancelDocumentImport()
            updateDocumentImport(DocumentImportState.Failed(DocumentImportIssue.CHANGED))
            return false
        }
        var result: ConfirmedEpubSelection? = null
        val accepted = epubImport.confirm(selection) {
            if (!transaction.canAccept(it)) false else {
                result = it
                true
            }
        }
        if (!accepted) {
            if (_state.value.documentImport === pending && epubImport.state.value == PendingEpubState.Idle) {
                failEpubSession(transaction)
            }
            return false
        }
        val confirmed = checkNotNull(result)
        if (!transaction.accept(confirmed)) {
            epubImport.release(confirmed)
            failEpubSession(transaction)
            return false
        }
        val operation = DocumentImportState.EpubExtracting(transaction)
        updateDocumentImport(operation)
        runEpubOperation {
            try {
                val extraction = confirmed.extract()
                val prepared = withContext(Dispatchers.Default) { transaction.prepared(confirmed, extraction) }
                if (_state.value.documentImport !== operation) return@runEpubOperation
                when {
                    !transaction.isCurrent() -> failEpubSession(transaction)
                    !canCommitDocumentImport(transaction.target) -> {
                        cancelDocumentImport()
                        updateDocumentImport(DocumentImportState.Failed(DocumentImportIssue.CHANGED))
                    }
                    DocumentCapacity.fitsEditor(prepared.text.length.toLong()) ->
                        offerDocumentReplacement(transaction.target, ArticleDocument.plain(prepared.text, prepared.source), transaction)
                    else -> updateDocumentImport(DocumentImportState.LongDocument(transaction.target, prepared,
                        splitting = true, epub = transaction, settings = SplitSettings(SplitMode.TARGET_LENGTH)))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (_state.value.documentImport !== operation) return@runEpubOperation
                val fatal = failure is EpubException && failure.code in setOf(EpubError.CLOSED, EpubError.STALE_SELECTION)
                if (fatal || !transaction.isCurrent()) failEpubSession(transaction)
                else returnToEpubSelection(transaction, (failure as? DocumentImportException)?.issue ?: DocumentImportIssue.EPUB_EXTRACT)
            } finally {
                confirmed.release()
            }
        }
        return true
    }

    internal fun cancelEpubExtraction(operation: DocumentImportState.EpubExtracting) {
        if (_state.value.documentImport !== operation || operation.cancelling) return
        val extracting = documentImportJob
        val waiting = DocumentImportState.EpubExtracting(operation.transaction, cancelling = true)
        updateDocumentImport(waiting)
        extracting?.cancel()
        runEpubOperation {
            extracting?.join()
            if (_state.value.documentImport === waiting) returnToEpubSelection(operation.transaction)
        }
    }

    private fun runEpubOperation(action: suspend () -> Unit) {
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try { action() }
            finally {
                if (documentImportJob === coroutineContext[Job]) documentImportJob = null
            }
        }
        documentImportJob = job
        job.start()
    }

    private fun failEpubSession(transaction: EpubImportTransaction) {
        cancelDocumentImport()
        val previous = transaction.previous
        if (previous != null && committedEpub === previous) {
            committedEpub = null
            epubImport.release(previous.session)
            val current = _state.value
            val source = current.document.documentSource
            if (source != null && source.epubVersion == previous.snapshot.version) {
                _state.value = current.copy(document = current.document.withDocumentSource(source.copy(epubAvailable = false)))
                return
            }
        }
        updateDocumentImport(DocumentImportState.Failed(DocumentImportIssue.EPUB_STALE))
    }

    private fun canCommitDocumentImport(expected: ArticleDocument): Boolean {
        val current = _state.value
        return current.document === expected && !current.readingActive && readingJob?.isActive != true
    }

    private fun canCommitDocumentImport(target: DocumentImportTarget) =
        canCommitDocumentImport(target.expected) && markdownRevision === target.markdownRevision

    private fun commitDocumentImport(target: DocumentImportTarget, replacement: ArticleDocument,
                                     epub: EpubImportTransaction? = null) {
        if (!canCommitDocumentImport(target)) {
            cancelDocumentImport()
            updateDocumentImport(DocumentImportState.Failed(DocumentImportIssue.CHANGED))
            return
        }
        if (epub != null && (!epub.isCurrent() || epub.previous != null && epub.previous !== committedEpub)) {
            failEpubSession(epub)
            return
        }
        replaceReadingWorkspace(replacement, epub?.committed())
        documentImportNoticeChannel.trySend(DocumentImportNotice(replacement.parts.size, epub != null, epub?.previous != null))
    }

    private fun updateDocumentImport(importState: DocumentImportState) {
        _state.value = _state.value.copy(documentImport = importState)
    }

    /** Replaces only the unsaved reading workspace after clipboard text has been validated. */
    fun importClipboardArticle(text: String, confirmed: ArticleDocument? = null): Boolean {
        val draft = _state.value.document
        if ((draft.segmented || confirmed != null) && draft !== confirmed) return false
        require(text.isNotBlank())
        cancelDocumentImport()
        replaceReadingWorkspace(ArticleDocument.plain(text))
        return true
    }

    private fun replaceReadingWorkspace(document: ArticleDocument, epub: CommittedEpubSource? = null) {
        val old = committedEpub
        committedEpub = epub
        markdownRevision = Any()
        requestGeneration.invalidate()
        readingCall?.cancel()
        readingJob?.cancel()
        readingCall = null
        readingJob = null
        accumulated = StringBuilder()
        accumulatedThinking = StringBuilder()
        cachedHtml = null
        pendingExport = null
        pendingHtmlExport = null
        followupOrigin = null
        val current = _state.value
        val picker = if (current.documentImport === DocumentImportState.DiscardPickerResult) {
            DocumentImportState.DiscardPickerResult
        } else {
            DocumentImportState.Idle
        }
        _state.value = current.withClearedMarkdown().copy(document = document, documentImport = picker)
        if (old != null && old.session !== epub?.session) epubImport.release(old.session)
    }

    fun prepareMarkdownExport(): Boolean {
        val report = _state.value.result
        if (report.isEmpty()) return false
        pendingExport = report
        _state.value = _state.value.copy(resultActionMessage = null)
        return true
    }

    fun completeMarkdownExport(uri: Uri?) {
        val report = pendingExport
        pendingExport = null
        if (uri == null) return
        if (report == null) {
            _state.value = _state.value.copy(resultActionMessage = "保存未完成，请重新选择文件。")
            return
        }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")?.use {
                        MarkdownExport.write(it, report)
                    } ?: throw IllegalStateException("无法打开目标文件")
                }
                _state.value = _state.value.copy(resultActionMessage = "Markdown 文件已保存。")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                _state.value = _state.value.copy(resultActionMessage = "保存失败，请重新选择位置。")
            }
        }
    }

    fun reportShareFailure() {
        _state.value = _state.value.copy(resultActionMessage = "无法打开分享面板。")
    }

    fun setHtmlFontSize(value: Int) {
        if (value !in 14..36) return
        _state.value = _state.value.copy(htmlFontSizePx = value)
        cachedHtml = null
        viewModelScope.launch {
            try { htmlSettings.saveFontSize(value) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                _state.value = _state.value.copy(resultActionMessage = "HTML 字体大小保存失败。")
            }
        }
    }

    suspend fun htmlForCurrentResult(fontSizePx: Int = _state.value.htmlFontSizePx,
                                     theme: HtmlDocumentTheme = HtmlDocumentTheme.AUTO): String? {
        val snapshot = _state.value
        if (!MarkdownWorkspace.canUseHtml(snapshot.result, readingJob?.isActive == true)) return null
        cachedHtml?.takeIf { it.markdown == snapshot.result && it.fontSizePx == fontSizePx &&
            it.theme == theme }?.let { return it.html }
        return withContext(Dispatchers.Default) {
            htmlConverter.convert(snapshot.result, fontSizePx, theme)
        }.also { cachedHtml = HtmlCacheEntry(snapshot.result, fontSizePx, theme, it) }
    }

    suspend fun prepareHtmlExport(): Boolean {
        return try {
            val html = htmlForCurrentResult() ?: return false
            pendingHtmlExport = html
            _state.value = _state.value.copy(resultActionMessage = null)
            true
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            _state.value = _state.value.copy(resultActionMessage = "HTML 生成失败。")
            false
        }
    }

    suspend fun browserHtmlUri(): Uri? {
        return try {
            val html = htmlForCurrentResult() ?: return null
            withContext(Dispatchers.IO) { HtmlBrowser.uri(context, html) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            _state.value = _state.value.copy(resultActionMessage = "无法准备浏览器文件，请使用 HTML 预览或保存 HTML。")
            null
        }
    }

    fun completeHtmlExport(uri: Uri?) {
        val html = pendingHtmlExport
        pendingHtmlExport = null
        if (uri == null) return
        if (html == null) {
            _state.value = _state.value.copy(resultActionMessage = "保存未完成，请重新选择文件。")
            return
        }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { HtmlExport.write(it, html) }
                        ?: throw IllegalStateException("无法打开目标文件")
                }
                _state.value = _state.value.copy(resultActionMessage = "HTML 文件已保存。")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                _state.value = _state.value.copy(resultActionMessage = "保存 HTML 失败，请重新选择位置。")
            }
        }
    }

    fun reportHtmlFailure(message: String) {
        _state.value = _state.value.copy(resultActionMessage = message)
    }

    fun saveSettings(profileId: String?, name: String, settings: ApiSettings,
                     newKey: String, deleteKey: Boolean, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            try {
                val config = configFrom(settings)
                if (profileId == null) apiProfilesRepository.add(name, config, newKey)
                else apiProfilesRepository.save(profileId, name, config, newKey, deleteKey)
                _state.value = _state.value.copy(settingsMessage = null)
                onResult(true)
                apiNoticeChannel.send("API 配置已保存")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                _state.value = _state.value.copy(settingsMessage = ApiErrorMapper.message(error))
                onResult(false)
            }
        }
    }

    fun saveGlobalApiSettings(settings: GlobalApiSettings, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            try {
                globalApiSettingsStore.save(settings)
                _state.value = _state.value.copy(globalApiSettings = settings,
                    globalApiSettingsMessage = null)
                onResult(true)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                _state.value = _state.value.copy(globalApiSettingsMessage =
                    "全局 API 参数保存失败，请检查参数或存储数据。")
                onResult(false)
            }
        }
    }

    fun testConnection(settings: ApiSettings, newKey: String, deleteKey: Boolean,
                       existingProfileId: String?,
                       onResult: (String, Boolean) -> Unit) {
        if (testJob?.isActive == true) return
        val key = if (newKey.isNotBlank()) newKey else if (deleteKey || existingProfileId == null) null
            else selectedApiKey
        if (key.isNullOrBlank()) {
            onResult("请先输入 API Key，再测试连接。", false)
            return
        }
        val config = try { _state.value.globalApiSettings.applyTo(configFrom(settings)) }
        catch (error: Exception) {
            onResult(ApiErrorMapper.message(error), false)
            return
        }
        _state.value = _state.value.copy(testingConnection = true)
        testJob = viewModelScope.launch {
            try {
                client.testConnection(config, key, onCallCreated = { testCall = it })
                onResult("连接成功：密钥、模型和响应格式可用。", true)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                onResult("测试失败：${ApiErrorMapper.message(error)}", false)
            } finally {
                testCall = null
                testJob = null
                _state.value = _state.value.copy(testingConnection = false)
            }
        }
    }

    suspend fun listModels(settings: ApiSettings, newKey: String, deleteKey: Boolean,
                           existingProfileId: String?): List<String> {
        val config = _state.value.globalApiSettings.applyTo(configFrom(settings))
        val key = when {
            newKey.isNotBlank() -> newKey
            deleteKey || existingProfileId == null -> null
            existingProfileId == _state.value.selectedApiProfileId -> selectedApiKey
            else -> apiProfilesRepository.loadKey(existingProfileId).value
        }
        return client.listModels(config, key)
    }

    fun selectApiProfile(id: String, notifySuccess: Boolean = false,
                         onComplete: (Boolean) -> Unit = {}) = viewModelScope.launch {
        try {
            apiProfilesRepository.select(id)
            applyApiCatalog(apiProfilesRepository.catalogs.first())
            _state.value = _state.value.copy(settingsMessage = null)
            if (notifySuccess) apiNoticeChannel.send("已切换 API 配置")
            onComplete(true)
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            _state.value = _state.value.copy(settingsMessage = "无法切换 API 配置。")
            onComplete(false)
        }
    }

    fun copyApiProfile(id: String, name: String) = viewModelScope.launch {
        try {
            apiProfilesRepository.copy(id, "$name 副本")
            _state.value = _state.value.copy(settingsMessage = null)
            apiNoticeChannel.send("API 配置已复制")
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { _state.value = _state.value.copy(settingsMessage = "无法复制 API 配置。") }
    }

    fun deleteApiProfile(id: String) = viewModelScope.launch {
        try {
            apiProfilesRepository.delete(id)
            _state.value = _state.value.copy(settingsMessage = null)
            apiNoticeChannel.send("API 配置已删除")
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { _state.value = _state.value.copy(settingsMessage = "无法删除 API 配置。") }
    }

    suspend fun saveMode(id: String?, name: String, prompt: String): String? = try {
        if (id == null) {
            val newId = java.util.UUID.randomUUID().toString()
            promptRepository.add(name, prompt, newId)
            newId
        } else {
            promptRepository.save(id, name, prompt)
            id
        }
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) {
        _state.value = _state.value.copy(storageError = "提示词保存失败，原内容已保留。")
        null
    }

    suspend fun deleteMode(id: String): Boolean = try {
        promptRepository.delete(id)
        true
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) {
        _state.value = _state.value.copy(storageError = "提示词删除失败。")
        false
    }

    suspend fun restoreDefault(id: String): Boolean = try {
        promptRepository.restoreDefault(id)
        true
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) {
        _state.value = _state.value.copy(storageError = "恢复默认提示词失败。")
        false
    }

    override fun onCleared() {
        cancelDocumentImport()
        epubImport.cancel()
        committedEpub?.let { epubImport.release(it.session) }
        committedEpub = null
        readingCall?.cancel()
        testCall?.cancel()
        super.onCleared()
    }
}
