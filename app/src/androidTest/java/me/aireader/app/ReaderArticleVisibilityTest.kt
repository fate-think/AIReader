package me.aireader.app

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Before
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Run on a portrait phone with a docked software keyboard. */
class ReaderArticleVisibilityTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private val article get() = ui.onNodeWithTag("readerArticle")
    private val markdown get() = ui.onNodeWithTag("readerMarkdownEditor")
    private val action get() = ui.onNodeWithTag("readerAction")
    private val viewport get() = ui.onNodeWithTag("readerViewport")

    @Before fun closeFirstRunGuide() {
        runBlocking { QuickReadSettings(ui.activity.applicationContext).setEnabled(false) }
        ui.waitForIdle()
    }

    private fun setKeyboard(visible: Boolean) {
        val window = ui.activity.window
        ui.runOnIdle {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            if (visible) controller.show(WindowInsetsCompat.Type.ime())
            else controller.hide(WindowInsetsCompat.Type.ime())
        }
        ui.waitUntil(5000) {
            ui.runOnUiThread {
                ViewCompat.getRootWindowInsets(window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == visible
            }
        }
        ui.waitForIdle()
    }

    private fun paste(text: String, editor: SemanticsNodeInteraction = article) {
        ui.runOnIdle {
            val clipboard = requireNotNull(ui.activity.getSystemService(ClipboardManager::class.java))
            clipboard.setPrimaryClip(ClipData.newPlainText("reader test", text))
        }
        editor.performSemanticsAction(SemanticsActions.PasteText)
        editor.assertTextContains(text, substring = true)
        ui.waitForIdle()
    }

    private fun assertEditorEndVisible() {
        val view = viewport.getUnclippedBoundsInRoot()
        val field = article.getUnclippedBoundsInRoot()
        val button = action.getUnclippedBoundsInRoot()
        val geometry = "viewport=$view field=$field button=$button"
        assertTrue(geometry, field.bottom > view.top && field.bottom <= button.top)
        assertTrue(geometry, button.top >= view.top && button.bottom + 15.dp <= view.bottom)
    }

    @Test fun clipboardPasteWithAndWithoutKeyboardAfterScrolling() {
        article.performScrollTo().performClick()
        setKeyboard(false)
        paste("First paragraph.\n".repeat(600))
        assertEditorEndVisible()

        setKeyboard(true)
        assertEditorEndVisible()
        viewport.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -10000f) }
        ui.waitForIdle()
        article.assertIsFocused()
        val hidden = action.getUnclippedBoundsInRoot()
        val view = viewport.getUnclippedBoundsInRoot()
        assertTrue("Reproduction requires an occluded action: button=$hidden viewport=$view", hidden.top >= view.bottom)

        paste("Second paragraph.\n".repeat(600))
        assertEditorEndVisible()
        paste("Third paragraph.")
        assertEditorEndVisible()
    }

    @Test fun segmentedEditorRetainsEditsAndRevealsActionAfterPaste() {
        val first = "甲第一段。\r\n".repeat(200)
        val second = "乙第二段。\r\n".repeat(200)
        article.performScrollTo().performClick()
        paste(first + second)
        setKeyboard(false)
        ui.onNodeWithTag("splitArticle").performScrollTo().performClick()
        val confirm = ui.onNodeWithTag("confirmArticleSplit")
        ui.waitUntil(5000) { !confirm.fetchSemanticsNode().config.contains(SemanticsProperties.Disabled) }
        confirm.performClick()
        article.assertTextContains(first)
        ui.onNodeWithTag("previousArticlePart").assertIsNotEnabled()
        ui.onNodeWithTag("nextArticlePart").performScrollTo().performClick()
        ui.onNodeWithTag("nextArticlePart").assertIsNotEnabled()
        article.assertTextContains(second)
        article.performScrollTo().performClick()
        setKeyboard(true)
        viewport.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -10000f) }
        paste("新增正文。".repeat(600))
        assertEditorEndVisible()
        setKeyboard(false)
        ui.onNodeWithTag("jumpArticlePart").performScrollTo().performClick()
        ui.onNodeWithText(ui.activity.getString(R.string.split_part, 1)).performClick()
        article.assertTextContains(first)
        ui.onNodeWithText(ui.activity.uiString(BottomTab.SETTINGS.title)).performClick()
        ui.onNodeWithText(ui.activity.uiString(BottomTab.READING.title)).performClick()
        ui.onNodeWithTag("nextArticlePart").performScrollTo().performClick()
        article.assertTextContains("新增正文。", substring = true)
        ui.activityRule.scenario.recreate()
        article.assertTextContains("新增正文。", substring = true)
        ui.onNodeWithTag("restoreArticle").performScrollTo().performClick()
        ui.waitUntil(5000) {
            article.fetchSemanticsNode().config[SemanticsProperties.EditableText].text.contains(first)
        }
        article.assertTextContains("新增正文。", substring = true)
        ui.onNodeWithTag("jumpArticlePart").assertDoesNotExist()
    }

    @Test fun invalidatingAPreviewAndCancellingClearPreserveAllParts() {
        article.performScrollTo().performClick()
        paste("0123456789".repeat(100))
        setKeyboard(false)
        ui.onNodeWithTag("splitArticle").performScrollTo().performClick()
        val parameter = ui.onNodeWithTag("articleSplitParameter")
        val confirm = ui.onNodeWithTag("confirmArticleSplit")
        parameter.performTextReplacement("3")
        ui.waitUntil(5000) { !confirm.fetchSemanticsNode().config.contains(SemanticsProperties.Disabled) }
        parameter.performTextReplacement("0")
        confirm.assertIsNotEnabled()
        parameter.performTextReplacement("10")
        parameter.performTextReplacement("5")
        ui.waitUntil(5000) { !confirm.fetchSemanticsNode().config.contains(SemanticsProperties.Disabled) }
        confirm.performClick()
        ui.onNodeWithTag("jumpArticlePart").assertTextContains("1 / 5")
        val clear = ui.onNodeWithText(ui.activity.uiString("清空文章"))
        clear.performScrollTo().performClick()
        ui.onNodeWithText(ui.activity.uiString("取消")).performClick()
        ui.onNodeWithTag("jumpArticlePart").assertTextContains("1 / 5")
        clear.performScrollTo().performClick()
        ui.onNodeWithText(ui.activity.uiString("确认")).performClick()
        ui.onNodeWithTag("jumpArticlePart").assertDoesNotExist()
        ui.onNodeWithTag("splitArticle").assertIsNotEnabled()
    }

    @Test fun clipboardReplacementRequiresConfirmationForTheLatestSplitDraft() {
        ui.runOnIdle {
            val model = ViewModelProvider(ui.activity)[ReaderViewModel::class.java]
            val draft = model.state.value.document
            model.setArticle(draft.editorKey, "甲乙丙丁")
            val original = model.state.value.document
            assertTrue(model.confirmSplit(original, ArticleSplitter.split(original.current, SplitMode.COUNT, 2)))
            val split = model.state.value.document
            assertFalse(model.importClipboardArticle("新文章"))
            assertSame(split, model.state.value.document)
            model.setArticle(split.editorKey, "未保存的修改")
            assertFalse(model.importClipboardArticle("新文章", split))
            assertTrue(model.importClipboardArticle("新文章", model.state.value.document))
            assertFalse(model.state.value.document.segmented)
            assertEquals("新文章", model.state.value.article)
        }
    }

    @Test fun markdownPasteRevealsEditorBottomWithAndWithoutKeyboard() {
        markdown.performScrollTo().performClick()
        setKeyboard(false)
        paste("Markdown paragraph.\n".repeat(600), markdown)
        assertMarkdownBottomVisible()

        setKeyboard(true)
        viewport.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -10000f) }
        ui.waitForIdle()
        markdown.assertIsFocused()
        val hidden = markdown.getUnclippedBoundsInRoot()
        val view = viewport.getUnclippedBoundsInRoot()
        assertTrue("Expected Markdown bottom below viewport: field=$hidden viewport=$view",
            hidden.bottom > view.bottom)

        paste("## More Markdown\n".repeat(600), markdown)
        assertMarkdownBottomVisible()
    }

    private fun assertMarkdownBottomVisible() {
        val field = markdown.getUnclippedBoundsInRoot()
        val view = viewport.getUnclippedBoundsInRoot()
        assertTrue("Markdown bottom must be visible: field=$field viewport=$view",
            field.bottom > view.top && field.bottom + 15.dp <= view.bottom)
    }
}
