package com.bvvr.icc.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import com.bvvr.icc.recorder.RecorderController
import com.bvvr.icc.video.VideoRecorderController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class PlayerState(
    val recordingId: Long = -1,
    val playing: Boolean = false,
    val positionMs: Int = 0,
    val durationMs: Int = 0,
    val path: String = "",
)

/** One app-wide MediaPlayer, so only one recording plays at a time. Main thread only. */
object AudioPlayer {
    private var player: MediaPlayer? = null
    private var audioManager: AudioManager? = null
    private var appContext: Context? = null
    private val handler = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val focusRequest by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener({ change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause()
            }, handler)
            .build()
    }

    private val ticker = object : Runnable {
        override fun run() {
            val p = player ?: return
            try {
                _state.value = _state.value.copy(positionMs = p.currentPosition)
            } catch (_: IllegalStateException) {}
            handler.postDelayed(this, 200)
        }
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        audioManager = context.applicationContext.getSystemService(AudioManager::class.java)
    }

    /** Plays/pauses [id]. Returns false when playback could not start. */
    fun toggle(id: Long, path: String): Boolean {
        if ((RecorderController.state.value.isActive || VideoRecorderController.state.value.isActive)) return false
        val p = player
        if (p != null && _state.value.recordingId == id) {
            if (p.isPlaying) pause() else play()
            return true
        }
        return load(id, path, 0, autoplay = true)
    }

    fun seekTo(id: Long, path: String, positionMs: Int): Boolean {
        val p = player
        if (p == null || _state.value.recordingId != id) {
            if ((RecorderController.state.value.isActive || VideoRecorderController.state.value.isActive)) return false
            return load(id, path, positionMs, autoplay = false)
        }
        p.seekTo(positionMs)
        _state.value = _state.value.copy(positionMs = positionMs)
        return true
    }

    /** Moves the position by [deltaMs] (e.g. ±10 s), clamped to the recording. */
    fun seekBy(id: Long, path: String, deltaMs: Int, fallbackDurationMs: Int): Boolean {
        val current = if (_state.value.recordingId == id && player != null) _state.value.positionMs else 0
        val duration = if (_state.value.recordingId == id && player != null) _state.value.durationMs else fallbackDurationMs
        val target = (current + deltaMs).coerceIn(0, duration.coerceAtLeast(0))
        return seekTo(id, path, target)
    }

    private fun load(id: Long, path: String, startMs: Int, autoplay: Boolean): Boolean {
        release()
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(attributes)
            mp.setDataSource(path)
            mp.prepare()
        } catch (e: Exception) {
            mp.release()
            return false
        }
        mp.setOnCompletionListener {
            handler.removeCallbacks(ticker)
            try { it.seekTo(0) } catch (_: IllegalStateException) {}
            _state.value = _state.value.copy(playing = false, positionMs = 0)
            abandonFocus()
        }
        mp.setOnErrorListener { _, _, _ ->
            release()
            true
        }
        player = mp
        val start = startMs.coerceIn(0, mp.duration.coerceAtLeast(0))
        if (start > 0) mp.seekTo(start)
        _state.value = PlayerState(id, false, start, mp.duration, path)
        if (autoplay) play()
        return true
    }

    fun play() {
        val p = player ?: return
        if ((RecorderController.state.value.isActive || VideoRecorderController.state.value.isActive)) return
        audioManager?.requestAudioFocus(focusRequest)
        try {
            p.start()
        } catch (e: IllegalStateException) {
            release()
            return
        }
        _state.value = _state.value.copy(playing = true)
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        // Keeps playback alive on Home, app switch and screen lock, with media controls.
        appContext?.let { PlaybackService.ensureRunning(it) }
    }

    /** Seeks the loaded recording (notification / media session controls). */
    fun seekCurrent(positionMs: Int) {
        val st = _state.value
        if (player == null || st.recordingId < 0) return
        seekTo(st.recordingId, st.path, positionMs.coerceIn(0, st.durationMs.coerceAtLeast(0)))
    }

    fun skipCurrent(deltaMs: Int) {
        val st = _state.value
        if (player == null || st.recordingId < 0) return
        seekBy(st.recordingId, st.path, deltaMs, st.durationMs)
    }

    fun hasLoaded(): Boolean = player != null

    fun pause() {
        val p = player ?: return
        try {
            if (p.isPlaying) p.pause()
            _state.value = _state.value.copy(playing = false, positionMs = p.currentPosition)
        } catch (_: IllegalStateException) {}
        handler.removeCallbacks(ticker)
        abandonFocus()
    }

    /** Releases the player if it is playing [id] (before rename/delete). */
    fun releaseIf(id: Long) {
        if (_state.value.recordingId == id) release()
    }

    fun release() {
        handler.removeCallbacks(ticker)
        player?.let {
            try { it.stop() } catch (_: IllegalStateException) {}
            it.release()
        }
        player = null
        abandonFocus()
        _state.value = PlayerState()
    }

    private fun abandonFocus() {
        audioManager?.abandonAudioFocusRequest(focusRequest)
    }
}
