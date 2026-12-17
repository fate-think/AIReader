package me.aireader.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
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
internal fun ArticleDocumentSourceBar(source: DocumentSource) {
    Surface(modifier = Modifier.fillMaxWidth().testTag("articleDocumentSource"),
        shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(source.displayName ?: stringResource(R.string.document_import_untitled),
                    modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(source.format.label, style = MaterialTheme.typography.labelMedium)
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                val status = when {
                    source.edited -> R.string.document_import_edited
                    source.format == DocumentFormat.MARKDOWN -> R.string.document_import_markdown_preserved
                    else -> R.string.document_import_status
                }
                Text(stringResource(status), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.document_import_encoding, source.encoding),
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private val DocumentImportIssue.message: Int get() = when (this) {
    DocumentImportIssue.UNSUPPORTED -> R.string.document_import_unsupported
    DocumentImportIssue.EMPTY -> R.string.document_import_empty
    DocumentImportIssue.ENCODING -> R.string.document_import_invalid_utf8
    DocumentImportIssue.TOO_LARGE -> R.string.document_import_too_large
    DocumentImportIssue.ACCESS -> R.string.document_import_access
    DocumentImportIssue.READ -> R.string.document_import_read_failed
    DocumentImportIssue.CHANGED -> R.string.document_import_changed
}
