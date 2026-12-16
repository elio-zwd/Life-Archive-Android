package com.elio.jianyu.ui.screens.skills

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.elio.jianyu.domain.JianyuRepository
import com.elio.jianyu.skill.catalog.OfficialSkillCatalogRuntime
import com.elio.jianyu.skill.catalog.OfficialSkillCatalogRuntimeResult
import com.elio.jianyu.skill.catalog.OfficialSkillUseRequest
import java.util.UUID

/**
 * PR09-04 可直接消费的稳定公共入口。
 *
 * App 组合层应先创建 [OfficialSkillCatalogRuntime]，使用其中 validator 构造
 * RoomJianyuRepository，再把同一 runtime 传入本 Route，保证目录与 ID 校验事实源一致。
 */
@Composable
fun OfficialSkillCatalogRoute(
    presentationLoader: com.elio.jianyu.skill.role.RolePresentationLoader,

    repository: JianyuRepository,
    runtime: OfficialSkillCatalogRuntime,
    onUseSkill: (OfficialSkillUseRequest) -> Unit,
    modifier: Modifier = Modifier,
    initialSkillId: String? = null,
    onDismissInitialDetail: (() -> Unit)? = null,
    clock: () -> Long = System::currentTimeMillis,
    combinationIdFactory: () -> String = { "official-combination-${UUID.randomUUID()}" },
) {
    OfficialSkillCatalogRoute(
        presentationLoader = presentationLoader,
        repository = repository,
        catalog = runtime.catalog,
        preferences = runtime.preferences,
        onUseSkill = onUseSkill,
        modifier = modifier,
        initialSkillId = initialSkillId,
        onDismissInitialDetail = onDismissInitialDetail,
        clock = clock,
        combinationIdFactory = combinationIdFactory,
    )
}

/** Catalog 解析失败时保持本地错误状态，不降级为允许任意官方 ID。 */
@Composable
fun OfficialSkillCatalogRoute(
    presentationLoader: com.elio.jianyu.skill.role.RolePresentationLoader,

    repository: JianyuRepository,
    runtimeResult: OfficialSkillCatalogRuntimeResult,
    onUseSkill: (OfficialSkillUseRequest) -> Unit,
    modifier: Modifier = Modifier,
    initialSkillId: String? = null,
    onDismissInitialDetail: (() -> Unit)? = null,
) {
    when (runtimeResult) {
        is OfficialSkillCatalogRuntimeResult.Failure -> OfficialSkillCatalogScreen(
            uiState = OfficialSkillCatalogUiState(
                isLoading = false,
                catalogError = runtimeResult.message,
            ),
            onEvent = {},
            modifier = modifier,
        )
        is OfficialSkillCatalogRuntimeResult.Success -> OfficialSkillCatalogRoute(
            presentationLoader = presentationLoader,
            repository = repository,
            runtime = runtimeResult.runtime,
            onUseSkill = onUseSkill,
            modifier = modifier,
            initialSkillId = initialSkillId,
            onDismissInitialDetail = onDismissInitialDetail,
        )
    }
}
