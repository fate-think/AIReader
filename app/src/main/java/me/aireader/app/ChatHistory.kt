package me.aireader.app

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

enum class ChatKind { NORMAL_CHAT, ARTICLE_CONTEXT, READING_FOLLOWUP }
enum class ChatAnswerStatus { SUCCESS, FAILED, STOPPED }

@Entity(tableName = "chat_sessions", indices = [Index(value = ["kind", "workItemId", "contentHash"]),
    Index(value = ["kind", "pinned", "lastActivityAt"])])
data class ChatSessionEntity(
    @PrimaryKey val id: String,
    val kind: ChatKind,
    val title: String,
    val articleSnapshot: String?,
    val promptSnapshot: String?,
    val markdownSnapshot: String?,
    val workItemId: String?,
    val sourceId: String?,
    val contentHash: String?,
    val createdAt: Long,
    val lastActivityAt: Long,
    val pinned: Boolean = false,
    val lastOpenedAt: Long = createdAt
)

@Entity(tableName = "chat_questions", foreignKeys = [ForeignKey(entity = ChatSessionEntity::class,
    parentColumns = ["id"], childColumns = ["sessionId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("sessionId"), Index("parentAnswerId")])
data class ChatQuestionEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val parentAnswerId: String?,
    val text: String,
    val sourceId: String?,
    val selectedAnswerId: String?,
    val createdAt: Long
)

@Entity(tableName = "chat_answers", foreignKeys = [ForeignKey(entity = ChatQuestionEntity::class,
    parentColumns = ["id"], childColumns = ["questionId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("questionId")])
data class ChatAnswerEntity(
    @PrimaryKey val id: String,
    val questionId: String,
    val markdown: String,
    val status: ChatAnswerStatus,
    val modelId: String,
    val createdAt: Long,
    val version: Int,
    val thinking: String? = null
)

data class ChatSummary(val id: String, val kind: ChatKind, val title: String,
    val lastActivityAt: Long, val pinned: Boolean)

data class ChatConversation(val session: ChatSessionEntity,
    val questions: List<ChatQuestionEntity> = emptyList(),
    val answers: List<ChatAnswerEntity> = emptyList())

@Dao
abstract class ChatDao {
    @Query("SELECT id, kind, title, lastActivityAt, pinned FROM chat_sessions ORDER BY pinned DESC, lastActivityAt DESC, id DESC")
    abstract fun summaries(): Flow<List<ChatSummary>>

    @Query("SELECT * FROM chat_sessions WHERE id = :id LIMIT 1")
    abstract suspend fun session(id: String): ChatSessionEntity?

    @Query("SELECT * FROM chat_sessions WHERE kind = :kind AND workItemId = :workItemId AND contentHash = :hash ORDER BY lastActivityAt DESC, id DESC")
    abstract suspend fun matching(kind: ChatKind, workItemId: String, hash: String): List<ChatSessionEntity>

    @Query("SELECT * FROM chat_questions WHERE sessionId = :id ORDER BY createdAt, id")
    abstract suspend fun questions(id: String): List<ChatQuestionEntity>

    @Query("SELECT a.* FROM chat_answers a INNER JOIN chat_questions q ON q.id = a.questionId WHERE q.sessionId = :id ORDER BY a.createdAt, a.version")
    abstract suspend fun answers(id: String): List<ChatAnswerEntity>

    @Transaction
    open suspend fun load(id: String): ChatConversation? {
        val current = session(id) ?: return null
        return ChatConversation(current, questions(id), answers(id))
    }

    @Upsert abstract suspend fun upsertSession(session: ChatSessionEntity)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertQuestions(questions: List<ChatQuestionEntity>)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertAnswers(answers: List<ChatAnswerEntity>)
    @Query("DELETE FROM chat_questions WHERE sessionId = :id")
    abstract suspend fun deleteQuestions(id: String)

    @Transaction
    open suspend fun save(conversation: ChatConversation) {
        val questionIds = conversation.questions.map { it.id }.toSet()
        val answerIds = conversation.answers.map { it.id }.toSet()
        require(conversation.questions.all { it.sessionId == conversation.session.id &&
            it.sourceId == conversation.session.sourceId &&
            (it.parentAnswerId == null || it.parentAnswerId in answerIds) &&
            (it.selectedAnswerId == null || it.selectedAnswerId in answerIds) })
        require(conversation.answers.all { it.questionId in questionIds })
        upsertSession(conversation.session)
        deleteQuestions(conversation.session.id)
        insertQuestions(conversation.questions)
        insertAnswers(conversation.answers)
    }

    @Query("UPDATE chat_sessions SET title = :title WHERE id = :id")
    abstract suspend fun rename(id: String, title: String): Int
    @Query("UPDATE chat_sessions SET pinned = :pinned WHERE id = :id")
    abstract suspend fun pin(id: String, pinned: Boolean): Int
    @Query("UPDATE chat_sessions SET lastOpenedAt = :openedAt WHERE id = :id")
    abstract suspend fun touchOpened(id: String, openedAt: Long): Int
    @Query("DELETE FROM chat_sessions WHERE id = :id")
    abstract suspend fun deleteRow(id: String): Int
    @Query("DELETE FROM chat_sessions")
    abstract suspend fun clearRows(): Int

    @Transaction open suspend fun delete(id: String): Int = deleteRow(id)
    @Transaction open suspend fun clearAll(): Int = clearRows()
}

/** A separate database leaves the existing reading-history schema and queries untouched. */
@Database(entities = [ChatSessionEntity::class, ChatQuestionEntity::class, ChatAnswerEntity::class],
    version = 2, exportSchema = true)
abstract class ChatDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_answers ADD COLUMN thinking TEXT")
            }
        }
        @Volatile private var instance: ChatDatabase? = null
        fun get(context: Context): ChatDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, ChatDatabase::class.java,
                "ai_conversations.db").addMigrations(MIGRATION_1_2).build().also { instance = it }
        }
    }
}
