package com.elio.jianyu.data.persistence

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import com.elio.jianyu.domain.MessageAnswerStatus
import kotlinx.coroutines.flow.Flow

internal const val LIFE_KNOWLEDGE_TABLE = "life_knowledge_turns"
internal const val LIFE_KNOWLEDGE_INDEX = "index_life_knowledge_turns_chatId"
internal const val CREATE_LIFE_KNOWLEDGE_TABLE = "CREATE TABLE IF NOT EXISTS `life_knowledge_turns` (" +
    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `chatId` INTEGER NOT NULL, " +
    "`question` TEXT NOT NULL, `characterId` TEXT NOT NULL, `characterName` TEXT NOT NULL, " +
    "`avatar` TEXT NOT NULL, `citations` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, " +
    "`answer` TEXT NOT NULL, `status` TEXT NOT NULL, " +
    "FOREIGN KEY(`chatId`) REFERENCES `chat_sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
internal const val CREATE_LIFE_KNOWLEDGE_INDEX = "CREATE INDEX IF NOT EXISTS `index_life_knowledge_turns_chatId` ON `life_knowledge_turns` (`chatId`)"

/** 这些回合供本地阅读，普通见域上下文的消息查询不会读到它们。 */
@Entity(
    tableName = LIFE_KNOWLEDGE_TABLE,
    foreignKeys = [ForeignKey(
        entity = ChatSession::class, parentColumns = ["id"], childColumns = ["chatId"], onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("chatId")],
)
internal data class LifeKnowledgeTurn(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val chatId: Long,
    val question: String,
    val characterId: String,
    val characterName: String,
    val avatar: String,
    val citations: String,
    val createdAt: Long,
    val answer: String = "",
    val status: String = MessageAnswerStatus.GENERATING,
)

@Dao
internal interface LifeKnowledgeTurnDao {
    @Insert suspend fun insert(turn: LifeKnowledgeTurn): Long

    @Query("SELECT * FROM life_knowledge_turns WHERE chatId = :chatId ORDER BY createdAt, id")
    fun observe(chatId: Long): Flow<List<LifeKnowledgeTurn>>

    @Query("UPDATE life_knowledge_turns SET answer = :answer, status = :status WHERE id = :id")
    suspend fun update(id: Long, answer: String, status: String)

    @Query("UPDATE life_knowledge_turns SET status = 'STOPPED' WHERE status = 'GENERATING'")
    suspend fun markInterrupted()
}
