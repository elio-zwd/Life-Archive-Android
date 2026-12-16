package com.elio.jianyu.viewmodel

import android.app.Application
import com.elio.jianyu.JianyuAppRuntime
import com.elio.jianyu.data.CharacterRepository
import com.elio.jianyu.domain.Character
import com.elio.jianyu.skill.catalog.OfficialSkillCatalogRuntimeResult
import com.elio.jianyu.skill.role.OfficialSkillConversationRoleAdapter
import com.elio.jianyu.telemetry.PrivacySafeLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal class RoundtableCharacters(
    private val application: Application,
    private val scope: CoroutineScope,
    private val appRuntime: JianyuAppRuntime,
    private val charRepo: CharacterRepository,
) {
    private val database = appRuntime.database

    private val groupRepo = com.elio.jianyu.data.CharacterGroupRepository(database.characterGroupDao())

    val allCharacters: StateFlow<List<Character>> = charRepo.allCharacters
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allGroups: StateFlow<List<com.elio.jianyu.domain.CharacterGroup>> = groupRepo.allGroups
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _currentDetailSkillContent = MutableStateFlow<String?>(null)
    val currentDetailSkillContent: StateFlow<String?> = _currentDetailSkillContent.asStateFlow()

    fun ensureCoreCharactersExist() {
        scope.launch(Dispatchers.IO) {
            val context = application.applicationContext
            val skillConfigs = com.elio.jianyu.skill.SkillLoader.loadSkillsConfig(context)
            if (skillConfigs.isEmpty()) {
                PrivacySafeLogger.e("RoundtableViewModel", "No valid skill configuration found")
                return@launch
            }

            val catalogRuntime = runCatching {
                appRuntime.officialSkillCatalogRuntimeResult
            }.getOrNull() as? OfficialSkillCatalogRuntimeResult.Success
            val officialAdapter = OfficialSkillConversationRoleAdapter(context, charRepo)

            for (config in skillConfigs) {
                val vectorStr = config.descriptionVector.joinToString(",")
                val officialDefinition = catalogRuntime?.runtime?.catalog?.findById(config.id)
                    ?.takeIf { it.availability.executable }
                if (officialDefinition != null) {
                    val compatible = officialAdapter.ensureCompatibleCharacter(officialDefinition)
                    if (compatible != null) {
                        if (
                            compatible.skillDescriptionVector.isBlank() &&
                            vectorStr.isNotBlank()
                        ) {
                            charRepo.insert(
                                compatible.copy(skillDescriptionVector = vectorStr),
                            )
                        }
                        continue
                    }
                }

                val existing = charRepo.getCharacterById(config.id)
                val prompt = com.elio.jianyu.skill.SkillLoader.loadSkill(context, config.skillAssetPath)
                val character = Character(
                    id = config.id,
                    name = config.name,
                    avatar = config.avatar,
                    tagline = config.tagline,
                    systemPrompt = prompt,
                    skillAssetPath = config.skillAssetPath,
                    order = config.order,
                    isActive = config.isActive,
                    skillDescriptionVector = vectorStr
                )

                if (existing == null) {
                    charRepo.insert(character)
                } else {
                    charRepo.insert(
                        existing.copy(
                            name = config.name,
                            avatar = config.avatar,
                            tagline = config.tagline,
                            skillAssetPath = config.skillAssetPath,
                            systemPrompt = prompt,
                            order = config.order,
                            skillDescriptionVector = vectorStr
                        )
                    )
                }
            }

            val extraIds = listOf(
                "industry_analyst",
                "ai_visionary",
                "career_coach",
                "silver_spoon",
                "academic_dean",
                "freelance_nomad"
            )
            for (extraId in extraIds) charRepo.deleteById(extraId)
        }
    }

    fun addOrUpdateCharacter(character: Character) {
        scope.launch { charRepo.insert(character) }
    }

    fun deleteCharacter(id: String) {
        scope.launch { charRepo.deleteById(id) }
    }

    fun applyCharacterGroup(group: com.elio.jianyu.domain.CharacterGroup) {
        scope.launch(Dispatchers.IO) {
            val activeIds = group.characterIds.split(",").map { it.trim() }.toSet()
            val all = database.characterDao().getAllCharacters().first()
            val updated = all.map { char -> char.copy(isActive = activeIds.contains(char.id)) }
            database.characterDao().insertAll(updated)
        }
    }

    fun saveCurrentActiveAsGroup(name: String, description: String) {
        scope.launch(Dispatchers.IO) {
            val all = database.characterDao().getAllCharacters().first()
            val activeIds = all.filter { it.isActive }.map { it.id }.joinToString(",")
            val newGroup = com.elio.jianyu.domain.CharacterGroup(
                id = "custom_" + System.currentTimeMillis(),
                name = name,
                description = description,
                characterIds = activeIds,
                isPreset = false
            )
            groupRepo.insert(newGroup)
        }
    }

    fun deleteGroup(id: String) {
        scope.launch(Dispatchers.IO) { groupRepo.deleteById(id) }
    }

    fun loadDetailSkill(character: Character) {
        val context = application.applicationContext
        scope.launch(Dispatchers.IO) {
            try {
                _currentDetailSkillContent.value = com.elio.jianyu.skill.SkillLoader.loadSkill(
                    context,
                    character.skillAssetPath
                )
            } catch (error: Exception) {
                PrivacySafeLogger.e("RoundtableViewModel", "Skill detail loading failed", error)
                _currentDetailSkillContent.value = "无法加载该角色的思维模型详情"
            }
        }
    }

    fun clearDetailSkill() {
        _currentDetailSkillContent.value = null
    }
}
