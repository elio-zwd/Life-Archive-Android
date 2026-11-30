package com.elio.lifearchive

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.elio.lifearchive.core.backup.RestoreResult
import com.elio.lifearchive.core.preferences.DocumentTheme
import com.elio.lifearchive.core.preferences.ThemeMode
import com.elio.lifearchive.core.preferences.UserPreferences
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import javax.inject.Provider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class DisplayPreferencesHintTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun invalidatingAColdHintUpdatesExistingObserversWithoutOpeningLife() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val hint = DisplayPreferencesHint(context)
        hint.record(UserPreferences(documentTheme = DocumentTheme.WARM))
        val access = LifeRuntimeAccess(Provider { error("不得打开 Life") }, hint)
        val observed = MutableStateFlow<UserPreferences?>(null)
        val subscription = launch(Dispatchers.Unconfined) { access.preferences.collect { observed.value = it } }
        try {
            withTimeout(10_000) { observed.first { it?.documentTheme == DocumentTheme.WARM } }
            hint.invalidate()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            withTimeout(10_000) { observed.first { it == UserPreferences() } }
        } finally { subscription.cancelAndJoin() }
    }

    @Test fun authoritativeWritesAndRestoreUpdateTheDisposableHintWithoutAnObserver() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val hint = DisplayPreferencesHint(context)
        val runtime = FoundationRuntime(context, temp.newFolder())
        try {
            assertEquals(UserPreferences(), hint.read())
            runtime.preferences.setTheme(ThemeMode.DARK)
            runtime.preferences.setDocumentTheme(DocumentTheme.WARM)
            assertEquals(ThemeMode.DARK, hint.read().theme)
            assertEquals(DocumentTheme.WARM, hint.read().documentTheme)
            val archive = ByteArrayOutputStream().also { runtime.backup.export(it) }.toByteArray()
            runtime.preferences.setDocumentTheme(DocumentTheme.GRAPHITE)
            assertTrue(runtime.backup.commit(runtime.backup.prepare(archive.inputStream())) is RestoreResult.Committed)
            assertEquals(DocumentTheme.WARM, DisplayPreferencesHint(context).read().documentTheme)
        } finally { runtime.closeAndJoin() }
    }

    @Test fun interruptedRestoreLeavesTheHintInvalidUntilTheOriginalGateConfirmsRecovery() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val hint = DisplayPreferencesHint(context)
        val root = temp.newFolder()
        val runtime = FoundationRuntime(context, root)
        try {
            runtime.preferences.setDocumentTheme(DocumentTheme.WARM)
            val archive = ByteArrayOutputStream().also { runtime.backup.export(it) }.toByteArray()
            runtime.preferences.setDocumentTheme(DocumentTheme.GRAPHITE)
            val fault: (String) -> Unit = { if (it == "committed") throw AssertionError("合成进程中断") }
            runtime.backup.javaClass.declaredMethods.single { it.name.startsWith("setFault") }.invoke(runtime.backup, fault)
            try { runtime.backup.commit(runtime.backup.prepare(archive.inputStream())); fail("应中断") }
            catch (_: AssertionError) { }
            assertEquals(UserPreferences(), hint.read())
        } finally { runtime.closeAndJoin() }
        val reopened = FoundationRuntime(context, root)
        try {
            reopened.notes.initialize()
            assertEquals(DocumentTheme.WARM, reopened.preferences.preferences.first().documentTheme)
            assertEquals(DocumentTheme.WARM, hint.read().documentTheme)
        } finally { reopened.closeAndJoin() }
    }

    @Test fun malformedHintFallsBackAndNeverChangesTheAuthoritativeSettings() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        context.getSharedPreferences("display-preferences-hint", 0).edit()
            .putString("theme", "unknown").putString("document", "WARM").commit()
        val hint = DisplayPreferencesHint(context)
        assertEquals(UserPreferences(), hint.read())
        val runtime = FoundationRuntime(context, temp.newFolder())
        try {
            assertEquals(DocumentTheme.BLUE, runtime.preferences.preferences.first().documentTheme)
            assertEquals(DocumentTheme.BLUE, hint.read().documentTheme)
        } finally { runtime.closeAndJoin() }
    }
}
