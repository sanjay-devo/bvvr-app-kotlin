package com.bvvr.icc.video

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.camera.video.Quality
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class VideoStatus { IDLE, STARTING, RECORDING, STOPPING }

data class VideoRecorderState(
    val status: VideoStatus = VideoStatus.IDLE,
    /** elapsedRealtime when recording actually started (0 until then). */
    val startedAt: Long = 0,
    val front: Boolean = false,
    val quality: VideoQuality = VideoQuality.FHD,
    /** 1.0.5: aspect ratio of the bound camera / recording. */
    val aspect: VideoAspect = VideoAspect.RATIO_16_9,
    /** 1.0.5: whether the active camera has a flash unit (torch control shown only then). */
    val hasFlash: Boolean = false,
    /** 1.0.5: torch currently on. */
    val torch: Boolean = false,
) {
    val isActive: Boolean get() = status != VideoStatus.IDLE
    val isRecording: Boolean get() = status == VideoStatus.RECORDING

    fun elapsedMs(now: Long = SystemClock.elapsedRealtime()): Long =
        if (startedAt > 0 && (status == VideoStatus.RECORDING || status == VideoStatus.STOPPING)) now - startedAt else 0
}

/** Video recording state, independent from the audio recorder's [com.bvvr.icc.recorder.RecorderController]. */
object VideoRecorderController {
    private val _state = MutableStateFlow(VideoRecorderState())
    val state: StateFlow<VideoRecorderState> = _state.asStateFlow()

    internal fun update(state: VideoRecorderState) {
        _state.value = state
    }

    /** Must be called from a user action while the app is visible (camera foreground service rules). */
    fun start(context: Context) {
        if (_state.value.isActive) return
        ContextCompat.startForegroundService(
            context, Intent(context, VideoRecordingService::class.java).setAction(VideoRecordingService.ACTION_START),
        )
    }

    fun stop(context: Context) {
        if (!_state.value.isActive) return
        context.startService(Intent(context, VideoRecordingService::class.java).setAction(VideoRecordingService.ACTION_STOP))
    }
}

/**
 * Basic quality choice.
 *
 * 1.0.6: each quality also has its own target video bitrate, so the file size follows the chosen
 * quality (1.0.5 used the device's camcorder default, e.g. ~17 Mbps, for every quality). When the
 * device cannot record the exact resolution, CameraX falls back to the *nearest* supported one
 * (lower first), see [fallbackOrder].
 */
enum class VideoQuality(val label: String, val description: String, val videoBitRate: Int) {
    SD("SD", "480p", 2_000_000),
    HD("HD", "720p", 5_000_000),
    FHD("FHD", "1080p", 10_000_000);

    fun cameraXQuality(): Quality = when (this) {
        SD -> Quality.SD
        HD -> Quality.HD
        FHD -> Quality.FHD
    }

    /** Requested quality first, then the nearest lower ones, then the nearest higher ones. */
    fun fallbackOrder(): List<VideoQuality> {
        val lower = entries.filter { it.ordinal < ordinal }.reversed()
        val higher = entries.filter { it.ordinal > ordinal }
        return listOf(this) + lower + higher
    }

    companion object {
        fun parse(name: String?): VideoQuality = entries.firstOrNull { it.name == name } ?: FHD
    }
}

