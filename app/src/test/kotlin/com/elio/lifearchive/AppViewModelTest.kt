package com.elio.lifearchive

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.elio.lifearchive.core.preferences.ThemeMode
import com.elio.lifearchive.core.preferences.UserPreferences
import java.io.File
import javax.inject.Provider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class AppViewModelTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun constructingTheHostAndBridgeDoesNotConstructOrInitializeLife() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        var constructions = 0
        val life = LifeRuntimeAccess(Provider { constructions++; error("不应打开 Life") }, hints())
        val model = AppViewModel(life)
        try {
            val bridge = LazyLifeKnowledge(life) {}
            runCurrent()
            assertEquals(UserPreferences(), model.state.value.preferences)
            assertFalse(model.state.value.ready)
            assertTrue(bridge.validate(emptyList()))
            assertEquals(0, constructions)
        } finally { model.viewModelScope.cancel(); Dispatchers.resetMain() }
    }

    @Test fun explicitLifeEntryUsesOneRuntimeAndContinuesFollowingItsPreferences() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        var constructions = 0
        val runtime = FoundationRuntime(ApplicationProvider.getApplicationContext(), temp.newFolder())
        val life = LifeRuntimeAccess(Provider { constructions++; runtime }, hints())
        val model = AppViewModel(life)
        try {
            model.ensureLife()
            withTimeout(30_000) { model.state.first { it.ready } }
            assertSame(runtime, model.state.value.runtime)
            repeat(4) { model.ensureLife(); assertSame(runtime, life.open()) }
            assertEquals(1, constructions)
            runtime.preferences.setTheme(ThemeMode.DARK)
            withTimeout(10_000) { model.state.first { it.preferences.theme == ThemeMode.DARK } }
            assertEquals(ThemeMode.DARK, model.state.value.preferences.theme)
        } finally { model.viewModelScope.cancel(); runtime.closeAndJoin(); Dispatchers.resetMain() }
    }

    @Test fun failedConstructionCanBeRetriedWithoutReportingReady() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        var attempts = 0
        val root = File(temp.newFolder(), "library").apply { writeText("合成故障：这里原本应为目录") }
        val context = ApplicationProvider.getApplicationContext<Application>()
        var runtime: FoundationRuntime? = null
        val life = LifeRuntimeAccess(Provider {
            attempts++
            FoundationRuntime(context, root).also { runtime = it }
        }, hints())
        val model = AppViewModel(life)
        try {
            model.ensureLife()
            withTimeout(10_000) { model.state.first { it.error != null } }
            assertFalse(model.state.value.ready)
            model.ensureLife()
            assertEquals(1, attempts)
            check(root.delete())
            model.ensureLife(retry = true)
            withTimeout(30_000) { model.state.first { it.ready } }
            assertEquals(2, attempts)
        } finally { model.viewModelScope.cancel(); runtime?.closeAndJoin(); Dispatchers.resetMain() }
    }

    private fun hints() = DisplayPreferencesHint(ApplicationProvider.getApplicationContext())
}
