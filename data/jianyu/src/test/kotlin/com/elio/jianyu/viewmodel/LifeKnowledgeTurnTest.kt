package com.elio.jianyu.viewmodel

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.elio.jianyu.data.RoundtableDatabase
import com.elio.jianyu.domain.Character
import com.elio.jianyu.domain.ChatSession
import com.elio.jianyu.domain.LifeCitation
import com.elio.jianyu.domain.LifeExcerpt
import com.elio.jianyu.domain.LifeQuestion
import com.elio.jianyu.domain.Message
import com.elio.jianyu.domain.MessageAnswerStatus
import com.elio.jianyu.network.AiModel
import com.elio.jianyu.roundtable.TranscriptBuilder
import com.elio.lifearchive.domain.ai.AiEvent
import com.elio.lifearchive.domain.ai.AiGateway
import com.elio.lifearchive.domain.ai.AiRequest
import com.elio.lifearchive.domain.ai.AiThinkingLevel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LifeKnowledgeTurnTest {
    private val character = Character("test-role", "测试角色", "A", "", "既有角色提示词", order = 0)
    private val source = LifeCitation("local-life-id", "version-v1", "本地笔记文件名", 0, 4, "sha256")
    private fun request(session: Long) = LifeQuestion(session, character.id, AiModel.GEMINI_35_FLASH,
        "单轮问题", listOf(LifeExcerpt(source, "确认发送的私有片段", 0L)))
    private fun database() = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext<Context>(), RoundtableDatabase::class.java,
    ).build()

    @Test fun onlyApprovedInputIsSentAndOrdinaryFollowupCannotReadThisTurn() = runBlocking {
        val db = database()
        try {
            val chats = db.chatDao()
            val session = chats.insertSession(ChatSession(title = "测试会话"))
            chats.insertMessage(Message(chatId = session, senderId = "user", senderName = "你", avatar = "", text = "普通历史问题"))
            val captured = mutableListOf<AiRequest>()
            val turns = db.lifeKnowledgeTurnDao()
            LifeKnowledgeTurnRunner(turns, AiGateway { outgoing ->
                captured += outgoing
                flowOf(AiEvent.Text("片段"), AiEvent.Complete("使用片段后的回答 [1]"))
            }).send(request(session), character)

            val outgoing = captured.single()
            assertEquals(AiModel.GEMINI_35_FLASH, outgoing.confirmedModel)
            assertEquals(AiThinkingLevel.MEDIUM, outgoing.thinkingLevel)
            val payload = Json.parseToJsonElement(outgoing.messages.single().text).jsonObject
            assertEquals(setOf("question", "sources"), payload.keys)
            assertEquals("单轮问题", payload.getValue("question").jsonPrimitive.content)
            val quote = payload.getValue("sources").jsonArray.single().jsonObject
            assertEquals(setOf("number", "text"), quote.keys)
            assertEquals("确认发送的私有片段", quote.getValue("text").jsonPrimitive.content)
            assertFalse(outgoing.messages.single().text.contains(source.title))
            assertFalse(outgoing.messages.single().text.contains("普通历史问题"))

            val stored = turns.observe(session).first().single()
            assertFalse(stored.citations.contains("确认发送的私有片段"))
            assertEquals(listOf(source), stored.toDialogueTurn().citations)
            assertEquals("使用片段后的回答 [1]", stored.answer)
            chats.insertMessage(Message(chatId = session, senderId = "user", senderName = "你", avatar = "", text = "下一轮普通追问"))
            val normalMessages = chats.getMessagesForChat(session)
            assertEquals(2, normalMessages.size)
            val followup = TranscriptBuilder.build(normalMessages, character, roundIndex = 0)
            assertTrue(followup.contains("下一轮普通追问"))
            for (privateText in listOf("单轮问题", "确认发送的私有片段", "使用片段后的回答")) {
                assertFalse(followup.contains(privateText))
            }
            chats.deleteSessionById(session)
            assertTrue(turns.observe(session).first().isEmpty())
        } finally {
            db.close()
        }
    }

    @Test fun eachLifeTurnCarriesTheSelectedIntensityAndItsMatchingAnswerDirective() = runBlocking {
        val db = database()
        try {
            val session = db.chatDao().insertSession(ChatSession(title = "强度测试"))
            val captured = mutableListOf<AiRequest>()
            val runner = LifeKnowledgeTurnRunner(db.lifeKnowledgeTurnDao(), AiGateway { outgoing ->
                captured += outgoing
                flowOf(AiEvent.Complete("合成回答"))
            })
            for (intensity in ConversationThinkingIntensity.entries) {
                runner.send(request(session), character, intensity.label)
                assertEquals(intensity.level, captured.last().thinkingLevel)
                assertTrue(captured.last().instruction.contains(intensity.directive))
            }
            assertEquals(listOf(AiThinkingLevel.MINIMAL, AiThinkingLevel.MEDIUM, AiThinkingLevel.HIGH), captured.map { it.thinkingLevel })
        } finally { db.close() }
    }

    @Test fun cancellationLeavesOnlyTheLocalInterruptedTurn() = runBlocking {
        val db = database()
        try {
            val session = db.chatDao().insertSession(ChatSession(title = "测试会话"))
            val turns = db.lifeKnowledgeTurnDao()
            val started = CompletableDeferred<Unit>()
            val runner = LifeKnowledgeTurnRunner(turns, AiGateway {
                flow {
                    emit(AiEvent.Text("半段回答"))
                    started.complete(Unit)
                    awaitCancellation()
                }
            })
            val job = launch { runner.send(request(session), character) }
            started.await()
            job.cancelAndJoin()
            val stopped = turns.observe(session).first().single()
            assertEquals(MessageAnswerStatus.STOPPED, stopped.status)
            assertEquals("半段回答", stopped.answer)
            assertTrue(db.chatDao().getMessagesForChat(session).isEmpty())
        } finally {
            db.close()
        }
    }
}
