package com.elio.jianyu.ui.screens.dialog

import com.elio.jianyu.domain.ContextSourceType
import com.elio.jianyu.domain.Material
import com.elio.jianyu.domain.PersonalContext
import com.elio.jianyu.viewmodel.ConversationContextSelection

internal data class DialogContextCandidate(
    val sourceType: ContextSourceType,
    val sourceId: String,
    val title: String,
    val content: String,
    val sourceKind: String = "",
    val sourceLocator: String? = null,
    val expectedSourceHash: String,
    val expectedSourceUpdatedAt: Long,
    val sensitive: Boolean,
    val selected: Boolean = false,
    val selectionOrder: Int? = null,
    val sensitiveConfirmed: Boolean = false,
    val expanded: Boolean = false,
)

internal data class DialogContextState(
    val candidates: List<DialogContextCandidate>,
) {
    val selectedItems: List<DialogContextCandidate>
        get() = candidates
            .filter { it.selected }
            .sortedBy { it.selectionOrder ?: Int.MAX_VALUE }
}

internal fun updateDialogContextCandidate(
    state: DialogContextState,
    candidate: DialogContextCandidate,
): DialogContextState {
    val current = state.candidates.firstOrNull {
        it.sourceType == candidate.sourceType && it.sourceId == candidate.sourceId
    } ?: return state
    val normalized = when {
        candidate.selected && !current.selected -> candidate.copy(
            selectionOrder = (state.candidates.mapNotNull { it.selectionOrder }.maxOrNull() ?: -1) + 1,
        )
        !candidate.selected -> candidate.copy(selectionOrder = null)
        else -> candidate.copy(selectionOrder = current.selectionOrder)
    }
    return state.copy(
        candidates = state.candidates.map {
            if (it.sourceType == normalized.sourceType && it.sourceId == normalized.sourceId) {
                normalized
            } else {
                it
            }
        },
    )
}

internal fun dialogContextState(
    materials: List<Material>,
    personalContexts: List<PersonalContext>,
    selections: List<ConversationContextSelection>,
): DialogContextState {
    val selected = selections.associateBy { it.sourceType to it.sourceId }

    // 资料换版后不能继续使用旧摘录或上次的敏感确认。
    fun DialogContextCandidate.restoreSelection(): DialogContextCandidate {
        val previous = selected[sourceType to sourceId] ?: return this
        if (previous.expectedSourceHash != expectedSourceHash ||
            previous.expectedSourceUpdatedAt != expectedSourceUpdatedAt
        ) return this
        return copy(
            content = previous.content,
            selected = true,
            selectionOrder = previous.confirmationOrder,
            sensitiveConfirmed = previous.sensitiveConfirmed,
        )
    }

    val materialCandidates = materials.map { material ->
        DialogContextCandidate(
            sourceType = ContextSourceType.MATERIAL,
            sourceId = material.id,
            title = material.title,
            content = material.content,
            sourceKind = material.sourceType,
            sourceLocator = material.sourceLocator,
            expectedSourceHash = material.contentHash,
            expectedSourceUpdatedAt = material.updatedAt,
            sensitive = material.sensitive,
        ).restoreSelection()
    }
    val personalCandidates = personalContexts.map { personal ->
        DialogContextCandidate(
            sourceType = ContextSourceType.PERSONAL_CONTEXT,
            sourceId = personal.id,
            title = personal.title,
            content = personal.content,
            sourceKind = "personal_context",
            expectedSourceHash = personal.contentHash,
            expectedSourceUpdatedAt = personal.updatedAt,
            sensitive = personal.sensitive,
        ).restoreSelection()
    }
    val skillKnowledgeCandidates = selected.values
        .filter { it.sourceType == ContextSourceType.SKILL_KNOWLEDGE }
        .sortedBy { it.confirmationOrder }
        .map { previous ->
            DialogContextCandidate(
                sourceType = ContextSourceType.SKILL_KNOWLEDGE,
                sourceId = previous.sourceId,
                title = previous.title,
                content = previous.content,
                sourceKind = previous.sourceKind,
                sourceLocator = previous.sourceLocator,
                expectedSourceHash = previous.expectedSourceHash,
                expectedSourceUpdatedAt = 0L,
                sensitive = false,
                selected = true,
                selectionOrder = previous.confirmationOrder,
                sensitiveConfirmed = false,
            )
        }
    return DialogContextState(materialCandidates + personalCandidates + skillKnowledgeCandidates)
}

internal fun DialogContextState.confirmedSelections(): List<ConversationContextSelection> =
    selectedItems.map { candidate ->
        ConversationContextSelection(
            sourceType = candidate.sourceType,
            sourceId = candidate.sourceId,
            title = candidate.title,
            content = candidate.content,
            sourceKind = candidate.sourceKind,
            sourceLocator = candidate.sourceLocator,
            expectedSourceHash = candidate.expectedSourceHash,
            expectedSourceUpdatedAt = candidate.expectedSourceUpdatedAt,
            confirmationOrder = requireNotNull(candidate.selectionOrder),
            // 勾选某项资料本身就是用户对“本次发送”的明确授权，不再二次打钩。
            networkAllowed = true,
            sensitive = candidate.sensitive,
            sensitiveConfirmed = candidate.sensitiveConfirmed,
        )
    }
