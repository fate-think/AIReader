package me.aireader.app

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ChatDatabaseThinkingTest {
    @Test fun migrationKeepsOldAnswerWithoutInventingThinking() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val name = "chat-migration-${UUID.randomUUID()}.db"
        context.openOrCreateDatabase(name, android.content.Context.MODE_PRIVATE, null).use { old ->
            old.execSQL("""CREATE TABLE chat_sessions (id TEXT NOT NULL PRIMARY KEY,
                kind TEXT NOT NULL, title TEXT NOT NULL, articleSnapshot TEXT,
                promptSnapshot TEXT, markdownSnapshot TEXT, workItemId TEXT, sourceId TEXT,
                contentHash TEXT, createdAt INTEGER NOT NULL, lastActivityAt INTEGER NOT NULL,
                pinned INTEGER NOT NULL, lastOpenedAt INTEGER NOT NULL)""")
            old.execSQL("CREATE INDEX index_chat_sessions_kind_workItemId_contentHash ON chat_sessions(kind, workItemId, contentHash)")
            old.execSQL("CREATE INDEX index_chat_sessions_kind_pinned_lastActivityAt ON chat_sessions(kind, pinned, lastActivityAt)")
            old.execSQL("""CREATE TABLE chat_questions (id TEXT NOT NULL PRIMARY KEY,
                sessionId TEXT NOT NULL, parentAnswerId TEXT, text TEXT NOT NULL,
                sourceId TEXT, selectedAnswerId TEXT, createdAt INTEGER NOT NULL,
                FOREIGN KEY(sessionId) REFERENCES chat_sessions(id) ON UPDATE NO ACTION ON DELETE CASCADE)""")
            old.execSQL("CREATE INDEX index_chat_questions_sessionId ON chat_questions(sessionId)")
            old.execSQL("CREATE INDEX index_chat_questions_parentAnswerId ON chat_questions(parentAnswerId)")
            old.execSQL("""CREATE TABLE chat_answers (id TEXT NOT NULL PRIMARY KEY,
                questionId TEXT NOT NULL, markdown TEXT NOT NULL, status TEXT NOT NULL,
                modelId TEXT NOT NULL, createdAt INTEGER NOT NULL, version INTEGER NOT NULL,
                FOREIGN KEY(questionId) REFERENCES chat_questions(id) ON UPDATE NO ACTION ON DELETE CASCADE)""")
            old.execSQL("CREATE INDEX index_chat_answers_questionId ON chat_answers(questionId)")
            old.execSQL("INSERT INTO chat_sessions VALUES ('s', 'NORMAL_CHAT', 'old', NULL, NULL, NULL, NULL, NULL, NULL, 1, 1, 0, 1)")
            old.execSQL("INSERT INTO chat_questions VALUES ('q', 's', NULL, 'question', NULL, 'a', 2)")
            old.execSQL("INSERT INTO chat_answers VALUES ('a', 'q', 'answer', 'SUCCESS', 'model', 3, 1)")
            old.version = 1
        }
        try {
            val migrated = Room.databaseBuilder(context, ChatDatabase::class.java, name)
                .addMigrations(ChatDatabase.MIGRATION_1_2).build()
            try {
                val answer = migrated.chatDao().load("s")!!.answers.single()
                assertEquals("answer", answer.markdown)
                assertNull(answer.thinking)
            } finally { migrated.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun answerVersionsKeepTheirOwnThinkingAfterReopen() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val name = "chat-thinking-${UUID.randomUUID()}.db"
        fun open() = Room.databaseBuilder(context, ChatDatabase::class.java, name)
            .addMigrations(ChatDatabase.MIGRATION_1_2).build()
        val session = ChatSessionEntity("session", ChatKind.NORMAL_CHAT, "question", null, null,
            null, null, null, null, 1, 1)
        val question = ChatQuestionEntity("question", "session", null, "What?", null, "second", 2)
        val answers = listOf(
            ChatAnswerEntity("first", "question", "A", ChatAnswerStatus.SUCCESS, "model-1", 3, 1,
                "thinking one"),
            ChatAnswerEntity("second", "question", "B", ChatAnswerStatus.SUCCESS, "model-2", 4, 2,
                "thinking two"))
        try {
            val first = open()
            try { first.chatDao().save(ChatConversation(session, listOf(question), answers)) }
            finally { first.close() }
            val reopened = open()
            try {
                val loaded = reopened.chatDao().load("session")!!
                assertEquals("thinking two", ChatBranch.visible(loaded).single().second.thinking)
                assertEquals("thinking one", loaded.answers.single { it.id == "first" }.thinking)
            } finally { reopened.close() }
        } finally { context.deleteDatabase(name) }
    }
}
