package com.bvvr.icc.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import java.io.File
import java.io.FileOutputStream

/**
 * Videos live in app-specific *internal* storage: <filesDir>/videos/. Not visible to file managers
 * or the gallery (no MediaStore), removed with the app, and no storage permission is needed.
 */
object VideoStorage {
    private const val SUB_DIR = "videos"
    private const val THUMB_DIR = "video_thumbs"

    fun directory(context: Context): File = File(context.filesDir, SUB_DIR).apply { if (!exists()) mkdirs() }

    data class Meta(val durationMs: Long, val width: Int, val height: Int)

    /** Duration/size of a finished video, or null when the file is unreadable (e.g. never finalised). */
    fun metadata(file: File): Meta? {
        if (!file.exists() || file.length() == 0L) return null
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(file.absolutePath)
            val d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null
            var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
            Meta(d, w, h)
        } catch (e: Exception) {
            null
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
    }

    /** Cached JPEG thumbnail (a frame near the start), keyed by file path + modification time. */
    fun thumbnail(context: Context, videoPath: String, maxSize: Int = 320): File? {
        val video = File(videoPath)
        if (!video.exists()) return null
        val dir = File(context.cacheDir, THUMB_DIR).apply { if (!exists()) mkdirs() }
        val key = (videoPath.hashCode().toLong() and 0xffffffffL).toString(16) + "_" + video.lastModified() + "_" + video.length()
        val cached = File(dir, "$key.jpg")
        if (cached.exists() && cached.length() > 0) return cached
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(videoPath)
            val frame = r.getFrameAtTime(500_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: r.frameAtTime ?: return null
            val scale = maxSize.toFloat() / maxOf(frame.width, frame.height)
            val bmp = if (scale < 1f) {
                Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt().coerceAtLeast(1), (frame.height * scale).toInt().coerceAtLeast(1), true)
            } else frame
            FileOutputStream(cached).use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            if (bmp !== frame) frame.recycle()
            cached
        } catch (e: Exception) {
            cached.delete()
            null
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
    }

    fun clearThumbnails(context: Context, videoPath: String) {
        val prefix = (videoPath.hashCode().toLong() and 0xffffffffL).toString(16) + "_"
        File(context.cacheDir, THUMB_DIR).listFiles()?.filter { it.name.startsWith(prefix) }?.forEach { it.delete() }
    }
}
