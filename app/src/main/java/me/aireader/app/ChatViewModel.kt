package me.aireader.app

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import java.util.UUID

private val Context.chatSettings by preferencesDataStore("ai_chat_settings")
private val autoSaveKey = booleanPreferencesKey("auto_save_chat")

enum class ChatWorkspace { NORMAL, CONTEXT }
data class TemporaryAnswer(val questionId: String, val originalAnswerId: String,
    val markdown: String, val status: ChatAnswerStatus, val message: String?, val thinking: String)
data class ChatUiState(
    val workspace: ChatWorkspace? = null,
    val current: ChatConversation? = null,
    val summaries: List<ChatSummary> = emptyList(),
    val draft: String = "",
    val drawerOpen: Boolean = false,
    val generating: Boolean = false,
    val generationQuestion: String? = null,
    val generationQuestionId: String? = null,
    val regenerating: Boolean = false,
    val generatedText: String = "",
    val thinking: String = "",
    val generationStatus: String = "",
    val temporary: TemporaryAnswer? = null,
    val dirty: Boolean = false,
    val autoSave: Boolean = true,
    val autoSaveReady: Boolean = false,
    val pendingSwitch: Boolean = false,
    val navigationCancelCount: Int = 0,
    val message: String? = null
)

private sealed interface ChatTarget {
    data object Normal : ChatTarget
    data class Article(val workId: String, val article: String) : ChatTarget
    data class Followup(val origin: ReadingFollowupOrigin, val markdown: String) : ChatTarget
    data class Saved(val id: String) : ChatTarget
    data object ContextHistory : ChatTarget
    data object Return : ChatTarget
}

private data class RunningChat(val token: String, val sessionId: String,
    val question: ChatQuestionEntity, val originalAnswerId: String?,
    val regenerate: Boolean, val modelId: String,
    val text: StringBuilder = StringBuilder(), val thinking: StringBuilder = StringBuilder())

class ChatViewModel(application: Application) : AndroidViewModel(application) {
    private val dao = ChatDatabase.get(application).chatDao()
    private val client = OpenAiCompatibleClient()
    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state
    private val drafts = mutableMapOf<String, String>()
    private val memory = mutableMapOf<String, ChatConversation>()
    private var persistedIds = emptySet<String>()
    private var pending: ChatTarget? = null
    private val persistenceMutex = Mutex()
    private val navigationMutex = Mutex()
    @Volatile private var generation: RunningChat? = null
    private var generationJob: Job? = null
    @Volatile private var call: Call? = null

    init {
        viewModelScope.launch {
            try { dao.summaries().collectLatest { rows ->
                persistedIds = rows.map { it.id }.toSet()
                refreshSummaries(rows)
            } } catch (_: Exception) { report("无法读取 AI 对话记录。") }
        }
        viewModelScope.launch {
            try { application.chatSettings.data.map { it[autoSaveKey] ?: true }.collectLatest {
                _state.value = _state.value.copy(autoSave = it, autoSaveReady = true)
            } } catch (_: Exception) { report("无法读取 AI 对话自动保存设置。") }
        }
    }

    private fun refreshSummaries(stored: List<ChatSummary>? = null) {
        val base = stored ?: _state.value.summaries.filter { it.id in persistedIds }
        val overlay = memory.values.filter { it.questions.isNotEmpty() || it.session.id in persistedIds ||
            drafts[it.session.id].orEmpty().isNotEmpty() || it.session.pinned || it.session.title.isNotBlank() }
            .associate { item -> item.session.id to ChatSummary(item.session.id, item.session.kind,
                item.session.title.ifBlank { "新对话" }, item.session.lastActivityAt, item.session.pinned) }
        _state.value = _state.value.copy(summaries = (base.filterNot { it.id in overlay } + overlay.values)
            .sortedWith(compareByDescending<ChatSummary> { it.pinned }
                .thenByDescending { it.lastActivityAt }.thenByDescending { it.id }))
    }

    fun setAutoSave(value: Boolean) = viewModelScope.launch {
        try { getApplication<Application>().chatSettings.edit { it[autoSaveKey] = value } }
        catch (_: Exception) { report("自动保存设置失败。") }
    }

    fun setDraft(value: String) {
        val id = _state.value.current?.session?.id ?: return
        drafts[id] = value
        _state.value = _state.value.copy(draft = value)
        refreshSummaries()
    }

    fun setDrawer(open: Boolean) { _state.value = _state.value.copy(drawerOpen = open) }
    fun dismissMessage() { _state.value = _state.value.copy(message = null) }
    fun reportBrowserFailure() { report("无法在浏览器中打开这条回答。") }
    private fun report(text: String) { _state.value = _state.value.copy(message = text) }

    fun openNormal() = request(ChatTarget.Normal)
    fun openArticle(workId: String, article: String) {
        if (article.isBlank()) return
        request(ChatTarget.Article(workId, article))
    }
    fun openFollowup(origin: ReadingFollowupOrigin, markdown: String) {
        if (markdown.isBlank()) return
        request(ChatTarget.Followup(origin, markdown))
    }
    fun openContextHistory() = request(ChatTarget.ContextHistory)
    fun openSaved(id: String) = request(ChatTarget.Saved(id))
    fun returnToReader() {
        if (_state.value.generating) stop()
        request(ChatTarget.Return)
    }

    private fun request(target: ChatTarget) {
        if (_state.value.generating) return
        if (target is ChatTarget.Saved && target.id == _state.value.current?.session?.id) {
            setDrawer(false)
            return
        }
        if (_state.value.dirty &&
            (target !is ChatTarget.Saved || target.id != _state.value.current?.session?.id)) {
            pending = target
            _state.value = _state.value.copy(pendingSwitch = true)
            return
        }
        viewModelScope.launch { navigationMutex.withLock { perform(target) } }
    }

    fun resolveSwitch(choice: String) {
        val target = pending ?: return
        if (choice == "cancel") {
            pending = null
            _state.value = _state.value.copy(pendingSwitch = false,
                navigationCancelCount = _state.value.navigationCancelCount + 1)
            return
        }
        viewModelScope.launch {
            try {
                if (choice == "save" && _state.value.dirty && !saveCurrent()) return@launch
                if (choice == "discard") {
                    persistenceMutex.withLock {
                        val current = _state.value.current
                        if (current != null) {
                            if (current.session.id in persistedIds) {
                                val stored = dao.load(current.session.id) ?: error("missing")
                                memory[stored.session.id] = stored
                            } else { memory.remove(current.session.id); drafts.remove(current.session.id) }
                        }
                        _state.value = _state.value.copy(dirty = false)
                    }
                }
                pending = null
                _state.value = _state.value.copy(pendingSwitch = false)
                navigationMutex.withLock { perform(target) }
            } catch (_: Exception) {
                report("无法读取上次保存的对话，仍停留在当前会话。")
            }
        }
    }

    private suspend fun perform(target: ChatTarget) {
        try {
            when (target) {
                ChatTarget.Return -> _state.value = _state.value.copy(workspace = null, drawerOpen = false)
                ChatTarget.ContextHistory -> show(null, ChatWorkspace.CONTEXT, true)
                ChatTarget.Normal -> show(newSession(ChatKind.NORMAL_CHAT), ChatWorkspace.NORMAL, false)
                is ChatTarget.Article -> {
                    val found = findMatching(ChatKind.ARTICLE_CONTEXT, target.workId,
                        target.article, null, null, null)
                    show(found ?: newSession(ChatKind.ARTICLE_CONTEXT,
                        target.workId, target.article, null, null, null,
                        explicitHeading(target.article)), ChatWorkspace.CONTEXT, false)
                }
                is ChatTarget.Followup -> {
                    val source = target.origin
                    val found = findMatching(ChatKind.READING_FOLLOWUP, source.workItemId,
                        target.markdown, source.sourceId, source.prompt, source.articleSent)
                    show(found ?: newSession(ChatKind.READING_FOLLOWUP, source.workItemId,
                        source.articleSent, source.prompt, target.markdown, source.sourceId,
                        explicitHeading(target.markdown)),
                        ChatWorkspace.CONTEXT, false)
                }
                is ChatTarget.Saved -> {
                    val conversation = memory[target.id] ?: dao.load(target.id)
                    if (conversation == null) { report("会话已不存在。"); return }
                    show(conversation, if (conversation.session.kind == ChatKind.NORMAL_CHAT)
                        ChatWorkspace.NORMAL else ChatWorkspace.CONTEXT, false)
                }
            }
        } catch (_: Exception) { report("无法打开会话，请重试。") }
    }

    private suspend fun findMatching(kind: ChatKind, workId: String, content: String,
                                     sourceId: String?, prompt: String?, article: String?): ChatConversation? {
        val hash = ChatBranch.hash(content)
        fun matches(item: ChatConversation): Boolean = item.session.kind == kind &&
            item.session.workItemId == workId && item.session.contentHash == hash &&
            item.session.sourceId == sourceId && item.session.promptSnapshot == prompt &&
            item.session.articleSnapshot == (article ?: content) &&
            (kind != ChatKind.READING_FOLLOWUP || item.session.markdownSnapshot == content)
        val inMemory = memory.values.filter(::matches)
        val persisted = dao.matching(kind, workId, hash).mapNotNull { row ->
            (memory[row.id] ?: dao.load(row.id))?.takeIf(::matches)
        }
        return (inMemory + persisted).distinctBy { it.session.id }
            .maxWithOrNull(compareBy<ChatConversation> { it.session.lastOpenedAt }.thenBy { it.session.id })
    }

    private fun newSession(kind: ChatKind, workId: String? = null,
                           article: String? = null, prompt: String? = null,
                           markdown: String? = null, sourceId: String? = null,
                           title: String = ""): ChatConversation {
        val now = System.currentTimeMillis()
        return ChatConversation(ChatSessionEntity(UUID.randomUUID().toString(), kind, title,
            article, prompt, markdown, workId, sourceId,
            when (kind) {
                ChatKind.NORMAL_CHAT -> null
                ChatKind.ARTICLE_CONTEXT -> article?.let(ChatBranch::hash)
                ChatKind.READING_FOLLOWUP -> markdown?.let(ChatBranch::hash)
            }, now, now))
    }

    private fun explicitHeading(text: String): String = text.lineSequence()
        .map { it.trim() }.firstOrNull { it.isNotEmpty() }
        ?.let { Regex("^#{1,6}\\s+(.+)").matchEntire(it)?.groupValues?.get(1)?.take(60) }
        .orEmpty()

    private suspend fun show(conversation: ChatConversation?, workspace: ChatWorkspace, drawer: Boolean) {
        val id = conversation?.session?.id
        val opened = conversation?.let {
            it.copy(session = it.session.copy(lastOpenedAt = System.currentTimeMillis()))
        }
        if (opened != null) {
            val sessionId = opened.session.id
            if (sessionId in persistedIds || dao.session(sessionId) != null) {
                persistedIds = persistedIds + sessionId
                dao.touchOpened(sessionId, opened.session.lastOpenedAt)
            }
            memory[sessionId] = opened
        }
        _state.value = _state.value.copy(workspace = workspace, current = opened,
            draft = id?.let { drafts[it] }.orEmpty(), drawerOpen = drawer,
            dirty = false, temporary = null, message = null)
        refreshSummaries()
    }

    fun save() { viewModelScope.launch { saveCurrent() } }
    private suspend fun saveCurrent(): Boolean = persistenceMutex.withLock {
        val snapshot = _state.value.current ?: return@withLock false
        if (!_state.value.dirty || snapshot.questions.isEmpty()) return@withLock false
        try {
            dao.save(snapshot)
            persistedIds = persistedIds + snapshot.session.id
            if (_state.value.current == snapshot) _state.value = _state.value.copy(dirty = false)
            true
        } catch (_: Exception) { report("保存对话失败，内容仍保留在内存中。"); false }
    }

    fun send(reader: ReaderViewModel) {
        val conversation = _state.value.current ?: return
        val text = _state.value.draft
        if (text.isBlank() || _state.value.generating) return
        if (!_state.value.autoSaveReady) { report("正在读取对话保存设置，请稍后重试。"); return }
        val prior = ChatBranch.visible(conversation)
        val parent = prior.lastOrNull()?.second?.id
        val question = ChatQuestionEntity(UUID.randomUUID().toString(), conversation.session.id,
            parent, text, conversation.session.sourceId, null, System.currentTimeMillis())
        begin(reader, conversation, question, null, false, prior)
        if (_state.value.generating) setDraft("")
    }

    fun regenerate(reader: ReaderViewModel, questionId: String) {
        val conversation = _state.value.current ?: return
        if (_state.value.generating) return
        if (!_state.value.autoSaveReady) { report("正在读取对话保存设置，请稍后重试。"); return }
        val question = conversation.questions.firstOrNull { it.id == questionId } ?: return
        val selected = ChatBranch.selected(question, conversation) ?: return
        begin(reader, conversation, question, selected.id, true,
            ChatBranch.ancestors(conversation, question))
    }

    private fun begin(reader: ReaderViewModel, conversation: ChatConversation,
                      question: ChatQuestionEntity, originalAnswerId: String?, regenerate: Boolean,
                      prior: List<Pair<ChatQuestionEntity, ChatAnswerEntity>>) {
        val (config, key) = try { reader.chatRequestSnapshot() }
        catch (error: Exception) { report(ApiErrorMapper.message(error)); return }
        val messages = ChatBranch.request(conversation, prior, question.text)
        val running = RunningChat(UUID.randomUUID().toString(), conversation.session.id,
            question, originalAnswerId, regenerate, config.modelId)
        generation = running
        _state.value = _state.value.copy(generating = true, generationQuestion = question.text,
            generationQuestionId = question.id, regenerating = regenerate,
            generatedText = "", thinking = "", generationStatus = "连接中", temporary = null, message = null)
        generationJob = viewModelScope.launch {
            var finished = false
            try {
                client.completeMessages(config, key, messages, onCallCreated = { created ->
                    if (generation?.token == running.token) call = created else created.cancel()
                }).collect { event ->
                    if (generation?.token != running.token) return@collect
                    when (event) {
                        ReadingEvent.Connected -> updateGeneration(status = "等待响应")
                        is ReadingEvent.Thinking -> {
                            running.thinking.append(event.value)
                            updateGeneration(thinking = running.thinking.toString(), status = "思考中")
                        }
                        is ReadingEvent.Text -> {
                            running.text.append(event.value)
                            updateGeneration(text = running.text.toString(), status = "生成中")
                        }
                        is ReadingEvent.RetryWaiting -> updateGeneration(status = "等待重试 · ${event.seconds} 秒")
                        is ReadingEvent.Retrying -> updateGeneration(status = "重试中")
                        ReadingEvent.RetryExhausted -> updateGeneration(status = "重试次数已用尽")
                        ReadingEvent.Finished -> finished = true
                    }
                }
                if (!finished) throw ApiException("响应在完成前中断。")
                if (generation?.token == running.token) finish(running, ChatAnswerStatus.SUCCESS, null)
            } catch (cancelled: CancellationException) {
                if (generation?.token == running.token) finish(running, ChatAnswerStatus.STOPPED, null)
            } catch (error: Exception) {
                if (generation?.token == running.token)
                    finish(running, ChatAnswerStatus.FAILED, ApiErrorMapper.message(error))
            } finally {
                if (generation?.token == running.token) { generation = null; call = null; generationJob = null }
            }
        }
    }

    private fun updateGeneration(text: String = _state.value.generatedText,
                                 thinking: String = _state.value.thinking,
                                 status: String = _state.value.generationStatus) {
        _state.value = _state.value.copy(generatedText = text, thinking = thinking, generationStatus = status)
    }

    fun stop() {
        val running = generation ?: return
        generation = null
        call?.cancel(); call = null
        generationJob?.cancel(); generationJob = null
        finish(running, ChatAnswerStatus.STOPPED, null)
    }

    private fun finish(running: RunningChat, status: ChatAnswerStatus, error: String?) {
        if (_state.value.current?.session?.id != running.sessionId) return
        val old = _state.value.current ?: return
        val now = System.currentTimeMillis()
        if (running.regenerate && status != ChatAnswerStatus.SUCCESS) {
            _state.value = _state.value.copy(temporary = TemporaryAnswer(running.question.id,
                running.originalAnswerId.orEmpty(), running.text.toString(), status, error,
                running.thinking.toString()),
                generating = false, generationQuestion = null, generationQuestionId = null,
                generatedText = "", thinking = "", message = error)
            return
        }
        val version = if (running.regenerate) old.answers.count { it.questionId == running.question.id } + 1 else 1
        val answer = ChatAnswerEntity(UUID.randomUUID().toString(), running.question.id,
            running.text.toString(), status, running.modelId, now, version,
            running.thinking.toString().takeIf { it.isNotBlank() })
        val questions = if (running.regenerate) old.questions.map {
            if (it.id == running.question.id) it.copy(selectedAnswerId = answer.id) else it
        } else old.questions + running.question.copy(selectedAnswerId = answer.id)
        val updated = old.copy(session = old.session.copy(
            title = old.session.title.ifBlank { running.question.text.take(60) },
            lastActivityAt = now), questions = questions, answers = old.answers + answer)
        memory[updated.session.id] = updated
        _state.value = _state.value.copy(current = updated, generating = false,
            generationQuestion = null, generationQuestionId = null, generatedText = "",
            thinking = "", dirty = true, temporary = null, message = error)
        refreshSummaries()
        if (_state.value.autoSave) viewModelScope.launch { saveCurrent() }
    }

    fun selectVersion(questionId: String, answerId: String) {
        val current = _state.value.current ?: return
        if (_state.value.generating || current.answers.none { it.id == answerId && it.questionId == questionId }) return
        val old = current.questions.firstOrNull { it.id == questionId } ?: return
        if (old.selectedAnswerId == answerId) return
        val updated = current.copy(questions = current.questions.map {
            if (it.id == questionId) it.copy(selectedAnswerId = answerId) else it
        })
        memory[updated.session.id] = updated
        _state.value = _state.value.copy(current = updated, dirty = true)
        if (_state.value.autoSave) viewModelScope.launch { saveCurrent() }
    }

    fun closeTemporary() { _state.value = _state.value.copy(temporary = null) }

    fun rename(id: String, title: String) = viewModelScope.launch {
        val cleaned = title.trim()
        if (cleaned.isEmpty()) { report("标题不能为空。"); return@launch }
        try {
            persistenceMutex.withLock {
                if (id in persistedIds && dao.rename(id, cleaned) == 0) error("missing")
                val current = memory[id] ?: dao.load(id) ?: return@withLock
                val updated = current.copy(session = current.session.copy(title = cleaned))
                memory[id] = updated
                if (_state.value.current?.session?.id == id) _state.value = _state.value.copy(current = updated)
                refreshSummaries()
            }
        } catch (_: Exception) { report("重命名失败，原标题已保留。") }
    }

    fun pin(id: String, pinned: Boolean) = viewModelScope.launch {
        try {
            persistenceMutex.withLock {
                if (id in persistedIds && dao.pin(id, pinned) == 0) error("missing")
                val current = memory[id] ?: dao.load(id) ?: return@withLock
                val updated = current.copy(session = current.session.copy(pinned = pinned))
                memory[id] = updated
                if (_state.value.current?.session?.id == id) _state.value = _state.value.copy(current = updated)
                refreshSummaries()
            }
        } catch (_: Exception) { report("置顶设置失败。") }
    }

    fun delete(id: String) = viewModelScope.launch {
        if (_state.value.generating) return@launch
        try {
            persistenceMutex.withLock {
                if (id in persistedIds && dao.delete(id) == 0) error("missing")
                persistedIds = persistedIds - id
                memory.remove(id); drafts.remove(id)
                if (_state.value.current?.session?.id == id) _state.value = _state.value.copy(
                    current = null, draft = "", dirty = false, temporary = null)
                refreshSummaries()
            }
        } catch (_: Exception) { report("删除对话失败。") }
    }

    fun clearAll() = viewModelScope.launch {
        if (_state.value.generating) return@launch
        try {
            navigationMutex.withLock {
                persistenceMutex.withLock {
                    dao.clearAll()
                    memory.clear(); drafts.clear(); persistedIds = emptySet(); pending = null
                    _state.value = _state.value.copy(current = null, draft = "", dirty = false,
                        temporary = null, pendingSwitch = false, summaries = emptyList(), message = "AI 对话记录已清空。")
                }
            }
        } catch (_: Exception) { report("清空 AI 对话记录失败，原数据已保留。") }
    }

    override fun onCleared() { call?.cancel(); super.onCleared() }
}
