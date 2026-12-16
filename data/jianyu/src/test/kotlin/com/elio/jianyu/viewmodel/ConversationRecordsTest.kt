package com.elio.jianyu.viewmodel

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.elio.jianyu.data.CharacterRepository
import com.elio.jianyu.data.ChatRepository
import com.elio.jianyu.data.RoomJianyuRepository
import com.elio.jianyu.data.RoundtableDatabase
import com.elio.jianyu.domain.Message
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConversationRecordsTest {
    @Test fun backfillsLegacyMessagesAndKeepsRetrySnapshotsScopedToRoleReplies() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, RoundtableDatabase::class.java).build()
        try {
            val chats = ChatRepository(db.chatDao(), context)
            val contexts = ConversationContexts()
            val records = ConversationRecords(
                chats, CharacterRepository(db.characterDao()), RoomJianyuRepository(db), contexts,
            )
            val session = chats.createSession("已有对话")
            val other = chats.createSession("另一对话")
            val question = Message(chatId = session, senderId = "user", senderName = "你", avatar = "", text = "问题")
            val legacyId = chats.insertMessage(question)
            val formal = requireNotNull(records.ensureFormalConversation(session))
            assertEquals("dialog-session-$session", formal.issueId)
            assertEquals("dialog-node-$session", formal.stageId)
            records.forget(session)
            assertEquals(formal, records.ensureFormalConversation(session))

            contexts.restoreRetry(session, "[\"snapshot\"]", emptyList())
            val userId = records.insertMessage(question.copy(text = "追问"))
            val answer = question.copy(senderId = "role", senderName = "角色", text = "回答")
            val answerId = records.insertMessage(answer)
            records.insertMessage(answer.copy(chatId = other))
            val messages = records.getMessages(session).associateBy(Message::id)
            assertEquals(formal.issueId, messages.getValue(legacyId).issueId)
            assertTrue(messages.values.all { it.stageId == formal.stageId })
            assertNull(messages.getValue(userId).conversationContextSnapshotIds)
            assertEquals("[\"snapshot\"]", messages.getValue(answerId).conversationContextSnapshotIds)
            assertNull(records.getMessages(other).single().conversationContextSnapshotIds)
        } finally {
            db.close()
        }
    }
}
