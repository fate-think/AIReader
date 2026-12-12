package me.aireader.app

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.onNodeWithTag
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
