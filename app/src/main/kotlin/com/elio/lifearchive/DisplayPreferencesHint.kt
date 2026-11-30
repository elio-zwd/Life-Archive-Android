package com.elio.lifearchive

import android.content.Context
import com.elio.lifearchive.core.preferences.DocumentTheme
import com.elio.lifearchive.core.preferences.ThemeMode
import com.elio.lifearchive.core.preferences.UserPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/** 可丢弃的启动显示提示；只由原设置成功读取/写入/恢复后更新，不是设置来源。 */
@Singleton
internal class DisplayPreferencesHint @Inject constructor(@ApplicationContext context: Context) {
    private val store = context.getSharedPreferences("display-preferences-hint", Context.MODE_PRIVATE)
    val preferences = callbackFlow {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(read()) }
        store.registerOnSharedPreferenceChangeListener(listener)
        trySend(read())
        awaitClose { store.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    fun read(): UserPreferences = try {
        if (!store.contains("theme") || !store.contains("document")) UserPreferences()
        else UserPreferences(
            theme = ThemeMode.valueOf(requireNotNull(store.getString("theme", null))),
            documentTheme = store.getString("document", null)?.takeUnless { it == "follow" }?.let(DocumentTheme::valueOf),
        )
    } catch (_: Exception) { UserPreferences() }

    fun record(value: UserPreferences) {
        // 投影失败不能把已提交的设置误报失败，也不能反向改写权威设置。
        try {
            val theme = value.theme.name
            val document = value.documentTheme?.name ?: "follow"
            if (store.getString("theme", null) == theme && store.getString("document", null) == document) return
            store.edit().putString("theme", theme).putString("document", document).commit()
        } catch (error: Exception) { android.util.Log.w("LifeDisplay", "暂时无法更新启动显示提示", error) }
    }

    fun invalidate() {
        // 旧 Android 的 clear() 不保证通知监听者，逐键移除保证现有页面收到默认值。
        try { store.edit().remove("theme").remove("document").commit() }
        catch (error: Exception) { android.util.Log.w("LifeDisplay", "暂时无法清理启动显示提示", error) }
    }
}
