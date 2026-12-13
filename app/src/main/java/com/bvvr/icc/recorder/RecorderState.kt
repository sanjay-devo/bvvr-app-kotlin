package com.bvvr.icc.recorder

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class RecStatus { IDLE, RECORDING, PAUSED }

data class RecorderState(
    val status: RecStatus = RecStatus.IDLE,
    /** Recorded time before the current RECORDING stretch. */
    val accumulatedMs: Long = 0,
    /** elapsedRealtime when the current RECORDING stretch started. */
    val resumedAt: Long = 0,
    /** True when the recording was paused automatically (e.g. a phone call took the microphone). */
    val interrupted: Boolean = false,
) {
    fun elapsedMs(now: Long = SystemClock.elapsedRealtime()): Long =
        if (status == RecStatus.RECORDING) accumulatedMs + (now - resumedAt) else accumulatedMs

    val isActive: Boolean get() = status != RecStatus.IDLE
}

/** Single source of truth for the recorder; the UI only observes and sends user commands. */
object RecorderController {
    private val _state = MutableStateFlow(RecorderState())
    val state: StateFlow<RecorderState> = _state.asStateFlow()

    internal fun update(state: RecorderState) {
        _state.value = state
    }

    /** Must be called from a user action while the app is visible. */
    fun start(context: Context) {
        if (_state.value.isActive) return
        ContextCompat.startForegroundService(context, intent(context, RecordingService.ACTION_START))
    }

    fun pause(context: Context) = send(context, RecordingService.ACTION_PAUSE)
    fun resume(context: Context) = send(context, RecordingService.ACTION_RESUME)
    fun stop(context: Context) = send(context, RecordingService.ACTION_STOP)

    private fun send(context: Context, action: String) {
        if (!_state.value.isActive) return
        context.startService(intent(context, action))
    }

    private fun intent(context: Context, action: String) =
        Intent(context, RecordingService::class.java).setAction(action)
}
