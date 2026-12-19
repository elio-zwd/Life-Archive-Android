package com.elio.lifearchive.feature.pet

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.elio.lifearchive.core.live2d.Live2DView
import com.elio.lifearchive.core.live2d.Live2DInteraction
import com.elio.lifearchive.domain.pet.*

@Composable
fun CompanionAvatar(state: CompanionState, modifier: Modifier = Modifier, onTap: () -> Unit = {}, allowParentScroll: Boolean = false,
    onInteraction: (CompanionTrigger) -> Unit = {}) {
    val owner = LocalLifecycleOwner.current
    val currentTap by rememberUpdatedState(onTap)
    val currentInteraction by rememberUpdatedState(onInteraction)
    var lastTrigger by remember { mutableStateOf<CompanionTrigger?>(null) }
    var lastFeedback by remember { mutableLongStateOf(Long.MIN_VALUE) }
    val message = state.messages.lastOrNull { it.role == MessageRole.COMPANION }
    val mood = if (state.generating) "THINKING" else message?.emotion?.name ?: "CALM"
    val token = "${message?.id}:${message?.status}:$mood"
    var status by remember { mutableStateOf<String?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val view = remember(context) { Live2DView(context) }
    DisposableEffect(owner, view) {
        fun active() = view.setActive(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        val observer = LifecycleEventObserver { _, _ -> active() }
        owner.lifecycle.addObserver(observer); active()
        onDispose { owner.lifecycle.removeObserver(observer); view.setActive(false) }
    }
    Box(modifier) {
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize(), update = {
            syncLive2DCatalog(state.importedModels)
            it.allowParentScroll = allowParentScroll
            it.onStatus = { error -> status = error }
            it.onTap = { currentTap() }
            it.onInteraction = { interaction ->
                val trigger = when (interaction) {
                    Live2DInteraction.HEAD -> CompanionTrigger.HEAD
                    Live2DInteraction.BODY -> CompanionTrigger.BODY
                    Live2DInteraction.STROKE -> CompanionTrigger.STROKE
                }
                val now = android.os.SystemClock.elapsedRealtime()
                if (trigger != lastTrigger || lastFeedback == Long.MIN_VALUE || now - lastFeedback >= 2500) {
                    lastTrigger = trigger; lastFeedback = now; currentInteraction(trigger)
                }
            }
            it.setModel(state.profile.modelId)
            it.setCue(token, mood)
        }, onRelease = { it.setActive(false); it.cancelInteraction(); it.onStatus = {}; it.onTap = {}; it.onInteraction = {} })
        status?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}
