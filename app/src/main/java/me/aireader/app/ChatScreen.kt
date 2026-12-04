package me.aireader.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.flow.drop

@Composable
fun ChatScreen(state: ChatUiState, model: ChatViewModel, reader: ReaderViewModel,
               readerState: ReaderState) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val listState = rememberLazyListState()
    var menuOpen by remember { mutableStateOf(false) }
    var switchingApiProfile by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<ChatSummary?>(null) }
    var deleting by remember { mutableStateOf<ChatSummary?>(null) }
    val current = state.current
    val workspace = state.workspace ?: return
    val readingActive = readerState.status in setOf(ReadingStatus.Loading, ReadingStatus.WaitingResponse,
        ReadingStatus.Thinking, ReadingStatus.WaitingForRetry, ReadingStatus.Retrying, ReadingStatus.Streaming)
    val rows = remember(current) { current?.let(ChatBranch::visible).orEmpty() }
    val currentSummary = current?.session?.let {
        ChatSummary(it.id, it.kind, it.title, it.lastActivityAt, it.pinned)
    }
    fun copyUserMessage(text: String) {
        clipboard.setText(AnnotatedString(text))
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(context.getString(R.string.chat_user_message_copied),
                duration = SnackbarDuration.Short)
        }
    }
    LaunchedEffect(state.drawerOpen) { if (state.drawerOpen) drawer.open() else drawer.close() }
    LaunchedEffect(drawer) {
        snapshotFlow { drawer.currentValue }.drop(1).collect {
            model.setDrawer(it == DrawerValue.Open)
        }
    }
    BackHandler { if (state.drawerOpen) model.setDrawer(false) else model.returnToReader() }

    ModalNavigationDrawer(drawerState = drawer, gesturesEnabled = true,
        drawerContent = {
            ModalDrawerSheet(Modifier.widthIn(max = 330.dp)) {
                Column(Modifier.fillMaxHeight().padding(16.dp)) {
                    UiText(if (workspace == ChatWorkspace.NORMAL) "普通聊天历史" else "上下文对话历史",
                        style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(8.dp))
                    if (workspace == ChatWorkspace.NORMAL) {
                        OutlinedButton(onClick = { model.setDrawer(false); model.openNormal() },
                            enabled = !state.generating, modifier = Modifier.fillMaxWidth()) {
                            UiText("新聊天")
                        }
                    }
                    val entries = state.summaries.filter {
                        if (workspace == ChatWorkspace.NORMAL) it.kind == ChatKind.NORMAL_CHAT
                        else it.kind != ChatKind.NORMAL_CHAT
                    }
                    if (entries.isEmpty()) UiText("还没有对话记录", modifier = Modifier.padding(top = 20.dp))
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(entries, key = { it.id }) { item ->
                            var rowMenu by remember { mutableStateOf(false) }
                            OutlinedCard(Modifier.fillMaxWidth()) {
                                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f).clickable(enabled = !state.generating) {
                                        model.setDrawer(false); model.openSaved(item.id)
                                    }.padding(6.dp)) {
                                        Text("${if (item.pinned) "★ " else ""}${item.title.ifBlank { "新对话" }}",
                                            style = MaterialTheme.typography.bodyLarge, maxLines = 2,
                                            overflow = TextOverflow.Ellipsis)
                                        if (workspace == ChatWorkspace.CONTEXT) UiText(
                                            if (item.kind == ChatKind.ARTICLE_CONTEXT) "基于本文" else "阅读追问",
                                            style = MaterialTheme.typography.labelSmall)
                                        Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                                            .format(Date(item.lastActivityAt)),
                                            style = MaterialTheme.typography.labelSmall)
                                        if (state.dirty && item.id == current?.session?.id)
                                            UiText("未保存更改", style = MaterialTheme.typography.labelSmall)
                                    }
                                    Box {
                                        TextButton(onClick = { rowMenu = true }) { UiText("···") }
                                        DropdownMenu(expanded = rowMenu, onDismissRequest = { rowMenu = false }) {
                                            DropdownMenuItem(text = { UiText(if (item.pinned) "取消置顶" else "置顶") },
                                                onClick = { rowMenu = false; model.pin(item.id, !item.pinned) })
                                            DropdownMenuItem(text = { UiText("重命名") },
                                                onClick = { rowMenu = false; renaming = item })
                                            DropdownMenuItem(text = { UiText("删除") }, enabled = !state.generating,
                                                onClick = { rowMenu = false; deleting = item })
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }) {
        Scaffold(modifier = Modifier.imePadding(),
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = { Surface(shadowElevation = 2.dp) {
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = model::returnToReader) { UiText("返回") }
                    TextButton(onClick = { model.setDrawer(true) }) { UiText("历史") }
                    UiText(if (workspace == ChatWorkspace.NORMAL) "AI 聊天" else "上下文对话",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Box {
                        TextButton(onClick = { menuOpen = true }) { UiText("···") }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(text = { UiText("新的对话") }, enabled = !state.generating,
                                onClick = { menuOpen = false; model.openNormal() })
                            DropdownMenuItem(text = { UiText("保存对话") },
                                enabled = state.dirty && !state.generating,
                                onClick = { menuOpen = false; model.save() })
                            if (currentSummary != null) {
                                DropdownMenuItem(text = { UiText("重命名") }, onClick = {
                                    menuOpen = false; renaming = currentSummary
                                })
                                DropdownMenuItem(text = { UiText(if (currentSummary.pinned) "取消置顶" else "置顶") },
                                    onClick = { menuOpen = false; model.pin(currentSummary.id, !currentSummary.pinned) })
                                DropdownMenuItem(text = { UiText("删除") }, enabled = !state.generating,
                                    onClick = { menuOpen = false; deleting = currentSummary })
                            }
                        }
                    }
                }
            } },
            bottomBar = { Surface(shadowElevation = 4.dp) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        val selectedProfile = readerState.apiProfiles.firstOrNull {
                            it.id == readerState.selectedApiProfileId
                        }
                        Column(Modifier.weight(1f)) {
                            Text(selectedProfile?.name ?: "未载入 API 配置", maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelMedium)
                            Text(readerState.settings.modelId.ifBlank { "未配置模型" }, maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelSmall)
                        }
                        ReasoningQuickControl(readerState, reader, enabled = !state.generating && !readingActive)
                    }
                    ChatApiProfileSwitcher(readerState,
                        enabled = !state.generating && !readingActive && !switchingApiProfile,
                        onSelect = { id ->
                            switchingApiProfile = true
                            reader.selectApiProfile(id, onComplete = { success ->
                                switchingApiProfile = false
                                if (!success) scope.launch {
                                    snackbarHostState.showSnackbar(context.uiString("无法切换 API 配置。"))
                                }
                            })
                        })
                    if (readingActive) UiText("请先结束当前阅读生成，再发送聊天问题。",
                        style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(value = state.draft, onValueChange = model::setDraft,
                        enabled = current != null && !state.generating,
                        placeholder = { UiText("输入问题") }, maxLines = 6,
                        modifier = Modifier.fillMaxWidth())
                    Button(onClick = { if (state.generating) model.stop() else model.send(reader) },
                        enabled = state.generating || current != null && state.draft.isNotBlank() &&
                            readerState.globalApiSettingsReady && !readingActive &&
                            !switchingApiProfile && state.autoSaveReady,
                        modifier = Modifier.fillMaxWidth()) {
                        UiText(if (state.generating) "停止生成" else "发送")
                    }
                }
            } }) { padding ->
            LazyColumn(Modifier.fillMaxSize().padding(padding), state = listState,
                contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    if (current == null) UiText("从历史侧边栏选择对话，或返回阅读页创建新对话。")
                    else {
                        val source = when (current.session.kind) {
                            ChatKind.NORMAL_CHAT -> "普通聊天"
                            ChatKind.ARTICLE_CONTEXT -> "文章上下文已加载"
                            ChatKind.READING_FOLLOWUP -> "阅读报告上下文已加载"
                        }
                        UiText(source, style = MaterialTheme.typography.labelMedium)
                        if (state.dirty) UiText("未保存更改", color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.labelSmall)
                        if (rows.isEmpty() && !state.generating) UiText("输入问题，开始对话。",
                            modifier = Modifier.padding(top = 24.dp))
                    }
                }
                items(rows, key = { it.first.id }) { (question, answer) ->
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ElevatedCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween) {
                                    UiText("你", style = MaterialTheme.typography.labelMedium)
                                    TextButton(onClick = { copyUserMessage(question.text) }) {
                                        UiText("复制")
                                    }
                                }
                                Text(question.text, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        OutlinedCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                UiText("AI · ${answer.modelId}", style = MaterialTheme.typography.labelMedium)
                                ChatThinking(answer.thinking, answer.id)
                                if (answer.markdown.isNotEmpty()) MarkdownMessage(answer.markdown)
                                if (answer.status != ChatAnswerStatus.SUCCESS) UiText(
                                    if (answer.status == ChatAnswerStatus.STOPPED) "已停止" else "生成失败")
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton(onClick = { clipboard.setText(AnnotatedString(answer.markdown)) }) {
                                        UiText("复制MD")
                                    }
                                    TextButton(onClick = { scope.launch {
                                        try { val uri = withContext(Dispatchers.IO) {
                                            HtmlBrowser.uri(context, MarkdownHtmlConverter().convert(answer.markdown))
                                        }; HtmlBrowser.open(context, uri) }
                                        catch (_: Exception) { model.reportBrowserFailure() }
                                    } }, enabled = answer.markdown.isNotBlank()) { UiText("浏览器打开") }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(onClick = { model.regenerate(reader, question.id) },
                                        enabled = !state.generating) { UiText("重新生成") }
                                    val versions = current?.answers?.filter { it.questionId == question.id }
                                        ?.sortedBy { it.version }.orEmpty()
                                    if (versions.size > 1) {
                                        val index = versions.indexOfFirst { it.id == answer.id }
                                        TextButton(onClick = { model.selectVersion(question.id, versions[index - 1].id) },
                                            enabled = !state.generating && index > 0) { UiText("〈") }
                                        UiText("${index + 1} / ${versions.size}")
                                        TextButton(onClick = { model.selectVersion(question.id, versions[index + 1].id) },
                                            enabled = !state.generating && index < versions.lastIndex) { UiText("〉") }
                                    }
                                }
                                if (state.regenerating && state.generationQuestionId == question.id) {
                                    ChatGeneration(state)
                                }
                                state.temporary?.takeIf { it.questionId == question.id &&
                                    it.originalAnswerId == answer.id }?.let { temp ->
                                    HorizontalDivider()
                                    UiText(if (temp.status == ChatAnswerStatus.STOPPED)
                                        "临时结果 · 已停止" else "临时结果 · 失败")
                                    ChatThinking(temp.thinking, "temporary_${temp.questionId}")
                                    if (temp.markdown.isNotEmpty()) MarkdownMessage(temp.markdown)
                                    temp.message?.let { UiText(it, color = MaterialTheme.colorScheme.error) }
                                    Row {
                                        TextButton(onClick = { clipboard.setText(AnnotatedString(temp.markdown)) },
                                            enabled = temp.markdown.isNotEmpty()) { UiText("复制MD") }
                                        TextButton(onClick = model::closeTemporary) { UiText("关闭") }
                                    }
                                }
                            }
                        }
                    }
                }
                if (state.generating && !state.regenerating) item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ElevatedCard {
                            Column(Modifier.padding(12.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween) {
                                    UiText("你", style = MaterialTheme.typography.labelMedium)
                                    TextButton(onClick = {
                                        copyUserMessage(state.generationQuestion.orEmpty())
                                    }) { UiText("复制") }
                                }
                                Text(state.generationQuestion.orEmpty(), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        OutlinedCard { Column(Modifier.padding(12.dp)) { ChatGeneration(state) } }
                    }
                }
                state.message?.let { message -> item { UiText(message, color = MaterialTheme.colorScheme.error) } }
            }
        }
    }

    renaming?.let { item ->
        var title by remember(item.id) { mutableStateOf(item.title) }
        AlertDialog(onDismissRequest = { renaming = null }, title = { UiText("重命名对话") },
            text = { OutlinedTextField(title, onValueChange = { title = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { model.rename(item.id, title); renaming = null },
                enabled = title.isNotBlank()) { UiText("保存") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { UiText("取消") } })
    }
    deleting?.let { item ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { UiText("删除对话？") },
            text = { UiText("会删除这条对话的全部回答版本和分支，无法恢复。") },
            confirmButton = { TextButton(onClick = { model.delete(item.id); deleting = null }) { UiText("删除") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { UiText("取消") } })
    }
    if (state.pendingSwitch) AlertDialog(onDismissRequest = { model.resolveSwitch("cancel") },
        title = { UiText("未保存的对话更改") },
        text = { UiText("当前对话有尚未保存的正式问答或分支更改。") },
        confirmButton = { TextButton(onClick = { model.resolveSwitch("save") }) { UiText("保存并离开") } },
        dismissButton = {
            Column {
                TextButton(onClick = { model.resolveSwitch("discard") }) { UiText("不保存离开") }
                TextButton(onClick = { model.resolveSwitch("cancel") }) { UiText("取消") }
            }
        })
}

@Composable
private fun ChatGeneration(state: ChatUiState) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        UiText(state.generationStatus, style = MaterialTheme.typography.labelMedium)
        if (state.thinking.isNotBlank()) {
            var expanded by remember { mutableStateOf(false) }
            TextButton(onClick = { expanded = !expanded }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    UiText(if (expanded) "收起思考" else "展开思考")
                    ExpandCollapseArrow(expanded)
                }
            }
            if (expanded) Text(state.thinking, style = MaterialTheme.typography.bodySmall)
        }
        if (state.generatedText.isNotEmpty()) MarkdownMessage(state.generatedText)
    }
}

@Composable
private fun ChatThinking(thinking: String?, versionId: String) {
    if (thinking.isNullOrBlank()) return
    var expanded by remember(versionId) { mutableStateOf(false) }
    Column {
        TextButton(onClick = { expanded = !expanded }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                UiText(if (expanded) "收起思考" else "展开思考")
                ExpandCollapseArrow(expanded)
            }
        }
        if (expanded) Text(thinking, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ChatApiProfileSwitcher(state: ReaderState, enabled: Boolean,
                                   onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val context = LocalContext.current
    LaunchedEffect(enabled) { if (!enabled) expanded = false }
    Box {
        TextButton(onClick = { expanded = true },
            enabled = enabled && state.apiProfiles.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                UiText("切换 API 配置")
                ExpandCollapseArrow(expanded)
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            state.apiProfiles.forEach { profile ->
                DropdownMenuItem(
                    text = { Text("${profile.name} · ${profile.config.modelId.ifBlank { context.uiString("未配置模型") }}") },
                    enabled = enabled,
                    onClick = {
                        expanded = false
                        onSelect(profile.id)
                    })
            }
        }
    }
}

@Composable
fun ReasoningQuickControl(state: ReaderState, model: ReaderViewModel, enabled: Boolean,
                          showChevron: Boolean = false) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, enabled = enabled && state.globalApiSettingsReady) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                UiText("思考：${state.globalApiSettings.reasoning.reasoningEffort.displayName}${if (showChevron) "" else " ▾"}",
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (showChevron) ExpandCollapseArrow(open)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            ReasoningEffort.entries.forEach { effort ->
                DropdownMenuItem(text = { UiText(effort.displayName) }, onClick = {
                    model.setReasoningEffortQuick(effort); open = false
                })
            }
        }
    }
}
