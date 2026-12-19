package com.elio.jianyu.viewmodel

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class ConversationThinkingSettings(private val preferences: SharedPreferences) {
    private val mutable = MutableStateFlow(read().label)
    val state = mutable.asStateFlow()

    fun select(value: String) {
        val selected = ConversationThinkingIntensity.fromLabel(value)
        preferences.edit().putString(KEY, selected.label).apply()
        mutable.value = selected.label
    }

    fun reload() { mutable.value = read().label }

    private fun read(): ConversationThinkingIntensity = ConversationThinkingIntensity.fromLabel(
        try { preferences.getString(KEY, null) } catch (_: ClassCastException) { null },
    )

    private companion object { const val KEY = "thinking_intensity" }
}
