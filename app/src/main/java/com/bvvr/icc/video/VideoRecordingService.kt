package com.bvvr.icc.video

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.bvvr.icc.BvvrApp
import com.bvvr.icc.R
import com.bvvr.icc.data.VideoEntity
import com.bvvr.icc.data.VideoStorage
import com.bvvr.icc.player.AudioPlayer
import com.bvvr.icc.recorder.RecorderController
import com.bvvr.icc.schedule.ScheduleKind
import com.bvvr.icc.schedule.ScheduleManager
import com.bvvr.icc.util.FileNames
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Owns the camera and the video recording.
 *
 * - A [LifecycleService]: CameraX is bound to *this service's* lifecycle, not to an Activity, so the
 *   recording keeps going when the user presses Back, switches apps, locks the screen or swipes BVVR
 *   away from Recents (stopWithTask=false, [onTaskRemoved] keeps recording).
 * - While recording it is a foreground service of type camera|microphone with a persistent
 *   notification (elapsed time + Stop). It is only ever put in the foreground from a user action.
 * - The camera screen binds to it only to show the preview: it attaches/detaches the preview
 *   surface; the [VideoCapture] use case and the recording are untouched by that.
 * - Not recording and no screen bound → the service stops and the camera is released.
 * - A force-stop (Settings → Force stop) kills everything; that cannot be survived.
 */
class VideoRecordingService : LifecycleService() {

    inner class LocalBinder : Binder() {
        val service: VideoRecordingService get() = this@VideoRecordingService
    }

    private val app get() = application as BvvrApp
    private val handler = Handler(Looper.getMainLooper())
    private val binder = LocalBinder()

    private var cameraProvider: ProcessCameraProvider? = null
    private var preview: Preview? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var camera: Camera? = null
    private var surfaceProvider: Preview.SurfaceProvider? = null

    private var recording: Recording? = null
    private var currentFile: File? = null
    private var draft: VideoEntity? = null
    private var insertedId: CompletableDeferred<Long>? = null
    private var startWall = 0L
    private var pendingStart = false
    private var inForeground = false

    private var front = false
    private var quality = VideoQuality.FHD

    private val storageCheck = object : Runnable {
        override fun run() {
            val dir = currentFile?.parentFile
            if (recording != null && dir != null && dir.usableSpace < MIN_FREE_WHILE_RECORDING) {
                stopRecording(R.string.err_storage_full_video)
                return
            }
            if (recording != null) handler.postDelayed(this, 3000)
        }
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate() {
        super.onCreate()
        front = VideoPrefs.front(this)
        quality = VideoPrefs.quality(this)
        publish(VideoRecorderState(front = front, quality = quality))
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                cameraProvider = future.get()
                bindUseCases()
                if (pendingStart) {
                    pendingStart = false
                    startRecordingNow()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Camera provider unavailable", e)
                toast(R.string.err_camera_unavailable)
                if (pendingStart) {
                    pendingStart = false
                    publish(state().copy(status = VideoStatus.IDLE, startedAt = 0))
                    leaveForeground()
                }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        return binder
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START -> onStartRequested()
            ACTION_STOP -> {
                if (recording != null) stopRecording(R.string.video_saved)
                else if (pendingStart) {
                    pendingStart = false
                    publish(state().copy(status = VideoStatus.IDLE, startedAt = 0))
                    leaveForeground()
                } else leaveForeground()
            }
            else -> if (recording == null && !pendingStart) leaveForeground()
        }
        return START_NOT_STICKY
    }

    /** Swiped away from Recents: keep recording; release the camera only when idle. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (recording == null && !pendingStart) leaveForeground()
    }

    override fun onDestroy() {
        // The system or a stopService() is destroying us mid-recording: stop so CameraX finalises
        // a playable file (finalisation completes asynchronously; the row is completed on the app scope).
        if (recording != null) stopRecording(R.string.video_saved)
        handler.removeCallbacksAndMessages(null)
        surfaceProvider = null
        super.onDestroy() // lifecycle → DESTROYED: CameraX unbinds and closes the camera
    }

    // ---------------------------------------------------------------- preview (camera screen)

    /** The camera screen became visible: show the preview. Never affects an ongoing recording. */
    fun attachPreview(provider: Preview.SurfaceProvider) {
        surfaceProvider = provider
        val p = preview
        if (p != null) p.setSurfaceProvider(provider) else bindUseCases()
    }

    /** The camera screen was hidden: drop the preview surface only. VideoCapture keeps recording. */
    fun detachPreview(provider: Preview.SurfaceProvider) {
        if (surfaceProvider !== provider) return
        surfaceProvider = null
        preview?.setSurfaceProvider(null)
    }

    fun flipCamera(): Boolean {
        if (state().isActive) return false
        front = !front
        VideoPrefs.setFront(this, front)
        publish(state().copy(front = front))
        bindUseCases()
        return true
    }

    fun setQuality(q: VideoQuality): Boolean {
        if (state().isActive) return false
        if (q == quality) return true
        quality = q
        VideoPrefs.setQuality(this, q)
        publish(state().copy(quality = q))
        bindUseCases()
        return true
    }

    /** (Re)binds Preview + VideoCapture to this service's lifecycle. Never while recording. */
    private fun bindUseCases() {
        val provider = cameraProvider ?: return
        if (recording != null) return
        try {
            var selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            if (!provider.hasCamera(selector)) {
                front = !front
                selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                if (!provider.hasCamera(selector)) {
                    toast(R.string.err_no_camera)
                    return
                }
                publish(state().copy(front = front))
            }
            val recorder = Recorder.Builder()
                .setQualitySelector(
                    QualitySelector.from(quality.cameraXQuality(), FallbackStrategy.lowerQualityOrHigherThan(Quality.SD))
                )
                .build()
            val vc = VideoCapture.withOutput(recorder)
            val pv = Preview.Builder().build()
            surfaceProvider?.let { pv.setSurfaceProvider(it) }
            provider.unbindAll()
            camera?.cameraInfo?.cameraState?.removeObservers(this)
            val cam = provider.bindToLifecycle(this, selector, pv, vc)
            preview = pv
            videoCapture = vc
            camera = cam
            cam.cameraInfo.cameraState.observe(this) { onCameraState(it) }
        } catch (e: Exception) {
            Log.e(TAG, "Binding camera failed", e)
            preview = null
            videoCapture = null
            camera = null
            toast(R.string.err_camera_unavailable)
        }
    }

    private fun onCameraState(s: CameraState) {
        val error = s.error ?: return
        val fatal = error.type == CameraState.ErrorType.CRITICAL ||
            error.code == CameraState.ERROR_CAMERA_IN_USE || error.code == CameraState.ERROR_MAX_CAMERAS_IN_USE
        if (fatal && recording != null) {
            // Camera disconnected / taken by another app / disabled: finalise what was recorded.
            Log.w(TAG, "Camera error ${error.code} while recording; finalising")
            stopRecording(R.string.err_camera_disconnected)
        }
    }

    // ---------------------------------------------------------------- start

    private fun onStartRequested() {
        if (recording != null || pendingStart) {
            enterForeground()
            return
        }
        // startForegroundService() requires startForeground() promptly, even when we then refuse.
        if (!enterForeground()) {
            toast(R.string.err_video_start)
            leaveForeground()
            return
        }
        when {
            !hasPermission(Manifest.permission.CAMERA) -> refuse(R.string.err_camera_permission)
            RecorderController.state.value.isActive -> refuse(R.string.err_audio_active)
            VideoStorage.directory(this).usableSpace < MIN_FREE_TO_START -> refuse(R.string.err_no_space)
            videoCapture == null -> {
                pendingStart = true
                publish(state().copy(status = VideoStatus.STARTING))
                if (cameraProvider != null) {
                    // Provider ready but nothing bound yet: bind now and start, or give up clearly.
                    bindUseCases()
                    pendingStart = false
                    if (videoCapture != null) startRecordingNow() else refuse(R.string.err_camera_unavailable)
                }
            }
            else -> startRecordingNow()
        }
    }

    private fun refuse(@StringRes message: Int) {
        toast(message)
        publish(state().copy(status = VideoStatus.IDLE, startedAt = 0))
        leaveForeground()
    }

    @SuppressLint("MissingPermission") // RECORD_AUDIO is checked right before withAudioEnabled()
    private fun startRecordingNow() {
        val vc = videoCapture
        if (vc == null) {
            refuse(R.string.err_camera_unavailable)
            return
        }
        if (RecorderController.state.value.isActive) {
            refuse(R.string.err_audio_active)
            return
        }
        val dir = VideoStorage.directory(this)
        if (dir.usableSpace < MIN_FREE_TO_START) {
            refuse(R.string.err_no_space)
            return
        }
        AudioPlayer.release() // never play audio while recording

        val start = System.currentTimeMillis()
        val file = FileNames.uniqueFile(dir, start, FileNames.VIDEO_EXTENSION)
        val options = FileOutputOptions.Builder(file)
            .setFileSizeLimit((dir.usableSpace - MIN_FREE_WHILE_RECORDING).coerceAtLeast(5L * 1024 * 1024))
            .build()
        val rec = try {
            var pending = vc.output.prepareRecording(this, options)
            if (hasPermission(Manifest.permission.RECORD_AUDIO)) pending = pending.withAudioEnabled()
            pending.start(ContextCompat.getMainExecutor(this)) { onRecordEvent(it) }
        } catch (e: Exception) {
            Log.e(TAG, "Could not start recording", e)
            file.delete()
            refuse(R.string.err_video_start)
            return
        }
        recording = rec
        currentFile = file
        startWall = start
        val entity = VideoEntity(
            fileName = file.name, filePath = file.absolutePath, startTime = start,
            camera = if (front) "front" else "back",
        )
        draft = entity
        val deferred = CompletableDeferred<Long>()
        insertedId = deferred
        app.appScope.launch {
            try {
                deferred.complete(withContext(Dispatchers.IO) { app.database.videoDao().insert(entity) })
            } catch (e: Exception) {
                deferred.complete(-1L)
            }
        }
        ScheduleManager.cancelStartNotification(this, ScheduleKind.VIDEO)
        publish(state().copy(status = VideoStatus.STARTING))
        handler.postDelayed(storageCheck, 3000)
    }

    private fun onRecordEvent(event: VideoRecordEvent) {
        when (event) {
            is VideoRecordEvent.Start -> {
                publish(state().copy(status = VideoStatus.RECORDING, startedAt = SystemClock.elapsedRealtime()))
                updateNotification()
            }
            is VideoRecordEvent.Finalize -> onFinalized(event)
            else -> Unit
        }
    }

    // ---------------------------------------------------------------- stop & save

    private fun stopRecording(@StringRes message: Int) {
        val rec = recording ?: return
        stopMessage = message
        publish(state().copy(status = VideoStatus.STOPPING))
        handler.removeCallbacks(storageCheck)
        try {
            rec.stop() // → VideoRecordEvent.Finalize
        } catch (e: Exception) {
            Log.w(TAG, "stop failed", e)
        }
    }

    @StringRes private var stopMessage: Int = R.string.video_saved

    private fun onFinalized(event: VideoRecordEvent.Finalize) {
        val file = currentFile
        val entity = draft
        val idDeferred = insertedId
        val end = System.currentTimeMillis()
        val recordedMs = event.recordingStats.recordedDurationNanos / 1_000_000
        recording?.close()
        recording = null
        currentFile = null
        draft = null
        insertedId = null
        handler.removeCallbacks(storageCheck)

        val message = when (event.error) {
            VideoRecordEvent.Finalize.ERROR_NONE -> stopMessage
            VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED,
            VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE -> R.string.err_storage_full_video
            VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE -> R.string.err_camera_disconnected
            else -> R.string.err_video_recording
        }
        stopMessage = R.string.video_saved
        if (event.error != VideoRecordEvent.Finalize.ERROR_NONE) Log.w(TAG, "Finalize error ${event.error}", event.cause)

        publish(state().copy(status = VideoStatus.IDLE, startedAt = 0))
        leaveForeground()

        if (file != null && entity != null && idDeferred != null) {
            val noData = event.error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA
            app.appScope.launch {
                val id = idDeferred.await()
                val saved = withContext(Dispatchers.IO) { finalizeRow(id, entity, file, end, recordedMs, noData) }
                toast(if (saved) message else R.string.err_video_not_saved)
            }
        }
        // The camera screen may still be bound (preview); rebind lazily for the next recording.
        if (cameraProvider != null && videoCapture == null) bindUseCases()
    }

    private suspend fun finalizeRow(id: Long, entity: VideoEntity, file: File, end: Long, recordedMs: Long, noData: Boolean): Boolean {
        val dao = app.database.videoDao()
        val meta = if (noData) null else VideoStorage.metadata(file)
        if (meta == null || file.length() == 0L) {
            file.delete()
            if (id > 0) dao.delete(id)
            return false
        }
        val final = entity.copy(
            endTime = end,
            durationMs = if (meta.durationMs > 0) meta.durationMs else recordedMs,
            fileSize = file.length(),
            width = meta.width,
            height = meta.height,
            completed = true,
        )
        return try {
            if (id > 0) dao.update(final.copy(id = id)) else dao.insert(final)
            VideoStorage.thumbnail(this, file.absolutePath) // warm the thumbnail cache
            true
        } catch (e: Exception) {
            false
        }
    }

    // ---------------------------------------------------------------- foreground & notification

    private fun enterForeground(): Boolean = try {
        var type = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            if (hasPermission(Manifest.permission.RECORD_AUDIO)) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
        inForeground = true
        true
    } catch (e: Exception) {
        // e.g. ForegroundServiceStartNotAllowedException / SecurityException when not started from a user action.
        Log.w(TAG, "startForeground refused", e)
        false
    }

    /** Leaves the foreground and drops the "started" state; stays alive only while a screen is bound. */
    private fun leaveForeground() {
        if (recording != null || pendingStart) return
        if (inForeground) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            inForeground = false
        }
        stopSelf()
    }

    private fun updateNotification() {
        if (!inForeground) return
        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, buildNotification())
        } catch (_: SecurityException) {
            // Notifications not allowed; recording continues.
        }
    }

    private fun buildNotification(): Notification {
        val s = state()
        val open = PendingIntent.getActivity(
            this, 0, CameraActivity.intent(this, autoRecord = false).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, VideoRecordingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val camera = getString(if (s.front) R.string.camera_front else R.string.camera_back)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_videocam)
            .setContentTitle(getString(R.string.video_notif_recording))
            .setContentText("$camera · ${s.quality.label}")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setUsesChronometer(true)
            .setShowWhen(true)
            .setWhen(System.currentTimeMillis() - s.elapsedMs())
            .addAction(R.drawable.ic_stop, getString(R.string.stop_recording), stop)
            .build()
    }

    // ---------------------------------------------------------------- helpers

    private fun state() = VideoRecorderController.state.value

    private fun publish(s: VideoRecorderState) = VideoRecorderController.update(s)

    private fun hasPermission(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun toast(@StringRes res: Int) {
        handler.post { Toast.makeText(applicationContext, res, Toast.LENGTH_SHORT).show() }
    }

    companion object {
        private const val TAG = "BVVR-Video"
        const val CHANNEL_ID = "video_recording"
        const val NOTIFICATION_ID = 1002
        const val ACTION_START = "com.bvvr.icc.video.action.START"
        const val ACTION_STOP = "com.bvvr.icc.video.action.STOP"
        private const val MIN_FREE_TO_START = 50L * 1024 * 1024
        private const val MIN_FREE_WHILE_RECORDING = 20L * 1024 * 1024
    }
}
