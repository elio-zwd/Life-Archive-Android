package com.elio.jianyu.ui.screens.dialog

/** 仅处理页面局部交互，不伪造或修改真实业务数据。 */
internal fun reduceDialogLocalState(
    currentState: DialogUiState,
    event: DialogEvent,
): DialogUiState = when (event) {
    is DialogEvent.SetDrawerOpen -> currentState.copy(
        activeOverlay = if (event.open) DialogOverlayType.DRAWER_SESSIONS else DialogOverlayType.NONE,
    )
    is DialogEvent.SetOverlay -> currentState.copy(activeOverlay = event.overlay)
    DialogEvent.DismissOverlay -> currentState.copy(activeOverlay = DialogOverlayType.NONE)
    DialogEvent.ToggleMoreMenu -> currentState.copy(isMoreMenuOpen = !currentState.isMoreMenuOpen)
    DialogEvent.DismissMoreMenu -> currentState.copy(isMoreMenuOpen = false)
    is DialogEvent.InputTextChanged -> currentState.copy(
        composerState = currentState.composerState.copy(inputText = event.text),
    )
    DialogEvent.ClickPlusButton -> currentState.copy(
        activeOverlay = DialogOverlayType.SHEET_COMPOSER_PLUS_MENU,
    )
    DialogEvent.ClickAtButton -> currentState.copy(
        activeOverlay = DialogOverlayType.SHEET_TARGET_ROLE_SELECT,
    )
    is DialogEvent.SelectReplyTargetRole -> currentState.copy(
        composerState = currentState.composerState.copy(
            targetRole = event.role,
            isMultiRoleAnswer = false,
        ),
        activeOverlay = DialogOverlayType.NONE,
    )
    DialogEvent.SelectMultiRoleAnswer -> currentState.copy(
        composerState = currentState.composerState.copy(
            targetRole = null,
            isMultiRoleAnswer = true,
        ),
        activeOverlay = DialogOverlayType.NONE,
    )
    DialogEvent.ClearReplyTargetRole -> currentState.copy(
        composerState = currentState.composerState.copy(
            targetRole = null,
            isMultiRoleAnswer = false,
        ),
    )
    is DialogEvent.ClickSkillCard -> {
        val role = currentState.activeRoles.firstOrNull { it.id == event.skillId }
        if (role == null) {
            currentState
        } else {
            currentState.copy(
                activeOverlay = DialogOverlayType.SHEET_SKILL_DETAIL,
                selectedSkillDetail = SkillRoleDetailUiModel(
                    role = role,
                    isInCurrentSession = true,
                    fullDescription = role.shortDescription,
                    capabilities = emptyList(),
                ),
            )
        }
    }
    DialogEvent.ClickAddSkillCard -> currentState.copy(
        activeOverlay = DialogOverlayType.SHEET_ADD_SKILL,
    )
    is DialogEvent.SearchSessions -> currentState.copy(
        drawerData = currentState.drawerData.copy(searchQuery = event.query),
    )
    is DialogEvent.SearchSkillsToAdd -> currentState.copy(
        addSkillCatalog = currentState.addSkillCatalog.copy(searchQuery = event.query),
    )
    else -> currentState
}

/** @ 点名与多角色选择只作用于当前一次请求，发送后必须复位。 */
internal fun clearComposerAfterSubmission(state: DialogComposerState): DialogComposerState =
    clearComposerReplySelection(state).copy(inputText = "")

/** 切换会话或移除被点名角色时保留草稿，只清除本次回复范围。 */
internal fun clearComposerReplySelection(state: DialogComposerState): DialogComposerState =
    state.copy(
        targetRole = null,
        isMultiRoleAnswer = false,
    )
