package com.elio.lifearchive

import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.runBlocking
import com.elio.lifearchive.core.preferences.DocumentTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = LifeArchiveApplication::class)
class ThreeDomainEntryTest {
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val temp = org.junit.rules.TemporaryFolder()

    @Test fun companionIntentWinsOverSavedJianyuWhenTheActivityIsNewlyConstructed() {
        val context = ApplicationProvider.getApplicationContext<LifeArchiveApplication>()
        val saved = android.os.Bundle()
        val first = Robolectric.buildActivity(MainActivity::class.java,
            Intent(context, MainActivity::class.java).putExtra("open-companion", true)).setup()
        try {
            ViewModelProvider(first.get())[BusinessHostViewModel::class.java].select(Business.JIANYU)
            first.pause().saveInstanceState(saved).stop()
        } finally { first.destroy(); resetJianyuRuntimeForTest(context) }
        for (entry in listOf("open-companion", "open-companion-settings")) {
            val restored = Robolectric.buildActivity(MainActivity::class.java,
                Intent(context, MainActivity::class.java).putExtra(entry, true)).create(android.os.Bundle(saved))
            try {
                val model = ViewModelProvider(restored.get())[BusinessHostViewModel::class.java]
                assertEquals(Business.PET, model.selected.value)
                assertEquals(JianyuHostState.Idle, model.jianyu.value)
                assertLifeUnopened()
            } finally { restored.destroy() }
        }
    }

    @Test fun companionColdEntryReadsTheConfirmedCustomThemeWithoutOpeningLife() {
        val context = ApplicationProvider.getApplicationContext<LifeArchiveApplication>()
        val seed = FoundationRuntime(context, temp.newFolder())
        runBlocking {
            try { seed.preferences.setDocumentTheme(DocumentTheme.WARM) } finally { seed.closeAndJoin() }
        }
        launchCompanion().use { scenario ->
            waitFor("pet-input")
            scenario.onActivity {
                val state = ViewModelProvider(it)[AppViewModel::class.java].state.value
                assertEquals(DocumentTheme.WARM, state.preferences.documentTheme)
                assertNull(state.runtime)
                assertLifeUnopened()
            }
        }
    }

    @Test fun companionColdEntryAndNewIntentKeepLifeUnconstructed() {
        launchCompanion().use { scenario ->
            waitFor("pet-input")
            scenario.onActivity { activity ->
                assertLifeUnopened()
                androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(
                    activity, Intent(activity, MainActivity::class.java).putExtra("open-companion-settings", true))
            }
            waitFor("pet-tab-2")
            scenario.onActivity { assertLifeUnopened() }
            scenario.recreate()
            waitFor("pet-tab-2")
            scenario.onActivity { assertLifeUnopened() }
        }
    }

    @Test fun restoredOrdinaryJianyuConversationDoesNotOpenLife() {
        val context = ApplicationProvider.getApplicationContext<LifeArchiveApplication>()
        try {
            launchCompanion().use { scenario ->
                waitFor("pet-input")
                scenario.onActivity { ViewModelProvider(it)[BusinessHostViewModel::class.java].select(Business.JIANYU) }
                waitFor("chat_input")
                compose.onNodeWithTag("chat_input").performTextInput("普通对话草稿")
                scenario.onActivity { assertLifeUnopened() }
                scenario.recreate()
                waitFor("chat_input")
                compose.onNodeWithTag("chat_input").assertTextContains("普通对话草稿")
                scenario.onActivity {
                    assertEquals(Business.JIANYU, ViewModelProvider(it)[BusinessHostViewModel::class.java].selected.value)
                    assertLifeUnopened()
                }
            }
        } finally { resetJianyuRuntimeForTest(context) }
    }

    @Test fun lifeFailureStillOffersTheExistingSwitcherAndRetry() {
        val context = ApplicationProvider.getApplicationContext<LifeArchiveApplication>()
        val obstruction = File(context.filesDir, "library").apply { writeText("合成阻塞") }
        try {
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
                compose.waitUntil(30_000) { compose.onAllNodesWithText("初始化失败：", substring = true).fetchSemanticsNodes().isNotEmpty() }
                scenario.onActivity { it.window.decorView.dispatchWindowFocusChanged(true) }
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("business-switch").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("business-switch").performClick()
                compose.onNodeWithTag("business-select-PET").performClick()
                waitFor("pet-input")
                scenario.onActivity { ViewModelProvider(it)[BusinessHostViewModel::class.java].select(Business.JIANYU) }
                waitFor("chat_input")
                compose.onNodeWithTag("chat_input").performTextInput("Life 不可用时的普通问题")
                compose.onNodeWithContentDescription("发送").performClick()
                compose.waitUntil(10_000) { ShadowToast.getTextOfLatestToast()?.contains("没有可用的 API 密钥") == true }
                check(obstruction.delete())
                scenario.onActivity { ViewModelProvider(it)[BusinessHostViewModel::class.java].select(Business.LIFE) }
                compose.onNodeWithText("重试").performClick()
                waitFor("new-note")
            }
        } finally { resetJianyuRuntimeForTest(context) }
    }

    @Test fun desktopServiceInjectionDoesNotConstructLife() {
        val controller = Robolectric.buildService(CompanionOverlayService::class.java).create()
        try { assertLifeUnopened() } finally { controller.destroy() }
    }

    private fun launchCompanion(): ActivityScenario<MainActivity> {
        val context = ApplicationProvider.getApplicationContext<LifeArchiveApplication>()
        return ActivityScenario.launch(Intent(context, MainActivity::class.java).putExtra("open-companion", true))
    }

    private fun waitFor(tag: String) = compose.waitUntil(30_000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }

    private fun assertLifeUnopened() {
        val context = ApplicationProvider.getApplicationContext<LifeArchiveApplication>()
        // NotesStorage.open 的构造会创建 notes 目录；仅检查 UI 隐藏无法抓住 eager Hilt 回归。
        assertFalse("不得构造笔记存储", File(context.filesDir, "library/notes").exists())
    }
}
