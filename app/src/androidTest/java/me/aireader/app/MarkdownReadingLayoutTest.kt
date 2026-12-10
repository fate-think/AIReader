package me.aireader.app

import android.graphics.Typeface
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class MarkdownReadingLayoutTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun wrappedBlocksUseTheirOwnFontSizeForEveryLine() {
        val mixed = "中文阅读 Mixed text ".repeat(8).trim()
        val blocks = listOf(
            mixed to 1.6f,
            "1. Parent\n   - **$mixed**" to 1.6f,
            "# $mixed" to 1.3f,
            "###### $mixed" to 1.3f,
            "```\n$mixed\n$mixed\n$mixed\n```" to 1.5f,
            "| Heading |\n| --- |\n| $mixed |" to 1.5f
        )
        var size by mutableIntStateOf(24)
        var markdown by mutableStateOf(mixed)
        var importedFont by mutableStateOf(false)
        val fontFile = listOf("NotoSerif-Regular.ttf", "Roboto-Regular.ttf", "DroidSansMono.ttf")
            .map { File("/system/fonts", it) }.first { it.isFile }
        val custom = typographyForFont(Typeface.createFromFile(fontFile))
        val normal = typographyForFont(null)
        ui.runOnUiThread {
            ui.activity.setContent {
                MaterialTheme(typography = if (importedFont) custom else normal,
                    colorScheme = if (importedFont) darkColorScheme() else lightColorScheme()) {
                    Box(Modifier.width(240.dp)) {
                        MarkdownResult(markdown, rememberLazyListState(), streaming = false, fontSizePx = size)
                    }
                }
            }
        }
        for (useFont in listOf(false, true)) for (setting in listOf(14, 24, 30, 36)) {
            for ((sample, ratio) in blocks) {
                ui.runOnIdle { importedFont = useFont; size = setting; markdown = sample }
                val layouts = mutableListOf<TextLayoutResult>()
                ui.onNodeWithText(mixed, substring = true, useUnmergedTree = true)
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                val layout = layouts.single()
                val style = layout.layoutInput.style
                assertEquals(ratio.em, style.lineHeight)
                assertTrue("Expected multiline layout at size $setting", layout.lineCount >= 2)
                val expected = with(layout.layoutInput.density) { style.fontSize.toPx() } * ratio
                for (line in 1 until layout.lineCount) {
                    val advance = layout.getLineBaseline(line) - layout.getLineBaseline(line - 1)
                    assertTrue("size=$setting line=$line advance=$advance expected=$expected", advance >= expected - 2f)
                }
                if (sample.startsWith("```")) assertEquals(FontFamily.Monospace, style.fontFamily)
            }
            for ((sample, emGap) in listOf("First\n\nSecond" to 0.8f, "- First\n- Second" to 0.5f)) {
                ui.runOnIdle { markdown = sample }
                val first = ui.onNodeWithText("First", useUnmergedTree = true)
                val second = ui.onNodeWithText("Second", useUnmergedTree = true)
                val layouts = mutableListOf<TextLayoutResult>()
                first.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                val style = layouts.single().layoutInput.style
                val gap = second.getUnclippedBoundsInRoot().top - first.getUnclippedBoundsInRoot().bottom
                with(ui.density) {
                    assertEquals(style.fontSize.toPx() * emGap, gap.toPx(), 1.1f)
                }
            }
        }
    }
}
