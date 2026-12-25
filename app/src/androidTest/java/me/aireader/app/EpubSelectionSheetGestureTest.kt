package me.aireader.app

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTouchInput
import java.util.UUID
import me.aireader.app.epub.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Run on a portrait phone with the keyboard closed. */
class EpubSelectionSheetGestureTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val sheet get() = ui.onNodeWithTag("epubSelectionSheet")
    private val directory get() = ui.onNodeWithTag("epubDirectory")
    private var cancellations = 0

    private fun show(chapters: Int = 100, query: String = "") {
        val roots = List(chapters) {
            EpubChapterNode("$it", "章节 $it", ChapterTarget("book.xhtml", "$it"),
                emptyList(), ChapterStatus.UNRESOLVED)
        }
        val snapshot = EpubDirectorySnapshot(EpubDirectoryVersion(UUID.randomUUID(), 0),
            EpubDirectory.NAV, roots, true, emptyList())
        val selection = EpubSelectionState(EpubDirectoryIndex(snapshot),
            EpubMetadata("书", emptyList(), "3.0", null, "book.epub"), false, false, query = query)
        ui.runOnUiThread {
            ui.activity.setContent {
                val scope = rememberCoroutineScope()
                val controller = remember { PendingEpubImport(scope, openBook = { error("Unexpected open") }) }
                MaterialTheme {
                    EpubSelectionSheet(controller, PendingEpubState.Ready(selection),
                        onCancel = { cancellations++ }, onChooseAgain = {}, onConfirm = { false })
                }
            }
        }
        ui.waitForIdle()
    }

    private fun sheetTop() = sheet.fetchSemanticsNode().positionInWindow.y

    private fun scrollPosition(): Float {
        val range = directory.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        return ui.runOnIdle { range.value() }
    }

    // Inject into the dialog root. Injecting directly into the list's Compose root bypasses
    // Material's draggable and would miss a regression in AndroidView touch dispatch.
    private fun drag(fraction: Float, fling: Boolean = false): Float {
        val bounds = directory.fetchSemanticsNode().boundsInWindow
        val start = bounds.center - sheet.fetchSemanticsNode().positionInWindow
        val top = sheetTop()
        sheet.performTouchInput {
            down(start)
            moveBy(Offset(0f, 2f))
        }
        ui.mainClock.advanceTimeByFrame()
        assertEquals(top, sheetTop(), 0f)
        sheet.performTouchInput {
            repeat(5) { moveBy(Offset(0f, bounds.height * fraction / 5), delayMillis = 12) }
        }
        ui.mainClock.advanceTimeByFrame()
        // Check before UP, so a displaced sheet cannot pass by springing back.
        assertEquals(top, sheetTop(), 0f)
        val held = scrollPosition()
        sheet.performTouchInput {
            if (!fling) advanceEventTime(150)
            up()
        }
        ui.mainClock.advanceTimeBy(64)
        assertEquals(top, sheetTop(), 0f)
        return held
    }

    @Test fun immediateReverseDragScrollsTheListAndReleaseKeepsItsMomentum() {
        show()
        directory.performScrollToIndex(40)
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
        val before = scrollPosition()
        val forward = drag(-0.35f)
        assertTrue(forward > before)
        // Start below touch slop inside the 300 ms settle window of the old sheet.
        val backward = drag(0.35f, fling = true)
        assertTrue(backward < forward)
        assertTrue(scrollPosition() < backward)
    }

    @Test fun repeatedPullsAtBothEndsStayInTheDirectory() {
        show()
        ui.mainClock.autoAdvance = false
        assertTrue(drag(-0.15f) > 0f)
        // Cross the top in a single drag, then keep pulling with no scroll range left.
        repeat(2) { assertEquals(0f, drag(0.35f, fling = true), 0f) }
        ui.mainClock.autoAdvance = true
        directory.performScrollToKey("epub-supplement-heading")
        ui.waitForIdle()
        val end = scrollPosition()
        assertTrue(end > 0f)
        ui.mainClock.autoAdvance = false
        repeat(2) { assertEquals(end, drag(-0.35f, fling = true), 0f) }
    }

    @Test fun shortDirectoryDoesNotMoveAndCancelStillAcceptsATap() {
        show(chapters = 1)
        ui.mainClock.autoAdvance = false
        repeat(2) { drag(0.3f) }
        val cancel = ui.onNodeWithTag("cancelEpubSelection").fetchSemanticsNode().boundsInWindow
        val tap = cancel.center - sheet.fetchSemanticsNode().positionInWindow
        sheet.performTouchInput { click(tap) }
        ui.runOnIdle { assertEquals(1, cancellations) }
    }

    @Test fun emptySearchResultsDoNotDragTheSheet() {
        show(query = "no match")
        ui.onNodeWithText("未找到匹配的章节").assertExists()
        ui.mainClock.autoAdvance = false
        drag(-0.3f)
        drag(0.3f)
        assertEquals(0f, scrollPosition(), 0f)
    }
}
