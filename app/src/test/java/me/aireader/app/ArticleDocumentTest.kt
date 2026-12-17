package me.aireader.app

import org.junit.Assert.*
import org.junit.Test

class ArticleDocumentTest {
    private fun ArticleDocument.split(n: Int) = withSplit(ArticleSplitter.split(fullText(), SplitMode.COUNT, n))
    private fun ArticleDocument.edit(text: String) = edit(editorKey, text)

    @Test fun navigationEditingResplittingAndRestoreUseAllLatestParts() {
        val original = "甲。\r\n乙。\r\n丙。\r\n"
        val first = ArticleDocument.plain(original).split(3)
        assertEquals(0, first.index)
        assertFalse(first.canGoBack)
        assertTrue(first.canGoForward)
        assertSame(first, first.select(-1))
        val edited = first.edit("  edited one\n")
        val last = edited.select(2)
        assertFalse(last.canGoForward)
        assertSame(last, last.select(3))
        val second = last.select(1).edit("第二份改过\r\n")
        val expected = "  edited one\n第二份改过\r\n" + first.parts.last()
        assertEquals("  edited one\n", second.select(0).current)
        assertEquals(expected.length.toLong(), second.totalLength)
        assertEquals(expected, second.fullText())
        val again = second.split(2)
        assertEquals(0, again.index)
        assertNotEquals(second.session, again.session)
        assertEquals(expected, again.fullText())
        val restored = again.restore(Long.MAX_VALUE)
        assertFalse(restored.segmented)
        assertEquals(expected, restored.current)
    }

    @Test fun emptyPartAndLateImeCommitCannotOverwriteAnotherPart() {
        val first = ArticleDocument.plain("甲乙丙丁戊己").split(3)
        val empty = first.edit("")
        assertEquals(3, empty.parts.size)
        assertTrue(empty.current.isEmpty())
        val second = empty.select(1)
        assertSame(second, second.edit(first.editorKey, "过时输入"))
        val back = second.select(0)
        assertSame(back, back.edit(first.editorKey, "过时输入"))
        assertEquals(first.parts.drop(1).joinToString(""), back.fullText())
    }

    @Test fun cancelledFailedAndSupersededOperationsLeaveTheDraftIntact() {
        val first = ArticleDocument.plain("0123456789").split(3).select(1)
        val state = ReaderState(document = first, result = "保留报告")
        val candidate = first.split(2) // opening the preview alone cannot commit it
        assertTrue(runCatching { first.split(99) }.isFailure)
        assertSame(first, state.document)
        assertEquals(1, state.document.index)
        val edited = first.edit("新编辑")
        val latest = state.copy(document = edited)
        assertSame(latest, latest.changeDocument(first, candidate))
        val confirmed = state.changeDocument(first, candidate)
        assertSame(confirmed, confirmed.changeDocument(first, candidate))
        assertEquals("保留报告", confirmed.result)
        assertSame(edited, latest.document) // cancelling clear leaves all parts in place
        val cleared = latest.changeDocument(edited, ArticleDocument.plain())
        assertEquals("", cleared.article)
        assertFalse(cleared.document.segmented)
        assertEquals("保留报告", cleared.result)
    }

    @Test fun restoreCommitPreservesReportAndRejectsTheOldMergeAfterAnEdit() {
        val original = ArticleDocument.plain("甲乙丙丁戊己").split(3)
        val report = ReaderState(document = original).withMarkdownGenerationStarted()
            .withGeneratedMarkdown("# 旧分段报告", ReadingStatus.Completed)
        val merged = original.restore(Long.MAX_VALUE)
        val restored = report.changeDocument(original, merged)
        assertEquals(original.fullText(), restored.article)
        assertFalse(restored.document.segmented)
        assertEquals(report.result, restored.result)
        assertEquals(original.source, restored.reportPart)

        val edited = original.select(1).edit("保留新的分段编辑")
        val latest = report.copy(document = edited)
        assertSame(latest, latest.changeDocument(original, merged))
        assertEquals(listOf(original.parts.first(), "保留新的分段编辑", original.parts.last()), latest.document.parts)
        val active = report.copy(status = ReadingStatus.Streaming)
        assertSame(active, active.changeDocument(original, merged))
    }

    @Test fun fileSourceSurvivesStructureChangesAndTracksActualEdits() {
        for (format in DocumentFormat.entries) {
            val source = DocumentSource("notes.${format.label.lowercase()}", format, "content://test/notes", null, null)
            val imported = ArticleDocument.plain("甲乙丙丁戊己", source)
            assertSame(imported, imported.edit(imported.current))
            val firstSplit = imported.split(2).select(1)
            assertSame(source, firstSplit.documentSource)
            assertSame(source, firstSplit.split(3).restore(Long.MAX_VALUE).documentSource)
            val edited = firstSplit.edit("  用户编辑\r\n")
            val restored = edited.select(0).split(3).restore(Long.MAX_VALUE)
            assertEquals(edited.fullText(), restored.current)
            assertEquals(source.copy(edited = true), restored.documentSource)
            assertFalse(restored.segmented)
        }
    }

    @Test fun restoringLargeEditedDocumentChecksMemoryBeforeJoining() {
        val original = "甲".repeat(60_000)
        val split = ArticleDocument.plain(original).split(2)
        assertEquals(original, split.restore(64_000_000).current)
        val enlarged = split.edit("乙".repeat(40_000))
        assertEquals(SplitIssue.TOO_LARGE,
            (runCatching { enlarged.restore(1_000_000) }.exceptionOrNull() as ArticleSplitException).issue)
        assertEquals(70_000L, enlarged.totalLength)
        assertEquals(SplitIssue.TOO_LARGE,
            (runCatching { enlarged.restore(Long.MAX_VALUE) }.exceptionOrNull() as ArticleSplitException).issue)
        val shortened = enlarged.edit("乙".repeat(20_000))
        assertEquals(shortened.fullText(), shortened.restore(64_000_000).current)
    }

    @Test fun settingsCopiesKeepTheDraftAndLoadingStatesRejectStructuralChanges() {
        val draft = ArticleDocument.plain("甲乙丙丁戊己").split(3)
        val state = ReaderState(document = draft)
        assertSame(draft, state.copy(selectedApiProfileId = "另一配置", selectedModeId = "其他模式").document)
        val next = draft.select(1)
        for (status in ReadingStatus.entries) {
            val reader = state.copy(status = status)
            val changed = reader.changeDocument(draft, next)
            when (status) {
                ReadingStatus.Loading, ReadingStatus.Streaming, ReadingStatus.WaitingResponse, ReadingStatus.Thinking,
                ReadingStatus.WaitingForRetry, ReadingStatus.Retrying -> assertSame(reader, changed)
                else -> assertSame(next, changed.document)
            }
        }
    }
}
