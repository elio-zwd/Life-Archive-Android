package com.elio.jianyu.viewmodel

import com.elio.jianyu.execution.SearchMode
import org.junit.Assert.*
import org.junit.Test

class RoundtablePolicyTest {
    @Test fun decisionKeepsFirstUniqueQueriesWithinBudgetAndSupportsForcedSearch() {
        val decision = parseBrokerDecision("""{"needSearch":true,"searchQueries":[" a ","","a","b","c"],"other":1}""")
        assertEquals(BrokerDecision(true, listOf("a", "b")), decision.forSearch(SearchMode.AUTO, "问题", 2))
        assertEquals(BrokerDecision(), parseBrokerDecision("").forSearch(SearchMode.AUTO, "问题", 2))
        assertEquals(BrokerDecision(true, listOf("问题")), BrokerDecision().forSearch(SearchMode.ON, "问题", 2))
        assertEquals(listOf("最新进展"), BrokerDecision().forSearch(SearchMode.ON, " ", 2).searchQueries)
        assertEquals(BrokerDecision(true, listOf("a")), parseBrokerDecision(
            """说明 {"needSearch":true,"searchQueries":["a"]}""",
        ))
    }

    @Test fun multiLineContextKeepsExistingPromptWhitespace() {
        for (mode in listOf(SearchMode.AUTO, SearchMode.ON)) {
            val prompt = brokerPrompt(mode, "第一行\n第二行")
            val indent = " ".repeat(28)
            assertTrue(prompt.contains("${indent}【对话上下文】\n${indent}第一行\n第二行\n\n${indent}【输出规范】"))
            assertTrue(brokerPrompt(mode, "单行").contains("\n【对话上下文】\n单行\n"))
        }
    }

    @Test fun retryKeepsFailureOrderAndNeverRepeatsCompletedRoles() {
        val targets = buildRetryableCharacterIds(listOf("b", "a", "b"), listOf("b", "c", "c"))
        assertEquals(listOf("b", "a", "c"), targets)
        assertEquals(listOf("b", "c"), remainingRetryableCharacterIds(targets, setOf("a", "other")))
    }

    @Test fun targetMustBelongToTheCurrentSession() {
        val roles = listOf("b", "a", "b")
        assertEquals(listOf("b", "a"), resolveRequestedSkillRoleIds(roles, null))
        assertEquals(listOf("b"), resolveRequestedSkillRoleIds(roles, "b"))
        assertTrue(resolveRequestedSkillRoleIds(roles, "missing").isEmpty())
        assertEquals(listOf("naval_ravikant", "b"), resolveDefaultSessionRoleIds(roles + "naval_ravikant"))
    }
}
