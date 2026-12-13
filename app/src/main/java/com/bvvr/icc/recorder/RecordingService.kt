package com.bvvr.icc.recorder

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.bvvr.icc.BvvrApp
import com.bvvr.icc.R
import com.bvvr.icc.data.RecordingEntity
import com.bvvr.icc.data.RecordingStorage
import com.bvvr.icc.player.AudioPlayer
import com.bvvr.icc.ui.MainActivity
import com.bvvr.icc.util.FileNames
import com.bvvr.icc.util.Format
import com.bvvr.icc.schedule.ScheduleManager
import com.bvvr.icc.widget.BvvrWidget
import com.bvvr.icc.video.VideoRecorderController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Foreground service (type microphone) that owns the MediaRecorder. Recording continues while the
 * user switches apps or locks the screen. It only ever starts from an explicit user action.
 */
class RecordingService : Service() {

    private val app get() = application as BvvrApp
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var audioManager: AudioManager

    private var recorder: MediaRecorder? = null
    private var currentFile: File? = null
    private var draft: RecordingEntity? = null
    private var insertedId: CompletableDeferred<Long>? = null
    private var focusRequest: AudioFocusRequest? = null
    private var recordingCallback: AudioManager.AudioRecordingCallback? = null
    private var modeListener: Any? = null

    /** Live HH:MM:SS on the Home screen widget while recording. */
    private val widgetTicker = object : Runnable {
        override fun run() {
            val state = RecorderController.state.value
            if (recorder == null || state.status != RecStatus.RECORDING) return
            BvvrWidget.updateTimer(this@RecordingService, state.elapsedMs())
            handler.postDelayed(this, 1000)
        }
    }

    private fun publish(state: RecorderState) {
        RecorderController.update(state)
        if (state.isActive) ScheduleManager.cancelStartNotification(this) // the scheduled-start prompt is done
        BvvrWidget.updateAll(this, state)
        handler.removeCallbacks(widgetTicker)
        if (state.status == RecStatus.RECORDING && BvvrWidget.ids(this).isNotEmpty()) {
            handler.postDelayed(widgetTicker, 1000)
        }
    }

    private val storageCheck = object : Runnable {
        override fun run() {
            val dir = currentFile?.parentFile
            if (recorder != null && dir != null && dir.usableSpace < MIN_FREE_WHILE_RECORDING) {
                stopRecording(R.string.err_storage_full)
                return
            }
            handler.postDelayed(this, 2000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(AudioManager::class.java)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startRecording(fromSchedule = intent.getBooleanExtra(EXTRA_FROM_SCHEDULE, false))
            ACTION_PAUSE -> pauseRecording(interrupted = false)
            ACTION_RESUME -> resumeRecording()
            ACTION_STOP -> stopRecording(R.string.saved)
            ACTION_WIDGET_TOGGLE -> {
                // Started with startForegroundService from the widget: enter the foreground first.
                if (recorder != null) {
                    enterForeground()
                    stopRecording(R.string.saved)
                } else {
                    startRecording()
                }
            }
            else -> if (recorder == null) stopSelf()
        }
        return START_NOT_STICKY
    }

    // ---------------------------------------------------------------- start

    private fun startRecording(fromSchedule: Boolean = false) {
        if (recorder != null) {
            // Already recording: keep the existing session (prevents duplicates).
            enterForeground()
            return
        }
        if (VideoRecorderController.state.value.isActive) {
            // Audio and video recording are independent but share the microphone: the second one is blocked.
            enterForeground() // satisfy startForegroundService() before stopping
            toast(R.string.err_video_active)
            BvvrWidget.updateAll(this)
            finishService()
            return
        }
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            toast(R.string.err_mic_permission)
            BvvrWidget.updateAll(this)
            finishService()
            return
        }
        if (!enterForeground()) {
            // e.g. Android 14+ refused a microphone service started from the background.
            if (fromSchedule) ScheduleManager.notifyStartAction(this) else toast(R.string.err_start)
            finishService()
            return
        }

        val dir = RecordingStorage.directory(this)
        if (dir.usableSpace < MIN_FREE_TO_START) {
            toast(R.string.err_no_space)
            finishService()
            return
        }

        AudioPlayer.release() // never play while recording

        val start = System.currentTimeMillis()
        val file = FileNames.uniqueFile(dir, start)
        val r = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(44_100)
            r.setAudioEncodingBitRate(128_000)
            r.setOutputFile(file.absolutePath)
            r.setMaxFileSize((dir.usableSpace - MIN_FREE_WHILE_RECORDING).coerceAtLeast(1_000_000L))
            r.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) {
                    handler.post { stopRecording(R.string.err_storage_full) }
                }
            }
            r.setOnErrorListener { _, _, _ -> handler.post { stopRecording(R.string.err_recording) } }
            r.prepare()
            r.start()
        } catch (e: Exception) {
            try { r.release() } catch (_: Exception) {}
            file.delete()
            toast(R.string.err_start)
            finishService()
            return
        }

        recorder = r
        currentFile = file
        val entity = RecordingEntity(fileName = file.name, filePath = file.absolutePath, startTime = start)
        draft = entity
        val deferred = CompletableDeferred<Long>()
        insertedId = deferred
        app.appScope.launch {
            try {
                deferred.complete(withContext(Dispatchers.IO) { app.database.recordingDao().insert(entity) })
            } catch (e: Exception) {
                deferred.complete(-1L)
            }
        }

        publish(RecorderState(RecStatus.RECORDING, 0, SystemClock.elapsedRealtime()))
        updateNotification()
        registerInterruptionHandling()
        handler.postDelayed(storageCheck, 2000)
    }

    // ---------------------------------------------------------------- pause / resume

    private fun pauseRecording(interrupted: Boolean) {
        val r = recorder ?: return
        val state = RecorderController.state.value
        if (state.status != RecStatus.RECORDING) return
        try {
            r.pause()
        } catch (e: IllegalStateException) {
            return
        }
        publish(
            state.copy(status = RecStatus.PAUSED, accumulatedMs = state.elapsedMs(), interrupted = interrupted)
        )
        updateNotification()
    }

    private fun resumeRecording() {
        val r = recorder ?: return
        val state = RecorderController.state.value
        if (state.status != RecStatus.PAUSED) return
        try {
            r.resume()
        } catch (e: IllegalStateException) {
            return
        }
        publish(
            state.copy(status = RecStatus.RECORDING, resumedAt = SystemClock.elapsedRealtime(), interrupted = false)
        )
        updateNotification()
    }

    // ---------------------------------------------------------------- stop & save

    private fun stopRecording(@StringRes message: Int) {
        val r = recorder
        if (r == null) {
            finishService()
            return
        }
        recorder = null
        handler.removeCallbacks(storageCheck)
        unregisterInterruptionHandling()

        val elapsed = RecorderController.state.value.elapsedMs()
        val end = System.currentTimeMillis()
        val stoppedCleanly = try {
            r.stop()
            true
        } catch (e: RuntimeException) {
            false // no valid audio was captured
        }
        try { r.release() } catch (_: Exception) {}

        val file = currentFile
        val entity = draft
        val idDeferred = insertedId
        currentFile = null
        draft = null
        insertedId = null
        publish(RecorderState())

        if (file != null && entity != null && idDeferred != null) {
            app.appScope.launch {
                val id = idDeferred.await()
                val saved = withContext(Dispatchers.IO) { finalize(id, entity, file, end, elapsed, stoppedCleanly) }
                toast(if (saved) message else R.string.err_not_saved)
            }
        }
        finishService()
    }

    /** Writes final metadata; removes the file and row when nothing usable was recorded. */
    private suspend fun finalize(
        id: Long, entity: RecordingEntity, file: File, end: Long, elapsed: Long, stoppedCleanly: Boolean,
    ): Boolean {
        val dao = app.database.recordingDao()
        val duration = RecordingStorage.audioDurationMs(file)
        val usable = file.exists() && file.length() > 0 && (stoppedCleanly || duration != null)
        if (!usable) {
            file.delete()
            if (id > 0) dao.delete(id)
            return false
        }
        val final = entity.copy(
            endTime = end,
            durationMs = duration ?: elapsed,
            fileSize = file.length(),
            completed = true,
        )
        return try {
            if (id > 0) dao.update(final.copy(id = id)) else dao.insert(final)
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun finishService() {
        if (recorder != null) return
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (recorder != null) stopRecording(R.string.saved)
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ---------------------------------------------------------------- interruptions

    private fun isInCall(): Boolean =
        audioManager.mode == AudioManager.MODE_IN_CALL || audioManager.mode == AudioManager.MODE_IN_COMMUNICATION

    private fun registerInterruptionHandling() {
        // Audio focus: a phone/VoIP call taking focus pauses the recording.
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener({ change ->
                if ((change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) && isInCall()) {
                    pauseRecording(interrupted = true)
                }
            }, handler)
            .build()
        focusRequest = request
        audioManager.requestAudioFocus(request)

        // Android 10+: the system silences our microphone when another app (e.g. a call) takes it.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val cb = object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
                    val silenced = try {
                        recorder?.activeRecordingConfiguration?.isClientSilenced == true
                    } catch (e: Exception) {
                        false
                    }
                    if (silenced) pauseRecording(interrupted = true)
                }
            }
            recordingCallback = cb
            audioManager.registerAudioRecordingCallback(cb, handler)
        }

        // Android 12+: call mode changes.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val listener = AudioManager.OnModeChangedListener { if (isInCall()) pauseRecording(interrupted = true) }
            modeListener = listener
            audioManager.addOnModeChangedListener(ContextCompat.getMainExecutor(this), listener)
        }
    }

    private fun unregisterInterruptionHandling() {
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            recordingCallback?.let { audioManager.unregisterAudioRecordingCallback(it) }
        }
        recordingCallback = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (modeListener as? AudioManager.OnModeChangedListener)?.let { audioManager.removeOnModeChangedListener(it) }
        }
        modeListener = null
    }

    // ---------------------------------------------------------------- notification

    private fun enterForeground(): Boolean = try {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
        true
    } catch (e: Exception) {
        false
    }

    private fun updateNotification() {
        if (recorder == null) return
        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, buildNotification())
        } catch (e: SecurityException) {
            // Notifications not allowed; recording continues.
        }
    }

    private fun buildNotification(): Notification {
        val state = RecorderController.state.value
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, RecordingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val paused = state.status == RecStatus.PAUSED
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(if (paused) R.string.notif_paused else R.string.notif_recording))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(R.drawable.ic_stop, getString(R.string.stop_recording), stop)
        if (paused) {
            builder.setContentText(Format.timer(state.elapsedMs())).setShowWhen(false)
        } else {
            builder.setUsesChronometer(true)
                .setShowWhen(true)
                .setWhen(System.currentTimeMillis() - state.elapsedMs())
        }
        return builder.build()
    }

    private fun toast(@StringRes res: Int) {
        handler.post { Toast.makeText(applicationContext, res, Toast.LENGTH_SHORT).show() }
    }

    companion object {
        const val CHANNEL_ID = "recording"
        const val NOTIFICATION_ID = 1001
        const val ACTION_START = "com.bvvr.icc.action.START"
        const val ACTION_PAUSE = "com.bvvr.icc.action.PAUSE"
        const val ACTION_RESUME = "com.bvvr.icc.action.RESUME"
        const val ACTION_STOP = "com.bvvr.icc.action.STOP"
        const val ACTION_WIDGET_TOGGLE = "com.bvvr.icc.action.WIDGET_TOGGLE"
        const val EXTRA_FROM_SCHEDULE = "from_schedule"
        private const val MIN_FREE_TO_START = 10L * 1024 * 1024
        private const val MIN_FREE_WHILE_RECORDING = 3L * 1024 * 1024
    }
}
