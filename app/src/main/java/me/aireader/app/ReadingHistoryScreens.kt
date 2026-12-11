package me.aireader.app

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
private fun historyTime(timestamp: Long): String {
    val locale = LocalContext.current.resources.configuration.locales[0]
    return remember(timestamp, locale) {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(timestamp))
    }
}

@Composable
fun ReadingHistoryListScreen(state: ReadingHistoryState, model: ReadingHistoryViewModel,
                             onOpen: (String) -> Unit, onSuccessNotice: (String) -> Unit,
                             modifier: Modifier = Modifier) {
    var selected by remember { mutableStateOf(setOf<String>()) }
    var confirmBatch by remember { mutableStateOf(false) }
    var confirmClearAll by remember { mutableStateOf(false) }
    val currentIds = state.summaries.mapTo(HashSet<String>()) { it.id }
    val visibleSelected = selected.intersect(currentIds)
    Column(modifier) {
        OutlinedTextField(state.query, model::search, label = { UiText("搜索标题或阅读模式") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { confirmBatch = true }, enabled = visibleSelected.isNotEmpty()) {
                UiText("删除选中（${visibleSelected.size}）")
            }
            TextButton(onClick = { confirmClearAll = true }, enabled = state.totalCount > 0) {
                UiText("清空全部历史")
            }
        }
        state.message?.let { UiText(it, color = MaterialTheme.colorScheme.error) }
        if (state.summaries.isEmpty()) {
            UiText(if (state.query.isBlank()) "还没有阅读历史。成功生成报告后会自动保存在本机。"
                else "没有找到匹配的阅读历史。", modifier = Modifier.padding(16.dp))
        } else {
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 16.dp)) {
                items(state.summaries, key = { it.id }) { row ->
                    ElevatedCard(Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth()) {
                            Checkbox(checked = row.id in visibleSelected,
                                onCheckedChange = { checked -> selected = if (checked) selected + row.id else selected - row.id })
                            Column(Modifier.weight(1f).clickable { onOpen(row.id) }.padding(12.dp)) {
                                androidx.compose.material3.Text(row.title, style = MaterialTheme.typography.titleMedium,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                UiText(historyTime(row.createdAt), style = MaterialTheme.typography.bodySmall)
                                androidx.compose.material3.Text("${row.readingModeName} · ${row.modelId}",
                                    style = MaterialTheme.typography.bodySmall, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                                androidx.compose.material3.Text(row.preview, maxLines = 3, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        }
    }
    if (confirmBatch) AlertDialog(onDismissRequest = { confirmBatch = false },
        title = { UiText("删除选中的 ${visibleSelected.size} 条历史？") },
        text = { UiText("删除后无法恢复。不会影响提示词、API 配置和其他阅读记录。") },
        confirmButton = { TextButton(onClick = {
            model.deleteMany(visibleSelected) { success ->
                if (success) {
                    selected -= visibleSelected
                    onSuccessNotice("已删除")
                }
            }
            confirmBatch = false
        }) { UiText("删除") } },
        dismissButton = { TextButton(onClick = { confirmBatch = false }) { UiText("取消") } })
    if (confirmClearAll) AlertDialog(onDismissRequest = { confirmClearAll = false },
        title = { UiText("确定清空全部阅读历史？") },
        text = { UiText("将删除数据库中的所有阅读报告及保存的文章原文，无法恢复。") },
        confirmButton = { TextButton(onClick = {
            model.clearAll { success ->
                if (success) {
                    selected = emptySet()
                    onSuccessNotice("清空完成")
                }
            }
            confirmClearAll = false
        }) { UiText("清空全部") } },
        dismissButton = { TextButton(onClick = { confirmClearAll = false }) { UiText("取消") } })
}

@Composable
fun ReadingHistoryDetailScreen(state: ReadingHistoryState, model: ReadingHistoryViewModel,
                               onBack: () -> Unit, onPreviewHtml: (String) -> Unit,
                               fontSizePx: Int, onSuccessNotice: (String) -> Unit, modifier: Modifier = Modifier) {
    val record = state.detail
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val scrollState = rememberLazyListState()
    var showOriginal by remember { mutableStateOf(false) }
    var showFinalMessage by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var titleDraft by remember(record?.id, rename) { mutableStateOf(record?.title.orEmpty()) }
    var confirmDelete by remember { mutableStateOf(false) }
    var exportingHtml by remember { mutableStateOf(false) }
    var openingBrowser by remember { mutableStateOf(false) }
    val markdownLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) {
        model.completeMarkdownExport(it)
    }
    val htmlLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/html")) {
        model.completeHtmlExport(it)
    }
    if (state.loadingDetail) {
        Box(modifier) { CircularProgressIndicator() }
        return
    }
    if (record == null) {
        Box(modifier.padding(16.dp)) { UiText(state.message ?: "找不到这条阅读历史。") }
        return
    }
    MarkdownResult(record.markdownResult, scrollState, streaming = false, fontSizePx = fontSizePx, modifier = modifier,
        header = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = onBack) { UiText("← 返回阅读历史") }
        androidx.compose.material3.Text(record.title, style = MaterialTheme.typography.titleLarge, maxLines = 2,
            overflow = TextOverflow.Ellipsis)
        androidx.compose.material3.Text("${historyTime(record.createdAt)} · ${record.readingModeName} · ${record.modelId}",
            style = MaterialTheme.typography.bodySmall)
        androidx.compose.material3.Text(context.getString(R.string.ui_dyn_api_profile, record.apiConfigName),
            style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { rename = true }) { UiText("重命名") }
            if (record.originalArticle != null) TextButton(onClick = { showOriginal = true }) { UiText("查看原文") }
            TextButton(onClick = { confirmDelete = true }) { UiText("删除") }
        }
        TextButton(onClick = { showFinalMessage = true }) { UiText("查看最终发送内容") }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { clipboard.setText(AnnotatedString(record.markdownResult)) }) { UiText("复制MD") }
            TextButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, record.markdownResult)
                }
                try { context.startActivity(Intent.createChooser(send, context.uiString("分享阅读报告"))) }
                catch (_: Exception) { model.reportFailure("无法打开分享面板。") }
            }) { UiText("分享MD") }
            TextButton(onClick = {
                model.prepareMarkdownExport(record.markdownResult)
                markdownLauncher.launch("AIReader-history.md")
            }) { UiText("保存 MD") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { onPreviewHtml(record.markdownResult) }) { UiText("HTML 预览") }
            TextButton(onClick = {
                exportingHtml = true
                scope.launch {
                    try {
                        if (model.prepareHtmlExport(record.markdownResult, fontSizePx)) {
                            htmlLauncher.launch("AIReader-history.html")
                        }
                    } finally { exportingHtml = false }
                }
            }, enabled = !exportingHtml) { UiText(if (exportingHtml) "转换中…" else "保存 HTML") }
        }
        TextButton(onClick = {
            openingBrowser = true
            scope.launch {
                try {
                    model.browserHtmlUri(record.markdownResult, fontSizePx)?.let { uri ->
                        try { HtmlBrowser.open(context, uri) }
                        catch (_: Exception) {
                            model.reportFailure("浏览器可能不支持直接打开此文件。可使用 HTML 预览，或保存 HTML 后用支持本地文件的浏览器打开。")
                        }
                    }
                } finally { openingBrowser = false }
            }
        }, enabled = !openingBrowser) { UiText(if (openingBrowser) "转换中…" else "浏览器打开") }
        state.message?.let { UiText(it, color = MaterialTheme.colorScheme.error) }
        HorizontalDivider()
    } })
    if (showOriginal && record?.originalArticle != null) HistoryTextDialog(
        title = "原始文章", content = record.originalArticle, copyLabel = "复制原文",
        copiedMessage = "原文已复制", onDismiss = { showOriginal = false })
    if (showFinalMessage && record != null) HistoryTextDialog(
        title = "最终发送内容",
        content = record.finalUserMessage ?: "该历史记录未保存最终发送内容。",
        copyLabel = if (record.finalUserMessage == null) null else "复制全部内容",
        copiedMessage = "最终发送内容已复制", onDismiss = { showFinalMessage = false })
    if (rename && record != null) AlertDialog(onDismissRequest = { rename = false },
        title = { UiText("修改历史标题") },
        text = { OutlinedTextField(titleDraft, { titleDraft = it }, label = { UiText("标题") }) },
        confirmButton = { TextButton(onClick = {
            model.rename(record.id, titleDraft)
            rename = false
        }, enabled = titleDraft.isNotBlank()) { UiText("保存") } },
        dismissButton = { TextButton(onClick = { rename = false }) { UiText("取消") } })
    if (confirmDelete && record != null) AlertDialog(onDismissRequest = { confirmDelete = false },
        title = { UiText("删除这条阅读历史？") },
        text = { UiText("将删除报告及保存的文章原文，无法恢复。") },
        confirmButton = { TextButton(onClick = {
            model.delete(record.id) { success ->
                if (success) {
                    onBack()
                    onSuccessNotice("已删除")
                }
            }
            confirmDelete = false
        }) { UiText("删除") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { UiText("取消") } })
}

@Composable
private fun HistoryTextDialog(title: String, content: String, copyLabel: String?,
                              copiedMessage: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    AlertDialog(onDismissRequest = onDismiss, title = {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            UiText(title, modifier = Modifier.weight(1f))
            if (copyLabel != null) TextButton(onClick = {
                clipboard.setText(AnnotatedString(content))
                Toast.makeText(context, context.uiString(copiedMessage), Toast.LENGTH_SHORT).show()
            }) { UiText(copyLabel) }
        }
    }, text = { androidx.compose.material3.Text(content,
        modifier = Modifier.fillMaxWidth().heightIn(max = 500.dp).verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = onDismiss) { UiText("关闭") } })
}
