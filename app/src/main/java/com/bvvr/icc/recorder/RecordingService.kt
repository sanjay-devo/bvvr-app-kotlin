package com.bvvr.icc.recorder

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.os.PowerManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.bvvr.icc.notify.NotifCategory
import com.bvvr.icc.notify.NotifIds
import com.bvvr.icc.notify.NotifKind
import com.bvvr.icc.notify.NotificationPrivacy
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.bvvr.icc.BvvrApp
import com.bvvr.icc.autorec.ArmedService
import com.bvvr.icc.autorec.AutoFailure
import com.bvvr.icc.autorec.AutoRecOptions
import com.bvvr.icc.autorec.AutoRecPolicy
import com.bvvr.icc.autorec.AutoRecPrefs
import com.bvvr.icc.autorec.AutoRecord
import com.bvvr.icc.autorec.AutoTrigger
import com.bvvr.icc.autorec.SegmentPolicy
import com.bvvr.icc.schedule.ScheduleKind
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
 * user switches apps or locks the screen.
 *
 * 1.0.5 armed mode (opt-in by enabling Auto start / start-when-charging): the service is started from
 * a visible screen and stays in the foreground, idle (no microphone, no wake lock), with an "Auto
 * record armed" notification. Automatic starts are handed to it in-process ([startAuto]) and record
 * directly, keeping the while-in-use microphone access it got when it was started.
 */
class RecordingService : Service(), ArmedService {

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

    // 1.0.5: armed mode, continuous segments, wake lock, charger triggers
    private var inForeground = false
    private var armed = false
    private var options = AutoRecOptions()
    private var autoTrigger: AutoTrigger? = null
    private val restartLimiter = SegmentPolicy.RestartLimiter()
    private var wakeLock: PowerManager.WakeLock? = null
    private var powerReceiver: BroadcastReceiver? = null

    private val rotateSegment = Runnable { onSegmentDue() }
    private val wakeLockRefresh = object : Runnable {
        override fun run() {
            if (recorder == null) return
            acquireWakeLock()
            handler.postDelayed(this, WAKELOCK_REFRESH_MS)
        }
    }

    private fun publish(state: RecorderState) {
        RecorderController.update(state)
        if (state.isActive) ScheduleManager.cancelStartNotification(this) // the scheduled-start prompt is done
        BvvrWidget.updateAll(this, state)
    }

    private val storageCheck = object : Runnable {
        override fun run() {
            val dir = currentFile?.parentFile
            if (recorder != null && dir != null && dir.usableSpace < MIN_FREE_WHILE_RECORDING) {
                if (autoTrigger != null || options.continuous) {
                    AutoRecord.notifyFailure(this@RecordingService, ScheduleKind.AUDIO, AutoFailure.STORAGE_LOW)
                }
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
        options = AutoRecPrefs.load(this, ScheduleKind.AUDIO)
        registerPowerReceiver()
        NotificationPrivacy.addListener(privacyListener)
    }

    /**
     * A Privacy switch changed (applies at once, no restart):
     * - armed (1.0.9): it stays armed; only its notification is re-posted on the SAME id in its new
     *   form (full, or minimal while hidden). It disarms only when Auto record itself is turned off;
     * - recording → the mandatory foreground notification is re-posted on the SAME id in its new
     *   form (full, or minimal while Hide Audio is ON) — never a second notification.
     */
    private val privacyListener: () -> Unit = {
        if (armed && !AutoRecord.shouldArm(this, ScheduleKind.AUDIO)) disarm()
        if (inForeground) {
            if (recorder != null) updateNotification()
            else if (armed) notify(AutoRecord.armedNotification(this, ScheduleKind.AUDIO))
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val fgRequired = intent?.getBooleanExtra(AutoRecord.EXTRA_FG_REQUIRED, false) == true
        when (intent?.action) {
            AutoRecord.ACTION_ARM -> arm(fgRequired)
            AutoRecord.ACTION_DISARM -> disarm()
            ACTION_START -> {
                val trigger = intent.getStringExtra(AutoRecord.EXTRA_TRIGGER)?.let { t -> AutoTrigger.entries.firstOrNull { it.name == t } }
                startRecording(fromSchedule = intent.getBooleanExtra(EXTRA_FROM_SCHEDULE, false) || trigger != null, trigger = trigger)
            }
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
            null -> onStickyRestart()
            else -> if (recorder == null) finishService()
        }
        // Armed: ask the system to restart the service if it is killed (see onStickyRestart).
        return if (armed) START_STICKY else START_NOT_STICKY
    }

    // ---------------------------------------------------------------- armed mode (1.0.5)

    private fun arm(fgRequired: Boolean) {
        AutoRecord.armSettled(ScheduleKind.AUDIO)
        options = AutoRecPrefs.load(this, ScheduleKind.AUDIO)
        // 1.0.9: the Privacy switches do not disarm (they only minimise the armed notification).
        val wanted = AutoRecord.shouldArm(this, ScheduleKind.AUDIO)
        if (fgRequired && recorder == null) {
            // startForegroundService() must be answered with startForeground(), even when refusing.
            if (!startForegroundWith(AutoRecord.armedNotification(this, ScheduleKind.AUDIO))) {
                AutoRecord.notifyFailure(this, ScheduleKind.AUDIO, AutoFailure.START_BLOCKED)
                armed = false
                finishService()
                return
            }
        }
        when {
            !wanted -> { armed = false; finishService() }
            !ScheduleManager.hasMic(this) -> {
                armed = false
                AutoRecord.notifyFailure(this, ScheduleKind.AUDIO, AutoFailure.PERMISSION)
                finishService()
            }
            !inForeground -> { armed = false; finishService() } // never armed without a foreground start
            else -> {
                armed = true
                armedInstance = this
                refreshArmed()
            }
        }
    }

    override fun refreshArmed() {
        options = AutoRecPrefs.load(this, ScheduleKind.AUDIO)
        if (armed && recorder == null && inForeground) notify(AutoRecord.armedNotification(this, ScheduleKind.AUDIO))
    }

    override fun disarm() {
        armed = false
        if (armedInstance === this) armedInstance = null
        if (recorder == null) finishService()
    }

    override fun startAuto(trigger: AutoTrigger): Boolean {
        if (recorder != null) return true
        return startRecording(fromSchedule = true, trigger = trigger)
    }

    /** The system restarted the (armed) service after killing it; the intent is null. */
    private fun onStickyRestart() {
        if (recorder != null) return
        if (AutoRecPolicy.canArmFromBackground(Build.VERSION.SDK_INT) && AutoRecord.shouldArm(this, ScheduleKind.AUDIO) &&
            startForegroundWith(AutoRecord.armedNotification(this, ScheduleKind.AUDIO))
        ) {
            arm(fgRequired = false)
            return
        }
        // Android 11+: a background restart would not get microphone access; recover from a visible
        // (invisible-window) screen where permitted, or say so (gated) instead of pretending.
        if (AutoRecord.shouldArm(this, ScheduleKind.AUDIO)) AutoRecord.rearmFromBackground(this)
        armed = false
        finishService()
    }

    private fun registerPowerReceiver() {
        if (powerReceiver != null) return
        // Charger broadcasts are not delivered to manifest receivers on Android 8+, so they are only
        // seen while this service (armed or recording) is running.
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                options = AutoRecPrefs.load(this@RecordingService, ScheduleKind.AUDIO)
                when (intent.action) {
                    Intent.ACTION_POWER_CONNECTED ->
                        if (options.powerStart && recorder == null && armed) AutoRecord.autoStart(this@RecordingService, ScheduleKind.AUDIO, AutoTrigger.POWER)
                    Intent.ACTION_POWER_DISCONNECTED ->
                        if (options.powerStop && recorder != null) stopRecording(R.string.saved)
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        ContextCompat.registerReceiver(this, r, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        powerReceiver = r
    }

    private fun unregisterPowerReceiver() {
        powerReceiver?.let { try { unregisterReceiver(it) } catch (_: Exception) {} }
        powerReceiver = null
    }

    // ---------------------------------------------------------------- wake lock & segments (1.0.5)

    private fun acquireWakeLock() {
        if (!options.wakeLock) return
        val wl = wakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BVVR:audio-recording").apply { setReferenceCounted(false) }
        wakeLock = wl
        try { wl.acquire(WAKELOCK_TIMEOUT_MS) } catch (_: Exception) {} // timeout = safety net; refreshed hourly
    }

    private fun releaseWakeLock() {
        handler.removeCallbacks(wakeLockRefresh)
        wakeLock?.let { if (it.isHeld) try { it.release() } catch (_: Exception) {} }
        wakeLock = null
    }

    private fun onSegmentDue() {
        if (recorder == null || !options.continuous) return
        if (RecorderController.state.value.status != RecStatus.RECORDING) {
            handler.postDelayed(rotateSegment, 60_000L) // paused (e.g. a call): rotate once it records again
            return
        }
        stopRecording(R.string.saved, next = true)
    }

    // ---------------------------------------------------------------- start

    /**
     * [trigger] != null for automatic starts; [segment] = the next file of a continuous recording.
     * Calls startForeground() only when not yet in the foreground: an armed service must not be
     * promoted again from the background (it already has its microphone access).
     */
    private fun startRecording(fromSchedule: Boolean = false, trigger: AutoTrigger? = null, segment: Boolean = false): Boolean {
        if (recorder != null) {
            // Already recording: keep the existing session (prevents duplicates).
            enterForeground()
            return true
        }
        options = AutoRecPrefs.load(this, ScheduleKind.AUDIO)
        val auto = fromSchedule || trigger != null
        if (VideoRecorderController.state.value.isActive) {
            // Audio and video recording are independent but share the microphone: the second one is blocked.
            enterForeground() // satisfy startForegroundService() before stopping
            if (auto) AutoRecord.notifyFailure(this, ScheduleKind.AUDIO, AutoFailure.MIC_BUSY) else toast(R.string.err_video_active)
            BvvrWidget.updateAll(this)
            finishService()
            return false
        }
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            if (auto) AutoRecord.notifyFailure(this, ScheduleKind.AUDIO, AutoFailure.PERMISSION) else toast(R.string.err_mic_permission)
            BvvrWidget.updateAll(this)
            finishService()
            return false
        }
        if (!enterForeground()) {
            // e.g. Android 14+ refused a microphone service started from the background.
            if (auto) AutoRecord.notifyFailure(this, ScheduleKind.AUDIO, AutoFailure.START_BLOCKED) else toast(R.string.err_start)
            finishService()
            return false
        }

        val dir = RecordingStorage.directory(this)
        if (!SegmentPolicy.canStartNext(dir.usableSpace, MIN_FREE_TO_START)) {
            if (auto || segment) AutoRecord.notifyFailure(this, ScheduleKind.AUDIO, AutoFailure.STORAGE_LOW) else toast(R.string.err_no_space)
            publish(RecorderState())
            finishService()
            return false
        }

        AudioPlayer.release() // never play while recording

        val start = System.currentTimeMillis()
        val file = FileNames.uniqueFile(dir, start)
        val r = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            // 1.0.6: speech-optimised M4A (AAC-LC): mono, 24 kHz, 48 kbps (~21 MB/hour instead of ~56 MB/hour).
            r.setAudioChannels(AUDIO_CHANNELS)
            r.setAudioSamplingRate(AUDIO_SAMPLE_RATE)
            r.setAudioEncodingBitRate(AUDIO_BIT_RATE)
            r.setOutputFile(file.absolutePath)
            r.setMaxFileSize((dir.usableSpace - MIN_FREE_WHILE_RECORDING).coerceAtLeast(1_000_000L))
            r.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) {
                    handler.post { stopRecording(R.string.err_storage_full) }
                }
            }
            r.setOnErrorListener { _, _, _ -> handler.post { onRecorderError() } }
            r.prepare()
            r.start()
        } catch (e: Exception) {
            try { r.release() } catch (_: Exception) {}
            file.delete()
            if (auto || segment) AutoRecord.notifyFailure(this, ScheduleKind.AUDIO, AutoFailure.START_BLOCKED) else toast(R.string.err_start)
            publish(RecorderState())
            finishService()
            return false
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
        autoTrigger = trigger ?: if (segment) autoTrigger else null
        if (options.wakeLock) {
            acquireWakeLock()
            handler.removeCallbacks(wakeLockRefresh)
            handler.postDelayed(wakeLockRefresh, WAKELOCK_REFRESH_MS)
        }
        handler.removeCallbacks(rotateSegment)
        if (options.continuous) handler.postDelayed(rotateSegment, SegmentPolicy.segmentMs(options.segmentMinutes))
        if (trigger != null && !segment) AutoRecord.onAutoStarted(this, ScheduleKind.AUDIO)
        return true
    }

    /** MediaRecorder error: with continuous recording, restart in a new file (limited); else stop and save. */
    private fun onRecorderError() {
        if (recorder == null) return
        val retry = options.continuous && restartLimiter.tryAcquire(SystemClock.elapsedRealtime())
        stopRecording(R.string.err_recording, next = retry)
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

    /** Stops and saves. [next] = continuous recording: start the next segment right away (same service, no new foreground start). */
    private fun stopRecording(@StringRes message: Int, next: Boolean = false) {
        val r = recorder
        if (r == null) {
            finishService()
            return
        }
        recorder = null
        handler.removeCallbacks(storageCheck)
        handler.removeCallbacks(rotateSegment)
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

        if (file != null && entity != null && idDeferred != null) {
            app.appScope.launch {
                val id = idDeferred.await()
                val saved = withContext(Dispatchers.IO) { finalize(id, entity, file, end, elapsed, stoppedCleanly) }
                if (!next || !saved) toast(if (saved) message else R.string.err_not_saved)
            }
        }
        if (next && startRecording(fromSchedule = autoTrigger != null, trigger = null, segment = true)) return
        publish(RecorderState())
        autoTrigger = null
        if (!next) restartLimiter.reset()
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

    /** Not recording: back to the armed (idle) state, or leave the foreground and stop. */
    private fun finishService() {
        if (recorder != null) return
        releaseWakeLock()
        if (armed && inForeground) {
            notify(AutoRecord.armedNotification(this, ScheduleKind.AUDIO))
            return
        }
        if (armedInstance === this) armedInstance = null
        armed = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        inForeground = false
        unregisterPowerReceiver()
        stopSelf()
    }

    override fun onDestroy() {
        NotificationPrivacy.removeListener(privacyListener)
        if (recorder != null) stopRecording(R.string.saved)
        armed = false
        if (armedInstance === this) armedInstance = null
        releaseWakeLock()
        unregisterPowerReceiver()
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

    /**
     * Shows the recording notification. Already in the foreground (armed, or a second command):
     * only the notification is updated — startForeground() is not called again.
     */
    private fun enterForeground(): Boolean {
        if (inForeground) {
            notify(buildNotification())
            return true
        }
        return startForegroundWith(buildNotification())
    }

    /**
     * The ONLY place this service calls startForeground(). Android requires it (with a visible
     * notification and type microphone, declared in the manifest with FOREGROUND_SERVICE_MICROPHONE)
     * while the microphone records; BVVR never bypasses that. With "Hide Audio Notifications" ON this
     * mandatory notification still appears — as a single silent minimal "BVVR" notification on
     * [NOTIFICATION_ID] (also for the idle armed state, 1.0.9). The Privacy gate never blocks this call.
     */
    private fun startForegroundWith(n: Notification): Boolean = try {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, n, type)
        inForeground = true
        true
    } catch (e: Exception) {
        // e.g. ForegroundServiceStartNotAllowedException / SecurityException (Android 14+ while-in-use
        // rule for a microphone service started from the background). Never swallowed silently.
        Log.w("BVVR-Auto", "audio startForeground refused", e)
        false
    }

    /** Updates the foreground notification in place: same id, never a second notification. */
    private fun notify(n: Notification) {
        if (!inForeground) return // a stopped service must not leave a stale notification behind
        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, n)
        } catch (e: SecurityException) {
            // Notifications not allowed; the service keeps running.
        }
    }

    private fun updateNotification() {
        if (recorder == null) return
        notify(buildNotification())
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
        // Mandatory microphone notification (Android requires it while recording): minimised, never
        // removed, when Hide Audio Notifications is ON.
        return NotificationPrivacy.decorate(this, builder, NotifKind.AUDIO_RECORDING).build()
    }

    /** Recording toasts (saved, errors) go through the gate: not shown while Hide Audio is ON. */
    private fun toast(@StringRes res: Int) {
        NotificationPrivacy.toast(applicationContext, NotifCategory.AUDIO, res)
    }

    companion object {
        const val CHANNEL_ID = NotificationPrivacy.CHANNEL_RECORDING
        /** One stable id for this service's foreground notification (armed and recording share it). */
        const val NOTIFICATION_ID = NotifIds.AUDIO_FGS
        const val ACTION_START = "com.bvvr.icc.action.START"
        const val ACTION_PAUSE = "com.bvvr.icc.action.PAUSE"
        const val ACTION_RESUME = "com.bvvr.icc.action.RESUME"
        const val ACTION_STOP = "com.bvvr.icc.action.STOP"
        const val ACTION_WIDGET_TOGGLE = "com.bvvr.icc.action.WIDGET_TOGGLE"
        const val EXTRA_FROM_SCHEDULE = "from_schedule"
        /** 1.0.6 audio format: M4A container, AAC encoder, mono, 24 kHz, 48 kbps. */
        const val AUDIO_CHANNELS = 1
        const val AUDIO_SAMPLE_RATE = 24_000
        const val AUDIO_BIT_RATE = 48_000
        private const val MIN_FREE_TO_START = 10L * 1024 * 1024
        private const val MIN_FREE_WHILE_RECORDING = 3L * 1024 * 1024
        private const val WAKELOCK_TIMEOUT_MS = 2 * 60 * 60_000L
        private const val WAKELOCK_REFRESH_MS = 60 * 60_000L

        /** The running service while it is armed (in the foreground, started from a visible screen). */
        @Volatile
        var armedInstance: RecordingService? = null
            private set
    }
}
