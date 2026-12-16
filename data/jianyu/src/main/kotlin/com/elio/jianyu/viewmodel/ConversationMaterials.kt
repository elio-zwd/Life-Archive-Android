package com.elio.jianyu.viewmodel

import android.app.Application
import com.elio.jianyu.data.CharacterRepository
import com.elio.jianyu.data.ChatRepository
import com.elio.jianyu.domain.ArtifactMessageSourceEntity
import com.elio.jianyu.domain.ArtifactSources
import com.elio.jianyu.domain.Character
import com.elio.jianyu.domain.ConfirmedArtifactEntity
import com.elio.jianyu.domain.ContextContentHasher
import com.elio.jianyu.domain.ContextSourceLifecycle
import com.elio.jianyu.domain.ContextSourceType
import com.elio.jianyu.domain.CreateMaterialCommand
import com.elio.jianyu.domain.JianyuRepository
import com.elio.jianyu.domain.Material
import com.elio.jianyu.domain.MaterialFilter
import com.elio.jianyu.domain.Message
import com.elio.jianyu.domain.PersonalContextFilter
import com.elio.jianyu.domain.RepositoryError
import com.elio.jianyu.domain.RepositoryResult
import com.elio.jianyu.material.MaterialDocumentReadResult
import com.elio.jianyu.material.MaterialDocumentReader
import com.elio.jianyu.result.ArtifactType
import com.elio.jianyu.roundtable.RoleAnswerOptions
import com.elio.jianyu.roundtable.TranscriptBuilder
import com.elio.jianyu.skill.knowledge.SkillKnowledgeSelection
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

internal class ConversationMaterials(
    private val application: Application,
    private val chatRepo: ChatRepository,
    private val charRepo: CharacterRepository,
    private val formalRepository: JianyuRepository?,
    private val records: ConversationRecords,
    private val contexts: ConversationContexts,
    private val _currentSessionId: StateFlow<Long?>,
    private val currentMessages: StateFlow<List<Message>>,
    private val _thinkingIntensity: StateFlow<String>,
    private val _errorMessage: MutableStateFlow<String?>,
) {
    suspend fun exportConversation(sessionId: Long): String = withContext(Dispatchers.IO) {
        val session = chatRepo.getSessionById(sessionId) ?: return@withContext ""
        val messages = chatRepo.getMessages(sessionId).filter { !it.isPending }
        if (messages.isEmpty()) return@withContext ""

        val sb = java.lang.StringBuilder()
        sb.append("# ${session.title}\n")
        val dateStr = android.text.format.DateFormat.format("yyyy-MM-dd HH:mm:ss", session.createdAt).toString()
        sb.append("**时间**：$dateStr\n\n")

        for (msg in messages) {
            if (msg.senderId == "user") {
                sb.append("## 👤 用户\n")
                sb.append("> ${msg.text}\n\n")
            } else {
                sb.append("### ${msg.avatar} ${msg.senderName}\n")
                sb.append("${msg.text}\n\n")
            }
        }
        sb.toString()
    }

    /** 读取当前 formal 会话可选资料与全局个人背景；跨会话资料不进入候选。 */
    suspend fun loadAvailableConversationContext(): Pair<
        List<com.elio.jianyu.domain.Material>,
        List<com.elio.jianyu.domain.PersonalContext>
    > = withContext(Dispatchers.IO) {
        val repository = formalRepository
            ?: return@withContext emptyList<com.elio.jianyu.domain.Material>() to emptyList()
        val sessionId = _currentSessionId.value
            ?: return@withContext emptyList<com.elio.jianyu.domain.Material>() to emptyList()
        val formal = records.ensureFormalConversation(sessionId)
            ?: return@withContext emptyList<com.elio.jianyu.domain.Material>() to emptyList()
        val materials = (
            repository.listMaterials(
                MaterialFilter(
                    issueId = formal.issueId,
                    lifecycles = setOf(ContextSourceLifecycle.ACTIVE),
                ),
            ) as? RepositoryResult.Success
            )?.value.orEmpty()
            .filter { materialIsAvailableForConversation(it, formal) }
        val personal = (
            repository.listPersonalContexts(
                PersonalContextFilter(lifecycles = setOf(ContextSourceLifecycle.ACTIVE)),
            ) as? RepositoryResult.Success
            )?.value.orEmpty()
        materials to personal
    }

    fun confirmConversationContext(selections: List<ConversationContextSelection>): Boolean {
        val sessionId = _currentSessionId.value ?: return false
        val confirmed = contexts.confirm(sessionId, selections)
        if (!confirmed) _errorMessage.value = "参考内容确认不完整，请检查正文和敏感内容确认。"
        return confirmed
    }

    fun currentConversationContextSelections(): List<ConversationContextSelection> =
        _currentSessionId.value?.let(contexts::pending).orEmpty()

    fun addSkillKnowledgeToCurrentConversation(
        selection: SkillKnowledgeSelection,
    ): Boolean {
        val sessionId = _currentSessionId.value ?: return false
        if (
            selection.skillId.isBlank() ||
            selection.documentId.isBlank() ||
            selection.title.isBlank() ||
            selection.relativePath.isBlank() ||
            selection.content.isBlank() ||
            selection.contentHash != ContextContentHasher.hash(selection.content)
        ) {
            return false
        }
        val existing = contexts.pending(sessionId)
            .filterNot {
                it.sourceType == ContextSourceType.SKILL_KNOWLEDGE &&
                    it.sourceId == selection.documentId
            }
        val order = (existing.maxOfOrNull { it.confirmationOrder } ?: -1) + 1
        return confirmConversationContext(
            existing + ConversationContextSelection(
                sourceType = ContextSourceType.SKILL_KNOWLEDGE,
                sourceId = selection.documentId,
                title = selection.title,
                content = selection.content,
                sourceKind = selection.skillId,
                sourceLocator = selection.relativePath,
                expectedSourceHash = selection.contentHash,
                expectedSourceUpdatedAt = 0L,
                confirmationOrder = order,
                networkAllowed = true,
                sensitive = false,
                sensitiveConfirmed = false,
            ),
        )
    }

    fun currentActiveConversationContextSelections(): List<ConversationContextSelection> =
        _currentSessionId.value?.let(contexts::active).orEmpty()

    suspend fun preparePendingConversationContext(
        sessionId: Long,
        questionRunId: Long,
        targetCharacterIds: List<String>,
        responseMode: TranscriptBuilder.ResponseMode,
    ): RepositoryResult<List<ConversationContextSelection>> {
        val captured = contexts.capture(sessionId)
        if (captured.isEmpty()) return RepositoryResult.Success(emptyList())

        val repository = formalRepository ?: return RepositoryResult.Failure(
            RepositoryError.CompatibilityFailure(
                "prepare_conversation_context_usage",
                "repository_unavailable",
            ),
        )
        val formal = records.ensureFormalConversation(sessionId) ?: return RepositoryResult.Failure(
            RepositoryError.CompatibilityFailure(
                "prepare_conversation_context_usage",
                "formal_conversation_unavailable",
            ),
        )
        val messages = chatRepo.getMessages(sessionId)
        val charactersById = charRepo.allCharacters.first().associateBy(Character::id)
        val targetCharacters = targetCharacterIds.mapNotNull(charactersById::get)
        val appContext = application.applicationContext
        val thinking = currentCoroutineContext()[RoleAnswerOptions]?.thinking ?: _thinkingIntensity.value
        val thinkingDirectiveLength = thinkingIntensityDirective(thinking).length
        val skillPromptCharacters = targetCharacters.associate { character ->
            character.id to (
                com.elio.jianyu.skill.SkillLoader
                    .loadSkill(appContext, character.skillAssetPath)
                    .length + thinkingDirectiveLength
                )
        }
        return contexts.recordUsage(sessionId, questionRunId, captured, repository, formal) {
            conversationBaseContextCharacters(messages, targetCharacters, responseMode, skillPromptCharacters)
        }
    }

    suspend fun saveMessageAsArtifact(messageId: Long): RepositoryResult<ConfirmedArtifactEntity> =
        withContext(Dispatchers.IO) {
            val message = currentMessages.value.firstOrNull { it.id == messageId }
                ?: return@withContext RepositoryResult.Failure(
                    RepositoryError.NotFound("message", messageId.toString())
                )
            if (message.isPending || message.text.isBlank()) {
                return@withContext RepositoryResult.Failure(
                    RepositoryError.InvalidState("confirm_artifact", "message_not_completed")
                )
            }
            val formal = records.ensureFormalConversation(message.chatId)
                ?: return@withContext RepositoryResult.Failure(
                    RepositoryError.CompatibilityFailure("confirm_artifact", "formal_conversation_unavailable")
                )
            val confirmedAt = message.timestamp.coerceAtLeast(1L)
            val artifact = ConfirmedArtifactEntity(
                id = "artifact-dialog-message-$messageId",
                issueId = formal.issueId,
                stageId = formal.stageId,
                title = "${message.senderName}：${message.text.lineSequence().firstOrNull().orEmpty().take(40)}",
                content = message.text,
                artifactType = ArtifactType.KNOWLEDGE_NOTE.storageValue,
                contentFormat = "markdown",
                confirmedAt = confirmedAt,
                createdAt = confirmedAt,
                updatedAt = confirmedAt,
            )
            formalRepository?.confirmArtifact(
                com.elio.jianyu.domain.ConfirmArtifactCommand(
                    artifact = artifact,
                    sources = ArtifactSources(
                        messages = listOf(
                            ArtifactMessageSourceEntity(
                                artifactId = artifact.id,
                                issueId = formal.issueId,
                                messageId = message.id,
                                createdAt = confirmedAt,
                            )
                        )
                    ),
                )
            ) ?: RepositoryResult.Failure(
                RepositoryError.CompatibilityFailure("confirm_artifact", "repository_unavailable")
            )
        }

    suspend fun saveConversationAsArtifact(sessionId: Long): RepositoryResult<ConfirmedArtifactEntity> =
        withContext(Dispatchers.IO) {
            val markdown = exportConversation(sessionId)
            val messages = chatRepo.getMessages(sessionId).filter { !it.isPending && it.text.isNotBlank() }
            if (markdown.isBlank() || messages.isEmpty()) {
                return@withContext RepositoryResult.Failure(
                    RepositoryError.InvalidState("confirm_artifact", "conversation_empty")
                )
            }
            val formal = records.ensureFormalConversation(sessionId)
                ?: return@withContext RepositoryResult.Failure(
                    RepositoryError.CompatibilityFailure("confirm_artifact", "formal_conversation_unavailable")
                )
            val confirmedAt = messages.maxOf { it.timestamp }.coerceAtLeast(1L)
            val artifact = ConfirmedArtifactEntity(
                id = "artifact-dialog-session-$sessionId-${sha256Hex(markdown).take(16)}",
                issueId = formal.issueId,
                stageId = formal.stageId,
                title = chatRepo.getSessionById(sessionId)?.title ?: "对话成果",
                content = markdown,
                artifactType = ArtifactType.GENERAL_SUMMARY.storageValue,
                contentFormat = "markdown",
                confirmedAt = confirmedAt,
                createdAt = confirmedAt,
                updatedAt = confirmedAt,
            )
            formalRepository?.confirmArtifact(
                com.elio.jianyu.domain.ConfirmArtifactCommand(
                    artifact = artifact,
                    sources = ArtifactSources(
                        messages = messages.map { message ->
                            ArtifactMessageSourceEntity(
                                artifactId = artifact.id,
                                issueId = formal.issueId,
                                messageId = message.id,
                                createdAt = confirmedAt,
                            )
                        }
                    ),
                )
            ) ?: RepositoryResult.Failure(
                RepositoryError.CompatibilityFailure("confirm_artifact", "repository_unavailable")
            )
        }

    suspend fun attachTextMaterial(uri: String): RepositoryResult<com.elio.jianyu.domain.Material> =
        withContext(Dispatchers.IO) {
            val context = application.applicationContext
            val imported = when (val result = MaterialDocumentReader.read(context, android.net.Uri.parse(uri))) {
                is MaterialDocumentReadResult.Success -> result.document
                is MaterialDocumentReadResult.Failure -> return@withContext RepositoryResult.Failure(
                    RepositoryError.ConstraintViolation("create_material", result.code),
                )
            }
            val sessionId = _currentSessionId.value
                ?: return@withContext RepositoryResult.Failure(
                    RepositoryError.InvalidState("create_material", "conversation_missing")
                )
            val formal = records.ensureFormalConversation(sessionId)
                ?: return@withContext RepositoryResult.Failure(
                    RepositoryError.CompatibilityFailure("create_material", "formal_conversation_unavailable")
                )
            val now = System.currentTimeMillis()
            formalRepository?.createMaterial(
                CreateMaterialCommand(
                    id = "material-dialog-${System.currentTimeMillis()}",
                    issueId = formal.issueId,
                    stageId = formal.stageId,
                    title = imported.title,
                    sourceType = "file",
                    sourceLocator = imported.sourceLocator,
                    content = imported.content,
                    sourceCapturedAt = now,
                    createdAt = now,
                )
            ) ?: RepositoryResult.Failure(
                RepositoryError.CompatibilityFailure("create_material", "repository_unavailable")
            )
        }

    private fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }
}
