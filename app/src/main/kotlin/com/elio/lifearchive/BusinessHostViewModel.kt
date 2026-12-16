package com.elio.lifearchive

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.elio.jianyu.domain.LifeReadingReference
import com.elio.jianyu.runtime.JianyuHostRuntime
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.flow.*

internal enum class Business { LIFE, JIANYU, PET }

@HiltViewModel
internal class BusinessHostViewModel @Inject constructor(
    private val savedState: SavedStateHandle,
    runtimeProvider: Provider<JianyuHostRuntime>,
) : ViewModel() {
    private val selectedMutable = MutableStateFlow(Business.entries.find { it.name == savedState.get<String>(SELECTED) } ?: Business.LIFE)
    val selected = selectedMutable.asStateFlow()
    val companionChatRequest = savedState.getStateFlow("companion_chat_request", 0L)
    val companionSettingsRequest = savedState.getStateFlow("companion_settings_request", 0L)
    private val sessions = JianyuSessionController(runtimeProvider)
    val jianyu = sessions.state
    private val lifeNoteMutable = MutableStateFlow<NoteDestination?>(null)
    val lifeNote = lifeNoteMutable.asStateFlow()
    private val readingReferenceMutable = MutableStateFlow<LifeReadingReference?>(null)
    val readingReference = readingReferenceMutable.asStateFlow()

    init { if (selected.value == Business.JIANYU) sessions.ensureStarted(viewModelScope) }

    fun select(business: Business) {
        savedState[SELECTED] = business.name
        selectedMutable.value = business
        if (business == Business.JIANYU) sessions.ensureStarted(viewModelScope) else readingReferenceMutable.value = null
    }

    fun retryJianyu() = sessions.ensureStarted(viewModelScope, retry = true)
    fun openCompanionChat() {
        savedState["companion_chat_request"] = companionChatRequest.value + 1
        select(Business.PET)
    }
    fun openCompanionSettings() {
        savedState["companion_settings_request"] = companionSettingsRequest.value + 1
        select(Business.PET)
    }

    fun openLifeNote(destination: NoteDestination) {
        lifeNoteMutable.value = destination
        select(Business.LIFE)
    }

    fun consumeLifeNote(request: NoteDestination) {
        lifeNoteMutable.compareAndSet(request, null)
    }

    fun askFromLife(reference: LifeReadingReference) {
        if (selected.value != Business.LIFE) return
        readingReferenceMutable.value = reference
        select(Business.JIANYU)
    }

    fun dismissReadingReference(reference: LifeReadingReference, backToLife: Boolean) {
        if (readingReferenceMutable.compareAndSet(reference, null) && backToLife) select(Business.LIFE)
    }

    override fun onCleared() = sessions.releaseAsync()

    private companion object { const val SELECTED = "host.selected-business" }
}
