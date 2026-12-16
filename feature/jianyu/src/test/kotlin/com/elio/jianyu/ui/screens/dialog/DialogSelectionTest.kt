package com.elio.jianyu.ui.screens.dialog

import com.elio.jianyu.domain.ContextSourceType
import com.elio.jianyu.domain.ContextSourceLifecycle
import com.elio.jianyu.domain.PersonalContext
import org.junit.Assert.*
import org.junit.Test

class DialogSelectionTest {
    private val material = DialogContextCandidate(
        sourceType = ContextSourceType.MATERIAL, sourceId = "same", title = "资料",
        content = "全文", expectedSourceHash = "hash", expectedSourceUpdatedAt = 1,
        sensitive = false,
    )
    private val personal = material.copy(sourceType = ContextSourceType.PERSONAL_CONTEXT, sensitive = true)

    @Test fun onlyAnUnchangedSourceCanReuseTheExcerptAndSensitiveConfirmation() {
        val source = PersonalContext("same", "标题", "完整正文", "hash", true, ContextSourceLifecycle.ACTIVE, 1, 1)
        val selected = personal.copy(content = "摘录", selected = true, selectionOrder = 3, sensitiveConfirmed = true)
        val confirmed = DialogContextState(listOf(selected)).confirmedSelections()
        assertTrue(confirmed.single().networkAllowed)
        val restored = dialogContextState(emptyList(), listOf(source), confirmed).selectedItems.single()
        assertEquals("摘录", restored.content)
        assertEquals(3, restored.selectionOrder)
        assertTrue(restored.sensitiveConfirmed)
        for (changed in listOf(source.copy(updatedAt = 2), source.copy(contentHash = "changed"))) {
            val candidate = dialogContextState(emptyList(), listOf(changed), confirmed).candidates.single()
            assertFalse(candidate.selected)
            assertFalse(candidate.sensitiveConfirmed)
            assertEquals("完整正文", candidate.content)
        }
    }

    @Test fun sameIdAcrossSourcesKeepsSelectionOrderUntilDeselected() {
        var state = DialogContextState(listOf(material, personal))
        state = updateDialogContextCandidate(state, personal.copy(selected = true))
        state = updateDialogContextCandidate(state, material.copy(selected = true))
        state = updateDialogContextCandidate(state, personal.copy(selected = true, sensitiveConfirmed = true))
        assertEquals(listOf(personal.sourceType, material.sourceType), state.selectedItems.map { it.sourceType })
        assertTrue(state.selectedItems.first().sensitiveConfirmed)
        state = updateDialogContextCandidate(state, personal)
        state = updateDialogContextCandidate(state, personal.copy(selected = true))
        assertEquals(listOf(1, 2), state.selectedItems.map { it.selectionOrder })
        assertSame(state, updateDialogContextCandidate(state, material.copy(sourceId = "missing")))
    }

    @Test fun switchingSessionKeepsDraftWhileSubmissionClearsIt() {
        val typed = reduceDialogLocalState(DialogUiState(), DialogEvent.InputTextChanged("草稿"))
        val menu = reduceDialogLocalState(typed, DialogEvent.ClickAtButton)
        val selected = reduceDialogLocalState(menu, DialogEvent.SelectMultiRoleAnswer)
        assertEquals(DialogOverlayType.NONE, selected.activeOverlay)
        assertTrue(selected.composerState.isMultiRoleAnswer)
        assertEquals(typed.composerState, clearComposerReplySelection(selected.composerState))
        assertEquals(DialogComposerState(), clearComposerAfterSubmission(selected.composerState))
    }
}
