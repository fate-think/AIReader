package me.aireader.app

import android.view.MotionEvent
import android.view.ViewGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.flow.first

@Composable
internal fun ReaderConfigurationCard(title: String, detail: String, icon: Int,
                                     expanded: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.48f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(painterResource(icon), contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                UiText(title, style = MaterialTheme.typography.titleMedium)
                UiText(detail, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ExpandCollapseArrow(expanded)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModelReasoningSheet(state: ReaderState, model: ReaderViewModel,
                                 onDismiss: () -> Unit, reasoningEnabled: Boolean) {
    val maxHeight = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp * 0.82f
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().heightIn(max = maxHeight)
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding().padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            UiText("模型与思考配置", style = MaterialTheme.typography.titleLarge)
            UiText("当前 API 配置", style = MaterialTheme.typography.titleMedium)
            if (state.apiProfiles.isEmpty()) UiText("暂无 API 配置")
            state.apiProfiles.forEach { profile ->
                val selected = profile.id == state.selectedApiProfileId
                Row(Modifier.fillMaxWidth().clickable(enabled = !selected) {
                    model.selectApiProfile(profile.id)
                }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = selected, onClick = null)
                    Column(Modifier.weight(1f).padding(start = 8.dp)) {
                        UiText(profile.name, style = MaterialTheme.typography.bodyLarge)
                        UiText(profile.config.modelId.ifBlank { "未配置模型" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            HorizontalDivider()
            UiText("思考强度", style = MaterialTheme.typography.titleMedium)
            ReasoningEffort.entries.forEach { effort ->
                Row(Modifier.fillMaxWidth().clickable(enabled = reasoningEnabled && state.globalApiSettingsReady) {
                    model.setReasoningEffortQuick(effort)
                }.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = state.globalApiSettings.reasoning.reasoningEffort == effort,
                        onClick = null, enabled = reasoningEnabled && state.globalApiSettingsReady)
                    UiText(effort.displayName, modifier = Modifier.padding(start = 8.dp))
                }
            }
            Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { UiText("完成") }
            Spacer(Modifier.height(8.dp))
        }
    }
}

private enum class ReaderModeTab(val label: String) {
    INFO("信息提取"), SUMMARY("常用总结"), ADVANCED("高级分类")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderModeSheet(state: ReaderState, onDismiss: () -> Unit,
                              onSelect: (ReadingMode) -> Unit) {
    val current = state.modes.firstOrNull { it.id == state.selectedModeId }
    val currentGroup = current?.takeIf { it.builtIn }?.let { AdvancedPromptRegistry.groupOf(it.id) }
    val initialTab = when (currentGroup) {
        PromptGroup.COMMON_ANALYSIS -> ReaderModeTab.SUMMARY
        PromptGroup.COMMON, null -> ReaderModeTab.INFO
        else -> ReaderModeTab.ADVANCED
    }
    var tab by remember { mutableStateOf(initialTab) }
    var openAdvanced by remember { mutableStateOf(currentGroup?.takeUnless {
        it == PromptGroup.COMMON || it == PromptGroup.COMMON_ANALYSIS
    }) }
    val listState = rememberLazyListState()
    val advancedGroups = PromptGroup.entries.filter {
        it != PromptGroup.COMMON && it != PromptGroup.COMMON_ANALYSIS
    }
    val contentHeight = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp * 0.82f
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    LaunchedEffect(tab) { listState.scrollToItem(0) }
    LaunchedEffect(current?.id, initialTab) {
        val target = when (initialTab) {
            ReaderModeTab.INFO -> if (current?.builtIn == false) {
                state.modes.count { it.builtIn && AdvancedPromptRegistry.groupOf(it.id) == PromptGroup.COMMON } +
                    1 + state.modes.filterNot { it.builtIn }.indexOfFirst { it.id == current.id }
            } else state.modes.filter { it.builtIn && AdvancedPromptRegistry.groupOf(it.id) == PromptGroup.COMMON }
                .indexOfFirst { it.id == current?.id }
            ReaderModeTab.SUMMARY -> state.modes.filter {
                it.builtIn && AdvancedPromptRegistry.groupOf(it.id) == PromptGroup.COMMON_ANALYSIS
            }.indexOfFirst { it.id == current?.id }
            ReaderModeTab.ADVANCED -> advancedGroups.indexOf(currentGroup) + 1 +
                state.modes.filter { it.builtIn && AdvancedPromptRegistry.groupOf(it.id) == currentGroup }
                    .indexOfFirst { it.id == current?.id }
        }
        if (target > 0) {
            snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it > target }
            if (tab == initialTab) listState.scrollToItem(target)
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        // Keep the expanded anchor independent of how many items the hosted list measures.
        Column(Modifier.testTag("readerModeSheet").fillMaxWidth().height(contentHeight)
            .navigationBarsPadding().padding(horizontal = 16.dp)) {
            UiText("选择阅读模式", style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(bottom = 12.dp))
            Surface(shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    UiText("当前阅读模式", style = MaterialTheme.typography.labelMedium)
                    UiText(current?.name ?: "未选择", style = MaterialTheme.typography.bodyLarge)
                }
            }
            Spacer(Modifier.height(12.dp))
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                ReaderModeTab.entries.forEachIndexed { index, item ->
                    SegmentedButton(selected = tab == item,
                        onClick = { tab = item; openAdvanced = null },
                        shape = SegmentedButtonDefaults.itemShape(index, ReaderModeTab.entries.size)) {
                        UiText(item.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            ReaderModeList(Modifier.fillMaxWidth().weight(1f), listState) {
                when (tab) {
                    ReaderModeTab.INFO -> {
                        items(state.modes.filter { it.builtIn &&
                            AdvancedPromptRegistry.groupOf(it.id) == PromptGroup.COMMON }, key = { it.id }) { mode ->
                            ReaderModeOption(mode, state.selectedModeId == mode.id) { onSelect(mode) }
                        }
                        item(key = "custom_header") {
                            UiText("我的自定义提示词", style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                        }
                        items(state.modes.filterNot { it.builtIn }, key = { it.id }) { mode ->
                            ReaderModeOption(mode, state.selectedModeId == mode.id) { onSelect(mode) }
                        }
                    }
                    ReaderModeTab.SUMMARY -> items(state.modes.filter { it.builtIn &&
                        AdvancedPromptRegistry.groupOf(it.id) == PromptGroup.COMMON_ANALYSIS },
                        key = { it.id }) { mode ->
                        ReaderModeOption(mode, state.selectedModeId == mode.id) { onSelect(mode) }
                    }
                    ReaderModeTab.ADVANCED -> advancedGroups.forEach { group ->
                        item(key = "group_${group.name}") {
                            Row(Modifier.fillMaxWidth().clickable {
                                openAdvanced = if (openAdvanced == group) null else group
                            }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                UiText(group.title, style = MaterialTheme.typography.titleSmall,
                                    modifier = Modifier.weight(1f))
                                ExpandCollapseArrow(openAdvanced == group)
                            }
                            HorizontalDivider()
                        }
                        if (openAdvanced == group) items(state.modes.filter { it.builtIn &&
                            AdvancedPromptRegistry.groupOf(it.id) == group }, key = { it.id }) { mode ->
                            ReaderModeOption(mode, state.selectedModeId == mode.id) { onSelect(mode) }
                        }
                    }
                }
            }
        }
    }
}

private object ReaderModeScrollBoundary : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) =
        Offset(0f, available.y)

    override suspend fun onPostFling(consumed: Velocity, available: Velocity) =
        Velocity(0f, available.y)
}

// Keep Material's pre-scroll, settle and direct drag outside the list's input root.
// Only the list crosses this boundary, so the handle and header still drag the sheet.
@Composable
private fun ReaderModeList(modifier: Modifier, state: LazyListState, items: LazyListScope.() -> Unit) {
    val latestItems = rememberUpdatedState(items)
    AndroidView(
        modifier = modifier,
        factory = { context ->
            object : AbstractComposeView(context) {
                init {
                    id = R.id.reader_mode_sheet_input_root
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }

                @Composable
                override fun Content() {
                    LazyColumn(
                        // Include gaps and bottom padding even when there is no scroll range.
                        modifier = Modifier.fillMaxWidth().testTag("readerModeList")
                            .pointerInput(Unit) {}.nestedScroll(ReaderModeScrollBoundary),
                        state = state,
                        contentPadding = PaddingValues(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        content = latestItems.value
                    )
                }

                override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                    val handled = super.dispatchTouchEvent(event)
                    if (handled && event.actionMasked == MotionEvent.ACTION_DOWN) {
                        // Deliver moves in Initial before the sheet's draggable sees Main.
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    return handled
                }
            }
        }
    )
}

@Composable
private fun ReaderModeOption(mode: ReadingMode, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick)
        .padding(vertical = 6.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null)
        UiText(mode.name, style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f).padding(start = 8.dp))
    }
}
