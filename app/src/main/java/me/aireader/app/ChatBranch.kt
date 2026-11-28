package me.aireader.app

import java.security.MessageDigest

object ChatBranch {
    fun hash(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    fun selected(question: ChatQuestionEntity, conversation: ChatConversation): ChatAnswerEntity? =
        conversation.answers.firstOrNull { it.id == question.selectedAnswerId && it.questionId == question.id }
            ?: conversation.answers.filter { it.questionId == question.id }.minByOrNull { it.version }

    fun visible(conversation: ChatConversation): List<Pair<ChatQuestionEntity, ChatAnswerEntity>> {
        val rows = mutableListOf<Pair<ChatQuestionEntity, ChatAnswerEntity>>()
        var parent: String? = null
        val visited = mutableSetOf<String>()
        while (true) {
            val question = conversation.questions.filter {
                it.sessionId == conversation.session.id && it.parentAnswerId == parent
            }
                .minWithOrNull(compareBy<ChatQuestionEntity> { it.createdAt }.thenBy { it.id }) ?: break
            if (!visited.add(question.id)) break
            val answer = selected(question, conversation) ?: break
            rows += question to answer
            parent = answer.id
        }
        return rows
    }

    fun ancestors(conversation: ChatConversation, question: ChatQuestionEntity): List<Pair<ChatQuestionEntity, ChatAnswerEntity>> {
        val result = mutableListOf<Pair<ChatQuestionEntity, ChatAnswerEntity>>()
        var answerId = question.parentAnswerId
        val visited = mutableSetOf<String>()
        while (answerId != null && visited.add(answerId)) {
            val answer = conversation.answers.firstOrNull { it.id == answerId } ?: break
            val parent = conversation.questions.firstOrNull {
                it.id == answer.questionId && it.sessionId == conversation.session.id
            } ?: break
            result += parent to answer
            answerId = parent.parentAnswerId
        }
        return result.asReversed()
    }

    fun request(conversation: ChatConversation, prior: List<Pair<ChatQuestionEntity, ChatAnswerEntity>>,
                question: String): List<ApiChatMessage> = buildList {
        val session = conversation.session
        val fixed = when (session.kind) {
            ChatKind.NORMAL_CHAT -> null
            ChatKind.ARTICLE_CONTEXT -> "以下是文章内容：\n\n${session.articleSnapshot.orEmpty()}\n\n请根据文章回答后续问题。"
            ChatKind.READING_FOLLOWUP -> "本轮阅读提示词：\n${session.promptSnapshot.orEmpty()}\n\n" +
                "本轮实际发送的文章：\n${session.articleSnapshot.orEmpty()}\n\n" +
                "本轮阅读报告：\n${session.markdownSnapshot.orEmpty()}\n\n请根据以上阅读背景回答后续问题。"
        }
        if (fixed != null) add(ApiChatMessage("user", fixed))
        prior.forEach { (q, a) ->
            if (a.status == ChatAnswerStatus.SUCCESS) {
                add(ApiChatMessage("user", q.text))
                add(ApiChatMessage("assistant", a.markdown))
            }
        }
        add(ApiChatMessage("user", question))
    }
}
