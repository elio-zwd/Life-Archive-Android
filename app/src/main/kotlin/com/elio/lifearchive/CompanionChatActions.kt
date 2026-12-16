package com.elio.lifearchive

import com.elio.lifearchive.domain.pet.*
import java.util.UUID
import kotlinx.coroutines.*

/** 聊天窗可反复关闭、重开，草稿写入和发送任务跟随服务的作用域。 */
internal class CompanionChatActions(
    private val scope: CoroutineScope,
    private val currentRepository: () -> CompanionRepository?,
    private val currentChat: () -> CompanionOverlayChat?,
) {
    private val repository get() = currentRepository()
    private val chat get() = currentChat()
    private var draftWrite: Job? = null
    private var draftVersion = 0L
    private var sending = false
    val canRefreshDraft get() = draftWrite?.isActive != true && !sending

    suspend fun awaitDraft() { draftWrite?.join() }

    fun bind(view: CompanionOverlayChat, collapse: () -> Unit, open: () -> Unit) {
        view.input.isEnabled = repository != null; view.send.isEnabled = repository != null && !sending
        view.onDraft = { text ->
            val previous = draftWrite; val version = ++draftVersion
            draftWrite = scope.launch {
                try {
                    previous?.join(); repository?.saveDraft(text)
                    if (draftVersion == version && !sending) repository?.state?.value?.let { chat?.render(it, updateBubble = false) }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { chat?.failure("草稿未保存，请重试。") }
            }
        }
        view.collapse.setOnClickListener { collapse() }
        view.open.setOnClickListener { collapse(); open() }
        view.send.setOnClickListener {
            val repo = repository ?: return@setOnClickListener
            if (repo.state.value.generating) { scope.launch { repo.cancel() }; return@setOnClickListener }
            val text = view.input.text.toString()
            if (text.isBlank() || sending) return@setOnClickListener
            sending = true; view.send.isEnabled = false
            scope.launch {
                try { draftWrite?.join(); repo.send(text, UUID.randomUUID().toString()) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { chat?.failure("发送未完成，请重试。") }
                finally { sending = false; chat?.send?.isEnabled = true }
            }
        }
    }
}
