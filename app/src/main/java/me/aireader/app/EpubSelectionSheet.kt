package me.aireader.app

import android.view.MotionEvent
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import java.text.NumberFormat
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import me.aireader.app.epub.ChapterLength
import me.aireader.app.epub.ChapterStatus
import me.aireader.app.epub.EpubCompleteness
import me.aireader.app.epub.EpubError
import me.aireader.app.epub.EpubUnitSelection

private enum class EpubSheetExit { CANCEL, CONFIRM }
private val EpubSheetHorizontalPadding = 16.dp

@OptIn(ExperimentalMaterial3Api::class)
internal fun allowEpubSheetTransition(target: SheetValue): Boolean = target != SheetValue.Hidden

// Let the directory consume scrolling first, then keep its vertical remainder inside the sheet.
internal object EpubSheetScrollBoundary : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        Offset(0f, available.y)

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
        Velocity(0f, available.y)
}

// Material 3 1.3.2 settles even a zero-velocity post-fling. During that animation its
// draggable can take the next DOWN before the list reaches touch slop. Keep all scrollables
// in one child Compose root, without a nested-scroll bridge back to the sheet.
@Composable
private fun EpubSheetInputRoot(content: @Composable () -> Unit) {
    val currentContent = rememberUpdatedState(content)
    AndroidView(
        modifier = Modifier.fillMaxWidth().testTag("epubSelectionSheet"),
        factory = { context ->
            object : AbstractComposeView(context) {
                init {
                    id = R.id.epub_sheet_input_root
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }

                @Composable
                override fun Content() = currentContent.value()

                override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                    val handled = super.dispatchTouchEvent(event)
                    if (handled && event.actionMasked == MotionEvent.ACTION_DOWN) {
                        // AndroidView will deliver subsequent moves in Initial, before the sheet's Main pass.
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    return handled
                }
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun EpubSelectionSheet(
    controller: PendingEpubImport,
    state: PendingEpubState,
    onCancel: () -> Unit,
    onChooseAgain: () -> Unit,
    onConfirm: (EpubUnitSelection) -> Boolean
) {
    if (state == PendingEpubState.Idle) return
    var exit by remember { mutableStateOf<EpubSheetExit?>(null) }
    val latestCancel by rememberUpdatedState(onCancel)
    val sheet = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = ::allowEpubSheetTransition
    )
    ModalBottomSheet(
        sheetState = sheet,
        dragHandle = null,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = false),
        onDismissRequest = {},
        // Keep the safe-area padding inside the input root so no strip of the surface can drag.
        contentWindowInsets = { WindowInsets(0) }
    ) {
        // Read insets from the dialog, before AndroidView adjusts them to the child's bounds.
        // ModalBottomSheet already applies imePadding outside its surface.
        val ime = WindowInsets.ime
        val imeSource = WindowInsets.imeAnimationSource
        val imeTarget = WindowInsets.imeAnimationTarget
        val bottomInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
        val safeInsets = BottomSheetDefaults.windowInsets
            .union(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
            .union(WindowInsets.navigationBars)
        EpubSheetInputRoot {
            val keyboard = LocalSoftwareKeyboardController.current
            val focus = LocalFocusManager.current
            val density = LocalDensity.current
            fun cancel() {
                if (exit != null) return
                exit = EpubSheetExit.CANCEL
                focus.clearFocus()
                keyboard?.hide()
                latestCancel()
            }
            // Handle Back in the dialog before Material can animate towards Hidden.
            BackHandler {
                if (exit == null) {
                    if (ime.getBottom(density) > 0) keyboard?.hide() else cancel()
                }
            }
            // Include blank padding in hit testing, just as Material Surface does.
            BoxWithConstraints(Modifier.fillMaxWidth().pointerInput(Unit) {}
                .nestedScroll(EpubSheetScrollBoundary)
                .consumeWindowInsets(ime).windowInsetsPadding(safeInsets)
                .padding(top = 8.dp)) {
                when (state) {
                    is PendingEpubState.Loading -> Column(Modifier.fillMaxWidth()
                        .padding(horizontal = EpubSheetHorizontalPadding).padding(bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SheetHeading("选择章节", ::cancel)
                        Text(when (state.step) {
                            EpubLoadingStep.WAITING_FOR_PERMIT -> stringResource(R.string.epub_waiting_for_resources)
                            EpubLoadingStep.OPENING -> "正在打开电子书…"
                            EpubLoadingStep.VALIDATING -> "正在检查目录…"
                            EpubLoadingStep.LOADING_CHAPTERS -> "正在加载章节…"
                        }, style = MaterialTheme.typography.bodyMedium)
                        state.source.displayName?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        TextButton(onClick = ::cancel) { Text("取消") }
                    }
                    is PendingEpubState.Failed -> Column(Modifier.fillMaxWidth()
                        .padding(horizontal = EpubSheetHorizontalPadding).padding(bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SheetHeading("选择章节", ::cancel)
                        Text(state.issue.message(), color = MaterialTheme.colorScheme.error)
                        Button(onClick = {
                            if (exit == null) {
                                exit = EpubSheetExit.CANCEL
                                onChooseAgain()
                            }
                        }) { Text("重新选择文件") }
                    }
                    is PendingEpubState.Ready -> key(state.selection.version) {
                        val bottomSafeArea = bottomInsets.getBottom(density)
                        val imeBottom = ime.getBottom(density)
                        val imeSpace = (imeBottom - bottomSafeArea).coerceAtLeast(0)
                        val imeStart = (imeSource.getBottom(density) - bottomSafeArea).coerceAtLeast(0)
                        val imeEnd = (imeTarget.getBottom(density) - bottomSafeArea).coerceAtLeast(0)
                        // When an open keyboard changes height, keep the bars collapsed at both endpoints.
                        val collapsedAt = if (imeStart > 0 && imeEnd > 0) minOf(imeStart, imeEnd)
                            else maxOf(imeStart, imeEnd, imeSpace)
                        val veryCompact = maxHeight < with(density) { 240.sp.toDp() }
                        val singleToolbar = maxHeight < with(density) { 175.sp.toDp() }
                        // Choose the bars' container using the height available without the keyboard.
                        val controlsInList = constraints.maxHeight + imeSpace < with(density) { 430.sp.toPx().roundToInt() }
                        val controlsFraction = when {
                            veryCompact && imeSpace > 0 -> 0f
                            collapsedAt == 0 -> 1f
                            else -> (1f - imeSpace.toFloat() / collapsedAt).coerceIn(0f, 1f)
                        }
                        DirectoryContent(state.selection, controller, controlsInList, controlsFraction,
                            veryCompact, singleToolbar, ime, ::cancel) { request ->
                            if (exit == null) {
                                exit = EpubSheetExit.CONFIRM
                                if (onConfirm(request)) {
                                    focus.clearFocus()
                                    keyboard?.hide()
                                } else {
                                    exit = null
                                }
                            }
                        }
                    }
                    PendingEpubState.Idle -> Unit
                }
            }
        }
    }
}

@Composable
private fun SheetHeading(title: String, close: () -> Unit, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        TextButton(onClick = close, enabled = enabled, modifier = Modifier.testTag("closeEpubSelection")) {
            Text("关闭", maxLines = 1)
        }
    }
}

@Composable
private fun CollapsingEpubBar(
    heightFraction: Float,
    modifier: Modifier = Modifier,
    content: @Composable (enabled: Boolean) -> Unit
) {
    if (heightFraction == 0f) return
    val expanded = heightFraction == 1f
    val collapse = if (expanded) Modifier else Modifier
        .graphicsLayer {
            clip = true
            alpha = heightFraction
        }
        .layout { measurable, constraints ->
            val bar = measurable.measure(constraints)
            val height = (bar.height * heightFraction).roundToInt().coerceAtLeast(constraints.minHeight)
            layout(bar.width, height) { bar.placeRelative(0, 0) }
        }
        .clearAndSetSemantics { hideFromAccessibility() }
    Box(modifier.then(collapse)) {
        content(expanded)
    }
}

@Composable
private fun DirectoryContent(
    state: EpubSelectionState,
    controller: PendingEpubImport,
    controlsInList: Boolean,
    controlsFraction: Float,
    veryCompact: Boolean,
    singleToolbar: Boolean,
    ime: WindowInsets,
    cancel: () -> Unit,
    confirm: (EpubUnitSelection) -> Unit
) {
    // Keep projection independent of progress changes and avoid deriving a subtree per row.
    val projection = remember(state.index, state.query, state.onlySelected, state.selected, state.own,
        state.expanded, state.titles, state.statistics, state.supplements, state.choice) { state.projection() }
    val rows = remember(projection) { projection.rows() }
    val supplementRows = projection.visibleSupplements
    val rowKeys = remember(rows, supplementRows, state.version) {
        (rows.map { it.key } + supplementRows.map { EpubRowKey.Supplement(it.id) })
            .associateBy { it.stableKey(state.version) }
    }
    val latestKeys by rememberUpdatedState(rowKeys)
    val list = rememberLazyListState(state.scroll.directoryIndex, state.scroll.directoryOffset)
    val actionsList = rememberLazyListState(state.scroll.actionsIndex, state.scroll.actionsOffset)
    val numberFormat = remember { NumberFormat.getIntegerInstance() }
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    var unfilteredHeight by remember(configuration.screenWidthDp, configuration.orientation, density) {
        mutableIntStateOf(0)
    }
    // Keep the resting list height when filtering would make the expanded sheet shorter.
    val listHeight = when {
        state.searchTerm.isNotEmpty() -> Modifier.heightIn(min = with(density) { unfilteredHeight.toDp() })
        ime.getBottom(density) == 0 -> Modifier.onSizeChanged {
            if (ime.getBottom(density) == 0) unfilteredHeight = it.height
        }
        else -> Modifier
    }
    LaunchedEffect(list, state.version, state.presentation) {
        snapshotFlow {
            list.layoutInfo.visibleItemsInfo.mapNotNull { (it.key as? String)?.let(latestKeys::get) }
        }.collectLatest {
            delay(65)
            controller.setVisible(state.version, it, state.presentation)
        }
    }

    val query by rememberUpdatedState(state.query)
    val searchField = remember(controller) {
        movableContentOf<Modifier, Boolean> { modifier, narrow ->
            OutlinedTextField(
                value = query,
                onValueChange = controller::setQuery,
                placeholder = {
                    Text(if (narrow) "搜索章节" else "搜索章节标题",
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                trailingIcon = if (narrow || query.isEmpty()) null else ({
                    TextButton(onClick = { controller.setQuery("") }) { Text("清空", maxLines = 1) }
                }),
                singleLine = true, modifier = modifier.testTag("epubSearch")
            )
        }
    }
    Column(Modifier.fillMaxWidth().padding(bottom = if (veryCompact) 0.dp else 8.dp)) {
        val horizontalPadding = Modifier.padding(horizontal = EpubSheetHorizontalPadding)
        if (!controlsInList) {
            CollapsingEpubBar(controlsFraction, horizontalPadding) { enabled ->
                SheetHeading("选择章节", cancel, enabled)
            }
        }
        if (!singleToolbar) searchField(Modifier.fillMaxWidth().then(horizontalPadding), false)
        if (!controlsInList) {
            CollapsingEpubBar(controlsFraction, horizontalPadding) { enabled ->
                EpubActions(state, controller, projection, actionsList, enabled)
            }
        }
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f, fill = false).then(listHeight)
                .testTag("epubDirectory"),
            state = list, contentPadding = PaddingValues(horizontal = EpubSheetHorizontalPadding, vertical = 4.dp)
        ) {
            if (controlsInList) {
                item("epub-heading") {
                    CollapsingEpubBar(controlsFraction) { enabled -> SheetHeading("选择章节", cancel, enabled) }
                }
                item("epub-actions") {
                    CollapsingEpubBar(controlsFraction) { enabled ->
                        EpubActions(state, controller, projection, actionsList, enabled)
                    }
                }
            }
            if (veryCompact) item("epub-total") { EpubTotalText(state, controller, numberFormat) }
            item("epub-metadata") { EpubBookInfo(state, numberFormat) }
            if (state.searchTerm.isNotEmpty() && !state.onlySelected && projection.chapterHits.isNotEmpty()) {
                item("epub-search-scope") {
                    SecondaryText("选择匹配的父级章节时，将同时选择其可用子章节。")
                }
            }
            if (rows.isEmpty() && supplementRows.isEmpty()) {
                item("epub-empty") {
                    SecondaryText(when {
                        state.onlySelected && state.selected.unitIds.isEmpty() -> "尚未选择任何正文"
                        state.searchTerm.isNotEmpty() -> "未找到匹配的章节"
                        else -> "目录中没有可显示的章节"
                    })
                }
            }
            items(rows, key = { it.key.stableKey(state.version) }) { row ->
                DirectoryRow(row, row.key in state.statisticsInProgress, numberFormat,
                    resolving = row.resolving,
                    onChoose = { controller.toggleRow(row.key) },
                    onExpand = (row.key as? EpubRowKey.Chapter)?.let { key ->
                        { controller.toggleExpanded(key.id) }
                    })
            }
            if (!state.onlySelected || supplementRows.isNotEmpty()) {
                item("epub-supplement-heading") {
                    SupplementHeading(state, controller, supplementRows)
                }
            }
            items(supplementRows, key = { EpubRowKey.Supplement(it.id).stableKey(state.version) }) { item ->
                val rowKey = EpubRowKey.Supplement(item.id)
                DirectoryRow(EpubDirectoryRow(rowKey, item.title, 0,
                    if (state.supplementChosen(item.id)) EpubCheck.ON else EpubCheck.OFF,
                    selectable = true, statistic = state.statistics[rowKey] ?: EpubRowStatistic()),
                    rowKey in state.statisticsInProgress, numberFormat,
                    onChoose = { controller.toggleRow(rowKey) },
                    resolving = state.choice?.affectsSupplement(item.id) == true)
            }
        }
        HorizontalDivider(horizontalPadding)
        if (!veryCompact) {
            Box(horizontalPadding) { EpubTotalText(state, controller, numberFormat) }
        }
        Row(Modifier.fillMaxWidth().then(horizontalPadding), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (singleToolbar) searchField(Modifier.weight(2f), true)
            OutlinedButton(onClick = cancel, modifier = Modifier.weight(1f).testTag("cancelEpubSelection")) {
                Text("取消", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Button(onClick = {
                controller.savePosition(state.presentation, EpubScrollPosition(
                    list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset,
                    actionsList.firstVisibleItemIndex, actionsList.firstVisibleItemScrollOffset))
                confirm(state.selected)
            }, enabled = state.canConfirm,
                modifier = Modifier.weight(1f).testTag("confirmEpubSelection")) {
                Text("确认选择", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun EpubActions(
    state: EpubSelectionState,
    controller: PendingEpubImport,
    projection: EpubDirectoryProjection,
    listState: LazyListState,
    enabled: Boolean
) {
    LazyRow(Modifier.fillMaxWidth(), state = listState, userScrollEnabled = enabled,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!state.onlySelected) item("select-all") {
            val searching = state.searchTerm.isNotEmpty()
            val hasChapters = if (searching) projection.chapterHits.isNotEmpty() else state.index.entries.isNotEmpty()
            AssistChip(onClick = controller::selectAll,
                enabled = enabled && (hasChapters || projection.visibleSupplements.isNotEmpty()),
                label = { Text(if (searching) "全选搜索结果" else "全选", maxLines = 1) })
        }
        item("clear-selection") {
            AssistChip(onClick = controller::clearSelection,
                enabled = enabled && (state.selected.unitIds.isNotEmpty() || state.selecting),
                label = { Text("清除选择", maxLines = 1) })
        }
        if (!state.onlySelected && state.searchTerm.isEmpty() && state.index.expandable.isNotEmpty()) {
            item("expand") {
                AssistChip(onClick = controller::toggleAllExpanded, enabled = enabled, label = {
                    Text(if (state.expanded.containsAll(state.index.expandable)) "全部折叠" else "全部展开", maxLines = 1)
                })
            }
        }
        if (!state.retryTargets().isEmpty) item("retry-stats") {
            AssistChip(onClick = controller::retryVisibleStatistics, enabled = enabled && !state.retrying,
                label = { Text("重试可见统计", maxLines = 1) })
        }
        item("selected-only") {
            FilterChip(selected = state.onlySelected, onClick = controller::toggleOnlySelected, enabled = enabled,
                label = { Text("仅看已选", maxLines = 1) }, modifier = Modifier.testTag("epubSelectedOnly"))
        }
    }
}

@Composable
private fun EpubBookInfo(state: EpubSelectionState, number: NumberFormat) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(state.metadata.title.ifBlank { state.metadata.displayName }, style = MaterialTheme.typography.titleMedium,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        val authors = state.metadata.authors.filter(String::isNotBlank).joinToString("、")
        Text(listOf(authors, "EPUB", "目录共 ${number.format(state.index.entries.size)} 项")
            .filter(String::isNotEmpty).joinToString(" · "), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (state.fallback) SecondaryText("已使用备用目录。")
        if (state.globalWarning) SecondaryText("部分正文可能无法读取，仍可选择其他可用章节。")
    }
}

@Composable
private fun DirectoryRow(
    row: EpubDirectoryRow,
    counting: Boolean,
    number: NumberFormat,
    onChoose: () -> Unit,
    onExpand: (() -> Unit)? = null,
    resolving: Boolean = false
) {
    val isOwn = row.key is EpubRowKey.Own
    Row(Modifier.fillMaxWidth().padding(start = (row.depth.coerceAtMost(4) * 12).dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (!row.contextOnly) {
            TriStateCheckbox(state = when (row.check) {
                EpubCheck.OFF -> ToggleableState.Off
                EpubCheck.PARTIAL -> ToggleableState.Indeterminate
                EpubCheck.ON -> ToggleableState.On
            }, onClick = onChoose, enabled = row.selectable,
                modifier = Modifier.size(48.dp).semantics { contentDescription = row.title })
        }
        val label = if (resolving) "正在处理选择…" else row.statistic.label(counting, number)
        Column(Modifier.weight(1f).heightIn(min = 48.dp).clickable(enabled = row.selectable, onClick = onChoose)
            .padding(vertical = 4.dp), verticalArrangement = Arrangement.Center) {
            if (isOwn) {
                Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.secondaryContainer) {
                    Text(row.title, Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.labelMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            } else {
                Text(row.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (!row.contextOnly) SecondaryText(label)
        }
        if (row.canExpand && onExpand != null) {
            IconButton(onClick = onExpand, modifier = Modifier.size(48.dp).semantics {
                contentDescription = if (row.expanded) "折叠 ${row.title}" else "展开 ${row.title}"
            }) { ExpandCollapseArrow(row.expanded) }
        }
    }
}

@Composable
private fun SupplementHeading(
    state: EpubSelectionState, controller: PendingEpubImport, visible: List<EpubSupplementRow>
) {
    Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("未列入目录的正文", style = MaterialTheme.typography.titleSmall)
        when (val supplements = state.supplements) {
            EpubSupplements.Idle -> TextButton(onClick = controller::scanSupplements) { Text("查找未列入目录的正文") }
            EpubSupplements.Scanning -> {
                SecondaryText("正在查找补充正文…")
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            EpubSupplements.Failed -> TextButton(onClick = controller::scanSupplements) { Text("查找失败，重试") }
            is EpubSupplements.Found -> {
                if (!supplements.complete) SecondaryText("部分正文无法确认归属或读取。")
                if (supplements.entries.isEmpty() && supplements.complete) SecondaryText("未发现补充正文")
                if (visible.isNotEmpty() && !state.onlySelected) {
                    TextButton(onClick = controller::selectSupplements,
                        enabled = state.canSelectShownSupplements(visible)) { Text("选择显示的补充正文") }
                }
            }
        }
    }
}

@Composable
private fun EpubTotalText(state: EpubSelectionState, controller: PendingEpubImport, number: NumberFormat) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        val result = (state.total as? EpubTotal.Measured)?.value
        val totalLabel = when {
            state.selecting -> "正在处理选择…"
            result?.completeness == EpubCompleteness.COMPLETE -> "${number.format(result.displayCharacterCount)} 字"
            result?.completeness == EpubCompleteness.PARTIAL ->
                "已知 ${number.format(result.displayCharacterCount)} 字 · 选择不完整"
            result?.completeness == EpubCompleteness.NO_TEXT -> "选择没有正文"
            result != null -> "所选正文不可用或归属不明确"
            state.total == EpubTotal.Counting -> "正在计算合计…"
            state.total == EpubTotal.Failed -> "无法计算所选正文"
            else -> "尚未选择正文"
        }
        Text("已选 ${number.format(state.selected.unitIds.size)} 项 · $totalLabel",
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("epubSelectionTotal"))
        val capacityLabel = when (result?.capacityHint()) {
            EpubCapacityHint.EXCEEDS_TOTAL -> "所选正文超过单次导入容量，请减少选择内容。"
            EpubCapacityHint.NEEDS_SPLIT -> "所选正文超过单份编辑器容量，导入时需要切分。"
            EpubCapacityHint.SUGGEST_SPLIT -> "正文较长，建议切分后阅读。"
            null -> null
        }
        if (capacityLabel != null && !state.selecting) SecondaryText(capacityLabel)
        if (state.matchesCommitted) SecondaryText(stringResource(R.string.epub_same_selection))
        state.importIssue?.let { Text(stringResource(it.message), color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall) }
        when (state.notice) {
            EpubSelectionNotice.SOME_UNAVAILABLE -> SecondaryText("不可用或无正文的章节未加入选择。")
            EpubSelectionNotice.SELECTION_FAILED -> SecondaryText("无法完成这次选择，请重试或缩小范围。")
            EpubSelectionNotice.SELECTION_CHANGED -> SecondaryText("部分选择已失效，请检查后重新选择。")
            null -> Unit
        }
        if (state.total == EpubTotal.Failed && !state.selecting) {
            TextButton(onClick = controller::retryTotal) { Text("重试统计") }
        }
    }
}

@Composable
private fun SecondaryText(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun EpubRowStatistic.label(counting: Boolean, number: NumberFormat): String {
    val base = when (val value = length) {
        is ChapterLength.Counted -> "${number.format(value.displayCharacterCount)} 字"
        is ChapterLength.Partial -> "已知 ${number.format(value.known.displayCharacterCount)} 字 · 部分不可用"
        ChapterLength.Empty -> "无正文"
        else -> when {
            counting -> "计算中…"
            status == ChapterStatus.UNRELIABLE_BOUNDARY -> "正文范围不明确"
            status == ChapterStatus.ENCRYPTED -> "正文受保护"
            status == ChapterStatus.PARTIAL -> "部分正文不可用"
            readFailed || status == ChapterStatus.MISSING_RESOURCE -> "正文读取失败"
            length is ChapterLength.Failed || status in setOf(ChapterStatus.INVALID_TARGET, ChapterStatus.UNSUPPORTED) -> "章节不可用"
            status == ChapterStatus.NO_TEXT -> "无正文"
            else -> "待统计"
        }
    }
    return when {
        sharedStart -> "$base · 共享正文起点"
        boundaryWarning && length is ChapterLength.Counted -> "$base · 目录位置异常"
        else -> base
    }
}

private fun EpubError.message() = when (this) {
    EpubError.ACCESS -> "无法打开所选文件，请重新选择。"
    EpubError.INVALID_ARCHIVE -> "无法识别此 EPUB，文件格式可能有误或已损坏。"
    EpubError.INVALID_PACKAGE, EpubError.UNSUPPORTED -> "无法识别该 EPUB 文件。"
    EpubError.LIMIT -> "EPUB 文件超过当前支持的容量限制。"
    EpubError.ENCRYPTED -> "此电子书包含受保护的正文，暂无法导入。"
    EpubError.STALE_SELECTION -> "目录已更新，请重新选择章节。"
    EpubError.CLOSED -> "电子书会话已关闭，请重新选择。"
    else -> "无法读取有效的 EPUB 目录。"
}
