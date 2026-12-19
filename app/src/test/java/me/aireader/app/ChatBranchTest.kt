package me.aireader.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatBranchTest {
    private val session = ChatSessionEntity("s", ChatKind.NORMAL_CHAT, "", null, null, null,
        null, null, null, 1, 1)
    private val q1 = ChatQuestionEntity("q1", "s", null, "first", null, "a1", 1)
    private val q2 = ChatQuestionEntity("q2", "s", "a1", "second", null, "a2", 2)
    private val a1 = ChatAnswerEntity("a1", "q1", "old", ChatAnswerStatus.SUCCESS, "model", 1, 1,
        "first thinking")
    private val a1b = ChatAnswerEntity("a1b", "q1", "new", ChatAnswerStatus.SUCCESS, "model", 3, 2,
        "regenerated thinking")
    private val a2 = ChatAnswerEntity("a2", "q2", "later", ChatAnswerStatus.SUCCESS, "model", 2, 1)

    @Test fun switchingEarlyAnswerRestoresItsWholeDescendantPath() {
        val original = ChatConversation(session, listOf(q1, q2), listOf(a1, a1b, a2))
        assertEquals(listOf("q1", "q2"), ChatBranch.visible(original).map { it.first.id })
        val branched = original.copy(questions = listOf(q1.copy(selectedAnswerId = "a1b"), q2))
        assertEquals(listOf("q1"), ChatBranch.visible(branched).map { it.first.id })
        assertEquals("regenerated thinking", ChatBranch.visible(branched).single().second.thinking)
        assertEquals("first thinking", ChatBranch.visible(original).first().second.thinking)
        assertEquals(listOf("q1", "q2"), ChatBranch.visible(original).map { it.first.id })
    }

    @Test fun regenerationUsesAncestorsAndSkipsFailedWholeTurn() {
        val failed = a1.copy(status = ChatAnswerStatus.FAILED)
        val conversation = ChatConversation(session, listOf(q1, q2), listOf(failed, a2))
        val messages = ChatBranch.request(conversation, ChatBranch.ancestors(conversation, q2), q2.text)
        assertEquals(listOf(ApiChatMessage("user", "second")), messages)
    }

    @Test fun regeneratingFirstQuestionExcludesOldAnswerAndDescendants() {
        val conversation = ChatConversation(session, listOf(q1, q2), listOf(a1, a2))
        val messages = ChatBranch.request(conversation, ChatBranch.ancestors(conversation, q1), q1.text)
        assertEquals(listOf(ApiChatMessage("user", "first")), messages)
    }

    @Test fun switchingPartsSeparatesArticleChatFromEarlierReportAndNormalChat() {
        val document = ArticleDocument.plain("甲甲甲。\n乙乙乙。\n")
        val first = document.withSplit(ArticleSplitter.split(document.current, SplitMode.COUNT, 2))
        val second = first.select(1)
        val mode = ReadingMode("reading", "阅读", "PROMPT", false)
        val state = ReaderState(document = first, selectedModeId = mode.id, modes = listOf(mode))
        val origin = requireNotNull(state.buildReadingPreview()).followupOrigin("report-id", first)
        val article = ChatConversation(session.copy(kind = ChatKind.ARTICLE_CONTEXT, workItemId = second.workItemId,
            articleSnapshot = second.current))
        val followup = ChatConversation(session.copy(kind = ChatKind.READING_FOLLOWUP, workItemId = origin.workItemId,
            sourceId = origin.sourceId, articleSnapshot = origin.articleSent, promptSnapshot = origin.prompt,
            markdownSnapshot = "第一份的报告"))
        val articleContext = ChatBranch.request(article, emptyList(), "问").first().content
        assertTrue(articleContext.contains("乙乙乙。"))
        assertFalse(articleContext.contains("甲甲甲。"))
        val reportContext = ChatBranch.request(followup, emptyList(), "问").first().content
        assertTrue(reportContext.contains("甲甲甲。"))
        assertFalse(reportContext.contains("乙乙乙。"))
        assertEquals(listOf(ApiChatMessage("user", "问")), ChatBranch.request(ChatConversation(session), emptyList(), "问"))
    }

    @Test fun fixedReadingContextAppearsOnlyOnce() {
        val reading = ChatConversation(session.copy(kind = ChatKind.READING_FOLLOWUP,
            articleSnapshot = "ARTICLE", promptSnapshot = "PROMPT", markdownSnapshot = "REPORT"))
        val messages = ChatBranch.request(reading, emptyList(), "question")
        assertEquals(2, messages.size)
        assertTrue(messages.first().content.contains("ARTICLE"))
        assertTrue(messages.first().content.contains("PROMPT"))
        assertTrue(messages.first().content.contains("REPORT"))
        assertFalse(messages.last().content.contains("ARTICLE"))
    }
}
