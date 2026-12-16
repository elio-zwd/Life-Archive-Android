package com.elio.lifearchive.data.notes

import android.content.Context
import com.elio.lifearchive.core.backup.BackupParticipant
import com.elio.lifearchive.core.backup.StorageGate
import com.elio.lifearchive.domain.notes.*
import java.io.File

/** 每个私有库只创建一个实例；数据库、文件路径与实现类型不暴露给 feature。 */
class NotesStorage private constructor(
    context: Context,
    directory: File,
    gate: StorageGate,
) : AutoCloseable {
    private val store = NoteStorageSession(context, directory, gate)
    internal var fault: (String) -> Unit by store::fault

    val repository: NotesRepository = store.notesRepository()
    val library: LibraryRepository = store.libraryRepository()
    val sync: NotesSyncRepository = store.syncRepository()
    val syncTrashBackupParticipant: BackupParticipant = store.syncTrashParticipant()
    val backupParticipant: BackupParticipant = store.notesParticipant()

    override fun close() = store.close()

    companion object {
        fun open(context: Context, directory: File, gate: StorageGate): NotesStorage {
            check(directory.isDirectory || directory.mkdirs())
            return NotesStorage(context.applicationContext, directory, gate)
        }
    }
}
