package me.aireader.app

import android.graphics.Typeface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun FontSettingsScreen(repository: FontRepository, snapshot: FontSnapshot, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<Pair<String, Typeface>?>(null) }
    var pendingDelete by remember { mutableStateOf<ImportedFont?>(null) }
    val selected = snapshot.fonts.firstOrNull { it.id == snapshot.activeId }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            message = try {
                repository.import(uri)
                "字体已导入，请预览后选择使用。"
            } catch (error: Exception) { error.message ?: "字体导入失败。" }
            busy = false
        }
    }

    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                UiText("当前字体", style = MaterialTheme.typography.titleLarge)
                UiText(selected?.name ?: "系统默认字体")
                OutlinedButton(onClick = { scope.launch {
                    busy = true
                    message = try {
                        if (repository.activate(null)) "已恢复系统默认字体。" else "恢复失败。"
                    } catch (_: Exception) { "恢复失败。" }
                    busy = false
                } }, enabled = selected != null && !busy) { UiText("恢复系统默认字体") }
            }
        }

        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                UiText("已导入字体", style = MaterialTheme.typography.titleLarge)
                if (snapshot.fonts.isEmpty()) {
                    UiText("还没有导入字体")
                    UiText("你可以导入本地 TTF 字体，在预览后选择使用。",
                        style = MaterialTheme.typography.bodyMedium)
                }
                snapshot.fonts.forEach { font ->
                    HorizontalDivider()
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        UiText(font.name, style = MaterialTheme.typography.titleMedium)
                        if (font.id == snapshot.activeId) UiText("使用中",
                            color = MaterialTheme.colorScheme.primary)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { scope.launch {
                                val face = withContext(Dispatchers.IO) { repository.load(font) }
                                if (face == null) message = "字体文件已损坏或丢失。"
                                else { preview = font.id to face; message = null }
                            } }, enabled = !busy) { UiText("预览") }
                            if (font.id != snapshot.activeId) TextButton(onClick = { scope.launch {
                                busy = true
                                message = try {
                                    if (repository.activate(font.id)) "已启用字体。"
                                    else "启用失败：字体文件已损坏或丢失。"
                                } catch (_: Exception) { "启用失败。" }
                                busy = false
                            } }, enabled = !busy) { UiText("使用此字体") }
                            TextButton(onClick = { pendingDelete = font }, enabled = !busy) { UiText("删除") }
                        }
                    }
                }
            }
        }

        preview?.let { (id, face) ->
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    UiText("字体预览", style = MaterialTheme.typography.titleLarge)
                    Text("阅读是一种与文字相处的方式。", fontFamily = FontFamily(face))
                    Text("AIReader · 中文 ABC 123", fontFamily = FontFamily(face))
                    snapshot.fonts.firstOrNull { it.id == id }?.let {
                        UiText(it.name, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        Button(onClick = { launcher.launch(arrayOf("*/*")) },
            enabled = !busy, modifier = Modifier.fillMaxWidth()) { UiText("＋ 导入 TTF 字体") }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.let { UiText(it, color = MaterialTheme.colorScheme.primary) }
    }

    pendingDelete?.let { font ->
        AlertDialog(onDismissRequest = { pendingDelete = null },
            title = { UiText("删除字体？") },
            text = { UiText(if (font.id == snapshot.activeId)
                "这款字体正在使用。删除成功后，将自动恢复系统默认字体。"
                else "删除后，该字体将从 AIReader 的本地字体列表中移除。") },
            confirmButton = { TextButton(onClick = {
                pendingDelete = null
                scope.launch {
                    busy = true
                    message = try {
                        if (repository.delete(font.id)) {
                            if (preview?.first == font.id) preview = null
                            "字体已删除。"
                        } else "删除失败。"
                    } catch (_: Exception) { "删除失败。" }
                    busy = false
                }
            }) { UiText("删除") } },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { UiText("取消") } })
    }
}
