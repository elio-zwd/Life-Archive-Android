package com.elio.lifearchive

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.elio.lifearchive.core.preferences.UserPreferences
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class AppState(val preferences: UserPreferences = UserPreferences(), val runtime: FoundationRuntime? = null, val error: String? = null) {
    val ready: Boolean get() = runtime != null
}

@HiltViewModel
internal class AppViewModel @Inject constructor(private val life: LifeRuntimeAccess) : ViewModel() {
    private val mutableState = MutableStateFlow(AppState())
    val state = mutableState.asStateFlow()
    private var initialization: kotlinx.coroutines.Job? = null
    init { viewModelScope.launch { life.preferences.collect { mutableState.value = mutableState.value.copy(preferences = it) } } }

    fun ensureLife(retry: Boolean = false) {
        if (initialization?.isActive == true || state.value.ready || (!retry && state.value.error != null)) return
        mutableState.value = mutableState.value.copy(error = null)
        initialization = viewModelScope.launch {
            try {
                val runtime = life.open()
                mutableState.value = mutableState.value.copy(runtime = runtime)
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                mutableState.value = mutableState.value.copy(error = e.message ?: "存储初始化失败")
            }
        }
    }
}
