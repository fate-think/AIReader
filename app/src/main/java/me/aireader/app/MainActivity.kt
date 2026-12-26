package me.aireader.app

import android.content.Intent
import android.content.ClipboardManager
import android.content.ContextWrapper
import android.Manifest
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.content.res.Configuration
import android.view.RoundedCorner
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    var foreground by mutableStateOf(false)
        private set
    var windowFocused by mutableStateOf(false)
        private set
    var pendingQuickRead by mutableStateOf<Long?>(null)
        private set
    private var nextQuickReadId = 0L

    private fun acceptQuickReadIntent(incoming: Intent?) {
        if (incoming?.action == QuickReadNotification.ACTION_IMPORT &&
            QuickReadNotification.isAuthorizedImport(this, incoming)) {
            pendingQuickRead = ++nextQuickReadId
            incoming.action = QuickReadNotification.ACTION_OPEN
        }
    }

    fun finishQuickRead(id: Long) {
        if (pendingQuickRead == id) pendingQuickRead = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        nextQuickReadId = savedInstanceState?.getLong("quick_read_sequence") ?: 0L
        if (savedInstanceState?.getBoolean("quick_read_pending") == true)
            pendingQuickRead = ++nextQuickReadId
        acceptQuickReadIntent(intent)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.auto(
            android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT))
        setContent {
            val model: ReaderViewModel = viewModel()
            val state by model.state.collectAsStateWithLifecycle()
            val fontRepository = remember { FontRepository(applicationContext) }
            val fontSnapshot by fontRepository.snapshots.collectAsStateWithLifecycle(initialValue = FontSnapshot())
            val activeFont = fontSnapshot.fonts.firstOrNull { it.id == fontSnapshot.activeId }
            val resolvedFont by produceState<Pair<String?, android.graphics.Typeface?>>(null to null,
                activeFont?.id) {
                value = null to null
                val face = activeFont?.let { withContext(Dispatchers.IO) { fontRepository.load(it) } }
                value = activeFont?.id to face
                if (activeFont != null && face == null) fontRepository.activate(null)
            }
            val activeTypeface = resolvedFont.second.takeIf { resolvedFont.first == activeFont?.id }
            val appTypography = remember(activeTypeface) { typographyForFont(activeTypeface) }
            val systemConfiguration = LocalConfiguration.current
            val activeLanguage = state.languageMode ?: LanguageMode.systemFallback(
                systemConfiguration.locales[0])
            val localizedContext = remember(activeLanguage, systemConfiguration) {
                val languageResources = createConfigurationContext(Configuration(systemConfiguration).apply {
                    setLocale(activeLanguage.locale)
                }).resources
                // Keep the Activity in the ContextWrapper chain so Activity Result launchers
                // can resolve their owner while UI resources use the selected language.
                object : ContextWrapper(this@MainActivity) {
                    override fun getResources() = languageResources
                    override fun getAssets() = languageResources.assets
                }
            }
            val useDark = state.themeMode.usesDark(isSystemInDarkTheme())
            LaunchedEffect(useDark) {
                val style = if (useDark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                else SystemBarStyle.light(android.graphics.Color.TRANSPARENT,
                    android.graphics.Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            CompositionLocalProvider(LocalContext provides localizedContext,
                LocalConfiguration provides localizedContext.resources.configuration) {
                MaterialTheme(colorScheme = if (useDark) darkColorScheme() else lightColorScheme(),
                    typography = appTypography) {
                    App(state, model, useDark, fontRepository, fontSnapshot,
                        this@MainActivity,
                        activeFont?.takeIf { activeTypeface != null })
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == QuickReadNotification.ACTION_OPEN) pendingQuickRead = null
        else acceptQuickReadIntent(intent)
    }

    override fun onResume() { super.onResume(); foreground = true }
    override fun onPause() { foreground = false; super.onPause() }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        windowFocused = hasFocus
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong("quick_read_sequence", nextQuickReadId)
        outState.putBoolean("quick_read_pending", pendingQuickRead != null)
        super.onSaveInstanceState(outState)
    }
}

private class PromptNotice(val text: String)

private class CapsuleNotice(override val message: String) : SnackbarVisuals {
    override val actionLabel: String? = null
    override val withDismissAction = false
    override val duration = SnackbarDuration.Indefinite
}

private suspend fun SnackbarHostState.showCapsule(message: String) {
    withFrameNanos { }
    withTimeoutOrNull(2500L) { showSnackbar(CapsuleNotice(message)) }
}

@Composable
private fun App(state: ReaderState, model: ReaderViewModel, useDark: Boolean,
                fontRepository: FontRepository, fontSnapshot: FontSnapshot, activity: MainActivity,
                activeFont: ImportedFont?) {
    val snackbarHostState = remember { SnackbarHostState() }
    val promptActionScope = rememberCoroutineScope()
    var capsuleJob by remember { mutableStateOf<Job?>(null) }
    fun showCapsuleNotice(message: String) {
        capsuleJob?.cancel()
        capsuleJob = promptActionScope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showCapsule(message)
        }
    }
    val uiContext = LocalContext.current
    val quickReadSettings = remember { QuickReadSettings(activity.applicationContext) }
    val quickReadPreference by produceState<QuickReadPreference?>(null, quickReadSettings) {
        quickReadSettings.preferences.collect { value = it }
    }
    var quickReadAllowed by remember { mutableStateOf(false) }
    var quickGuideBusy by remember { mutableStateOf(false) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()) { granted ->
        quickReadAllowed = granted && QuickReadNotification.postIfAllowed(activity)
    }
    fun enableQuickRead() {
        if (quickGuideBusy) return
        quickGuideBusy = true
        promptActionScope.launch {
            try {
                quickReadSettings.setEnabled(true)
                QuickReadNotification.createChannel(activity)
                quickReadAllowed = QuickReadNotification.allowed(activity)
                if (quickReadAllowed) QuickReadNotification.postIfAllowed(activity)
                else if (Build.VERSION.SDK_INT >= 33 &&
                    activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED)
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } catch (_: Exception) {
                quickReadAllowed = false
            } finally { quickGuideBusy = false }
        }
    }
    LaunchedEffect(activity.foreground, quickReadPreference) {
        if (activity.foreground) {
            val wasAllowed = quickReadAllowed
            quickReadAllowed = QuickReadNotification.allowed(activity)
            if (quickReadPreference?.enabled == true && quickReadAllowed && !wasAllowed)
                QuickReadNotification.postIfAllowed(activity)
        }
    }
    LaunchedEffect(quickReadPreference?.enabled) {
        if (quickReadPreference?.enabled == true && activity.foreground) {
            quickReadAllowed = QuickReadNotification.postIfAllowed(activity)
        }
    }
    LaunchedEffect(model, uiContext) {
        model.apiNotices.collect { message ->
            withTimeoutOrNull(2500L) {
                snackbarHostState.showSnackbar(uiContext.uiString(message), duration = SnackbarDuration.Indefinite)
            }
        }
    }
    val historyModel: ReadingHistoryViewModel = viewModel()
    val historyState by historyModel.state.collectAsStateWithLifecycle()
    val chatModel: ChatViewModel = viewModel()
    val chatState by chatModel.state.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf(BottomTab.READING.index) }
    var settingsDestination by rememberSaveable { mutableStateOf(SettingsDestination.HOME) }
    var apiEditorId by rememberSaveable { mutableStateOf<String?>(null) }
    var apiCreating by rememberSaveable { mutableStateOf(false) }
    var historyId by rememberSaveable { mutableStateOf<String?>(null) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var promptCategory by remember { mutableStateOf(PromptCategory.CUSTOM) }
    val customPromptScroll = rememberLazyListState()
    val builtInPromptScroll = rememberLazyListState()
    val promptGroupStore = remember { PromptGroupSettingsStore(activity.applicationContext.dataStore) }
    val builtInPromptGroupsExpanded = remember { mutableStateMapOf<PromptGroup, Boolean>() }
    LaunchedEffect(promptGroupStore) {
        promptGroupStore.expanded.collect { expanded ->
            PromptGroup.entries.forEach { group -> builtInPromptGroupsExpanded[group] = group in expanded }
        }
    }
    fun setPromptGroupExpanded(group: PromptGroup, expanded: Boolean) {
        builtInPromptGroupsExpanded[group] = expanded
        promptActionScope.launch { promptGroupStore.setExpanded(group, expanded) }
    }
    var focusedPromptId by remember { mutableStateOf<String?>(null) }
    var editorInitialName by rememberSaveable { mutableStateOf("") }
    var editorInitialPrompt by rememberSaveable { mutableStateOf("") }
    var editorName by rememberSaveable { mutableStateOf("") }
    var editorPrompt by rememberSaveable { mutableStateOf("") }
    var editorSaving by remember { mutableStateOf(false) }
    var confirmDiscardPrompt by remember { mutableStateOf(false) }
    var promptNotice by remember { mutableStateOf<PromptNotice?>(null) }
    var previewOpen by rememberSaveable { mutableStateOf(false) }
    var markdownFullscreen by rememberSaveable { mutableStateOf(false) }
    // null means closed. The article itself stays in the ViewModel.
    var immersiveMarkdown by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val readerScroll = rememberScrollState()
    var htmlPreview by remember { mutableStateOf<String?>(null) }
    var historyPreviewMarkdown by remember { mutableStateOf<String?>(null) }
    var historyPreviewHtml by remember { mutableStateOf<String?>(null) }
    var apiEditorExitRequest by remember { mutableStateOf<Long?>(null) }
    var apiEditorExitCancelled by remember { mutableStateOf<Long?>(null) }
    fun showQuickReadNotice(message: String) {
        promptActionScope.launch { snackbarHostState.showSnackbar(uiContext.uiString(message)) }
    }
    // Immersive reading is part of this workspace and does not leave the document import lifecycle.
    fun readerVisible() = page == BottomTab.READING.index && chatState.workspace == null &&
        !previewOpen && !markdownFullscreen && historyPreviewMarkdown == null
    val isReadingPage = readerVisible()
    val openDocument = remember { object : ActivityResultContracts.OpenDocument() {
        override fun createIntent(context: android.content.Context, input: Array<String>): Intent =
            super.createIntent(context, input).addCategory(Intent.CATEGORY_OPENABLE)
    } }
    val documentPicker = rememberLauncherForActivityResult(openDocument) { uri ->
        if (!readerVisible()) model.cancelDocumentImport()
        model.completeDocumentSelection(uri)
    }
    LaunchedEffect(isReadingPage) {
        if (!isReadingPage) model.cancelDocumentImport()
    }
    LaunchedEffect(model, uiContext) {
        model.documentImportNotices.collect { notice ->
            if (readerVisible()) {
                val message = when {
                    notice.reselected -> R.string.epub_reselect_success
                    notice.epub && notice.parts > 1 -> R.string.epub_split_success
                    notice.epub -> R.string.epub_import_success
                    notice.parts > 1 -> R.string.doc_split_success
                    else -> R.string.document_import_success
                }
                showCapsuleNotice(uiContext.getString(message, notice.parts))
            }
        }
    }
    fun launchDocumentPicker() {
        if (!model.beginDocumentSelection()) return
        try {
            documentPicker.launch(arrayOf("text/*", "application/octet-stream", "application/epub+zip", "application/zip"))
        } catch (_: android.content.ActivityNotFoundException) {
            model.failDocumentSelection()
        } catch (_: SecurityException) {
            model.failDocumentSelection()
        }
    }
    var clipboardReplacement by remember { mutableStateOf<Pair<ArticleDocument, String>?>(null) }
    fun finishClipboardImport(text: String, confirmed: ArticleDocument? = null) {
        if (!model.importClipboardArticle(text, confirmed)) {
            clipboardReplacement = model.state.value.document.takeIf { it.segmented }?.let { it to text }
            return
        }
        clipboardReplacement = null
        page = BottomTab.READING.index
        settingsDestination = SettingsDestination.HOME
        historyId = null
        previewOpen = false
        htmlPreview = null
        immersiveMarkdown = null
        historyPreviewMarkdown = null
        historyPreviewHtml = null
        showQuickReadNotice("已从剪贴板导入文章（${text.length} 字）")
    }
    clipboardReplacement?.let { (draft, text) ->
        ConfirmModeActionDialog(stringResource(R.string.split_replace),
            stringResource(R.string.split_replace_message, draft.parts.size),
            onConfirm = { finishClipboardImport(text, draft) }, onDismiss = { clipboardReplacement = null })
    }
    LaunchedEffect(activity.pendingQuickRead) {
        val requestId = activity.pendingQuickRead ?: return@LaunchedEffect
        clipboardReplacement = null
        model.state.first { it.loaded }
        snapshotFlow { activity.foreground && activity.windowFocused }.first { it }
        val text = try {
            val clipboard = activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = clipboard.primaryClip
            val item = if (clip != null && clip.itemCount > 0) clip.getItemAt(0) else null
            item?.text?.toString() ?: if (item != null && item.uri == null && item.intent == null)
                item.coerceToText(activity)?.toString() else null
        } catch (_: Exception) { null }
        if (text.isNullOrBlank()) {
            activity.finishQuickRead(requestId)
            showQuickReadNotice("剪贴板没有可用的文字，请复制文章后重试。")
            return@LaunchedEffect
        }
        if (chatModel.state.value.generating) {
            activity.finishQuickRead(requestId)
            showQuickReadNotice("请先停止聊天生成，再点击剪贴板阅读。")
            return@LaunchedEffect
        }
        if (creating || editingId != null) {
            activity.finishQuickRead(requestId)
            showQuickReadNotice("请先完成当前编辑，再点击剪贴板阅读。")
            return@LaunchedEffect
        }
        if (page == BottomTab.SETTINGS.index && settingsDestination == SettingsDestination.API_EDIT) {
            if (apiCreating || state.selectedApiProfileId == apiEditorId && apiEditorId != null) {
                apiEditorExitRequest = requestId
                try {
                    snapshotFlow {
                        settingsDestination != SettingsDestination.API_EDIT || apiEditorExitCancelled == requestId
                    }.first { it }
                } finally {
                    if (apiEditorExitRequest == requestId) apiEditorExitRequest = null
                }
                if (apiEditorExitCancelled == requestId) {
                    apiEditorExitCancelled = null
                    activity.finishQuickRead(requestId)
                    return@LaunchedEffect
                }
            } else settingsDestination = SettingsDestination.API_LIST
        }
        if (chatModel.state.value.workspace != null) {
            val cancelCount = chatModel.state.value.navigationCancelCount
            chatModel.returnToReader()
            val result = chatModel.state.first {
                it.workspace == null || it.navigationCancelCount != cancelCount
            }
            if (result.workspace != null) {
                activity.finishQuickRead(requestId)
                return@LaunchedEffect
            }
        }
        finishClipboardImport(text)
        activity.finishQuickRead(requestId)
    }
    if (quickReadPreference != null && !quickReadPreference!!.guideCompleted && state.loaded &&
        activity.foreground) AlertDialog(
        onDismissRequest = {}, title = { UiText("开启快捷阅读通知") },
        text = { UiText("允许 AIReader 发送通知，即可在通知栏使用快捷阅读入口。以后在其他 App 复制文章后，下拉通知栏点击 AIReader 通知，就能自动打开应用并将文字填入文章内容区域。") },
        confirmButton = { TextButton(onClick = ::enableQuickRead, enabled = !quickGuideBusy) {
            UiText("开启通知")
        } },
        dismissButton = { TextButton(onClick = { promptActionScope.launch {
            quickReadSettings.setEnabled(false)
        } }, enabled = !quickGuideBusy) { UiText("暂不开启") } })
    val previewTheme = if (useDark) HtmlDocumentTheme.DARK else HtmlDocumentTheme.LIGHT
    LaunchedEffect(page, creating, editingId, promptNotice, uiContext) {
        val notice = promptNotice
        if (page == BottomTab.PROMPTS.index && !creating && editingId == null && notice != null) {
            try {
                withTimeoutOrNull(2500L) {
                    snackbarHostState.showSnackbar(uiContext.uiString(notice.text),
                        duration = SnackbarDuration.Indefinite)
                }
            } finally {
                if (promptNotice === notice) promptNotice = null
            }
        }
    }
    val showingHistoryReport = historyId != null && (page == BottomTab.HISTORY.index ||
        page == BottomTab.SETTINGS.index && settingsDestination == SettingsDestination.HISTORY_DETAIL)
    LaunchedEffect(page, settingsDestination, historyId) {
        if (showingHistoryReport) {
            historyModel.open(historyId!!)
        }
        else historyModel.closeDetail()
    }
    val goBackSettings: () -> Unit = {
        settingsDestination = settingsDestination.parent() ?: SettingsDestination.HOME
        if (settingsDestination != SettingsDestination.HISTORY_DETAIL) historyId = null
        if (settingsDestination != SettingsDestination.API_EDIT) apiEditorId = null
        if (settingsDestination != SettingsDestination.API_EDIT) apiCreating = false
    }
    val closePromptEditor: () -> Unit = {
        creating = false
        editingId = null
        confirmDiscardPrompt = false
    }
    val requestPromptEditorExit: () -> Unit = {
        if (!editorSaving) {
            if (editorName != editorInitialName || editorPrompt != editorInitialPrompt)
                confirmDiscardPrompt = true
            else closePromptEditor()
        }
    }
    val openPromptEditor: (String?) -> Unit = { id ->
        val mode = state.modes.firstOrNull { it.id == id }
        editorInitialName = mode?.name.orEmpty()
        editorInitialPrompt = mode?.prompt.orEmpty()
        editorName = editorInitialName
        editorPrompt = editorInitialPrompt
        creating = id == null
        editingId = id
    }
    val editorReady = apiCreating || state.selectedApiProfileId == apiEditorId && apiEditorId != null
    BackHandler(enabled = page == BottomTab.HISTORY.index && historyId != null &&
        historyPreviewMarkdown == null) { historyId = null }
    BackHandler(enabled = creating || editingId != null) { requestPromptEditorExit() }
    BackHandler(enabled = page == BottomTab.SETTINGS.index && settingsDestination != SettingsDestination.HOME &&
        (settingsDestination != SettingsDestination.API_EDIT || !editorReady) &&
        historyPreviewMarkdown == null) {
        goBackSettings()
    }
    LaunchedEffect(historyPreviewMarkdown, previewTheme, state.htmlFontSizePx) {
        val markdown = historyPreviewMarkdown
        if (markdown != null) {
            historyPreviewHtml = null
            try { historyPreviewHtml = withContext(Dispatchers.Default) {
                MarkdownHtmlConverter().convert(markdown, state.htmlFontSizePx, previewTheme)
            } } catch (_: Exception) {
                historyPreviewMarkdown = null
                historyModel.reportFailure("HTML 预览生成失败。")
            }
        }
    }
    if (historyPreviewMarkdown != null) {
        val html = historyPreviewHtml
        if (html == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        } else Box(Modifier.fillMaxSize()) {
            HtmlPreview(html, state.htmlFontSizePx, fontRepository, activeFont,
                onFontSizeChange = model::setHtmlFontSize,
                onClose = { historyPreviewMarkdown = null; historyPreviewHtml = null })
            SnackbarHost(snackbarHostState, Modifier.align(Alignment.BottomCenter))
        }
        return
    }
    LaunchedEffect(previewTheme, state.htmlFontSizePx, previewOpen, state.loaded) {
        if (previewOpen) {
            if (state.loaded && state.result.isEmpty()) {
                previewOpen = false
                return@LaunchedEffect
            }
            try { model.htmlForCurrentResult(state.htmlFontSizePx, previewTheme)?.let { htmlPreview = it } }
            catch (_: Exception) { model.reportHtmlFailure("HTML 预览刷新失败。") }
        }
    }
    if (previewOpen) {
        val html = htmlPreview
        if (html == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else {
            Box(Modifier.fillMaxSize()) {
                HtmlPreview(html, state.htmlFontSizePx, fontRepository, activeFont, onFontSizeChange = { size ->
                    model.setHtmlFontSize(size)
                }, onClose = { previewOpen = false; htmlPreview = null })
                SnackbarHost(snackbarHostState, Modifier.align(Alignment.BottomCenter))
            }
        }
        return
    }
    if (chatState.workspace != null) {
        Box(Modifier.fillMaxSize()) {
            ChatScreen(chatState, chatModel, model, state)
            SnackbarHost(snackbarHostState, Modifier.align(Alignment.BottomCenter))
        }
        return
    }
    if (markdownFullscreen && state.result.isNotEmpty()) {
        ReadingFullscreen(uiContext.uiString("全屏查看"), state.htmlFontSizePx, model::setHtmlFontSize,
            onClose = { markdownFullscreen = false }) {
            SelectionContainer(Modifier.weight(1f)) {
                MarkdownResult(state.result, rememberLazyListState(), streaming = false,
                    fontSizePx = state.htmlFontSizePx)
            }
        }
        return
    }
    // Keep the editor value and selection while its read-only view is open.
    val articleField = if (page == BottomTab.READING.index) {
        remember(state.document.editorKey) { mutableStateOf(TextFieldValue(state.article)) }
    } else null
    val immersiveMode = immersiveMarkdown
    if (immersiveMode != null && articleField != null) {
        if (state.document.currentHasContent) {
            ImmersiveArticleReading(state.article, immersiveMode, { immersiveMarkdown = it },
                state.htmlFontSizePx, model::setHtmlFontSize, activity.window,
                onClose = { immersiveMarkdown = null })
            return
        }
        // A restored route can outlive the in-memory article after process death.
        LaunchedEffect(Unit) { immersiveMarkdown = null }
    }
    Scaffold(
        modifier = Modifier.imePadding(),
        snackbarHost = { SnackbarHost(snackbarHostState,
            modifier = Modifier.padding(bottom = if (page == BottomTab.PROMPTS.index &&
                !creating && editingId == null) 72.dp else 0.dp)) { data ->
            if (data.visuals is CapsuleNotice) CapsuleNoticeContent(data.visuals.message)
            else Snackbar(data)
        } },
        topBar = { Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 2.dp
        ) {
            // A 48dp action plus 4dp on either side fits the history tab's usual 56dp bar.
            val verticalPadding = if (showingHistoryReport && page == BottomTab.HISTORY.index) 4.dp else 12.dp
            Row(modifier = Modifier.statusBarsPadding().padding(horizontal = 12.dp, vertical = verticalPadding),
                verticalAlignment = Alignment.CenterVertically) {
                if (creating || editingId != null) {
                    TextButton(onClick = requestPromptEditorExit, enabled = !editorSaving) { UiText("‹ 返回") }
                } else if (page == BottomTab.SETTINGS.index && settingsDestination != SettingsDestination.HOME &&
                    (settingsDestination != SettingsDestination.API_EDIT || !editorReady)) {
                    TextButton(onClick = goBackSettings) { UiText("‹ 返回") }
                }
                UiText(when { creating || editingId != null -> "编辑阅读模式";
                    page == BottomTab.READING.index -> "AI 阅读助手";
                    page == BottomTab.PROMPTS.index -> "提示词管理";
                    page == BottomTab.HISTORY.index -> if (historyId == null) "阅读历史" else "历史报告";
                    else -> if (settingsDestination == SettingsDestination.API_EDIT && apiCreating)
                        "新增 API 配置" else settingsDestination.title }, style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (showingHistoryReport) ReadingFontSizeButtons(state.htmlFontSizePx, model::setHtmlFontSize)
            }
        } },
        bottomBar = { if (!creating && editingId == null &&
            !(page == BottomTab.SETTINGS.index && settingsDestination == SettingsDestination.API_EDIT)) NavigationBar {
            BottomTab.entries.forEach { tab ->
                NavigationBarItem(selected = page == tab.index, onClick = {
                    if (tab != BottomTab.READING) model.cancelDocumentImport()
                    if (tab == BottomTab.PROMPTS && page != BottomTab.PROMPTS.index)
                        promptCategory = PromptCategory.CUSTOM
                    page = tab.index
                    settingsDestination = SettingsDestination.HOME
                    historyId = null
                    apiEditorId = null
                }, icon = {
                    val iconColor = LocalContentColor.current
                    val iconRes = when (tab) {
                        BottomTab.READING -> R.drawable.ic_reading
                        BottomTab.PROMPTS -> R.drawable.ic_prompt_nav
                        BottomTab.HISTORY -> R.drawable.ic_history_nav
                        BottomTab.SETTINGS -> R.drawable.ic_settings_nav
                    }
                    Icon(painterResource(iconRes), contentDescription = null, tint = iconColor)
                }, label = { UiText(tab.title, maxLines = 1,
                    overflow = TextOverflow.Ellipsis) }, alwaysShowLabel = true)
            }
        } }
    ) { padding ->
        val pageViewport = Modifier.fillMaxSize().padding(padding)
        val modifier = pageViewport.verticalScroll(readerScroll).padding(16.dp)
        val nestedModifier = Modifier.fillMaxSize().padding(padding).padding(16.dp)
        when {
            !state.loaded && page != BottomTab.READING.index -> Box(modifier) { CircularProgressIndicator() }
            page == BottomTab.HISTORY.index && historyId != null -> ReadingHistoryDetailScreen(
                historyState, historyModel, onBack = { historyId = null },
                onSuccessNotice = ::showCapsuleNotice,
                onPreviewHtml = { historyPreviewMarkdown = it },
                fontSizePx = state.htmlFontSizePx, modifier = Modifier.fillMaxSize().padding(padding))
            page == BottomTab.HISTORY.index -> ReadingHistoryListScreen(historyState, historyModel,
                onOpen = { historyId = it }, onSuccessNotice = ::showCapsuleNotice, modifier = nestedModifier)
            page == BottomTab.SETTINGS.index -> when (settingsDestination) {
                SettingsDestination.HOME -> SettingsHomeScreen(
                    onOpen = { settingsDestination = it }, modifier = nestedModifier)
                SettingsDestination.QUICK_READ -> QuickReadSettingsScreen(
                    quickReadPreference, quickReadAllowed,
                    onToggle = { enabled ->
                        if (enabled) enableQuickRead() else promptActionScope.launch {
                            quickReadSettings.setEnabled(false)
                            QuickReadNotification.cancel(activity)
                        }
                    }, onOpenNotificationSettings = {
                        activity.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
                        })
                    }, modifier = Modifier.fillMaxSize().padding(padding))
                SettingsDestination.API_LIST -> ApiSettingsList(state, model,
                    onEdit = { id -> apiEditorId = id; settingsDestination = SettingsDestination.API_EDIT },
                    onAdd = { apiCreating = true; apiEditorId = null; settingsDestination = SettingsDestination.API_EDIT },
                    modifier = Modifier.fillMaxSize().padding(padding))
                SettingsDestination.API_EDIT -> if (editorReady) ApiSettingsEditor(state, model,
                    isNew = apiCreating, onBack = goBackSettings, onSaved = goBackSettings,
                    snackbarHostState = snackbarHostState, modifier = Modifier.fillMaxSize().padding(padding),
                    externalExitRequest = apiEditorExitRequest,
                    onExternalExitCancelled = { apiEditorExitCancelled = apiEditorExitRequest })
                    else Box(nestedModifier) {
                        if (state.apiProfilesError != null || state.settingsMessage?.startsWith("无法切换") == true)
                            UiText(state.apiProfilesError ?: state.settingsMessage.orEmpty())
                        else CircularProgressIndicator()
                    }
                SettingsDestination.APPEARANCE -> AppearanceSettingsScreen(state, model, modifier)
                SettingsDestination.FONTS -> FontSettingsScreen(fontRepository, fontSnapshot,
                    Modifier.fillMaxSize().padding(padding))
                SettingsDestination.LANGUAGE -> LanguageSettingsScreen(state, model, modifier)
                SettingsDestination.HISTORY_DATA -> HistoryDataSettingsScreen(state, model,
                    historyModel, historyState, chatModel, chatState,
                    onOpenHistory = { settingsDestination = SettingsDestination.HISTORY_LIST },
                    modifier = modifier)
                SettingsDestination.HISTORY_LIST -> ReadingHistoryListScreen(historyState, historyModel,
                    onOpen = { historyId = it; settingsDestination = SettingsDestination.HISTORY_DETAIL },
                    onSuccessNotice = ::showCapsuleNotice,
                    modifier = nestedModifier)
                SettingsDestination.HISTORY_DETAIL -> ReadingHistoryDetailScreen(historyState, historyModel,
                    onBack = goBackSettings, onPreviewHtml = { historyPreviewMarkdown = it },
                    onSuccessNotice = ::showCapsuleNotice,
                    fontSizePx = state.htmlFontSizePx, modifier = Modifier.fillMaxSize().padding(padding))
                SettingsDestination.ABOUT -> AboutScreen(modifier)
            }
            state.modes.isEmpty() && page != BottomTab.READING.index ->
                UiText("提示词数据读取失败：${state.storageError ?: "未知错误"}", modifier = modifier)
            creating || editingId != null -> ModeEditor(
                name = editorName, prompt = editorPrompt,
                onNameChange = { editorName = it }, onPromptChange = { editorPrompt = it },
                saving = editorSaving, onSavingChange = { editorSaving = it },
                onSave = { name, prompt -> model.saveMode(editingId, name, prompt) },
                onSaved = { id ->
                    if (creating) promptCategory = PromptCategory.CUSTOM
                    focusedPromptId = id
                    closePromptEditor()
                    promptNotice = PromptNotice("已保存")
                },
                onCancel = requestPromptEditorExit,
                onRestore = state.modes.firstOrNull { it.id == editingId && it.builtIn }?.let { mode ->
                    {
                        editorSaving = true
                        promptActionScope.launch {
                            try {
                                if (model.restoreDefault(mode.id)) {
                                    closePromptEditor()
                                    promptNotice = PromptNotice("已恢复默认")
                                }
                            } finally { editorSaving = false }
                        }
                    }
                },
                onDelete = state.modes.firstOrNull { it.id == editingId && !it.builtIn }?.let { mode ->
                    {
                        editorSaving = true
                        promptActionScope.launch {
                            try {
                                if (model.deleteMode(mode.id)) {
                                    closePromptEditor()
                                    promptNotice = PromptNotice("已删除")
                                }
                            } finally { editorSaving = false }
                        }
                    }
                },
                modifier = modifier)
            articleField != null -> Column(pageViewport.testTag("readerViewport")
                .verticalScroll(readerScroll)) {
                ReaderPage(state, model, previewTheme, articleField,
                    onHtmlPreview = { htmlPreview = it; previewOpen = true },
                    onArticleChat = { model.state.value.document.let { chatModel.openArticle(it.workItemId, it.current) } },
                    onArticleNotice = ::showCapsuleNotice,
                    onImportDocument = ::launchDocumentPicker,
                    onNewChat = chatModel::openNormal,
                    onFollowup = { model.followupSource()?.let { chatModel.openFollowup(it, state.result) } },
                    onContextHistory = chatModel::openContextHistory,
                    onModeSelected = {
                        if (page == BottomTab.READING.index) showCapsuleNotice("安静点，要开始读书啦")
                    },
                    onFullscreen = { markdownFullscreen = true },
                    onImmersiveReading = {
                        val latest = model.state.value
                        if (latest.document.currentHasContent && !latest.documentImport.busy) {
                            immersiveMarkdown = latest.document.documentSource?.format == DocumentFormat.MARKDOWN
                        }
                    },
                    readerScroll = readerScroll,
                    modifier = Modifier.fillMaxWidth())
            }
            page == BottomTab.PROMPTS.index -> ModesPage(state, category = promptCategory,
                onCategoryChange = { promptCategory = it },
                customScroll = customPromptScroll, builtInScroll = builtInPromptScroll,
                builtInGroupsExpanded = builtInPromptGroupsExpanded,
                onGroupExpanded = { group, value -> setPromptGroupExpanded(group, value) },
                focusModeId = focusedPromptId, onFocusHandled = { focusedPromptId = null },
                onEdit = { openPromptEditor(it) }, onAdd = { openPromptEditor(null) },
                onRestore = { id -> promptActionScope.launch {
                    if (model.restoreDefault(id)) promptNotice = PromptNotice("已恢复默认")
                } },
                onDelete = { id -> promptActionScope.launch {
                    if (model.deleteMode(id)) promptNotice = PromptNotice("已删除")
                } },
                modifier = nestedModifier)
            else -> Unit
        }
    }
    val pendingEpub = state.documentImport as? DocumentImportState.EpubPending
    if (isReadingPage && pendingEpub != null) key(pendingEpub) {
        val epubState by model.epubImport.state.collectAsStateWithLifecycle()
        EpubSelectionSheet(model.epubImport, epubState,
            onCancel = { model.cancelEpubImport(pendingEpub) },
            onChooseAgain = {
                if (model.cancelEpubImport(pendingEpub)) launchDocumentPicker()
            },
            onConfirm = { selection -> model.confirmEpubSelection(pendingEpub, selection) })
    }
    if (state.modes.isNotEmpty() && state.storageError != null) {
        AlertDialog(onDismissRequest = model::clearStorageError,
            title = { UiText("提示词提示") }, text = { UiText(state.storageError.orEmpty()) },
            confirmButton = { TextButton(onClick = model::clearStorageError) { UiText("知道了") } })
    }
    if (confirmDiscardPrompt) AlertDialog(onDismissRequest = { confirmDiscardPrompt = false },
        title = { UiText("放弃未保存的修改？") },
        text = { UiText("当前提示词还有尚未保存的内容。如果现在离开，本次修改将丢失。") },
        confirmButton = { TextButton(onClick = closePromptEditor) { UiText("放弃修改") } },
        dismissButton = { TextButton(onClick = { confirmDiscardPrompt = false }) { UiText("继续编辑") } })
}

@Composable
private fun CapsuleNoticeContent(message: String) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
        val shape = androidx.compose.foundation.shape.CircleShape
        UiText(message, color = MaterialTheme.colorScheme.onPrimaryContainer,
            textAlign = TextAlign.Center,
            modifier = Modifier.background(MaterialTheme.colorScheme.primaryContainer, shape)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
                .padding(horizontal = 18.dp, vertical = 10.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReadingFullscreen(title: String, fontSize: Int, onFontSizeChange: (Int) -> Unit,
                              onClose: () -> Unit, modeSelector: (@Composable () -> Unit)? = null,
                              onEnterDeepImmersion: (() -> Unit)? = null,
                              deepImmersionInsets: WindowInsets? = null,
                              content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = onClose)
    Surface(modifier = Modifier.fillMaxSize(), color = CardDefaults.outlinedCardColors().containerColor) {
        val insets = if (deepImmersionInsets == null) Modifier.statusBarsPadding().navigationBarsPadding()
        else Modifier.windowInsetsPadding(deepImmersionInsets)
        Column(insets) {
            if (deepImmersionInsets == null) Surface(shadowElevation = 2.dp) {
                Column(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onClose) { UiText("‹ 返回") }
                        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
                            maxLines = if (modeSelector == null) 1 else Int.MAX_VALUE,
                            overflow = if (modeSelector == null) TextOverflow.Ellipsis else TextOverflow.Clip)
                        if (modeSelector == null) ReadingFontSizeButtons(fontSize, onFontSizeChange)
                    }
                    if (modeSelector != null) {
                        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            itemVerticalAlignment = Alignment.CenterVertically) {
                            if (onEnterDeepImmersion != null) {
                                OutlinedButton(onClick = onEnterDeepImmersion, modifier = Modifier.padding(end = 8.dp)) {
                                    Text(stringResource(R.string.article_deep_immersion), textAlign = TextAlign.Center)
                                }
                            }
                            ReadingFontSizeButtons(fontSize, onFontSizeChange)
                        }
                        modeSelector()
                    }
                }
            }
            content()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ImmersiveArticleReading(article: String, markdown: Boolean, onMarkdownChange: (Boolean) -> Unit,
                                    fontSize: Int, onFontSizeChange: (Int) -> Unit, window: Window,
                                    onClose: () -> Unit) {
    val plainScroll = rememberScrollState()
    val markdownScroll = rememberLazyListState()
    var deepImmersion by rememberSaveable { mutableStateOf(false) }
    // Preserve the ordinary reading window's visibility across rotation and rapid re-entry.
    var previouslyVisibleBars by rememberSaveable { mutableStateOf<Int?>(null) }
    if (deepImmersion) previouslyVisibleBars?.let { DeepImmersionSystemBars(window, it) }

    val noticeHost = remember { SnackbarHostState() }
    val exitHint = stringResource(R.string.article_deep_immersion_exit_hint)
    var pendingHint by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(pendingHint) { pendingHint?.let { noticeHost.showCapsule(it) } }

    var roundedInsets by remember { mutableStateOf(WindowInsets(0, 0, 0, 0)) }
    val safeInsets = WindowInsets.safeDrawing.union(WindowInsets.waterfall).union(roundedInsets)
    Box(Modifier.fillMaxSize().onGloballyPositioned {
        if (Build.VERSION.SDK_INT >= 31) {
            val insets = window.decorView.rootWindowInsets
            if (insets != null) {
                roundedInsets = WindowInsets(
                    top = maxOf(insets.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius ?: 0,
                        insets.getRoundedCorner(RoundedCorner.POSITION_TOP_RIGHT)?.radius ?: 0),
                    bottom = maxOf(insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)?.radius ?: 0,
                        insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT)?.radius ?: 0)
                )
            }
        }
    }) {
        ReadingFullscreen(stringResource(R.string.article_immersive_reading), fontSize, onFontSizeChange,
            onClose = {
                if (!deepImmersion) onClose()
                else {
                    pendingHint = null
                    deepImmersion = false
                }
            }, onEnterDeepImmersion = {
                if (previouslyVisibleBars == null) previouslyVisibleBars = visibleReadingBars(window)
                deepImmersion = true
                pendingHint = exitHint
            }, deepImmersionInsets = safeInsets.takeIf { deepImmersion }, modeSelector = {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    SegmentedButton(selected = !markdown, onClick = { onMarkdownChange(false) },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)) {
                        Text(stringResource(R.string.article_read_plain_text), textAlign = TextAlign.Center)
                    }
                    SegmentedButton(selected = markdown, onClick = { onMarkdownChange(true) },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2)) {
                        Text(stringResource(R.string.article_read_markdown), textAlign = TextAlign.Center)
                    }
                }
            }) {
            if (markdown) {
                SelectionContainer(Modifier.weight(1f)) {
                    MarkdownResult(article, markdownScroll, streaming = false, fontSizePx = fontSize)
                }
            } else {
                SelectionContainer(Modifier.weight(1f)) {
                    PlainTextReading(article, plainScroll, fontSize)
                }
            }
        }
        if (deepImmersion) {
            SnackbarHost(noticeHost, Modifier.align(Alignment.BottomCenter)
                .windowInsetsPadding(safeInsets).padding(horizontal = 16.dp)) {
                CapsuleNoticeContent(it.visuals.message)
            }
        }
    }
}

private fun visibleReadingBars(window: Window): Int {
    val insets = ViewCompat.getRootWindowInsets(window.decorView)
    val status = WindowInsetsCompat.Type.statusBars()
    val navigation = WindowInsetsCompat.Type.navigationBars()
    var visible = 0
    if (insets?.isVisible(status) != false) visible = visible or status
    if (insets?.isVisible(navigation) != false) visible = visible or navigation
    return visible
}

@Composable
private fun DeepImmersionSystemBars(window: Window, previouslyVisibleBars: Int) {
    DisposableEffect(window, previouslyVisibleBars) {
        val bars = WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars()
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val behavior = controller.systemBarsBehavior
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(bars)
        onDispose {
            controller.systemBarsBehavior = behavior
            val previouslyHiddenBars = bars and previouslyVisibleBars.inv()
            if (previouslyHiddenBars != 0) controller.hide(previouslyHiddenBars)
            if (previouslyVisibleBars != 0) controller.show(previouslyVisibleBars)
        }
    }
}

@Composable
private fun ReadingFontSizeButtons(size: Int, onChange: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { onChange(size - 1) }, enabled = size > 14) { UiText("A−", maxLines = 1) }
        OutlinedButton(onClick = { onChange(size + 1) }, enabled = size < 36) { UiText("A+", maxLines = 1) }
    }
}

private suspend fun ScrollState.revealEditorBottom(
    fieldBottom: Int,
    targetBottom: Int,
    viewportHeight: Int,
    margin: Int,
    isDragging: () -> Boolean
) {
    withFrameNanos { }
    if (isDragging()) return
    // Let the text field finish bringing its cursor into view before moving the page.
    snapshotFlow { isDragging() || !isScrollInProgress }.first { it }
    if (isDragging()) return
    val firstOffset = targetBottom + margin - viewportHeight
    val lastOffset = fieldBottom - margin
    if (firstOffset > lastOffset) return
    val target = value.coerceIn(firstOffset, lastOffset).coerceIn(0, maxValue)
    if (target != value) scrollTo(target)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderPage(state: ReaderState, model: ReaderViewModel,
                       previewTheme: HtmlDocumentTheme,
                       articleFieldState: MutableState<TextFieldValue>,
                       onHtmlPreview: (String) -> Unit,
                       onArticleChat: () -> Unit, onNewChat: () -> Unit,
                       onFollowup: () -> Unit, onContextHistory: () -> Unit,
                       onModeSelected: () -> Unit, onArticleNotice: (String) -> Unit,
                       onImportDocument: () -> Unit,
                       onFullscreen: () -> Unit, onImmersiveReading: () -> Unit, readerScroll: ScrollState,
                       modifier: Modifier) {
    var configSheet by remember { mutableStateOf<ReaderConfigSheet?>(null) }
    var showPreprocessSettings by remember { mutableStateOf(false) }
    var showUsageGuide by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val resultScroll = rememberLazyListState()
    val thinkingScrollBoundary = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset,
                                      source: NestedScrollSource): Offset = Offset(0f, available.y)
            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
                Velocity(0f, available.y)
        }
    }
    val userDraggingResult by resultScroll.interactionSource.collectIsDraggedAsState()
    var followResult by remember { mutableStateOf(true) }
    var confirmClearResult by remember { mutableStateOf(false) }
    var confirmReplaceMarkdown by remember { mutableStateOf(false) }
    var moreActions by remember { mutableStateOf(false) }
    var htmlBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val draft = state.document
    val editorKey = draft.editorKey
    val focus = LocalFocusManager.current
    var splitOpen by remember(draft) { mutableStateOf(false) }
    var pendingClear by remember { mutableStateOf<ArticleDocument?>(null) }
    val restore = remember { ArticleRestoreFeedback() }
    LaunchedEffect(draft, pendingClear, state.readingActive) {
        val document = pendingClear ?: return@LaunchedEffect
        val latest = model.state.value
        if (document !== latest.document || latest.readingActive) pendingClear = null
    }
    var articleField by articleFieldState
    var contentCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var fieldBottom by remember { mutableIntStateOf(0) }
    var buttonBottom by remember { mutableIntStateOf(0) }
    val articleInteraction = remember(editorKey) { MutableInteractionSource() }
    var editNumber by remember { mutableIntStateOf(0) }
    val articleFocused by articleInteraction.collectIsFocusedAsState()
    val readerDragging by readerScroll.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(editorKey, state.article) {
        if (articleField.text != state.article) {
            articleField = TextFieldValue(state.article, selection = TextRange(state.article.length))
        }
    }
    // These edges are measured inside the scrolling content, including off-screen children.
    // Dragging changes the scroll offset, never the edges or the effect keys.
    val viewportHeight = readerScroll.viewportSize
    val editorMargin = with(density) { 16.dp.roundToPx() }
    LaunchedEffect(editNumber, articleFocused, viewportHeight, fieldBottom, buttonBottom) {
        if (!articleFocused || viewportHeight <= 0 || fieldBottom <= 0 || buttonBottom <= fieldBottom)
            return@LaunchedEffect
        readerScroll.revealEditorBottom(fieldBottom, buttonBottom, viewportHeight, editorMargin) { readerDragging }
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) {
        model.completeMarkdownExport(it)
    }
    val htmlExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/html")) {
        model.completeHtmlExport(it)
    }
    val active = state.readingActive
    val partActionsEnabled = !active && !restore.busy && !splitOpen && pendingClear == null &&
        !state.documentImport.busy
    fun leaveArticleEditor() {
        focus.clearFocus(force = true)
        keyboard?.hide()
    }
    fun openSplit() {
        val latest = model.state.value
        if (!partActionsEnabled || latest.readingActive || latest.documentImport.busy || latest.document !== draft) return
        restore.clearError()
        leaveArticleEditor()
        splitOpen = true
    }
    val htmlReady = MarkdownWorkspace.canUseHtml(state.result, active)
    fun requestReading() {
        if (MarkdownWorkspace.requiresOverwriteConfirmation(state.result, state.markdownSource)) {
            confirmReplaceMarkdown = true
        } else {
            keyboard?.hide()
            model.startReading()
        }
    }
    LaunchedEffect(state.status) {
        if (state.status == ReadingStatus.Loading) followResult = true
    }
    LaunchedEffect(userDraggingResult, resultScroll) {
        if (userDraggingResult) {
            snapshotFlow {
                val info = resultScroll.layoutInfo
                val last = info.visibleItemsInfo.lastOrNull()
                last != null && last.index == info.totalItemsCount - 1 &&
                    last.offset + last.size <= info.viewportEndOffset + 8
            }.collect { followResult = it }
        }
    }
    LaunchedEffect(state.result, active, followResult) {
        if (active && followResult && state.result.isNotEmpty()) {
            val lastChunk = MarkdownDocument.streamingChunks(state.result).lastIndex
            resultScroll.scrollToItem(lastChunk, 100_000)
        }
    }
    var finalPreview by remember { mutableStateOf<FinalRequestPreview?>(null) }
    val currentMode = state.modes.firstOrNull { it.id == state.selectedModeId }
    val currentApi = state.apiProfiles.firstOrNull { it.id == state.selectedApiProfileId }
    Column(modifier.onGloballyPositioned { contentCoordinates = it }.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            UiText("阅读配置", style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f))
            TextButton(onClick = { showUsageGuide = true }) { UiText("使用说明") }
        }
        ReaderConfigurationCard(
            title = currentApi?.name ?: context.uiString("未载入"),
            detail = "${state.settings.modelId.ifBlank { context.uiString("未配置模型") }} · 思考：${state.globalApiSettings.reasoning.reasoningEffort.displayName}",
            icon = R.drawable.ic_model_chip,
            expanded = configSheet == ReaderConfigSheet.MODEL,
            onClick = { configSheet = ReaderConfigSheet.MODEL })
        ReaderConfigurationCard(
            title = "当前阅读模式", detail = currentMode?.name ?: "未选择",
            icon = R.drawable.ic_filter_funnel,
            expanded = configSheet == ReaderConfigSheet.MODE,
            onClick = { configSheet = ReaderConfigSheet.MODE })
        if (state.loaded && state.modes.isEmpty()) UiText("提示词数据读取失败：${state.storageError ?: "未知错误"}",
            color = MaterialTheme.colorScheme.error)
        }
        ElevatedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ArticleImportHeader(state.article.length, partActionsEnabled, state.documentImport,
            onImport = {
                if (!restore.busy && !splitOpen && pendingClear == null) {
                    leaveArticleEditor()
                    onImportDocument()
                }
            }, onCancel = model::cancelDocumentImport)
        draft.documentSource?.let { source ->
            ArticleDocumentSourceBar(source, actionsEnabled = partActionsEnabled, onReselect = {
                if (partActionsEnabled) {
                    leaveArticleEditor()
                    model.beginEpubReselection(draft)
                }
            }) {
                if (!restore.busy && !splitOpen && pendingClear == null) {
                    leaveArticleEditor()
                    model.beginDocumentReread(draft)
                }
            }
        }
        if (draft.segmented) ArticlePartControls(draft, partActionsEnabled) { position ->
            leaveArticleEditor()
            model.selectPart(draft, position)
        }
        if (draft.segmented && !DocumentCapacity.fitsEditor(draft.totalLength)) {
            Text(stringResource(R.string.doc_restore_limit), style = MaterialTheme.typography.bodySmall)
        }
        key(editorKey) {
            BasicTextField(value = articleField, onValueChange = { updated ->
                    val textChanged = updated.text !== articleField.text
                    articleField = updated
                    if (textChanged) {
                        editNumber++
                        model.setArticle(editorKey, updated.text)
                    }
                },
                maxLines = 10,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                interactionSource = articleInteraction,
                modifier = Modifier.fillMaxWidth().heightIn(min = 220.dp, max = 280.dp)
                    .testTag("readerArticle")
                    .onGloballyPositioned { field ->
                        contentCoordinates?.let { content ->
                            fieldBottom = content.localPositionOf(field, Offset(0f, field.size.height.toFloat())).y.roundToInt()
                        }
                    },
                decorationBox = { inner -> OutlinedTextFieldDefaults.DecorationBox(
                    value = articleField.text, innerTextField = inner,
                    enabled = true, singleLine = false,
                    visualTransformation = VisualTransformation.None,
                    interactionSource = articleInteraction,
                    placeholder = { Text(stringResource(R.string.document_import_placeholder)) }
                ) })
        }
        Button(onClick = { if (active) model.stopReading() else requestReading() },
            enabled = active || draft.currentHasContent,
            modifier = Modifier.fillMaxWidth().testTag("readerAction").onGloballyPositioned { button ->
                contentCoordinates?.let { content ->
                    buttonBottom = content.localPositionOf(button, Offset(0f, button.size.height.toFloat())).y.roundToInt()
                }
            }) {
            UiText(if (state.status == ReadingStatus.WaitingForRetry) "取消重试" else if (active) "停止生成" else "开始阅读")
        }
        OutlinedButton(onClick = {
            leaveArticleEditor()
            onImmersiveReading()
        }, enabled = draft.currentHasContent && !restore.busy && !splitOpen && pendingClear == null &&
            !state.documentImport.busy, modifier = Modifier.fillMaxWidth().testTag("immersiveArticle")) {
            Text(stringResource(R.string.article_immersive_reading), textAlign = TextAlign.Center)
        }
        ReaderActionRow {
            OutlinedButton(onClick = onArticleChat, enabled = draft.currentHasContent,
                modifier = Modifier.weight(1f).fillMaxHeight().testTag("readerArticleChat")) {
                UiText("基于本文对话", textAlign = TextAlign.Center)
            }
            OutlinedButton(onClick = onNewChat,
                modifier = Modifier.weight(1f).fillMaxHeight().testTag("readerNewChat")) {
                UiText("全新对话", textAlign = TextAlign.Center)
            }
        }
        ReaderActionRow {
            OutlinedButton(onClick = ::openSplit,
                enabled = partActionsEnabled && !draft.segmented && draft.hasContent,
                modifier = Modifier.weight(1f).fillMaxHeight().testTag("splitArticle")) {
                Text(stringResource(R.string.split_action), textAlign = TextAlign.Center)
            }
            OutlinedButton(onClick = {
                val latest = model.state.value
                val document = latest.document
                if (!restore.busy && !splitOpen && pendingClear == null) {
                    if (document.segmented) {
                        if (!latest.readingActive) pendingClear = document
                    } else if (document.current.isNotEmpty() || document.documentSource != null) {
                        restore.clearError()
                        model.clearArticle(document)
                    }
                }
            }, enabled = !restore.busy && !splitOpen && pendingClear == null &&
                (if (draft.segmented) !active else state.article.isNotEmpty() || draft.documentSource != null),
                modifier = Modifier.weight(1f).fillMaxHeight().testTag("clearArticle")) {
                UiText("清空文章", textAlign = TextAlign.Center)
            }
        }
        ReaderActionRow {
            OutlinedButton(onClick = ::openSplit,
                enabled = partActionsEnabled && draft.segmented && draft.hasContent,
                modifier = Modifier.weight(1f).fillMaxHeight().testTag("resplitArticle")) {
                Text(stringResource(R.string.split_again), textAlign = TextAlign.Center)
            }
            OutlinedButton(onClick = {
                if (!restore.busy && !splitOpen && pendingClear == null && !model.state.value.documentImport.busy) {
                    leaveArticleEditor()
                    scope.launch {
                        if (restore.run { model.restoreArticle(draft) }) {
                            onArticleNotice(context.getString(R.string.split_restore_success))
                        }
                    }
                }
            }, enabled = partActionsEnabled && draft.segmented && DocumentCapacity.fitsEditor(draft.totalLength),
                modifier = Modifier.weight(1f).fillMaxHeight().testTag("restoreArticle")) {
                Text(stringResource(R.string.split_restore), textAlign = TextAlign.Center)
            }
        }
        OutlinedButton(onClick = { showPreprocessSettings = true },
            modifier = Modifier.fillMaxWidth().testTag("articlePreprocessSettings")) {
            UiText("文章预处理设置")
        }
        OutlinedButton(onClick = { preview = model.processedArticle() },
            enabled = draft.currentHasContent, modifier = Modifier.fillMaxWidth()) {
            UiText("预览处理结果")
        }
        OutlinedButton(onClick = { finalPreview = model.finalRequestPreview() },
            enabled = draft.currentHasContent, modifier = Modifier.fillMaxWidth()) {
            UiText("预览最终发送内容")
        }
        if (!active && (state.status != ReadingStatus.Idle || state.result.isNotEmpty())) {
            OutlinedButton(onClick = { requestReading() }, enabled = draft.currentHasContent,
                modifier = Modifier.fillMaxWidth()) { UiText("重新生成") }
        }
        restore.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        } }
        ElevatedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()) {
            UiText("AI 阅读结果", style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f))
            if (state.completedReport) {
                UiText("${state.result.length} 字", style = MaterialTheme.typography.bodySmall)
            }
        }
        state.reportPart?.let { source ->
            val label = if (source.session == draft.session) R.string.split_report else R.string.split_previous_report
            Text(stringResource(label, source.index + 1, source.count), style = MaterialTheme.typography.bodySmall)
        }
        UiText(when (state.status) {
            ReadingStatus.Idle -> when (state.markdownSource) {
                MarkdownSource.MANUAL -> "手动 Markdown"
                MarkdownSource.EDITED_AI -> "已手动修改"
                else -> "等待开始"
            }
            ReadingStatus.Loading -> "正在连接…"
            ReadingStatus.WaitingResponse -> "等待模型响应…"
            ReadingStatus.Thinking -> "正在思考…"
            ReadingStatus.WaitingForRetry -> state.retryMessage ?: "等待重试…"
            ReadingStatus.Retrying -> state.retryMessage ?: "正在重试…"
            ReadingStatus.Streaming -> "正在生成…"
            ReadingStatus.Completed -> "生成完成"
            ReadingStatus.Cancelled -> "已停止生成"
            ReadingStatus.Interrupted -> "生成中断"
            ReadingStatus.RetryExhausted -> "重试次数已用尽"
            ReadingStatus.Error -> "生成失败"
        })
        if (active) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        state.readingError?.let { UiText(it, color = MaterialTheme.colorScheme.error) }
        state.historySaveMessage?.let { UiText(it, color = MaterialTheme.colorScheme.error) }
        if (state.thinking.isNotEmpty()) {
            var thinkingExpanded by remember { mutableStateOf(false) }
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    TextButton(onClick = { thinkingExpanded = !thinkingExpanded }) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            UiText("思考过程")
                            ExpandCollapseArrow(thinkingExpanded)
                        }
                    }
                    if (thinkingExpanded) SelectionContainer {
                        androidx.compose.material3.Text(state.thinking, modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp)
                            .nestedScroll(thinkingScrollBoundary)
                            .verticalScroll(rememberScrollState()))
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = state.markdownViewMode == MarkdownViewMode.EDIT,
                onClick = { model.setMarkdownViewMode(MarkdownViewMode.EDIT) },
                enabled = !active, shape = RoundedCornerShape(24.dp),
                modifier = Modifier.weight(1f).heightIn(min = 56.dp).fillMaxHeight(),
                label = { UiText("编辑 Markdown", textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()) })
            FilterChip(selected = state.markdownViewMode == MarkdownViewMode.PREVIEW,
                onClick = { model.setMarkdownViewMode(MarkdownViewMode.PREVIEW) },
                enabled = !active, shape = RoundedCornerShape(24.dp),
                modifier = Modifier.weight(1f).heightIn(min = 56.dp).fillMaxHeight(),
                label = { UiText("预览 Markdown", textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()) })
        }
        if (!active && state.markdownViewMode == MarkdownViewMode.EDIT) {
            var markdownBottom by remember { mutableIntStateOf(0) }
            var markdownEdits by remember { mutableIntStateOf(0) }
            LaunchedEffect(markdownEdits, markdownBottom, viewportHeight) {
                if (markdownEdits > 0 && markdownBottom > 0 && viewportHeight > 0) {
                    readerScroll.revealEditorBottom(markdownBottom, markdownBottom, viewportHeight, editorMargin) {
                        readerDragging
                    }
                }
            }
            OutlinedTextField(value = state.result, onValueChange = { text ->
                if (text != state.result) {
                    model.setMarkdown(text)
                    markdownEdits++
                }
            },
                placeholder = { UiText("可粘贴其他 AI 软件生成的 Markdown，也可编辑 AIReader 生成的阅读报告。") },
                modifier = Modifier.fillMaxWidth().height(360.dp).testTag("readerMarkdownEditor")
                    .onFocusChanged { if (!it.isFocused) markdownEdits = 0 }
                    .onGloballyPositioned { field ->
                        contentCoordinates?.let { content ->
                            markdownBottom = content.localPositionOf(
                                field, Offset(0f, field.size.height.toFloat())).y.roundToInt()
                        }
                    })
        } else if (state.result.isEmpty()) {
            OutlinedCard(Modifier.fillMaxWidth().height(360.dp)) {
                Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                    UiText(if (active) "等待模型输出…" else "暂无 Markdown 内容。")
                }
            }
        } else {
            if (active && !followResult) {
                TextButton(onClick = { followResult = true }) { UiText("回到底部") }
            }
            OutlinedCard(Modifier.fillMaxWidth().height(360.dp)) {
                MarkdownResult(state.result, resultScroll, streaming = active,
                    fontSizePx = state.htmlFontSizePx)
            }
        }
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onFollowup,
                enabled = !active && state.result.isNotBlank() && model.followupSource() != null,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.weight(1f).heightIn(min = 56.dp).fillMaxHeight()) {
                UiText("继续追问", textAlign = TextAlign.Center)
            }
            OutlinedButton(onClick = onNewChat,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.weight(1f).heightIn(min = 56.dp).fillMaxHeight()) {
                UiText("全新对话", textAlign = TextAlign.Center)
            }
        }
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onContextHistory, shape = RoundedCornerShape(24.dp),
                modifier = Modifier.weight(1f).heightIn(min = 56.dp).fillMaxHeight()) {
                UiText("追问记录", textAlign = TextAlign.Center)
            }
            OutlinedButton(onClick = onFullscreen, enabled = state.result.isNotEmpty(),
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.weight(1f).heightIn(min = 56.dp).fillMaxHeight()) {
                UiText("全屏查看", textAlign = TextAlign.Center)
            }
        }
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { clipboard.setText(AnnotatedString(state.result)) },
                enabled = state.result.isNotEmpty(), shape = RoundedCornerShape(24.dp),
                modifier = Modifier.weight(1f).heightIn(min = 56.dp).fillMaxHeight()) {
                UiText("复制 Markdown", textAlign = TextAlign.Center)
            }
            Box(Modifier.weight(1f).heightIn(min = 56.dp).fillMaxHeight()) {
                OutlinedButton(onClick = { moreActions = true }, shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.fillMaxSize()) {
                    UiText("更多操作", textAlign = TextAlign.Center)
                }
                DropdownMenu(expanded = moreActions, onDismissRequest = { moreActions = false },
                    modifier = Modifier.widthIn(min = 220.dp).clip(RoundedCornerShape(16.dp))) {
                    DropdownMenuItem(text = { UiText("HTML 预览") }, enabled = htmlReady && !htmlBusy,
                        modifier = Modifier.heightIn(min = 52.dp),
                        onClick = {
                            moreActions = false; htmlBusy = true
                            scope.launch {
                                try { model.htmlForCurrentResult(theme = previewTheme)?.let(onHtmlPreview) }
                                catch (_: Exception) { model.reportHtmlFailure("HTML 预览生成失败。") }
                                finally { htmlBusy = false }
                            }
                        })
                    DropdownMenuItem(text = { UiText("浏览器打开") }, enabled = htmlReady && !htmlBusy,
                        modifier = Modifier.heightIn(min = 52.dp),
                        onClick = {
                            moreActions = false; htmlBusy = true
                            scope.launch {
                                try {
                                    model.browserHtmlUri()?.let { uri ->
                                        try { HtmlBrowser.open(context, uri) }
                                        catch (_: Exception) {
                                            model.reportHtmlFailure("浏览器可能不支持直接打开此文件。可使用 HTML 预览，或保存 HTML 后用支持本地文件的浏览器打开。")
                                        }
                                    }
                                } finally { htmlBusy = false }
                            }
                        })
                    DropdownMenuItem(text = { UiText("保存 HTML") }, enabled = htmlReady && !htmlBusy,
                        modifier = Modifier.heightIn(min = 52.dp),
                        onClick = {
                            moreActions = false; htmlBusy = true
                            scope.launch {
                                try {
                                    if (model.prepareHtmlExport()) htmlExportLauncher.launch("AIReader-阅读报告.html")
                                } finally { htmlBusy = false }
                            }
                        })
                    HorizontalDivider()
                    DropdownMenuItem(text = { UiText("分享结果") }, enabled = state.result.isNotEmpty(),
                        modifier = Modifier.heightIn(min = 52.dp), onClick = {
                        moreActions = false
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, state.result)
                        }
                        try { context.startActivity(Intent.createChooser(send, context.uiString("分享阅读结果"))) }
                        catch (_: Exception) { model.reportShareFailure() }
                    })
                    DropdownMenuItem(text = { UiText("保存 Markdown") }, enabled = state.result.isNotEmpty(),
                        modifier = Modifier.heightIn(min = 52.dp), onClick = {
                        moreActions = false
                        if (model.prepareMarkdownExport()) exportLauncher.launch("AIReader-report.md")
                    })
                    HorizontalDivider()
                    DropdownMenuItem(text = { UiText("清空 Markdown") }, enabled = !active && state.result.isNotEmpty(),
                        modifier = Modifier.heightIn(min = 52.dp),
                        onClick = { moreActions = false; confirmClearResult = true })
                }
            }
        }
        if (htmlBusy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        UiText("阅读字号：${state.htmlFontSizePx}px", style = MaterialTheme.typography.bodySmall)
        ReadingFontSizeButtons(state.htmlFontSizePx, model::setHtmlFontSize)
        state.resultActionMessage?.let { UiText(it, style = MaterialTheme.typography.bodySmall) }
        } }
        finalPreview?.let { request ->
            FinalRequestPreviewDialog(request, onDismiss = { finalPreview = null })
        }
    }
    when (configSheet) {
        ReaderConfigSheet.MODEL -> ModelReasoningSheet(state, model, onDismiss = { configSheet = null },
            reasoningEnabled = !active)
        ReaderConfigSheet.MODE -> ReaderModeSheet(state, onDismiss = { configSheet = null }) { mode ->
            val changed = mode.id != state.selectedModeId
            configSheet = null
            if (changed) model.selectMode(mode.id) { success ->
                if (success) onModeSelected()
            }
        }
        null -> Unit
    }
    if (showPreprocessSettings) PreprocessSettingsDialog(state.preprocessOptions,
        onSave = { model.savePreprocessOptions(it); showPreprocessSettings = false },
        onDismiss = { showPreprocessSettings = false })
    preview?.let { processed ->
        PreviewDialog(processed, state.article.length, onDismiss = { preview = null })
    }
    if (showUsageGuide) AlertDialog(onDismissRequest = { showUsageGuide = false },
        title = { UiText("使用说明") },
        text = { Text(USAGE_GUIDE_TEXT, modifier = Modifier.heightIn(max = 450.dp)
            .verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = { showUsageGuide = false }) { UiText("知道了") } })
    if (splitOpen && !active) ArticleSplitSheet(draft, dismiss = { splitOpen = false }) { result ->
        if (model.confirmSplit(draft, result)) {
            splitOpen = false
            onArticleNotice(context.getString(R.string.split_success, result.parts.size))
        }
    }
    pendingClear?.takeIf { it === draft && !active }?.let { document ->
        ConfirmModeActionDialog(context.uiString("清空文章"),
            stringResource(R.string.split_clear_message, document.parts.size),
            onConfirm = {
                pendingClear = null
                restore.clearError()
                leaveArticleEditor()
                model.clearArticle(document)
            },
            onDismiss = { pendingClear = null })
    }
    when (val importing = state.documentImport) {
        is DocumentImportState.ChoosingEncoding -> DocumentEncodingSheet(importing, model::cancelDocumentImport) { selection, encoding ->
            model.applyDocumentEncoding(importing, selection, encoding)
        }
        is DocumentImportState.EpubExtracting -> DocumentImportProgress(
            if (importing.cancelling) R.string.epub_cancelling_extract else R.string.epub_extracting,
            if (importing.cancelling) null else ({ model.cancelEpubExtraction(importing) }))
        is DocumentImportState.LongDocument -> when {
            importing.validating -> DocumentImportProgress(R.string.epub_validating_split) {
                model.dismissImportedSplit(importing)
            }
            importing.splitting -> ImportedDocumentSplitSheet(importing.prepared,
                { model.dismissImportedSplit(importing) }, importing.settings) { result ->
                model.importSplitDocument(importing, result)
            }
            else -> LongDocumentDialog(importing.prepared, onSplit = { model.splitImportedDocument(importing) },
                onDirect = { model.importLongDocumentDirectly(importing) }, onCancel = model::cancelDocumentImport)
        }
        is DocumentImportState.Confirming -> {
            val expected = importing.expected
            val message = when {
                importing.reread && expected.segmented -> stringResource(R.string.doc_encoding_replace_parts, expected.parts.size)
                importing.reread -> stringResource(R.string.doc_encoding_replace_edited)
                expected.segmented -> stringResource(R.string.document_import_replace_segments, expected.parts.size)
                importing.epub != null && expected.documentSource?.edited == true -> stringResource(R.string.epub_replace_edits)
                else -> stringResource(R.string.document_import_replace_body)
            }
            val title = if (importing.reread) R.string.doc_encoding_replace_title else R.string.document_import_replace_title
            ConfirmModeActionDialog(stringResource(title), message,
                onConfirm = { model.confirmDocumentImport(importing) },
                onDismiss = { model.dismissDocumentReplacement(importing) },
                confirmLabel = stringResource(R.string.document_import_replace_confirm),
                extraMessage = if (importing.replacesMarkdown) stringResource(R.string.document_import_replace_markdown) else null)
        }
        else -> Unit
    }
    if (confirmReplaceMarkdown) ConfirmModeActionDialog("替换当前 Markdown？",
        if (state.markdownSource == MarkdownSource.EDITED_AI)
            "当前 Markdown 已被手动修改。重新生成将替换当前内容，是否继续？"
        else "当前 Markdown 是手动输入的内容。新生成结果将替换当前 Markdown，是否继续？",
        onConfirm = { confirmReplaceMarkdown = false; keyboard?.hide(); model.startReading(confirmedOverwrite = true) },
        onDismiss = { confirmReplaceMarkdown = false })
    if (confirmClearResult) ConfirmModeActionDialog("清空 Markdown？", "这会清除当前 Markdown，不影响文章和提示词。",
        onConfirm = { model.clearResult(); confirmClearResult = false },
        onDismiss = { confirmClearResult = false })
}

@Composable
internal fun ReaderActionRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

private enum class ReaderConfigSheet { MODEL, MODE }

private val USAGE_GUIDE_TEXT = """【】具体步骤
设置api
常用选项或高级选项，选择一个模式
输入文章内容
点击 「开始阅读」

【】重要参数
「文章预处理设置」，每组自然段数，默认3，即合并3段为一段。可以自定义。数值越大，阅读越快。

【】技巧
复制文字后，下拉通知栏，点击 快捷阅读通知

【】技巧 2
如果你没有api，点击「预览最终发送内容」，点击「复制完整内容」，粘贴到其它AI客户端的 聊天对话框"""

@Composable
private fun FinalRequestPreviewDialog(request: FinalRequestPreview, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().fillMaxHeight(0.86f)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                UiText("预览最终发送内容", style = MaterialTheme.typography.titleLarge)
                androidx.compose.material3.Text(request.userMessage,
                    modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { clipboard.setText(AnnotatedString(request.userMessage)) }) { UiText("复制完整内容") }
                    TextButton(onClick = onDismiss) { UiText("关闭") }
                }
            }
        }
    }
}

@Composable
private fun PreprocessSettingsDialog(initial: PreprocessOptions, onSave: (PreprocessOptions) -> Unit,
                                     onDismiss: () -> Unit) {
    var enabled by remember(initial) { mutableStateOf(initial.enabled) }
    var paraOnce by remember(initial) { mutableStateOf(initial.paraOnce.toString()) }
    var detectTitles by remember(initial) { mutableStateOf(initial.detectTitles) }
    var detectLists by remember(initial) { mutableStateOf(initial.detectNumberedLists) }
    val count = paraOnce.toIntOrNull()
    val validCount = count?.let { it in 1..100 } == true
    AlertDialog(onDismissRequest = onDismiss, title = { UiText("文章预处理") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    UiText("启用预处理")
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
                OutlinedTextField(value = paraOnce, onValueChange = { paraOnce = it },
                    label = { UiText("每组自然段数（1–100）") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = !validCount, modifier = Modifier.fillMaxWidth())
                UiText("例如设为 3，则每 3 个自然段合并为 1 段。",
                    style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    UiText("自动识别标题")
                    Switch(checked = detectTitles, onCheckedChange = { detectTitles = it })
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    UiText("自动识别编号列表")
                    Switch(checked = detectLists, onCheckedChange = { detectLists = it })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(PreprocessOptions(enabled, count ?: initial.paraOnce, detectTitles, detectLists))
            }, enabled = validCount) { UiText("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { UiText("取消") } })
}

@Composable
private fun PreviewDialog(processed: String, originalLength: Int, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().fillMaxHeight(0.82f)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                UiText("预览处理结果", style = MaterialTheme.typography.titleLarge)
                UiText("处理前：$originalLength 字符 · 处理后：${processed.length} 字符")
                androidx.compose.material3.Text(processed, modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { clipboard.setText(AnnotatedString(processed)) }) { UiText("复制预处理结果") }
                    TextButton(onClick = onDismiss) { UiText("关闭") }
                }
            }
        }
    }
}

private enum class PromptCategory { CUSTOM, BUILT_IN }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModesPage(state: ReaderState,
                      category: PromptCategory, onCategoryChange: (PromptCategory) -> Unit,
                      customScroll: LazyListState, builtInScroll: LazyListState,
                      builtInGroupsExpanded: MutableMap<PromptGroup, Boolean>,
                      onGroupExpanded: (PromptGroup, Boolean) -> Unit,
                      focusModeId: String?, onFocusHandled: () -> Unit,
                      onEdit: (String) -> Unit, onAdd: () -> Unit,
                      onRestore: (String) -> Unit, onDelete: (String) -> Unit,
                      modifier: Modifier) {
    var pendingRestore by remember { mutableStateOf<ReadingMode?>(null) }
    var pendingDelete by remember { mutableStateOf<ReadingMode?>(null) }
    val modes = state.modes.filter { it.builtIn == (category == PromptCategory.BUILT_IN) }
    val listState = if (category == PromptCategory.CUSTOM) customScroll else builtInScroll
    val grouped = if (category == PromptCategory.BUILT_IN)
        modes.groupBy { AdvancedPromptRegistry.groupOf(it.id) } else emptyMap()
    LaunchedEffect(focusModeId, category, modes) {
        if (focusModeId != null) {
            val index = if (category == PromptCategory.BUILT_IN) {
                val group = AdvancedPromptRegistry.groupOf(focusModeId)
                onGroupExpanded(group, true)
                val preceding = PromptGroup.entries.takeWhile { it != group }.sumOf {
                    1 + if (builtInGroupsExpanded[it] == true) grouped[it].orEmpty().size else 0
                }
                preceding + 1 + grouped[group].orEmpty().indexOfFirst { it.id == focusModeId }
            } else modes.indexOfFirst { it.id == focusModeId }
            if (index >= 0) {
                if (category == PromptCategory.BUILT_IN)
                    snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it > index }
                if (listState.layoutInfo.visibleItemsInfo.none { it.key == focusModeId })
                    listState.scrollToItem(index)
                onFocusHandled()
            }
        }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            SegmentedButton(
                selected = category == PromptCategory.CUSTOM,
                onClick = { onCategoryChange(PromptCategory.CUSTOM) },
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)
            ) { UiText("我的自定义", maxLines = 2, overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center) }
            SegmentedButton(
                selected = category == PromptCategory.BUILT_IN,
                onClick = { onCategoryChange(PromptCategory.BUILT_IN) },
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2)
            ) { UiText("内置提示词", maxLines = 2, overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center) }
        }
        if (modes.isEmpty() && category == PromptCategory.CUSTOM) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    UiText("还没有自定义提示词", style = MaterialTheme.typography.titleMedium)
                    UiText("你可以创建自己的阅读提示词，在阅读页面中选择使用。",
                        style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                }
            }
        } else {
            LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth(), state = listState,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(vertical = 4.dp)) {
                if (category == PromptCategory.BUILT_IN) {
                    PromptGroup.entries.forEach { group ->
                        val groupModes = grouped[group].orEmpty()
                        item(key = "group_${group.name}") {
                            OutlinedCard(Modifier.fillMaxWidth()) {
                                Row(Modifier.fillMaxWidth().clickable {
                                    onGroupExpanded(group, builtInGroupsExpanded[group] != true)
                                }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    UiText("${group.title}（${groupModes.size}）",
                                        style = MaterialTheme.typography.titleMedium,
                                        modifier = Modifier.weight(1f))
                                    ExpandCollapseArrow(builtInGroupsExpanded[group] == true)
                                }
                            }
                        }
                        if (builtInGroupsExpanded[group] == true) items(groupModes, key = { it.id }) { mode ->
                            ModeCard(mode, onEdit, onRestore = { pendingRestore = mode }, onDelete = null)
                        }
                    }
                } else items(modes, key = { it.id }) { mode ->
                    ModeCard(mode, onEdit, onRestore = null,
                        onDelete = { pendingDelete = mode })
                }
            }
        }
        Button(onClick = onAdd, modifier = Modifier.fillMaxWidth()) {
            UiText("＋ 新增自定义提示词")
        }
    }
    pendingRestore?.let { mode ->
        ConfirmModeActionDialog("恢复默认提示词？", "将从 APK 内置文件恢复“${mode.name}”的名称和提示词正文。",
            onConfirm = { onRestore(mode.id); pendingRestore = null },
            onDismiss = { pendingRestore = null })
    }
    pendingDelete?.let { mode ->
        ConfirmModeActionDialog("删除自定义提示词？", "将删除“${mode.name}”。此操作不可撤销。",
            onConfirm = { onDelete(mode.id); pendingDelete = null },
            onDismiss = { pendingDelete = null })
    }
}

@Composable
internal fun ConfirmModeActionDialog(title: String, message: String,
                                    onConfirm: () -> Unit, onDismiss: () -> Unit,
                                    confirmLabel: String = "确认", extraMessage: String? = null) {
    AlertDialog(onDismissRequest = onDismiss, title = { UiText(title) }, text = {
        if (extraMessage == null) UiText(message) else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            UiText(message)
            UiText(extraMessage)
        }
    },
        confirmButton = { TextButton(onClick = onConfirm) { UiText(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { UiText("取消") } })
}

@Composable
private fun ModeCard(mode: ReadingMode, onEdit: (String) -> Unit,
                     onRestore: (() -> Unit)?, onDelete: (() -> Unit)?) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            androidx.compose.material3.Text(mode.name, style = MaterialTheme.typography.titleMedium)
            Row {
                TextButton(onClick = { onEdit(mode.id) }) { UiText("编辑") }
                if (onRestore != null) TextButton(onClick = onRestore) { UiText("恢复默认") }
                if (onDelete != null) TextButton(onClick = onDelete) { UiText("删除") }
            }
        }
    }
}

@Composable
private fun ModeEditor(name: String, prompt: String,
                       onNameChange: (String) -> Unit, onPromptChange: (String) -> Unit,
                       saving: Boolean, onSavingChange: (Boolean) -> Unit,
                       onSave: suspend (String, String) -> String?,
                       onSaved: (String) -> Unit, onCancel: () -> Unit, onRestore: (() -> Unit)?,
                       onDelete: (() -> Unit)?, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    var confirmRestore by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(value = name, onValueChange = onNameChange, label = { UiText("模式名称") },
            modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = prompt, onValueChange = onPromptChange, label = { UiText("提示词") },
            modifier = Modifier.fillMaxWidth().height(360.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                onSavingChange(true)
                scope.launch {
                    try {
                        onSave(name, prompt)?.let(onSaved)
                    } finally {
                        onSavingChange(false)
                    }
                }
            }, enabled = !saving && name.isNotBlank() && prompt.isNotBlank()) { UiText("保存") }
            OutlinedButton(onClick = onCancel, enabled = !saving) { UiText("取消") }
        }
        if (onRestore != null) OutlinedButton(onClick = { confirmRestore = true }, enabled = !saving) { UiText("恢复默认") }
        if (onDelete != null) TextButton(onClick = { confirmDelete = true }, enabled = !saving) { UiText("删除此提示词") }
    }
    if (confirmRestore && onRestore != null) ConfirmModeActionDialog("恢复默认提示词？",
        "将从 APK 内置文件恢复原始提示词；未保存的编辑内容会丢失。",
        onConfirm = { confirmRestore = false; onRestore() },
        onDismiss = { confirmRestore = false })
    if (confirmDelete && onDelete != null) ConfirmModeActionDialog("删除自定义提示词？",
        "此模式将被删除，未保存的编辑内容也会丢失。",
        onConfirm = { confirmDelete = false; onDelete() },
        onDismiss = { confirmDelete = false })
}
