package me.aireader.app

import android.graphics.Typeface
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.File

class ArticleSplitLayoutTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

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
