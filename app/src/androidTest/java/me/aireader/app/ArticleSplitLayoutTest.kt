package me.aireader.app

import android.graphics.Typeface
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class ArticleSplitLayoutTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun aWrappedLabelSetsTheHeightForBothButtonsInADisabledOrEnabledRow() {
        val fontFile = listOf("NotoSerif-Regular.ttf", "Roboto-Regular.ttf", "DroidSansMono.ttf")
            .map { File("/system/fonts", it) }.first { it.isFile }
        val custom = typographyForFont(Typeface.createFromFile(fontFile))
        var dark by mutableStateOf(false)
        var enabled by mutableStateOf(true)
        val longLabel = "基于本文对话"
        ui.runOnUiThread {
            ui.activity.setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                    MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme(),
                        typography = if (dark) custom else typographyForFont(null)) {
                        Box(Modifier.width(240.dp).verticalScroll(rememberScrollState())) {
                            ReaderActionRow {
                                OutlinedButton(onClick = {}, enabled = enabled,
                                    modifier = Modifier.weight(1f).fillMaxHeight().testTag("longAction")) {
                                    Text(longLabel, textAlign = TextAlign.Center)
                                }
                                OutlinedButton(onClick = {},
                                    modifier = Modifier.weight(1f).fillMaxHeight().testTag("shortAction")) {
                                    Text("对话", textAlign = TextAlign.Center)
                                }
                            }
                        }
                    }
                }
            }
        }
        val long = ui.onNodeWithTag("longAction")
        val short = ui.onNodeWithTag("shortAction")
        for (theme in listOf(false, true)) {
            ui.runOnIdle { dark = theme; enabled = true }
            val bounds = long.getUnclippedBoundsInRoot()
            val shortBounds = short.getUnclippedBoundsInRoot()
            assertTrue(bounds.width in (shortBounds.width - 1.dp)..(shortBounds.width + 1.dp))
            assertEquals(bounds.top, shortBounds.top)
            assertEquals(bounds.bottom, shortBounds.bottom)
            val layouts = mutableListOf<TextLayoutResult>()
            ui.onNodeWithText(longLabel, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertTrue(layouts.single().lineCount > 1)
            assertFalse(layouts.single().hasVisualOverflow)
            ui.runOnIdle { enabled = false }
            long.assertIsNotEnabled()
            assertEquals(bounds, long.getUnclippedBoundsInRoot())
            assertEquals(shortBounds, short.getUnclippedBoundsInRoot())
        }
    }

    @Test fun narrowLargeTypeControlsUseAppTypographyAndOpenLongListAtCurrentPart() {
        val plain = ArticleDocument.plain("正文。\n".repeat(200))
        var draft by mutableStateOf(plain.withSplit(ArticleSplitter.split(plain.current, SplitMode.COUNT, 100)).select(65))
        val font = listOf("NotoSerif-Regular.ttf", "Roboto-Regular.ttf", "DroidSansMono.ttf")
            .map { File("/system/fonts", it) }.first { it.isFile }
        val custom = typographyForFont(Typeface.createFromFile(font))
        val standard = typographyForFont(null)
        var dark by mutableStateOf(false)
        ui.runOnUiThread {
            ui.activity.setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.6f)) {
                    MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme(),
                        typography = if (dark) custom else standard) {
                        Box(Modifier.width(260.dp)) {
                            ArticlePartControls(draft, enabled = true) { draft = draft.select(it) }
                        }
                    }
                }
            }
        }
        for (darkTheme in listOf(false, true)) {
            ui.runOnIdle { dark = darkTheme }
            ui.onNodeWithTag("previousArticlePart").assertIsDisplayed()
            ui.onNodeWithTag("nextArticlePart").assertIsDisplayed()
            val layouts = mutableListOf<TextLayoutResult>()
            ui.onNodeWithText("66 / 100", useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val typography = if (darkTheme) custom else standard
            assertEquals(typography.labelLarge.fontFamily, layouts.single().layoutInput.style.fontFamily)
        }
        ui.onNodeWithTag("jumpArticlePart").performClick()
        ui.onNodeWithText(ui.activity.getString(R.string.split_part, 67)).performClick()
        ui.onNodeWithText("67 / 100").assertIsDisplayed()
    }
}
