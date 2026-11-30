package com.elio.jianyu.roundtable

import com.elio.jianyu.domain.Message
import com.elio.jianyu.domain.MessageAnswerStatus
import org.junit.Assert.*
import org.junit.Test

class RoleConversationHistoryTest {
    @Test
    fun followsUpUsingLatestTruncatedTextAndSixPriorRoundsWithinBudget() {
        val prior = (1..7).flatMap { number ->
            val id = number.toLong() * 100L
            listOf(
                message(id, "user", "用户问题-$number"),
                message(id + 1, "role", "自己的回复-$number", id,
                    if (number == 7) MessageAnswerStatus.TRUNCATED else MessageAnswerStatus.COMPLETED),
                message(id + 2, "other", "另一角色-$number", id),
                message(id + 3, "role", "旧失败内容-$number", id, MessageAnswerStatus.FAILED),
            )
        }
        val history = RoleConversationHistory.build(prior, "role", null)
        val recent = history.recentWithin(200)
        val older = history.olderWithin(800)
        assertTrue(recent.contains("自己的回复-7"))
        assertTrue(older.contains("用户问题-2"))
        assertFalse(older.contains("用户问题-1"))
        assertFalse((older + recent).contains("另一角色"))
        assertFalse((older + recent).contains("旧失败内容"))
        assertTrue(history.recentWithin(19).length <= 19)
        assertTrue(history.olderWithin(40).length <= 40)
    }

    private fun message(id: Long, sender: String, text: String, question: Long? = null,
                        status: String = MessageAnswerStatus.COMPLETED) =
        Message(id = id, chatId = 1L, senderId = sender, senderName = sender, avatar = "", text = text,
            questionMessageId = question, answerStatus = status)
}
