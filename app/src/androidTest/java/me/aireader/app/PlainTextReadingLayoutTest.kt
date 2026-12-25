package me.aireader.app

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PlainTextReadingLayoutTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun paragraphSpacingFollowsFontSizeAndSkipsExistingBlankLines() {
        val wrapped = "A long paragraph with ordinary words. ".repeat(8).trimEnd()
        val body = "$wrapped\r\nSecond\nThird\r\n\r\n \t\nFourth\n"
        val size = mutableIntStateOf(24)
        ui.runOnUiThread {
            ui.activity.setContent {
                MaterialTheme {
                    Box(Modifier.width(240.dp)) {
                        PlainTextReading(body, rememberScrollState(), size.intValue)
                    }
                }
            }
        }

        for (setting in listOf(14, 24, 36)) {
            ui.runOnIdle { size.intValue = setting }
            val layout = ui.onNodeWithText(body, useUnmergedTree = true).textLayout()
            val style = layout.layoutInput.style
            val em = with(layout.layoutInput.density) { style.fontSize.toPx() }
            val lastWrapped = layout.getLineForOffset(wrapped.lastIndex)
            val second = layout.getLineForOffset(body.indexOf("Second"))
            val third = layout.getLineForOffset(body.indexOf("Third"))
            val fourth = layout.getLineForOffset(body.indexOf("Fourth"))
            assertEquals(body, layout.layoutInput.text.text)
            assertEquals(1.6f.em, style.lineHeight)
            assertTrue(lastWrapped >= 1)
            val wrappedAdvance = layout.getLineBaseline(1) - layout.getLineBaseline(0)
            assertEquals(em * 1.6f, wrappedAdvance, 2f)
            for ((before, after) in listOf(lastWrapped to second, second to third)) {
                val extra = layout.getLineBaseline(after) - layout.getLineBaseline(before) - wrappedAdvance
                assertTrue("size=$setting extra=$extra em=$em", extra in em * 0.65f..em * 1.5f)
            }
            assertEquals(3, fourth - third)
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun crossParagraphCopyPreservesOriginalCharactersAndNewlines() {
        val selected = "Start **literal**\r\nSecond\n\n \t\r\nEnd"
        val body = "Skip $selected suffix"
        var copied: String? = null
        ui.runOnUiThread {
            ui.activity.setContent {
                val clipboard = LocalClipboard.current
                val recordingClipboard = remember(clipboard) {
                    object : Clipboard by clipboard {
                        override suspend fun setClipEntry(clipEntry: ClipEntry?) {
                            copied = clipEntry?.clipData?.getItemAt(0)?.text?.toString()
                        }
                    }
                }
                CompositionLocalProvider(LocalClipboard provides recordingClipboard) {
                    MaterialTheme {
                        SelectionContainer {
                            PlainTextReading(body, rememberScrollState(), 24)
                        }
                    }
                }
            }
        }

        val text = ui.onNodeWithText(body, useUnmergedTree = true)
        val layout = text.textLayout()
        val first = layout.getBoundingBox(body.indexOf("Start"))
        val last = layout.getBoundingBox(body.indexOf("End") + 2)
        text.performMouseInput {
            moveTo(Offset(first.left + first.width * 0.25f, first.center.y))
            press()
            moveTo(Offset(last.left + last.width * 0.75f, last.center.y))
            release()
        }
        text.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.C) } }
        ui.runOnIdle { assertEquals(selected, copied) }
    }

    private fun SemanticsNodeInteraction.textLayout(): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }
}
