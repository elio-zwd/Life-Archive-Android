package com.elio.jianyu.ui.screens.dialog

import com.elio.jianyu.domain.LifeCitation
import com.elio.jianyu.domain.LifeExcerpt
import com.elio.jianyu.domain.LifeQuestion
import com.elio.jianyu.network.AiModel
import org.junit.Assert.*
import org.junit.Test

class DialogLifeSelectionTest {
    private fun excerpt(id: String) =
        LifeExcerpt(LifeCitation(id, "v1", "标题", 0, 2, "hash"), "正文", 1L)

    private fun preview(excerpts: List<LifeExcerpt>) = LifePreview(
        LifeQuestion(12L, "role", AiModel.GEMINI_35_FLASH, "问题", excerpts),
        automatic = true,
        notice = "自动推荐",
    )

    @Test fun automaticExcerptsStayOutOfManualSelectionWhenEditingPreview() {
        val state = DialogLifeSelection()
        val auto = excerpt("a")
        val manual = excerpt("b")
        state.lifeConfirmation.value = preview(listOf(auto))
        assertTrue(state.addExcerpt(manual))
        assertEquals(listOf(manual), state.lifeSelection.value)
        val combined = requireNotNull(state.lifeConfirmation.value)
        assertEquals(preview(listOf(auto, manual)), combined)
        state.changePreview(combined, combined.question.copy(excerpts = listOf(auto)))
        assertTrue(state.lifeSelection.value.isEmpty())
        assertEquals(preview(listOf(auto)), state.lifeConfirmation.value)
    }

    @Test fun duplicateAndFifthSourceLeaveBothSelectionsUntouched() {
        val state = DialogLifeSelection()
        val manual = excerpt("a")
        assertTrue(state.addExcerpt(manual))
        val full = preview(listOf(manual, excerpt("b"), excerpt("c"), excerpt("d")))
        state.lifeConfirmation.value = full
        assertFalse(state.addExcerpt(excerpt("b")))
        assertFalse(state.addExcerpt(excerpt("e")))
        assertEquals(listOf(manual), state.lifeSelection.value)
        assertEquals(full, state.lifeConfirmation.value)
    }
}
