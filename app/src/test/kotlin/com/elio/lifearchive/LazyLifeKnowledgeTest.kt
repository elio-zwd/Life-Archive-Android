package com.elio.lifearchive

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.elio.jianyu.domain.*
import com.elio.lifearchive.core.backup.RestoreResult
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.File
import java.io.IOException
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.elio.lifearchive.core.backup.BackupParticipant
import com.elio.lifearchive.domain.notes.NoteResult
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Provider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class LazyLifeKnowledgeTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun validNotesRemainUsableWhenTheDisplayPreferencesCannotBeDecoded() = runBlocking {
        val root = temp.newFolder()
        val storageJob = SupervisorJob()
        val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(storageJob + Dispatchers.IO)) {
            File(root, "settings.preferences_pb")
        }
        try { store.edit { it[stringPreferencesKey("theme")] = "UNKNOWN_THEME" } }
        finally { storageJob.cancelAndJoin() }
        val runtime = FoundationRuntime(ApplicationProvider.getApplicationContext(), root)
        val bridge = LazyLifeKnowledge(LifeRuntimeAccess(Provider { runtime }, hints())) {}
        try {
            val options = requireNotNull(bridge.noteOptions())
            val draft = draft()
            assertEquals(SaveLifeNote.Saved(draft.noteId), bridge.saveNote(draft, options.libraryEpoch))
            assertTrue(bridge.search(LifeKnowledgeQuery()) is LifeKnowledgeResult.Found)
            try { runtime.preferences.preferences.first(); fail("权威损坏值应保留并被拒绝解码") }
            catch (_: IllegalArgumentException) { }
        } finally { runtime.closeAndJoin() }
    }

    @Test fun knownIncompleteRecoveryRejectsKnowledgeUntilLifeExplicitlyRecovers() = runBlocking {
        val runtime = FoundationRuntime(ApplicationProvider.getApplicationContext(), temp.newFolder())
        val bridge = LazyLifeKnowledge(LifeRuntimeAccess(Provider { runtime }, hints())) {}
        val participantsField = runtime.backup.javaClass.getDeclaredField("participants").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val participants = participantsField.get(runtime.backup) as List<BackupParticipant>
        var failRestore = true
        val guarded = participants.map { participant ->
            if (participant.id != "preferences") participant else object : BackupParticipant by participant {
                override suspend fun restore(directory: File) {
                    participant.restore(directory)
                    if (failRestore) throw IOException("合成设置恢复持续失败")
                }
            }
        }
        try {
            val options = requireNotNull(bridge.noteOptions())
            val archive = ByteArrayOutputStream().also { runtime.backup.export(it) }.toByteArray()
            val prepared = runtime.backup.prepare(archive.inputStream())
            participantsField.set(runtime.backup, guarded)
            assertTrue(runtime.backup.commit(prepared) is RestoreResult.RecoveryRequired)
            assertFalse(runtime.backup.isRestoring)
            assertTrue(runtime.backup.needsRecovery)
            assertNull(withTimeout(1_000) { bridge.noteOptions() })
            assertTrue(withTimeout(1_000) { bridge.saveNote(draft(), options.libraryEpoch) } is SaveLifeNote.Failed)
            failRestore = false
            assertTrue(runtime.notes.initialize() is NoteResult.Success)
            assertFalse(runtime.backup.needsRecovery)
            assertNotNull(bridge.noteOptions())
        } finally { runtime.closeAndJoin() }
    }

    @Test fun unavailableLifeOnlyFailsTheRequestedCapabilityAndCanBeRetried() = runBlocking {
        var attempts = 0
        val bridge = LazyLifeKnowledge(LifeRuntimeAccess(Provider { attempts++; error("合成 Life 故障") }, hints())) {}
        assertEquals(0, attempts)
        assertEquals(LifeKnowledgeResult.Unavailable, bridge.search(LifeKnowledgeQuery()))
        assertNull(bridge.noteOptions())
        assertTrue(bridge.saveNote(draft(), 0) is SaveLifeNote.Failed)
        assertEquals(3, attempts)
    }

    @Test fun anotherColdOpeningDoesNotQueueCrossDomainRequestsBehindTheInitializationMutex() = runBlocking {
        val runtime = FoundationRuntime(ApplicationProvider.getApplicationContext(), temp.newFolder())
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var constructions = 0
        val access = LifeRuntimeAccess(Provider {
            constructions++
            entered.countDown()
            check(release.await(30, TimeUnit.SECONDS))
            runtime
        }, hints())
        val opening = async(Dispatchers.IO) { access.open() }
        try {
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            val bridge = LazyLifeKnowledge(access) {}
            assertNull(withTimeout(1_000) { bridge.noteOptions() })
            assertTrue(withTimeout(1_000) { bridge.saveNote(draft(), 0) } is SaveLifeNote.Failed)
            assertEquals(1, constructions)
            release.countDown()
            opening.await()
            assertNotNull(bridge.noteOptions())
        } finally {
            release.countDown(); opening.cancelAndJoin(); runtime.closeAndJoin()
        }
    }

    @Test fun healthyOpenedLifeAcceptsConcurrentKnowledgeRequestsWithoutReopening() = runBlocking {
        val runtime = FoundationRuntime(ApplicationProvider.getApplicationContext(), temp.newFolder())
        var constructions = 0
        val access = LifeRuntimeAccess(Provider { constructions++; runtime }, hints())
        try {
            access.open()
            coroutineScope {
                List(32) {
                    async(Dispatchers.Default) {
                        repeat(32) { assertSame(runtime, access.openForKnowledge()) }
                        assertNotNull(LazyLifeKnowledge(access) {}.noteOptions())
                    }
                }.awaitAll()
            }
            assertEquals(1, constructions)
            assertFalse(runtime.backup.isRestoring)
        } finally { runtime.closeAndJoin() }
    }

    @Test fun restoreRejectsSaveWithoutWaitingAndNewPreviewRetainsTheStableSaveIdentity() = runBlocking {
        val runtime = FoundationRuntime(ApplicationProvider.getApplicationContext(), temp.newFolder())
        val bridge = LazyLifeKnowledge(LifeRuntimeAccess(Provider { runtime }, hints())) {}
        val writerEntered = CountDownLatch(1)
        val releaseWriter = CountDownLatch(1)
        var exporting: Deferred<Unit>? = null
        var restoring: Deferred<RestoreResult>? = null
        try {
            val before = requireNotNull(bridge.noteOptions())
            val archive = ByteArrayOutputStream().also { runtime.backup.export(it) }.toByteArray()
            val prepared = runtime.backup.prepare(archive.inputStream())
            val draft = draft()
            val saved = SaveLifeNote.Saved(draft.noteId)
            assertEquals(saved, bridge.saveNote(draft, before.libraryEpoch))
            assertEquals(saved, bridge.saveNote(draft, before.libraryEpoch))
            assertEquals(1, runtime.notes.observeNotes().first().size)

            // 用真实备份占住原 gate；commit 已请求但尚未替换时也不能挂起见域的保存。
            exporting = async(Dispatchers.IO) {
                runtime.backup.export(object : OutputStream() {
                    override fun write(value: Int) {
                        writerEntered.countDown()
                        check(releaseWriter.await(30, TimeUnit.SECONDS))
                    }
                    override fun write(bytes: ByteArray, offset: Int, length: Int) = write(0)
                })
            }
            assertTrue(writerEntered.await(10, TimeUnit.SECONDS))
            restoring = async(Dispatchers.IO) { runtime.backup.commit(prepared) }
            withTimeout(10_000) { while (!runtime.backup.isRestoring) yield() }
            assertTrue(withTimeout(1_000) { bridge.saveNote(draft, before.libraryEpoch) } is SaveLifeNote.Failed)
            assertNull(withTimeout(1_000) { bridge.noteOptions() })
            releaseWriter.countDown()
            exporting.await()
            assertTrue(restoring.await() is RestoreResult.Committed)
            assertFalse(runtime.backup.isRestoring)
            assertTrue(bridge.saveNote(draft, before.libraryEpoch) is SaveLifeNote.Failed)
            val after = requireNotNull(bridge.noteOptions())
            assertNotEquals(before.libraryEpoch, after.libraryEpoch)
            assertEquals(saved, bridge.saveNote(draft, after.libraryEpoch))
            assertEquals(saved, bridge.saveNote(draft, after.libraryEpoch))
            assertEquals(listOf(draft.noteId), runtime.notes.observeNotes().first().map { it.id.value })
        } finally {
            releaseWriter.countDown()
            exporting?.cancelAndJoin(); restoring?.cancelAndJoin()
            runtime.closeAndJoin()
        }
    }

    private fun draft() = LifeNoteDraft(UUID.randomUUID().toString(), "另存标题", "另存文件", "合成见域回复正文")
    private fun hints() = DisplayPreferencesHint(ApplicationProvider.getApplicationContext())
}
