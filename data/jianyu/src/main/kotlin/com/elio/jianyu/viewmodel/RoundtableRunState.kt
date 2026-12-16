package com.elio.jianyu.viewmodel

import kotlinx.coroutines.flow.MutableStateFlow

/** 每个 ViewModel 一份运行状态，页面只接收只读的 StateFlow。 */
internal class RoundtableRunState {
    val running = MutableStateFlow(false)
    val typing = MutableStateFlow<Set<String>>(emptySet())
    val retryable = MutableStateFlow<RetryableRoundtableState?>(null)
    val error = MutableStateFlow<String?>(null)

    fun finish() {
        typing.value = emptySet()
        running.value = false
    }
}
