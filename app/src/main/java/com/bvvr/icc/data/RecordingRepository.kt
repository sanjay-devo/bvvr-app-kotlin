package com.bvvr.icc.data

import com.bvvr.icc.util.FileNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File

sealed interface RenameResult {
    data object Success : RenameResult
    data class Error(val message: String) : RenameResult
}

class RecordingRepository(private val dao: RecordingDao) {

    val recordings: Flow<List<RecordingEntity>> = dao.observeCompleted()

    fun observe(id: Long): Flow<RecordingEntity?> = dao.observe(id)

    suspend fun get(id: Long): RecordingEntity? = dao.get(id)

    suspend fun updateNote(id: Long, note: String) = dao.updateNote(id, note)

    /** Renames the audio file on disk and the metadata together; start/end times are preserved. */
    suspend fun rename(id: Long, input: String): RenameResult = withContext(Dispatchers.IO) {
        val rec = dao.get(id) ?: return@withContext RenameResult.Error("Recording not found.")
        val base = FileNames.sanitize(input) ?: return@withContext RenameResult.Error("Enter a name.")
        val newFileName = base + FileNames.EXTENSION
        if (newFileName == rec.fileName) return@withContext RenameResult.Success

        val old = File(rec.filePath)
        if (!old.exists()) return@withContext RenameResult.Error("The audio file is missing.")
        val dir = old.parentFile ?: return@withContext RenameResult.Error("Could not rename the file.")
        val target = File(dir, newFileName)
        val caseOnlyChange = newFileName.equals(rec.fileName, ignoreCase = true)

        if (!caseOnlyChange && target.exists()) {
            return@withContext RenameResult.Error("A recording with this name already exists.")
        }
        val renamed = if (caseOnlyChange) {
            val temp = File(dir, ".rename_${System.currentTimeMillis()}.tmp")
            old.renameTo(temp) && (temp.renameTo(target) || run { temp.renameTo(old); false })
        } else {
            old.renameTo(target)
        }
        if (!renamed) return@withContext RenameResult.Error("Could not rename the file.")

        try {
            dao.update(rec.copy(fileName = newFileName, filePath = target.absolutePath))
            RenameResult.Success
        } catch (e: Exception) {
            target.renameTo(old)
            RenameResult.Error("Could not rename the recording.")
        }
    }

    /** Deletes the audio file and its metadata. */
    suspend fun delete(id: Long): Boolean = withContext(Dispatchers.IO) {
        val rec = dao.get(id) ?: return@withContext true
        val file = File(rec.filePath)
        if (file.exists() && !file.delete()) return@withContext false
        dao.delete(id)
        true
    }

    /**
     * Keeps metadata and files in sync after a restart:
     * - recordings left unfinished by a killed process are finalised if their audio is playable,
     *   otherwise the unusable file and row are removed;
     * - completed rows whose audio file disappeared are removed.
     * Only rows older than [cutoff] (process start) are touched, so a recording that has just begun is safe.
     */
    suspend fun recover(cutoff: Long) = withContext(Dispatchers.IO) {
        for (rec in dao.incompleteBefore(cutoff)) {
            val file = File(rec.filePath)
            val duration = RecordingStorage.audioDurationMs(file)
            if (duration != null && duration > 0) {
                dao.update(
                    rec.copy(
                        endTime = file.lastModified().coerceAtLeast(rec.startTime),
                        durationMs = duration,
                        fileSize = file.length(),
                        completed = true,
                    )
                )
            } else {
                if (file.exists()) file.delete()
                dao.delete(rec.id)
            }
        }
        for (rec in dao.allCompleted()) {
            if (!File(rec.filePath).exists()) dao.delete(rec.id)
        }
    }
}
