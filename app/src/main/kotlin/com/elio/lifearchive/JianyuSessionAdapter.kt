package com.elio.lifearchive

import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import com.elio.jianyu.runtime.*
import javax.inject.Provider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal sealed interface JianyuHostState {
    data object Idle : JianyuHostState
    data object Loading : JianyuHostState
    data object Maintenance : JianyuHostState
    data object Failed : JianyuHostState
    data class Ready(val session: JianyuHostSession, val uiOwner: ViewModelStoreOwner) : JianyuHostState
}

/** 见域专属 UI 租约：先清理消费者并释放旧世代，再接入新会话。 */
internal class JianyuSessionAdapter(
    private val runtimeProvider: Provider<JianyuHostRuntime>,
    private val scope: CoroutineScope,
) {
    private val mutableState = MutableStateFlow<JianyuHostState>(JianyuHostState.Idle)
    val state = mutableState.asStateFlow()
    private val runtime by lazy(LazyThreadSafetyMode.NONE) { runtimeProvider.get() }
    private var observer: Job? = null
    private var initialization: Job? = null
    private var ready: JianyuHostState.Ready? = null

    fun ensure(retry: Boolean = false) {
        if (initialization?.isActive == true || (!retry && (observer?.isActive == true || state.value == JianyuHostState.Failed))) return
        mutableState.value = JianyuHostState.Loading
        initialization = scope.launch {
            try {
                if (retry) {
                    // 维护释放可能尚在 NonCancellable 中；重试必须等旧租约完全结束。
                    observer?.cancelAndJoin()
                    observer = null
                }
                val target = runtime
                if (observer?.isActive != true) observer = scope.launch {
                    try { observe(target) }
                    catch (error: CancellationException) { throw error }
                    catch (error: Exception) { reportFailure(error); releaseReady() }
                }
                target.initialize(retry)
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                observer?.cancelAndJoin()
                observer = null
                releaseReady()
                reportFailure(error)
            }
        }
    }

    private suspend fun observe(target: JianyuHostRuntime) {
        target.availability.collect { availability ->
            when (availability) {
                JianyuAvailability.Uninitialized -> Unit
                JianyuAvailability.Failed -> {
                    mutableState.value = JianyuHostState.Failed
                    releaseReady()
                }
                is JianyuAvailability.Maintenance -> {
                    mutableState.value = JianyuHostState.Maintenance
                    releaseReady()
                }
                is JianyuAvailability.Ready -> {
                    if (ready?.session?.generation == availability.generation) {
                        mutableState.value = requireNotNull(ready)
                    } else {
                        mutableState.value = JianyuHostState.Loading
                        releaseReady()
                        try {
                            val session = target.openSession(availability.generation)
                            if (target.availability.value != availability) session.release()
                            else {
                                val owner = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
                                ready = JianyuHostState.Ready(session, owner)
                                mutableState.value = requireNotNull(ready)
                            }
                        } catch (error: CancellationException) { throw error }
                        catch (error: Exception) { reportFailure(error) }
                    }
                }
            }
        }
    }

    private suspend fun releaseReady() {
        val old = ready ?: return
        ready = null
        old.uiOwner.viewModelStore.clear()
        withContext(NonCancellable) { old.session.release() }
    }

    private fun reportFailure(error: Exception) {
        android.util.Log.e("JianyuHost", "见域初始化失败：${error.javaClass.simpleName}\n${error.stackTrace.take(8).joinToString("\n")}")
        mutableState.value = JianyuHostState.Failed
    }

    fun close() {
        ready?.let {
            it.uiOwner.viewModelStore.clear()
            it.session.releaseAsync()
        }
        ready = null
    }
}
