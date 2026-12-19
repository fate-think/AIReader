package me.aireader.app

import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ArticleRestoreFeedbackTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun aChangedDocumentRejectsRestoreAndCanBeRetried() = runBlocking {
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[ReaderViewModel::class.java] }
        val original = ui.runOnIdle {
            model.setArticle(model.state.value.document.editorKey, "甲乙丙丁")
            val draft = model.state.value.document
            assertTrue(model.confirmSplit(draft, ArticleSplitter.split(draft.current, SplitMode.COUNT, 2)))
            model.state.value.document
        }
        val feedback = ArticleRestoreFeedback()
        val continueRestore = CompletableDeferred<Unit>()
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            feedback.run {
                continueRestore.await()
                withContext(Dispatchers.Main) { model.restoreArticle(original) }
            }
        }
        assertTrue(feedback.busy)
        var duplicateRan = false
        assertFalse(feedback.run { duplicateRan = true; true })
        assertFalse(duplicateRan)
        assertNull(feedback.error)
        val edited = ui.runOnIdle {
            model.setArticle(original.editorKey, "最新正文")
            model.state.value.document
        }
        continueRestore.complete(Unit)
        assertFalse(first.await())
        assertEquals(R.string.split_restore_incomplete, feedback.error)
        assertFalse(feedback.busy)
        assertSame(edited, model.state.value.document)
        assertEquals(original.parts[1], edited.parts[1])

        assertTrue(feedback.run {
            withContext(Dispatchers.Main) { model.restoreArticle(edited) }
        })
        assertFalse(feedback.busy)
        assertNull(feedback.error)
        assertEquals(edited.fullText(), model.state.value.article)
    }

    @Test fun exceptionsAndCoroutineCancellationReleaseTheBusyState() = runBlocking {
        val feedback = ArticleRestoreFeedback()
        assertFalse(feedback.run { throw ArticleSplitException(SplitIssue.TOO_LARGE) })
        assertEquals(R.string.split_too_large, feedback.error)
        assertFalse(feedback.busy)
        assertFalse(feedback.run { throw IllegalStateException("Restore failed") })
        assertEquals(R.string.split_failed, feedback.error)
        assertFalse(feedback.busy)

        val pending = async(start = CoroutineStart.UNDISPATCHED) { feedback.run { awaitCancellation() } }
        assertTrue(feedback.busy)
        pending.cancelAndJoin()
        assertTrue(pending.isCancelled)
        assertFalse(feedback.busy)
        assertNull(feedback.error)
        assertTrue(feedback.run { true })
    }
}
