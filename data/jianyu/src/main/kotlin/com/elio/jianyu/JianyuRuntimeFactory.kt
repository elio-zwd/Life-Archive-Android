package com.elio.jianyu

import android.content.Context
import com.elio.jianyu.audio.runtime.createJianyuAudioRuntime
import com.elio.jianyu.backup.BackupOperationGate
import com.elio.jianyu.backup.BackupOperationGateRegistry
import com.elio.jianyu.collaboration.IssueCollaborationCoordinator
import com.elio.jianyu.collaboration.OfficialCollaborationSkillEligibility
import com.elio.jianyu.data.RoomJianyuRepository
import com.elio.jianyu.data.RoundtableDatabase
import com.elio.jianyu.execution.AiExecutionNetworkGateway
import com.elio.jianyu.execution.ExecutionContextBuilder
import com.elio.jianyu.execution.ExecutionRunCoordinator
import com.elio.jianyu.execution.JianyuExecutionPersistenceGateway
import com.elio.jianyu.execution.OfficialCatalogExecutionSkillResolver
import com.elio.jianyu.lifecycle.createJianyuLifecycleRuntime
import com.elio.jianyu.network.AiManager
import com.elio.jianyu.network.AiUseCase
import com.elio.jianyu.network.GeminiEmbeddingTransport
import com.elio.jianyu.result.StageResultService
import com.elio.jianyu.skill.catalog.OfficialSkillCatalogRuntimeResult
import com.elio.jianyu.skill.catalog.createOfficialSkillCatalogRuntime
import com.elio.jianyu.skill.knowledge.AndroidSkillKnowledgeAssetReader
import com.elio.jianyu.skill.knowledge.ConversationSkillKnowledge
import com.elio.jianyu.skill.knowledge.LocalSkillQueryEmbedder
import com.elio.jianyu.skill.knowledge.SkillKnowledgeAssetRepository
import com.elio.jianyu.skill.knowledge.SkillKnowledgeQueryEmbedder
import com.elio.jianyu.skill.knowledge.SkillKnowledgeRetriever
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 仅负责构造和检查候选运行时。代次切换、租约和对外发布仍由 Provider 协调。 */
internal class JianyuRuntimeFactory(
    private val registerRecovery: (RoundtableDatabase, Job) -> Unit,
) {
    private var localSkillEmbedder: LocalSkillQueryEmbedder? = null

    @Synchronized
    private fun skillEmbedder(assets: AndroidSkillKnowledgeAssetReader): LocalSkillQueryEmbedder =
        localSkillEmbedder ?: LocalSkillQueryEmbedder(assets).also { localSkillEmbedder = it }

    private val databaseScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun createValidatedRuntime(context: Context): JianyuAppRuntime {
        val candidate = create(
            context = context,
            // 显式重试也是重新公开数据的入口，须先处理遗留替换日志。
            // 只有同一次维护内的候选重开允许跳过恢复，交给其 afterReopen 核对。
            recoverPendingOperations = true,
        )
        try {
            validateRuntimeHealth(candidate)
            return candidate
        } catch (error: Throwable) {
            closeDatabaseBestEffort(candidate.database)
            throw error
        }
    }

    private fun validateRuntimeHealth(candidate: JianyuAppRuntime) {
        candidate.database.openHelper.writableDatabase
            .query("SELECT 1")
            .use { cursor -> check(cursor.moveToFirst()) { "database_minimal_query_failed" } }
        candidate.database.openHelper.writableDatabase
            .query("PRAGMA foreign_key_check")
            .use { cursor -> check(cursor.count == 0) { "database_foreign_key_check_failed" } }
    }

    fun closeDatabaseBestEffort(database: RoundtableDatabase) {
        runCatching {
            RoundtableDatabase.closeAndClear(database)
        }.onFailure {
            runCatching {
                if (database.isOpen) {
                    database.close()
                }
            }
        }
    }

    fun create(
        context: Context,
        recoverPendingOperations: Boolean,
    ): JianyuAppRuntime {
        if (recoverPendingOperations) com.elio.jianyu.backup.complete.CompleteTransferRecovery.recover(context)
        val catalogRuntimeResult = createOfficialSkillCatalogRuntime(context)
        val database = RoundtableDatabase.getDatabase(
            context = context,
            scope = databaseScope,
        )
        BackupOperationGateRegistry.register(database, BackupOperationGate.forContext(context))
        try {
            val repository = when (catalogRuntimeResult) {
                is OfficialSkillCatalogRuntimeResult.Success -> RoomJianyuRepository(
                    database = database,
                    officialSkillIdValidator = catalogRuntimeResult.runtime.validator,
                )
                is OfficialSkillCatalogRuntimeResult.Failure -> RoomJianyuRepository(
                    database = database,
                )
            }
            val skillAssets = AndroidSkillKnowledgeAssetReader(context)
            val skillKnowledgeRepository = SkillKnowledgeAssetRepository(skillAssets)
            val cloudEmbedder = SkillKnowledgeQueryEmbedder { sessionId, input, onAttemptStarted ->
                GeminiEmbeddingTransport.embedQuery(context, sessionId, input, onAttemptStarted)
            }
            val skillKnowledgeRetriever = SkillKnowledgeRetriever(
                repository = skillKnowledgeRepository,
                embedder = cloudEmbedder,
            )
            val conversationSkillKnowledge = ConversationSkillKnowledge(
                cloudRepository = skillKnowledgeRepository, cloudEmbedder = cloudEmbedder,
                localRepository = SkillKnowledgeAssetRepository(skillAssets, localIndex = true),
                localEmbedder = skillEmbedder(skillAssets),
            )
            var collaborationCoordinator: IssueCollaborationCoordinator? = null
            val executionCoordinator = when (catalogRuntimeResult) {
                is OfficialSkillCatalogRuntimeResult.Success -> {
                    val skillResolver = OfficialCatalogExecutionSkillResolver(
                        context = context,
                        catalog = catalogRuntimeResult.runtime.catalog,
                        executionEligibility = catalogRuntimeResult.runtime.executionEligibility,
                    )
                    ExecutionRunCoordinator(
                        persistence = JianyuExecutionPersistenceGateway(repository),
                        skillResolver = skillResolver,
                        networkGateway = AiExecutionNetworkGateway(context),
                        skillKnowledgeRetriever = skillKnowledgeRetriever,
                        contextBuilder = ExecutionContextBuilder(),
                        modelIdResolver = {
                            AiManager.configuration(context).configuration.value
                                .modelFor(AiUseCase.ISSUE_EXECUTION)
                                .modelId
                        },
                    ).also { coordinator ->
                        collaborationCoordinator = IssueCollaborationCoordinator(
                            repository = repository,
                            executionCoordinator = coordinator,
                            integratorResolver = skillResolver,
                            eligibility = OfficialCollaborationSkillEligibility(
                                catalog = catalogRuntimeResult.runtime.catalog,
                                executionEligibility = catalogRuntimeResult.runtime.executionEligibility,
                            ),
                            modelIdResolver = {
                                AiManager.configuration(context).configuration.value
                                    .modelFor(AiUseCase.ISSUE_EXECUTION)
                                    .modelId
                            },
                        )
                    }
                }
                is OfficialSkillCatalogRuntimeResult.Failure -> null
            }
            val audioRuntime = createJianyuAudioRuntime(context, database)
            val lifecycleRuntime = createJianyuLifecycleRuntime(
                context = context,
                database = database,
                repository = repository,
                audioRuntime = audioRuntime,
                executionCoordinator = executionCoordinator,
                collaborationCoordinator = collaborationCoordinator,
            )
            if (recoverPendingOperations) {
                val recoveryJob = databaseScope.launch {
                    lifecycleRuntime.purgeCoordinator.recoverPendingOperations()
                }
                registerRecovery(database, recoveryJob)
            }
            return JianyuAppRuntime(
                repository = repository,
                officialSkillCatalogRuntimeResult = catalogRuntimeResult,
                executionCoordinator = executionCoordinator,
                collaborationCoordinator = collaborationCoordinator,
                skillKnowledgeRepository = skillKnowledgeRepository,
                skillKnowledgeRetriever = skillKnowledgeRetriever,
                conversationSkillKnowledge = conversationSkillKnowledge,
                stageResultService = StageResultService(repository),
                audioRuntime = audioRuntime,
                lifecycleRuntime = lifecycleRuntime,
                database = database,
            )
        } catch (error: Throwable) {
            closeDatabaseBestEffort(database)
            throw error
        }
    }
}
