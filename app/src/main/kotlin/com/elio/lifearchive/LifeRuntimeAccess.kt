package com.elio.lifearchive

import com.elio.lifearchive.domain.notes.NoteResult
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 宿主和跨域入口共用同一实例；持有访问器不会打开 Life 文件或设置。 */
@Singleton
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal class LifeRuntimeAccess @Inject constructor(
    private val provider: Provider<FoundationRuntime>,
    private val displayHint: DisplayPreferencesHint,
) {
    private val mutex = Mutex()
    private val loaded = MutableStateFlow<FoundationRuntime?>(null)
    val preferences = loaded.flatMapLatest { runtime ->
        runtime?.preferences?.preferences?.catch { error ->
            if (error is CancellationException) throw error
            emit(displayHint.read())
            throw error
        } ?: displayHint.preferences
    }.retryWhen { error, _ ->
        if (error is CancellationException) throw error
        android.util.Log.w("LifeRuntime", "暂时无法读取 Life 显示偏好", error)
        delay(1_000)
        true
    }

    suspend fun open(): FoundationRuntime = withContext(Dispatchers.IO) {
        mutex.withLock { openLocked() }
    }

    /** 已有首次开库/日志恢复时跨域请求及时返回，不能排在初始化门锁后。 */
    suspend fun openForKnowledge(): FoundationRuntime? {
        loaded.value?.let { return it.takeUnless { runtime -> runtime.backup.isRestoring || runtime.backup.needsRecovery } }
        return withContext(Dispatchers.IO) {
            if (!mutex.tryLock()) return@withContext loaded.value?.takeUnless { it.backup.isRestoring || it.backup.needsRecovery }
            try { openLocked(allowRecovery = false).takeUnless { it.backup.isRestoring || it.backup.needsRecovery } } finally { mutex.unlock() }
        }
    }

    private suspend fun openLocked(allowRecovery: Boolean = true): FoundationRuntime {
        loaded.value?.let { return it }
        val runtime = provider.get()
        check(!runtime.backup.isRestoring) { "Life 笔记正在恢复，请稍后重试" }
        check(allowRecovery || !runtime.backup.needsRecovery) { "Life 笔记尚需完成恢复，请先打开 Life 重试" }
        val result = runtime.notes.initialize()
        check(result is NoteResult.Success) { "笔记存储恢复失败：$result" }
        // 仍从原库和原 StorageGate 读取；默认显示值不是另一套持久设置。
        loaded.value = runtime
        return runtime
    }
}
