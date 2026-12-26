package me.aireader.app

import android.content.res.Configuration
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class ImmersiveArticleReadingTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private lateinit var model: ReaderViewModel
    private val entry get() = ui.onNodeWithTag("immersiveArticle")
    private val article get() = ui.onNodeWithTag("readerArticle")
    private val plain get() = ui.onNodeWithText(localized().getString(R.string.article_read_plain_text))
    private val markdown get() = ui.onNodeWithText(localized().getString(R.string.article_read_markdown))
    private val depth get() = ui.onNodeWithText(localized().getString(R.string.article_deep_immersion))
    private val scroll get() = ui.onNode(hasScrollAction())

    @Before fun setup() {
        runBlocking { QuickReadSettings(ui.activity.applicationContext).setEnabled(false) }
        model = ui.runOnIdle { ViewModelProvider(ui.activity)[ReaderViewModel::class.java] }
        ui.waitUntil(5000) { model.state.value.loaded }
    }

    @Test fun entryFollowsStartReadingAndShowsLatestUnprocessedText() {
        entry.assertIsNotEnabled()
        article.performScrollTo().performTextReplacement(" \n\t")
        entry.assertIsNotEnabled()

        val body = "# Current heading\n\n**Keep markers** · 😀\n- List item  "
        article.performTextReplacement(body)
        val start = ui.onNodeWithTag("readerAction").getUnclippedBoundsInRoot()
        val immersive = entry.getUnclippedBoundsInRoot()
        assertEquals(start.left, immersive.left)
        assertEquals(start.right, immersive.right)
        assertTrue(start.bottom < immersive.top)
        assertTrue(immersive.bottom < ui.onNodeWithTag("readerArticleChat").getUnclippedBoundsInRoot().top)

        val report = "# Existing report"
        ui.runOnIdle { model.setMarkdown(report) }
        val before = model.state.value
        openArticle()
        plain.assertIsSelected()
        ui.onNodeWithText(body).assertIsDisplayed()
        ui.onNodeWithTag("readerViewport").assertDoesNotExist()
        markdown.performClick().assertIsSelected()
        ui.onNodeWithText("Current heading").assertIsDisplayed()
        ui.onNodeWithText(body).assertDoesNotExist()
        plain.performClick()
        ui.onNodeWithText(body).assertIsDisplayed()
        pressBack()

        assertSame(before.document, model.state.value.document)
        assertEquals(before.status, model.state.value.status)
        assertEquals(report, model.state.value.result)
        assertEquals(before.markdownViewMode, model.state.value.markdownViewMode)

        ui.onNode(hasClickAction() and hasText(localized().uiString("全屏查看"))).performScrollTo().performClick()
        ui.onNodeWithText("Existing report").assertIsDisplayed()
        ui.onNodeWithText("Current heading").assertDoesNotExist()
        plain.assertDoesNotExist()
        markdown.assertDoesNotExist()
        pressBack()
        entry.assertExists()
    }

    @Test fun importedFormatSetsDefaultAndManualChoiceSurvivesRecreation() {
        val body = "# Imported heading\r\n\r\nText **exactly** as written.  "
        importDocument("article.txt", DocumentFormat.TXT, body)
        openArticle()
        plain.assertIsSelected()
        ui.onNodeWithText(body).assertIsDisplayed()
        pressBack()
        ui.onNodeWithTag("clearArticle").performScrollTo().performClick()
        importDocument("article.md", DocumentFormat.MARKDOWN, body)

        val imported = model.state.value.document
        openArticle()
        markdown.assertIsSelected()
        ui.onNodeWithText("Imported heading").assertIsDisplayed()
        plain.performClick()
        ui.activityRule.scenario.recreate()
        plain.assertIsSelected()
        ui.onNodeWithText(body).assertIsDisplayed()
        assertSame(imported, model.state.value.document)
        pressBack()
        openArticle()
        markdown.assertIsSelected()
        ui.onNodeWithText("Imported heading").assertIsDisplayed()
    }

    @Test fun splitReadingFollowsSelectedPartEditsAndRestoredFullText() {
        val split = ui.runOnIdle {
            model.setArticle(model.state.value.document.editorKey, "First part.\n\nSecond part.")
            val draft = model.state.value.document
            assertTrue(model.confirmSplit(draft, ArticleSplitter.split(draft.current, SplitMode.COUNT, 2)))
            model.state.value.document
        }
        openArticle()
        ui.onNodeWithText(split.current).assertIsDisplayed()
        ui.onNodeWithText(split.fullText()).assertDoesNotExist()
        pressBack()

        ui.onNodeWithTag("nextArticlePart").performScrollTo().performClick()
        assertEquals(1, model.state.value.document.index)
        openArticle()
        ui.onNodeWithText(split.parts[1]).assertIsDisplayed()
        pressBack()

        val edited = "Edited second part.\n"
        article.performScrollTo().performTextReplacement(edited)
        openArticle()
        ui.onNodeWithText(edited).assertIsDisplayed()
        pressBack()

        ui.onNodeWithTag("restoreArticle").performScrollTo().performClick()
        ui.waitUntil(5000) { !model.state.value.document.segmented }
        openArticle()
        ui.onNodeWithText(split.parts[0] + edited).assertIsDisplayed()
    }

    @Test fun deepImmersionExpandsPlainTextAndBackExitsOneLevelAtATime() {
        val body = (1..80).joinToString("\n") { "Plain paragraph $it." }
        article.performScrollTo().performTextReplacement(body)
        depth.assertDoesNotExist()
        openArticle()
        val normalBounds = scroll.getUnclippedBoundsInRoot()
        scroll.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 340f) }
        val startOffset = scrollOffset()
        assertTrue(startOffset > 0f)

        depth.performClick()
        assertToolbarHidden()
        val expanded = scroll.getUnclippedBoundsInRoot()
        assertTrue(expanded.top < normalBounds.top)
        assertTrue(expanded.bottom - expanded.top > normalBounds.bottom - normalBounds.top)
        assertEquals(startOffset, scrollOffset(), 0f)
        ui.onNodeWithText(body).assertIsDisplayed()
        scroll.performTouchInput { click(Offset(width * 0.1f, height * 0.4f)) }
        assertToolbarHidden()
        scroll.performTouchInput { doubleClick(Offset(width * 0.85f, height * 0.6f)) }
        assertToolbarHidden()
        scroll.performTouchInput {
            swipeUp(startY = height * 0.55f, endY = height * 0.25f, durationMillis = 400)
        }
        assertToolbarHidden()
        val deepOffset = scrollOffset()
        assertTrue(deepOffset > startOffset)

        pressBack()
        depth.assertIsDisplayed()
        plain.assertIsSelected()
        assertEquals(deepOffset, scrollOffset(), 0f)
        pressBack()
        ui.onNodeWithTag("readerViewport").assertIsDisplayed()
        openArticle()
        depth.assertIsDisplayed()
        pressBack()

        ui.runOnIdle { model.setMarkdown("# AI fullscreen report") }
        ui.onNode(hasClickAction() and hasText(localized().uiString("全屏查看"))).performScrollTo().performClick()
        ui.onNodeWithText("AI fullscreen report").assertIsDisplayed()
        ui.onNodeWithText("A+").assertIsDisplayed()
        depth.assertDoesNotExist()
        pressBack()
        ui.onNodeWithTag("readerViewport").assertIsDisplayed()
    }

    @Test fun deepImmersionRestoresMarkdownAndKeepsBothScrollPositions() {
        val body = (1..60).joinToString("\n\n") { "# Chapter $it" }
        article.performScrollTo().performTextReplacement(body)
        openArticle()
        scroll.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 250f) }
        val plainOffset = scrollOffset()
        assertTrue(plainOffset > 0f)
        markdown.performClick()
        scroll.performScrollToIndex(24)
        val markdownOffset = scrollOffset()
        val chapter = ui.onNodeWithText("Chapter 25")
        chapter.assertIsDisplayed()

        depth.performClick()
        assertToolbarHidden()
        chapter.assertIsDisplayed()
        assertEquals(markdownOffset, scrollOffset(), 0f)
        ui.activityRule.scenario.recreate()
        assertToolbarHidden()
        chapter.assertIsDisplayed()
        assertEquals(markdownOffset, scrollOffset(), 0f)
        ui.onNodeWithText(localized().getString(R.string.article_deep_immersion_exit_hint)).assertDoesNotExist()

        pressBack()
        markdown.assertIsSelected()
        chapter.assertIsDisplayed()
        plain.performClick().assertIsSelected()
        assertEquals(plainOffset, scrollOffset(), 0f)
        markdown.performClick().assertIsSelected()
        chapter.assertIsDisplayed()
        assertEquals(markdownOffset, scrollOffset(), 0f)
    }

    private fun scrollOffset() = scroll.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

    private fun assertToolbarHidden() {
        depth.assertDoesNotExist()
        plain.assertDoesNotExist()
        markdown.assertDoesNotExist()
        ui.onNodeWithText(localized().getString(R.string.article_immersive_reading)).assertDoesNotExist()
        ui.onNodeWithText(localized().uiString("‹ 返回")).assertDoesNotExist()
        ui.onNodeWithText("A−").assertDoesNotExist()
        ui.onNodeWithText("A+").assertDoesNotExist()
    }

    private fun openArticle() {
        entry.performScrollTo().performClick()
        ui.onNodeWithText(localized().getString(R.string.article_immersive_reading)).assertIsDisplayed()
    }

    private fun pressBack() = ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }

    private fun importDocument(name: String, format: DocumentFormat, content: String) {
        val uri = Uri.parse("content://test.docs/$name")
        ui.runOnIdle {
            assertTrue(model.beginDocumentSelection())
            model.completeDocumentSelection(uri) {
                DocumentFile(DocumentSource(name, format, uri.toString(), null, null), content.toByteArray())
            }
        }
        ui.waitUntil(5000) { model.state.value.document.documentSource?.format == format }
    }

    private fun localized() = ui.activity.createConfigurationContext(Configuration(ui.activity.resources.configuration).apply {
        setLocale((model.state.value.languageMode ?: LanguageMode.systemFallback(locales[0])).locale)
    })
}
