package me.aireader.app

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Portrait phone, default font scale, keyboard closed. */
class ReaderModeSheetGestureTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val sheet get() = ui.onNodeWithTag("readerModeSheet")
    private val list get() = ui.onNodeWithTag("readerModeList")
    private val visible = mutableStateOf(true)
    private var selected: String? = null
    private var windowHeight = 0f

    private fun show(count: Int = 100) {
        val modes = List(count) { ReadingMode("info$it", "Info $it", "", true) } +
            AdvancedPromptRegistry.entries.map { ReadingMode(it.id, it.id, "", true) }
        val state = ReaderState(modes = modes)
        ui.runOnUiThread {
            windowHeight = ui.activity.window.decorView.height.toFloat()
            ui.activity.setContent {
                MaterialTheme {
                    if (visible.value) ReaderModeSheet(state, onDismiss = { visible.value = false }) {
                        selected = it.id
                        visible.value = false
                    }
                }
            }
        }
        ui.waitForIdle()
    }

    private fun top() = sheet.fetchSemanticsNode().positionInWindow.y

    private fun position(): Float {
        val range = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        return ui.runOnIdle { range.value() }
    }

    // Dispatch through the dialog, including AndroidView interop. In partial expansion
    // much of the child's measured viewport is below the physical screen.
    private fun begin(): Float {
        val bounds = list.fetchSemanticsNode().boundsInWindow
        val bottom = minOf(bounds.bottom, windowHeight)
        assertTrue(bottom > bounds.top)
        val start = Offset(bounds.center.x, (bounds.top + bottom) / 2) -
            sheet.fetchSemanticsNode().positionInWindow
        sheet.performTouchInput {
            down(start)
            moveBy(Offset(0f, 2f))
        }
        return bottom - bounds.top
    }

    private fun move(distance: Float, expectedTop: Float) {
        repeat(5) {
            sheet.performTouchInput { moveBy(Offset(0f, distance / 5), delayMillis = 12) }
            ui.mainClock.advanceTimeByFrame()
            assertEquals(expectedTop, top(), 0f)
        }
    }

    private fun drag(fraction: Float, fling: Boolean = false): Float {
        val before = top()
        val height = begin()
        move(height * fraction, before)
        val held = position()
        sheet.performTouchInput {
            if (!fling) advanceEventTime(150)
            up()
        }
        repeat(4) {
            ui.mainClock.advanceTimeByFrame()
            assertEquals(before, top(), 0f)
        }
        return held
    }

    private fun expandByHandle() {
        val partial = top()
        val handle = Offset(sheet.fetchSemanticsNode().size.width / 2f,
            -24f * ui.activity.resources.displayMetrics.density)
        ui.mainClock.autoAdvance = false
        sheet.performTouchInput {
            down(handle)
            repeat(8) { moveBy(Offset(0f, -windowHeight / 24), delayMillis = 12) }
        }
        ui.mainClock.advanceTimeByFrame()
        assertTrue(top() < partial)
        sheet.performTouchInput { up() }
        ui.mainClock.autoAdvance = true
        ui.waitForIdle()
        assertTrue(top() < partial)
    }

    @Test fun partialSheetKeepsBothEdgesAndListScrollIndependent() {
        show()
        ui.mainClock.autoAdvance = false
        assertEquals(0f, drag(0.35f), 0f)
        assertTrue(drag(-0.4f) > 0f)
        ui.mainClock.autoAdvance = true
        list.performScrollToKey("info99")
        ui.waitForIdle()
        val end = position()
        assertTrue(end > 0f)
        ui.mainClock.autoAdvance = false
        repeat(2) { assertEquals(end, drag(-0.4f, fling = true), 0f) }
    }

    @Test fun expandedListRetainsMomentumAndAcceptsImmediateReversals() {
        show()
        expandByHandle()
        list.performScrollToIndex(40)
        ui.waitForIdle()
        val expanded = top()
        val initial = position()
        ui.mainClock.autoAdvance = false
        val forward = drag(-0.35f, fling = true)
        assertTrue(forward > initial)
        val coastingForward = position()
        assertTrue(coastingForward > forward)
        val backward = drag(0.35f, fling = true)
        assertTrue(backward < coastingForward)
        val coastingBackward = position()
        assertTrue(coastingBackward < backward)
        assertTrue(drag(-0.35f, fling = true) > coastingBackward)
        repeat(16) {
            ui.mainClock.advanceTimeByFrame()
            assertEquals(expanded, top(), 0f)
        }
        ui.mainClock.autoAdvance = true
        ui.waitForIdle()
        assertEquals(expanded, top(), 0f)
    }

    @Test fun leavingListReversingAndCancellingStillAllowsHandleDrag() {
        show()
        val partial = top()
        ui.mainClock.autoAdvance = false
        val height = begin()
        move(-height * 0.8f, partial)
        val forward = position()
        assertTrue(forward > 0f)
        move(height * 0.6f, partial)
        assertTrue(position() < forward)
        sheet.performTouchInput { cancel() }
        ui.mainClock.advanceTimeByFrame()
        assertEquals(partial, top(), 0f)
        expandByHandle()
    }

    @Test fun shortListStaysFixedAndTapClosesThenReopens() {
        show(count = 1)
        val range = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        ui.runOnIdle { assertEquals(0f, range.maxValue(), 0f) }
        ui.mainClock.autoAdvance = false
        assertEquals(0f, drag(-0.35f), 0f)
        assertEquals(0f, drag(0.35f), 0f)
        val tap = ui.onNodeWithText("Info 0").fetchSemanticsNode().boundsInWindow.center -
            sheet.fetchSemanticsNode().positionInWindow
        sheet.performTouchInput { click(tap) }
        ui.mainClock.autoAdvance = true
        sheet.assertDoesNotExist()
        assertEquals("info0", selected)
        ui.runOnIdle { visible.value = true }
        ui.onNodeWithText("Info 0").assertIsDisplayed()
    }

    @Test fun tabsAndAdvancedGroupsUpdateTheHostedList() {
        show()
        fun label(text: String) = ui.onNodeWithText(ui.activity.uiString(text))
        label("常用总结").performClick()
        ui.onNodeWithText("builtin.common_analysis.quick_overview").assertIsDisplayed()
        label("高级分类").performClick()
        val group = label(PromptGroup.ARGUMENT.title)
        group.performClick()
        ui.onNodeWithText("advanced.argument.A1").assertExists()
        group.performClick()
        ui.onNodeWithText("advanced.argument.A1").assertDoesNotExist()
        label("信息提取").performClick()
        ui.onNodeWithText("Info 0").assertIsDisplayed()
        ui.mainClock.autoAdvance = false
        assertTrue(drag(-0.4f) > 0f)
    }

    @Test fun recreationWithOpenListAllowsAnotherRegistration() {
        show()
        list.assertExists()
        ui.activityRule.scenario.recreate()
        ui.waitForIdle()
        show()
        ui.onNodeWithText("Info 0").assertIsDisplayed()
    }
}
