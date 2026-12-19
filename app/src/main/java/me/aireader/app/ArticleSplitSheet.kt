package me.aireader.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private val SplitIssue.label: Int get() = when (this) {
    SplitIssue.INVALID_NUMBER -> R.string.split_invalid_number
    SplitIssue.TARGET_TOO_LARGE -> R.string.split_target_large
    SplitIssue.PART_LIMIT -> R.string.split_limit
    SplitIssue.TOO_LITTLE_CONTENT -> R.string.split_insufficient
    SplitIssue.TOO_LARGE -> R.string.split_too_large
}

@Composable
internal fun ArticleSplitSheet(document: ArticleDocument, dismiss: () -> Unit, confirm: (ArticleSplitResult) -> Unit) {
    SplitSettingsSheet(document, document.totalLength, readText = document::fullText,
        dismiss = dismiss, confirm = confirm)
}

@Composable
internal fun ImportedDocumentSplitSheet(prepared: PreparedDocument, dismiss: () -> Unit,
                                       confirm: (ArticleSplitResult) -> Unit) {
    SplitSettingsSheet(prepared, prepared.text.length.toLong(), readText = { prepared.text },
        importedName = prepared.source.displayName ?: stringResource(R.string.document_import_untitled),
        dismiss = dismiss, confirm = confirm)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SplitSettingsSheet(source: Any, length: Long, readText: () -> String,
                               importedName: String? = null, dismiss: () -> Unit,
                               confirm: (ArticleSplitResult) -> Unit) {
    var mode by remember(source) { mutableStateOf(if (importedName == null) SplitMode.COUNT else SplitMode.TARGET_LENGTH) }
    var count by remember { mutableStateOf("2") }
    var target by remember { mutableStateOf("10000") }
    val previewMode = mode
    val input = if (mode == SplitMode.COUNT) count else target
    fun update(value: String) {
        if (value.length <= 10 && value.all { it in '0'..'9' }) {
            if (mode == SplitMode.COUNT) count = value else target = value
        }
    }

    // Each parameter set owns a fresh result slot, including during debounce.
    var preview by remember(source, mode, input) { mutableStateOf<ArticleSplitResult?>(null) }
    var errorLabel by remember(source, mode, input) { mutableStateOf<Int?>(null) }
    var full by remember(source) { mutableStateOf<String?>(null) }
    var mergeError by remember(source) { mutableStateOf<Int?>(null) }
    LaunchedEffect(source) {
        try {
            if (!DocumentCapacity.fitsDocument(length)) throw ArticleSplitException(SplitIssue.TOO_LARGE)
            full = withContext(Dispatchers.Default) { readText() }
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: ArticleSplitException) { mergeError = error.issue.label }
        catch (_: Exception) { mergeError = R.string.split_failed }
    }
    LaunchedEffect(source, full, mode, input) {
        val value = input.toIntOrNull()
        if (value == null || value <= 0) { errorLabel = R.string.split_invalid_number; return@LaunchedEffect }
        val text = full ?: return@LaunchedEffect
        delay(180)
        try {
            preview = withContext(Dispatchers.Default) {
                ArticleSplitter.split(text, previewMode, value) { ensureActive() }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: ArticleSplitException) { errorLabel = error.issue.label }
        catch (_: Exception) { errorLabel = R.string.split_failed }
    }
    val oversized = remember(preview) { preview?.let(DocumentCapacity::oversizedPart) }
    val height = LocalConfiguration.current.screenHeightDp.dp
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = 16.dp)) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(if (importedName == null) R.string.split_action else R.string.doc_large_split),
                    style = MaterialTheme.typography.titleLarge)
                importedName?.let { Text(it, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }
                Text(stringResource(R.string.split_total, length))
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SplitMode.entries.forEachIndexed { index, item ->
                        SegmentedButton(selected = mode == item, onClick = { mode = item },
                            shape = SegmentedButtonDefaults.itemShape(index, SplitMode.entries.size)) {
                            Text(stringResource(if (item == SplitMode.COUNT) R.string.split_by_count else R.string.split_by_length))
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val number = input.toIntOrNull()
                    if (mode == SplitMode.COUNT) TextButton(
                        enabled = number != null && number > 2,
                        onClick = { number?.let { update((it - 1).toString()) } }) { Text("−") }
                    OutlinedTextField(value = input, onValueChange = ::update, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        label = { Text(stringResource(if (mode == SplitMode.COUNT) R.string.split_count else R.string.split_length)) },
                        modifier = Modifier.weight(1f).testTag("articleSplitParameter"))
                    if (mode == SplitMode.COUNT) TextButton(
                        enabled = (number ?: 1) < ArticleSplitter.MAX_PARTS,
                        onClick = { update(((number ?: 1) + 1).coerceAtLeast(2).toString()) }) { Text("+") }
                }
                val options = if (mode == SplitMode.COUNT) listOf(2, 3, 4, 5, 10) else listOf(5000, 10000, 15000, 20000)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(options) { n ->
                        FilterChip(selected = n.toString() == input, onClick = { update(n.toString()) },
                            label = { Text(n.toString()) })
                    }
                }
                Text(stringResource(R.string.split_note), style = MaterialTheme.typography.bodySmall)
                val problem = mergeError ?: errorLabel
                val result = preview
                when {
                    problem != null -> Text(if (problem == R.string.split_limit) stringResource(problem, ArticleSplitter.MAX_PARTS)
                        else stringResource(problem),
                        color = MaterialTheme.colorScheme.error)
                    result == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    else -> {
                        Text(stringResource(R.string.split_preview, result.parts.size), style = MaterialTheme.typography.titleMedium)
                        if (result.dividedStructure) Text(stringResource(R.string.split_structure_note))
                        oversized?.let { index ->
                            Text(stringResource(R.string.doc_part_limit, index + 1, result.parts[index].length,
                                DocumentCapacity.MAX_EDITOR_LENGTH), color = MaterialTheme.colorScheme.error)
                        }
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = height * 0.32f)) {
                            items(result.parts.size) { i -> PartLabel(i, result.parts[i].length) }
                        }
                    }
                }
            }
            Button(enabled = preview != null && oversized == null, modifier = Modifier.fillMaxWidth().testTag("confirmArticleSplit"),
                onClick = {
                    val currentInput = if (mode == SplitMode.COUNT) count else target
                    if (currentInput == input && mode == previewMode && oversized == null)
                        preview?.let(confirm)
                }) { Text(stringResource(if (importedName == null) R.string.split_confirm else R.string.doc_large_confirm)) }
        }
    }
}

@Composable
private fun PartLabel(index: Int, length: Int) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(stringResource(R.string.split_part, index + 1))
        UiText("$length 字")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ArticlePartControls(document: ArticleDocument, enabled: Boolean, select: (Int) -> Unit) {
    var jumping by remember(document) { mutableStateOf(false) }
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Text(stringResource(R.string.split_reading, document.totalLength), style = MaterialTheme.typography.titleSmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { select(document.index - 1) }, enabled = enabled && document.canGoBack,
                    modifier = Modifier.weight(1f).testTag("previousArticlePart")) { Text(stringResource(R.string.split_prev)) }
                TextButton(onClick = { jumping = true }, enabled = enabled, modifier = Modifier.testTag("jumpArticlePart")) {
                    Text("${document.index + 1} / ${document.parts.size}")
                }
                TextButton(onClick = { select(document.index + 1) }, enabled = enabled && document.canGoForward,
                    modifier = Modifier.weight(1f).testTag("nextArticlePart")) { Text(stringResource(R.string.split_next)) }
            }
            if (document.parts.size <= 5) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    document.parts.indices.forEach { i ->
                        val current = i == document.index
                        val label = stringResource(R.string.split_part, i + 1)
                        Box(Modifier.weight(1f).selectable(selected = current, enabled = enabled,
                            role = Role.Tab, onClick = { select(i) }).semantics { contentDescription = label }
                            .padding(vertical = 8.dp)) {
                            Surface(modifier = Modifier.fillMaxWidth().height(4.dp),
                                shape = MaterialTheme.shapes.small, color = if (current) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.outlineVariant) {}
                        }
                    }
                }
            }
        }
    }
    if (enabled && jumping) ModalBottomSheet(onDismissRequest = { jumping = false }) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp)) {
            Text(stringResource(R.string.split_choose), style = MaterialTheme.typography.titleLarge)
            LazyColumn(state = rememberLazyListState(initialFirstVisibleItemIndex = document.index)) {
                items(document.parts.size) { i ->
                    TextButton(onClick = { jumping = false; select(i) }, modifier = Modifier.fillMaxWidth()) {
                        RadioButton(selected = i == document.index, onClick = null)
                        PartLabel(i, document.parts[i].length)
                    }
                }
            }
        }
    }
}
