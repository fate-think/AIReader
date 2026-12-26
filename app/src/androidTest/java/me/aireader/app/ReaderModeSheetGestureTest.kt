package me.aireader.app

import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Portrait phone, default font scale, keyboard closed. */
class ReaderModeSheetGestureTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val sheet get() = ui.onNodeWithTag("readerModeSheet")
    private val list get() = ui.onNodeWithTag("readerModeList")
    private val handle get() = ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss))
    private val visible = mutableStateOf(true)
    private val readerState = mutableStateOf(ReaderState())
    private var selected: String? = null
    private var windowHeight = 0f

    private fun show(count: Int = 100) {
        val modes = List(count) { ReadingMode("info$it", "Info $it", "", true) } +
            AdvancedPromptRegistry.entries.map { ReadingMode(it.id, it.id, "", true) }
        ui.runOnUiThread {
            readerState.value = ReaderState(modes = modes)
            ui.activity.setContent {
                MaterialTheme {
                    if (visible.value) ReaderModeSheet(readerState.value, onDismiss = { visible.value = false }) {
                        selected = it.id
                        visible.value = false
                    }
                }
            }
        }
        windowHeight = ui.runOnIdle { ui.activity.window.decorView.height.toFloat() }
        assertTrue("Sheet should open at its high position", top() < windowHeight / 2)
    }

    private fun top() = sheet.fetchSemanticsNode().positionInWindow.y

    private fun position(): Float {
        val range = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        return ui.runOnIdle { range.value() }
    }

    // Dispatch through the dialog, including AndroidView interop.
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

    private fun dragHandle(distance: Float, whileHeld: () -> Unit) {
        handle.performTouchInput {
            down(center)
            repeat(5) { moveBy(Offset(0f, distance / 5), delayMillis = 80) }
        }
        ui.mainClock.advanceTimeByFrame()
        whileHeld()
        sheet.performTouchInput { up() }
    }

    @Test fun highSheetKeepsBothEdgesAndListScrollIndependent() {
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
        val expanded = top()
        ui.mainClock.autoAdvance = false
        val height = begin()
        move(-height * 0.8f, expanded)
        val forward = position()
        assertTrue(forward > 0f)
        move(height * 0.6f, expanded)
        assertTrue(position() < forward)
        sheet.performTouchInput { cancel() }
        ui.mainClock.advanceTimeByFrame()
        assertEquals(expanded, top(), 0f)

        val smallDrag = with(ui.density) { 32.dp.toPx() }
        dragHandle(-smallDrag) { assertEquals(expanded, top(), 0f) }
        ui.mainClock.autoAdvance = true
        ui.waitForIdle()
        assertEquals(expanded, top(), 0f)

        ui.mainClock.autoAdvance = false
        dragHandle(smallDrag) { assertTrue(top() > expanded) }
        ui.mainClock.autoAdvance = true
        ui.waitForIdle()
        assertEquals(expanded, top(), 0f)

        ui.mainClock.autoAdvance = false
        dragHandle(with(ui.density) { 120.dp.toPx() }) { assertTrue(top() > expanded) }
        ui.mainClock.autoAdvance = true
        sheet.assertDoesNotExist()
    }

    @Test fun shortListStaysFixedAndTapClosesThenReopens() {
        show(count = 1)
        val expanded = top()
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
        assertEquals(expanded, top(), 0f)
    }

    @Test fun tabsAndAdvancedGroupsUpdateTheHostedList() {
        show()
        fun label(text: String) = ui.onNodeWithText(ui.activity.uiString(text))
        assertStableDuringChange { label("常用总结").performClick() }
        ui.onNodeWithText("builtin.common_analysis.quick_overview").assertIsDisplayed()
        assertStableDuringChange { label("高级分类").performClick() }
        val group = label(PromptGroup.ARGUMENT.title)
        assertStableDuringChange { group.performClick() }
        ui.onNodeWithText("advanced.argument.A1").assertExists()
        assertStableDuringChange { group.performClick() }
        ui.onNodeWithText("advanced.argument.A1").assertDoesNotExist()
        assertStableDuringChange { label("信息提取").performClick() }
        ui.onNodeWithText("Info 0").assertIsDisplayed()
        val expanded = top()
        assertStableDuringChange {
            for (tab in listOf("常用总结", "高级分类", "信息提取")) {
                label(tab).performClick()
                ui.mainClock.advanceTimeByFrame()
                assertEquals(expanded, top(), 0f)
            }
        }
        ui.mainClock.autoAdvance = false
        assertTrue(drag(-0.4f) > 0f)
    }

    @Test fun customModeCountChangesKeepTheSameSheetAndViewport() {
        show(count = 1)
        val initial = readerState.value
        val customModes = List(100) { ReadingMode("custom$it", "Custom $it", "", false) }
        assertStableDuringChange {
            ui.runOnIdle { readerState.value = initial.copy(modes = initial.modes + customModes) }
        }
        list.performScrollToKey("custom99")
        ui.onNodeWithText("Custom 99").assertIsDisplayed()
        assertStableDuringChange { ui.runOnIdle { readerState.value = initial } }
        ui.onNodeWithText("Info 0").assertIsDisplayed()
        ui.onNodeWithText("Custom 99").assertDoesNotExist()
        val range = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        ui.runOnIdle { assertEquals(0f, range.maxValue(), 0f) }
    }

    @Test fun scrimAndSystemBackEachDismissTheHighSheet() {
        show()
        val expanded = top()
        val dialog = ui.onNode(isDialog())
        val gap = handle.fetchSemanticsNode().positionInWindow.y - dialog.fetchSemanticsNode().positionInWindow.y
        assertTrue(gap > 0f)
        dialog.performTouchInput { click(Offset(centerX, gap / 2)) }
        sheet.assertDoesNotExist()

        ui.runOnIdle { visible.value = true }
        assertEquals(expanded, top(), 0f)
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        sheet.assertDoesNotExist()
    }

    private fun assertStableDuringChange(change: () -> Unit) {
        val start = sheet.fetchSemanticsNode()
        val expectedTop = start.positionInWindow.y
        val expectedHeight = start.size.height
        val expectedViewport = list.fetchSemanticsNode().size.height
        ui.mainClock.autoAdvance = false
        try {
            change()
            // Sample each layout frame before automatic settling can hide a jump.
            repeat(20) {
                ui.mainClock.advanceTimeByFrame()
                val frame = sheet.fetchSemanticsNode()
                assertEquals(expectedTop, frame.positionInWindow.y, 0f)
                assertEquals(expectedHeight, frame.size.height)
                assertEquals(expectedViewport, list.fetchSemanticsNode().size.height)
            }
        } finally {
            ui.mainClock.autoAdvance = true
        }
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
