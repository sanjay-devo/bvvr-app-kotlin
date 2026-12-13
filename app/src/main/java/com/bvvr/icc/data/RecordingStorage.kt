package com.bvvr.icc.data

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Environment
import java.io.File

/**
 * Recordings live in <app-specific external files>/bvvr/recording/
 * (Android/data/com.bvvr.icc/files/bvvr/recording/), falling back to internal app storage
 * when external storage is unavailable. No storage permission is needed for either.
 */
object RecordingStorage {
    private const val SUB_DIR = "bvvr/recording"

    fun directory(context: Context): File {
        val external = context.getExternalFilesDir(null)
            ?.takeIf { Environment.getExternalStorageState(it) == Environment.MEDIA_MOUNTED }
        val dir = File(external ?: context.filesDir, SUB_DIR)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /** Duration of a finished audio file in ms, or null when the file is unreadable/corrupt. */
    fun audioDurationMs(file: File): Long? {
        if (!file.exists() || file.length() == 0L) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        } catch (e: Exception) {
            null
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }
    }
}
