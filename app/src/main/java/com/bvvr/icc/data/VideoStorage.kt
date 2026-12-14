package com.bvvr.icc.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import java.io.File
import java.io.FileOutputStream

/**
 * Videos live in app-specific *internal* storage: <filesDir>/videos/. Not visible to file managers
 * or the gallery (no MediaStore), removed with the app, and no storage permission is needed.
 */
object VideoStorage {
    private const val SUB_DIR = "videos"
    private const val THUMB_DIR = "video_thumbs"
    private const val THUMB_VERSION = "v2_"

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

    /**
     * Cached JPEG thumbnail, keyed by file path + modification time + size.
     *
     * 1.0.5 fix for black thumbnails on short clips: the first key frame of a CameraX recording is
     * often black (the camera is still adjusting exposure), and a "closest sync frame" near the start
     * of a 5 s clip *is* that first frame. Now a frame around 1 s / the middle is decoded exactly
     * (OPTION_CLOSEST), with sync-frame and frame-0 fallbacks; frames that are (almost) all black are
     * rejected in favour of the next candidate. Thumbnails cached by older versions are discarded.
     */
    fun thumbnail(context: Context, videoPath: String, maxSize: Int = 320): File? {
        val video = File(videoPath)
        if (!video.exists()) return null
        val dir = File(context.cacheDir, THUMB_DIR).apply { if (!exists()) mkdirs() }
        purgeLegacyThumbnails(dir)
        val key = THUMB_VERSION + keyPrefix(videoPath) + video.lastModified() + "_" + video.length() + "_" + maxSize
        val cached = File(dir, "$key.jpg")
        if (cached.exists() && cached.length() > 0) return cached
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(videoPath)
            val durationMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            var best: Bitmap? = null
            var bestLuma = -1
            for ((timeUs, option) in Thumbs.candidates(durationMs)) {
                val frame = grab(r, timeUs, option, maxSize) ?: continue
                val luma = Thumbs.maxLuma(samplePixels(frame))
                if (luma >= Thumbs.BLACK_LUMA) {
                    if (best != null && best !== frame) best.recycle()
                    best = frame
                    bestLuma = luma
                    break
                }
                if (luma > bestLuma) {
                    if (best != null && best !== frame) best.recycle()
                    best = frame
                    bestLuma = luma
                } else frame.recycle()
            }
            val frame = best ?: return null
            val scale = maxSize.toFloat() / maxOf(frame.width, frame.height)
            val bmp = if (scale < 1f) {
                Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt().coerceAtLeast(1), (frame.height * scale).toInt().coerceAtLeast(1), true)
            } else frame
            FileOutputStream(cached).use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            if (bmp !== frame) frame.recycle()
            cached
        } catch (e: Exception) {
            cached.delete()
            null
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
    }

    private fun grab(r: MediaMetadataRetriever, timeUs: Long, option: Int, maxSize: Int): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            r.getScaledFrameAtTime(timeUs, option, maxSize, maxSize) ?: r.getFrameAtTime(timeUs, option)
        } else {
            r.getFrameAtTime(timeUs, option)
        }
    } catch (e: Exception) {
        null
    }

    /** A 12x12 grid of pixels, enough to tell a black frame from a real one. */
    private fun samplePixels(b: Bitmap): IntArray {
        val n = 12
        val out = IntArray(n * n)
        var i = 0
        for (y in 0 until n) for (x in 0 until n) {
            val px = ((x + 0.5f) * b.width / n).toInt().coerceIn(0, b.width - 1)
            val py = ((y + 0.5f) * b.height / n).toInt().coerceIn(0, b.height - 1)
            out[i++] = b.getPixel(px, py)
        }
        return out
    }

    @Volatile private var legacyPurged = false

    /** Deletes thumbnails written by 1.0.4 (no version prefix), which may be black. Once per process. */
    private fun purgeLegacyThumbnails(dir: File) {
        if (legacyPurged) return
        legacyPurged = true
        dir.listFiles()?.filter { !it.name.startsWith(THUMB_VERSION) }?.forEach { it.delete() }
    }

    private fun keyPrefix(videoPath: String) = (videoPath.hashCode().toLong() and 0xffffffffL).toString(16) + "_"

    fun clearThumbnails(context: Context, videoPath: String) {
        val prefix = keyPrefix(videoPath)
        File(context.cacheDir, THUMB_DIR).listFiles()
            ?.filter { it.name.startsWith(prefix) || it.name.startsWith(THUMB_VERSION + prefix) }
            ?.forEach { it.delete() }
    }
}

/** Pure thumbnail helpers (unit tested). */
object Thumbs {
    /** A frame whose brightest sampled pixel is below this luma (0..255) counts as black. */
    const val BLACK_LUMA = 24

    /**
     * Frames to try, best first: ~1 s in (or the middle of shorter clips) decoded exactly, the middle,
     * the nearest sync frames, then the very first frame.
     */
    fun candidates(durationMs: Long): List<Pair<Long, Int>> {
        val closest = MediaMetadataRetriever.OPTION_CLOSEST
        val sync = MediaMetadataRetriever.OPTION_CLOSEST_SYNC
        val list = mutableListOf<Pair<Long, Int>>()
        if (durationMs > 0) {
            val oneSecond = minOf(1000L, durationMs / 2)
            val middle = durationMs / 2
            list += oneSecond * 1000 to closest
            if (middle != oneSecond) list += middle * 1000 to closest
            list += middle * 1000 to sync
            list += (durationMs * 3 / 4) * 1000 to closest
        } else {
            list += 1_000_000L to closest
        }
        list += 0L to sync
        list += 0L to closest
        return list.distinct()
    }

    /** Highest luma (0..255) among ARGB pixels. */
    fun maxLuma(pixels: IntArray): Int {
        var max = 0
        for (p in pixels) {
            val r = (p shr 16) and 0xff
            val g = (p shr 8) and 0xff
            val b = p and 0xff
            val y = (299 * r + 587 * g + 114 * b) / 1000
            if (y > max) max = y
        }
        return max
    }

    fun isBlack(pixels: IntArray): Boolean = maxLuma(pixels) < BLACK_LUMA
}
