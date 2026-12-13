package com.bvvr.icc.data

import android.content.Context
import com.bvvr.icc.util.FileNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File

/** Video history (1.0.4). Mirrors [RecordingRepository] for the separate `videos` table. */
class VideoRepository(private val context: Context, private val dao: VideoDao) {

    val videos: Flow<List<VideoEntity>> = dao.observeCompleted()

    fun observe(id: Long): Flow<VideoEntity?> = dao.observe(id)

    suspend fun get(id: Long): VideoEntity? = dao.get(id)

    suspend fun updateNote(id: Long, note: String) = dao.updateNote(id, note)

    suspend fun rename(id: Long, input: String): RenameResult = withContext(Dispatchers.IO) {
        val rec = dao.get(id) ?: return@withContext RenameResult.Error("Video not found.")
        val base = FileNames.sanitize(input, FileNames.VIDEO_EXTENSION) ?: return@withContext RenameResult.Error("Enter a name.")
        val newFileName = base + FileNames.VIDEO_EXTENSION
        if (newFileName == rec.fileName) return@withContext RenameResult.Success

        val old = File(rec.filePath)
        if (!old.exists()) return@withContext RenameResult.Error("The video file is missing.")
        val dir = old.parentFile ?: return@withContext RenameResult.Error("Could not rename the file.")
        val target = File(dir, newFileName)
        val caseOnlyChange = newFileName.equals(rec.fileName, ignoreCase = true)
        if (!caseOnlyChange && target.exists()) {
            return@withContext RenameResult.Error("A video with this name already exists.")
        }
        val renamed = if (caseOnlyChange) {
            val temp = File(dir, ".rename_${System.currentTimeMillis()}.tmp")
            old.renameTo(temp) && (temp.renameTo(target) || run { temp.renameTo(old); false })
        } else {
            old.renameTo(target)
        }
        if (!renamed) return@withContext RenameResult.Error("Could not rename the file.")
        try {
            VideoStorage.clearThumbnails(context, old.absolutePath)
            dao.update(rec.copy(fileName = newFileName, filePath = target.absolutePath))
            RenameResult.Success
        } catch (e: Exception) {
            target.renameTo(old)
            RenameResult.Error("Could not rename the video.")
        }
    }

    suspend fun delete(id: Long): Boolean = withContext(Dispatchers.IO) {
        val rec = dao.get(id) ?: return@withContext true
        val file = File(rec.filePath)
        if (file.exists() && !file.delete()) return@withContext false
        VideoStorage.clearThumbnails(context, rec.filePath)
        dao.delete(id)
        true
    }

    /**
     * After a restart: videos left unfinished by a killed process are kept if the file is playable,
     * otherwise removed; completed rows whose file disappeared are removed. Only rows older than
     * [cutoff] (process start) are touched.
     */
    suspend fun recover(cutoff: Long) = withContext(Dispatchers.IO) {
        for (rec in dao.incompleteBefore(cutoff)) {
            val file = File(rec.filePath)
            val meta = VideoStorage.metadata(file)
            if (meta != null && meta.durationMs > 0) {
                dao.update(
                    rec.copy(
                        endTime = file.lastModified().coerceAtLeast(rec.startTime),
                        durationMs = meta.durationMs,
                        fileSize = file.length(),
                        width = meta.width,
                        height = meta.height,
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
