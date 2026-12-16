package com.elio.jianyu.data

import com.elio.jianyu.domain.*

internal class ContextUsageRepositoryComponent(
    private val transactions: JianyuRepositoryTransactions,
) {
    suspend fun prepareExecutionContext(
        command: PrepareExecutionContextCommand,
    ): RepositoryResult<PreparedExecutionContext> =
        transactions.transaction("prepare_execution_context") {
            prepareExecutionContextInTransaction(command)
        }

    suspend fun prepareAndRecordConversationContextUsage(
        command: PrepareExecutionContextCommand,
        usageScopeId: String,
    ): RepositoryResult<PreparedExecutionContext> =
        transactions.transaction("prepare_conversation_context_usage") {
            when (val prepared = prepareExecutionContextInTransaction(command)) {
                is RepositoryResult.Failure -> prepared
                is RepositoryResult.Success -> {
                    when (
                        val recorded = recordPreparedConversationContextUsage(
                            prepared = prepared.value,
                            usageScopeId = usageScopeId,
                        )
                    ) {
                        is RepositoryResult.Failure -> recorded
                        is RepositoryResult.Success -> RepositoryResult.Success(
                            value = prepared.value.copy(usage = recorded.value),
                            idempotent = recorded.idempotent,
                        )
                    }
                }
            }
        }

    private suspend fun JianyuRepositoryDao.prepareExecutionContextInTransaction(
        command: PrepareExecutionContextCommand,
    ): RepositoryResult<PreparedExecutionContext> {
        require(command.preparedAt > 0L)
        val draft = command.draft
        if (!draft.confirmed) {
            return validationFailure(ContextValidationError.CONFIRMATION_REQUIRED)
        }
        val stage = getStage(draft.stageId)
        if (stage == null || stage.issueId != draft.issueId) {
            return RepositoryResult.Failure(
                RepositoryError.NotFound("stage", draft.stageId),
            )
        }
        val verified = mutableListOf<ConfirmedContextItem>()
        for (item in draft.items) {
            when (item.sourceType) {
                ContextSourceType.MATERIAL -> {
                    val source = getMaterialReference(item.sourceId)
                        ?: return validationFailure(ContextValidationError.SOURCE_NOT_FOUND)
                    lifecycleError(source.lifecycleState)?.let { return validationFailure(it) }
                    if (
                        source.issueId != draft.issueId ||
                        (source.stageId != null && source.stageId != draft.stageId)
                    ) {
                        return validationFailure(ContextValidationError.SOURCE_NOT_FOUND)
                    }
                    if (
                        source.updatedAt != item.expectedSourceUpdatedAt ||
                        source.contentHash != item.expectedSourceHash
                    ) {
                        return validationFailure(ContextValidationError.SOURCE_STALE)
                    }
                    if (
                        !ContextContentHasher.normalize(source.content)
                            .contains(ContextContentHasher.normalize(item.content))
                    ) {
                        return validationFailure(ContextValidationError.CONTENT_HASH_MISMATCH)
                    }
                    verified += item.copy(
                        title = source.title,
                        sourceKind = source.sourceType,
                        sourceLocator = source.sourceLocator,
                        sourcePublishedAt = source.sourcePublishedAt,
                        sourceCapturedAt = source.sourceCapturedAt,
                        sensitive = source.sensitive,
                    )
                }
                ContextSourceType.PERSONAL_CONTEXT -> {
                    val source = getPersonalContextEntry(item.sourceId)
                        ?: return validationFailure(ContextValidationError.SOURCE_NOT_FOUND)
                    lifecycleError(source.lifecycleState)?.let { return validationFailure(it) }
                    if (
                        source.updatedAt != item.expectedSourceUpdatedAt ||
                        source.contentHash != item.expectedSourceHash
                    ) {
                        return validationFailure(ContextValidationError.SOURCE_STALE)
                    }
                    if (
                        !ContextContentHasher.normalize(source.content)
                            .contains(ContextContentHasher.normalize(item.content))
                    ) {
                        return validationFailure(ContextValidationError.CONTENT_HASH_MISMATCH)
                    }
                    verified += item.copy(title = source.title, sensitive = source.sensitive)
                }
                ContextSourceType.SKILL_KNOWLEDGE -> {
                    val normalized = ContextContentHasher.normalize(item.content)
                    if (
                        normalized.isBlank() ||
                        item.sourceKind.isBlank() ||
                        item.sourceLocator.isNullOrBlank()
                    ) {
                        return validationFailure(ContextValidationError.SOURCE_NOT_FOUND)
                    }
                    val actualHash = ContextContentHasher.hash(normalized)
                    if (
                        item.expectedSourceHash != actualHash ||
                        item.contentHash != actualHash
                    ) {
                        return validationFailure(ContextValidationError.CONTENT_HASH_MISMATCH)
                    }
                    verified += item.copy(
                        content = normalized,
                        contentHash = actualHash,
                        expectedSourceHash = actualHash,
                        networkAllowed = true,
                        sensitive = false,
                        sensitiveConfirmed = false,
                    )
                }
            }
        }
        return when (
            val validated = ContextSelectionValidator.validate(
                baseContextCharacters = draft.baseContextCharacters,
                items = verified,
                maxContextCharacters = command.maxContextCharacters,
            )
        ) {
            is ContextPreparationResult.Invalid ->
                validationFailure(validated.errors.first())
            is ContextPreparationResult.Ready -> RepositoryResult.Success(
                PreparedExecutionContext(
                    preparation = validated,
                    usage = createUsageWriteSet(draft, validated.items, command.preparedAt),
                ),
            )
        }
    }

    suspend fun listRunContextUsage(
        runId: String,
    ): RepositoryResult<List<ContextUsageSnapshot>> =
        transactions.transaction("list_run_context_usage") {
            if (getExecutionRun(runId) == null) {
                return@transaction RepositoryResult.Failure(
                    RepositoryError.NotFound("execution_run", runId),
                )
            }
            val materials = getMaterialUsagesForRun(runId).map { usage ->
                ContextUsageSnapshot(
                    sourceType = ContextSourceType.MATERIAL,
                    sourceId = usage.materialReferenceId,
                    title = usage.titleSnapshot.takeIf(String::isNotBlank),
                    sourceKind = usage.sourceTypeSnapshot.takeIf(String::isNotBlank),
                    sourceLocator = usage.sourceLocatorSnapshot,
                    content = usage.contentSnapshot,
                    contentHash = usage.contentHash.takeIf(String::isNotBlank),
                    contentState = usage.contentState,
                    userConfirmedAt = usage.userConfirmedAt,
                    usedAt = usage.createdAt,
                    networkAllowed = usage.networkAllowed,
                    sensitive = usage.sensitive,
                )
            }
            val personal = getPersonalContextUsagesForRun(runId).map { usage ->
                ContextUsageSnapshot(
                    sourceType = ContextSourceType.PERSONAL_CONTEXT,
                    sourceId = usage.personalContextEntryId,
                    title = usage.titleSnapshot.takeIf(String::isNotBlank),
                    sourceKind = "personal_context",
                    sourceLocator = null,
                    content = usage.contentSnapshot,
                    contentHash = usage.contentHash.takeIf(String::isNotBlank),
                    contentState = usage.contentState,
                    userConfirmedAt = usage.userConfirmedAt,
                    usedAt = usage.createdAt,
                    networkAllowed = usage.networkAllowed,
                    sensitive = usage.sensitive,
                )
            }
            val skillKnowledge = getSkillKnowledgeUsagesForRun(runId).map { usage ->
                ContextUsageSnapshot(
                    sourceType = ContextSourceType.SKILL_KNOWLEDGE,
                    sourceId = usage.documentId,
                    title = usage.titleSnapshot.takeIf(String::isNotBlank),
                    sourceKind = usage.sourceSkillId,
                    sourceLocator = usage.relativePathSnapshot,
                    content = usage.contentSnapshot,
                    contentHash = usage.contentHash.takeIf(String::isNotBlank),
                    contentState = SnapshotContentState.AVAILABLE,
                    userConfirmedAt = usage.userConfirmedAt,
                    usedAt = usage.createdAt,
                    networkAllowed = true,
                    sensitive = false,
                )
            }
            RepositoryResult.Success(
                (materials + personal + skillKnowledge).sortedWith(
                    compareBy({ it.userConfirmedAt }, { it.sourceType.storageValue }, { it.sourceId }),
                ),
            )
        }

    private fun createUsageWriteSet(
        draft: ContextSelectionDraft,
        items: List<ConfirmedContextItem>,
        preparedAt: Long,
    ): ContextUsageWriteSet = ContextUsageWriteSet(
        materials = items.filter { it.sourceType == ContextSourceType.MATERIAL }.map { item ->
            MaterialUsageSnapshotEntity(
                id = "${draft.runId}:material:${item.sourceId}",
                issueId = draft.issueId,
                stageId = draft.stageId,
                runId = draft.runId,
                materialReferenceId = item.sourceId,
                titleSnapshot = item.title,
                sourceTypeSnapshot = item.sourceKind,
                sourceLocatorSnapshot = item.sourceLocator,
                contentSnapshot = ContextContentHasher.normalize(item.content),
                contentHash = ContextContentHasher.hash(item.content),
                sourcePublishedAtSnapshot = item.sourcePublishedAt,
                sourceCapturedAtSnapshot = item.sourceCapturedAt,
                userConfirmedAt = item.userConfirmedAt,
                createdAt = preparedAt,
                networkAllowed = item.networkAllowed,
                sensitive = item.sensitive,
            )
        },
        personalContexts = items
            .filter { it.sourceType == ContextSourceType.PERSONAL_CONTEXT }
            .map { item ->
                PersonalContextUsageSnapshotEntity(
                    id = "${draft.runId}:personal:${item.sourceId}",
                    issueId = draft.issueId,
                    stageId = draft.stageId,
                    runId = draft.runId,
                    personalContextEntryId = item.sourceId,
                    titleSnapshot = item.title,
                    contentSnapshot = ContextContentHasher.normalize(item.content),
                    contentHash = ContextContentHasher.hash(item.content),
                    userConfirmedAt = item.userConfirmedAt,
                    createdAt = preparedAt,
                    networkAllowed = item.networkAllowed,
                    sensitive = item.sensitive,
                )
            },
        skillKnowledge = items
            .filter { it.sourceType == ContextSourceType.SKILL_KNOWLEDGE }
            .map { item ->
                SkillKnowledgeUsageSnapshotEntity(
                    id = "${draft.runId}:skill-knowledge:${item.sourceId}",
                    issueId = draft.issueId,
                    stageId = draft.stageId,
                    runId = draft.runId,
                    sourceSkillId = item.sourceKind,
                    documentId = item.sourceId,
                    titleSnapshot = item.title,
                    relativePathSnapshot = requireNotNull(item.sourceLocator),
                    contentSnapshot = ContextContentHasher.normalize(item.content),
                    contentHash = ContextContentHasher.hash(item.content),
                    userConfirmedAt = item.userConfirmedAt,
                    createdAt = preparedAt,
                )
            },
        sourceExpectations = items.map { item ->
            ContextSourceExpectation(
                sourceType = item.sourceType,
                sourceId = item.sourceId,
                expectedUpdatedAt = item.expectedSourceUpdatedAt,
                expectedContentHash = item.expectedSourceHash,
            )
        },
    ).sorted()

    private fun lifecycleError(state: ContextSourceLifecycle): ContextValidationError? = when (state) {
        ContextSourceLifecycle.ACTIVE -> null
        ContextSourceLifecycle.DISABLED -> ContextValidationError.SOURCE_DISABLED
        ContextSourceLifecycle.ARCHIVED -> ContextValidationError.SOURCE_ARCHIVED
        ContextSourceLifecycle.DELETED -> ContextValidationError.SOURCE_DELETED
        ContextSourceLifecycle.PURGE_REQUESTED,
        ContextSourceLifecycle.PURGED -> ContextValidationError.SOURCE_PURGED
    }

    private fun validationFailure(error: ContextValidationError): RepositoryResult.Failure =
        RepositoryResult.Failure(
            RepositoryError.ConstraintViolation("prepare_execution_context", error.code),
        )
}
