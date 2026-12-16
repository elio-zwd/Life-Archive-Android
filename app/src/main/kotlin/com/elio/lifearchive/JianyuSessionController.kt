package com.elio.lifearchive

import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import com.elio.jianyu.runtime.*
import javax.inject.Provider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

internal sealed interface JianyuHostState {
    data object Idle : JianyuHostState
    data object Loading : JianyuHostState
    data object Maintenance : JianyuHostState
    data object Failed : JianyuHostState
    data class Ready(val session: JianyuHostSession, val uiOwner: ViewModelStoreOwner) : JianyuHostState
}

/** 跟随宿主的协程作用域，首次进入见域才取得运行时。业务切换不会释放会话。 */
internal class JianyuSessionController(runtimeProvider: Provider<JianyuHostRuntime>) {
    private val jianyuMutable = MutableStateFlow<JianyuHostState>(JianyuHostState.Idle)
    val state = jianyuMutable.asStateFlow()
    private val runtime by lazy(LazyThreadSafetyMode.NONE) { runtimeProvider.get() }
    private var observer: Job? = null
    private var initialization: Job? = null
    private var ready: JianyuHostState.Ready? = null

    fun ensureStarted(scope: CoroutineScope, retry: Boolean = false) {
        if (initialization?.isActive == true || (!retry && observer?.isActive == true)) return
        if (retry && runtime.availability.value is JianyuAvailability.Ready) {
            observer?.cancel()
            observer = null
        }
        jianyuMutable.value = JianyuHostState.Loading
        if (observer?.isActive != true) observer = scope.launch {
            runtime.availability.collect(::handleAvailability)
        }
        initialization = scope.launch {
            try { runtime.initialize(retry) }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) { reportFailure(error) }
        }
    }

    private suspend fun handleAvailability(availability: JianyuAvailability) {
        when (availability) {
            JianyuAvailability.Uninitialized -> Unit
            JianyuAvailability.Failed -> {
                jianyuMutable.value = JianyuHostState.Failed
                releaseReady()
            }
            is JianyuAvailability.Maintenance -> {
                jianyuMutable.value = JianyuHostState.Maintenance
                releaseReady()
            }
            is JianyuAvailability.Ready -> openGeneration(availability)
        }
    }

    private suspend fun openGeneration(availability: JianyuAvailability.Ready) {
        if (ready?.session?.generation == availability.generation) {
            jianyuMutable.value = requireNotNull(ready)
            return
        }
        jianyuMutable.value = JianyuHostState.Loading
        releaseReady()
        try {
            val session = runtime.openSession(availability.generation)
            if (runtime.availability.value != availability) {
                session.release()
            } else {
                val owner = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
                ready = JianyuHostState.Ready(session, owner)
                jianyuMutable.value = requireNotNull(ready)
            }
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) { reportFailure(error) }
    }

    private suspend fun releaseReady() {
        val old = ready ?: return
        ready = null
        old.uiOwner.viewModelStore.clear()
        old.session.release()
    }

    private fun reportFailure(error: Exception) {
        android.util.Log.e("JianyuHost", "见域初始化失败：${error.javaClass.simpleName}\n${error.stackTrace.take(8).joinToString("\n")}")
        jianyuMutable.value = JianyuHostState.Failed
    }

    fun releaseAsync() {
        ready?.let {
            it.uiOwner.viewModelStore.clear()
            it.session.releaseAsync()
        }
        ready = null
    }
}
