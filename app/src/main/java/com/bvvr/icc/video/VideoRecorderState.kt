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

/** Basic quality choice; CameraX falls back to a lower supported quality when needed. */
enum class VideoQuality(val label: String, val description: String) {
    SD("SD", "480p"),
    HD("HD", "720p"),
    FHD("FHD", "1080p");

    fun cameraXQuality(): Quality = when (this) {
        SD -> Quality.SD
        HD -> Quality.HD
        FHD -> Quality.FHD
    }

    companion object {
        fun parse(name: String?): VideoQuality = entries.firstOrNull { it.name == name } ?: FHD
    }
}

