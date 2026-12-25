package me.aireader.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalConfiguration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ArticleImportHeader(length: Int, canImport: Boolean, status: DocumentImportState,
                                 onImport: () -> Unit, onCancel: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        FlowRow(Modifier.fillMaxWidth().testTag("articleImportHeader"),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically) {
            UiText("文章内容", style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = onImport, enabled = canImport && !status.busy,
                modifier = Modifier.testTag("importArticleDocument")) {
                Text(stringResource(R.string.document_import_action))
            }
            UiText("$length 字", style = MaterialTheme.typography.bodySmall)
        }
        when (status) {
            is DocumentImportState.Loading -> {
                Row(Modifier.fillMaxWidth().testTag("documentImportLoading"), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.document_import_loading), modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onCancel) { UiText("取消") }
                }
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            is DocumentImportState.Failed -> Text(stringResource(status.issue.message),
                modifier = Modifier.testTag("documentImportError"), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
            else -> Unit
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ArticleDocumentSourceBar(source: DocumentSource, actionsEnabled: Boolean = false,
                                      onReselect: () -> Unit = {},
                                      onEncoding: () -> Unit = {}) {
    Surface(modifier = Modifier.fillMaxWidth().testTag("articleDocumentSource"),
        shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(source.displayName ?: stringResource(R.string.document_import_untitled),
                    modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                val format = if (source.format == DocumentFormat.EPUB && source.edited)
                    stringResource(R.string.epub_edited) else source.format.label
                Text(format, style = MaterialTheme.typography.labelMedium)
            }
            if (source.format == DocumentFormat.EPUB) {
                TextButton(onClick = onReselect, enabled = actionsEnabled && source.epubAvailable,
                    modifier = Modifier.testTag("reselectEpubChapters")) {
                    Text(stringResource(R.string.epub_reselect))
                }
                if (!source.epubAvailable) {
                    Text(stringResource(R.string.epub_source_stale), style = MaterialTheme.typography.bodySmall)
                }
            } else FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                val status = when {
                    source.edited -> R.string.document_import_edited
                    source.format == DocumentFormat.MARKDOWN -> R.string.document_import_markdown_preserved
                    else -> R.string.document_import_status
                }
                Text(stringResource(status), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = onEncoding, enabled = actionsEnabled, modifier = Modifier.testTag("documentEncoding")) {
                    Text(stringResource(R.string.document_import_encoding, source.encoding.label),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

internal val DocumentImportIssue.message: Int get() = when (this) {
    DocumentImportIssue.UNSUPPORTED -> R.string.document_import_unsupported
    DocumentImportIssue.EMPTY -> R.string.document_import_empty
    DocumentImportIssue.ENCODING -> R.string.doc_encoding_error
    DocumentImportIssue.UTF32 -> R.string.doc_encoding_utf32
    DocumentImportIssue.REREAD -> R.string.doc_encoding_reread_failed
    DocumentImportIssue.TOO_LARGE -> R.string.document_import_too_large
    DocumentImportIssue.ACCESS -> R.string.document_import_access
    DocumentImportIssue.READ -> R.string.document_import_read_failed
    DocumentImportIssue.CHANGED -> R.string.document_import_changed
    DocumentImportIssue.EPUB_EMPTY -> R.string.epub_empty
    DocumentImportIssue.EPUB_INCOMPLETE -> R.string.epub_incomplete
    DocumentImportIssue.EPUB_MISMATCH -> R.string.epub_mismatch
    DocumentImportIssue.EPUB_EXTRACT -> R.string.epub_extract_failed
    DocumentImportIssue.EPUB_TOO_LARGE -> R.string.epub_too_large
    DocumentImportIssue.EPUB_STALE -> R.string.epub_source_stale
}

@Composable
internal fun DocumentImportProgress(title: Int, onCancel: (() -> Unit)?) {
    AlertDialog(onDismissRequest = { onCancel?.invoke() },
        title = { Text(stringResource(title)) },
        text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
        confirmButton = {
            if (onCancel != null) TextButton(onClick = onCancel) { UiText("取消") }
        })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DocumentEncodingSheet(choice: DocumentImportState.ChoosingEncoding, onCancel: () -> Unit,
                                  onApply: (TextEncoding?, TextEncoding) -> Unit) {
    var selection by remember(choice) { mutableStateOf(choice.selection) }
    val requested = selection
    val initialIssue = remember(choice) { choice.issue }
    var preview by remember(choice, requested) { mutableStateOf<DecodedDocumentText?>(null) }
    var error by remember(choice, requested) { mutableStateOf<DocumentImportIssue?>(null) }
    LaunchedEffect(choice, requested) {
        try {
            preview = withContext(Dispatchers.Default) {
                DocumentDecoder.decode(choice.file.bytes, requested, preview = true) { ensureActive() }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: DocumentImportException) {
            error = failure.issue
        } catch (_: Exception) {
            error = DocumentImportIssue.ENCODING
        }
    }
    val oldEncoding = choice.target.expected.documentSource?.encoding.takeIf { choice.target.reread }
    ModalBottomSheet(onDismissRequest = onCancel,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        val maxHeight = LocalConfiguration.current.screenHeightDp.dp * 0.78f
        Column(Modifier.fillMaxWidth().heightIn(max = maxHeight).navigationBarsPadding().imePadding().padding(horizontal = 16.dp)) {
            Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.doc_encoding_title), style = MaterialTheme.typography.titleLarge)
                Text(choice.file.source.displayName ?: stringResource(R.string.document_import_untitled),
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                oldEncoding?.let { Text(stringResource(R.string.document_import_encoding, it.label)) }
                (listOf(null) + TextEncoding.entries).forEach { option ->
                    Row(Modifier.fillMaxWidth().selectable(selected = requested == option,
                        onClick = { selection = option }, role = Role.RadioButton)
                        .testTag("documentEncodingOption-${option?.name ?: "AUTO"}").padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = requested == option, onClick = null)
                        Text(option?.label ?: stringResource(R.string.doc_encoding_auto), modifier = Modifier.padding(start = 8.dp))
                    }
                }
                Text(stringResource(R.string.doc_encoding_preview), style = MaterialTheme.typography.titleMedium)
                if (initialIssue != null && requested == choice.selection && error == null) {
                    Text(stringResource(initialIssue.message), color = MaterialTheme.colorScheme.error)
                }
                val sample = preview
                val failure = error
                when {
                    failure != null -> Text(stringResource(failure.message), color = MaterialTheme.colorScheme.error)
                    sample == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    else -> {
                        Text(stringResource(R.string.document_import_encoding, sample.encoding.label))
                        Text(sample.text, modifier = Modifier.testTag("documentEncodingPreview"))
                    }
                }
            }
            Button(enabled = preview != null, onClick = {
                if (selection == requested) preview?.let { onApply(requested, it.encoding) }
            }, modifier = Modifier.fillMaxWidth().testTag("applyDocumentEncoding")) {
                Text(stringResource(if (choice.target.reread) R.string.doc_encoding_apply else R.string.doc_encoding_import))
            }
        }
    }
}

@Composable
internal fun LongDocumentDialog(prepared: PreparedDocument, onSplit: () -> Unit, onDirect: () -> Unit, onCancel: () -> Unit) {
    val direct = DocumentCapacity.fitsEditor(prepared.text.length.toLong())
    AlertDialog(onDismissRequest = onCancel, title = {
        Text(stringResource(if (direct) R.string.doc_large_recommend_title else R.string.doc_large_required_title))
    }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(prepared.source.displayName ?: stringResource(R.string.document_import_untitled),
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(stringResource(R.string.split_total, prepared.text.length))
            Text(stringResource(if (direct) R.string.doc_large_recommend_body else R.string.doc_large_required_body))
            Button(onClick = onSplit, modifier = Modifier.fillMaxWidth().testTag("splitImportedDocument")) {
                Text(stringResource(R.string.doc_large_split))
            }
            if (direct) OutlinedButton(onClick = onDirect, modifier = Modifier.fillMaxWidth().testTag("importFullDocument")) {
                Text(stringResource(R.string.doc_large_direct))
            }
        }
    }, confirmButton = { TextButton(onClick = onCancel) { UiText("取消") } })
}
