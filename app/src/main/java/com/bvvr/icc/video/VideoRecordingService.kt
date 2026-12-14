package com.bvvr.icc.video

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.PowerManager
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.OrientationEventListener
import android.view.Surface
import android.util.Log
import androidx.annotation.StringRes
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.Preview
import androidx.camera.core.TorchState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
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
import com.bvvr.icc.notify.NotifCategory
import com.bvvr.icc.notify.NotifIds
import com.bvvr.icc.notify.NotifKind
import com.bvvr.icc.notify.NotificationPrivacy
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.bvvr.icc.BvvrApp
import com.bvvr.icc.R
import com.bvvr.icc.autorec.ArmedService
import com.bvvr.icc.autorec.AutoFailure
import com.bvvr.icc.autorec.AutoRecOptions
import com.bvvr.icc.autorec.AutoRecPolicy
import com.bvvr.icc.autorec.AutoRecPrefs
import com.bvvr.icc.autorec.AutoRecord
import com.bvvr.icc.autorec.AutoTrigger
import com.bvvr.icc.autorec.SegmentPolicy
import com.bvvr.icc.data.VideoEntity
import com.bvvr.icc.data.VideoStorage
import com.bvvr.icc.player.AudioPlayer
import com.bvvr.icc.recorder.RecorderController
import com.bvvr.icc.schedule.ScheduleKind
import com.bvvr.icc.schedule.ScheduleManager
import com.bvvr.icc.util.FileNames
import com.bvvr.icc.widget.BvvrWidget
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
 *
 * 1.0.5 armed mode (opt-in: Auto start or "start when charging" enabled on a visible screen): the
 * service enters the foreground (camera|microphone) from that screen and stays there idle with an
 * "Auto record armed" notification. While armed and idle the camera is NOT opened (no use cases are
 * bound) and no wake lock is held. An automatic start is handed to it in-process ([startAuto]): it
 * binds the camera, records, and unbinds/releases the camera again after each recording when no
 * camera screen is showing. Continuous recording rotates segments and restarts after recoverable
 * errors (rate-limited).
 */
class VideoRecordingService : LifecycleService(), ArmedService {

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

    // 1.0.5: armed mode, continuous segments, wake lock, charger triggers
    private var armed = false
    private var options = AutoRecOptions()
    /** Non-null while the current recording was started automatically (kept across segments). */
    private var autoTrigger: AutoTrigger? = null
    private var pendingTrigger: AutoTrigger? = null
    private var pendingSegment = false
    private var startedNotified = false
    /** The current stop was asked for to rotate to the next segment. */
    private var rotating = false
    /** The current stop was asked for by the user / Auto stop / charger (never restart then). */
    private var stopRequested = false
    private val restartLimiter = SegmentPolicy.RestartLimiter()
    private var wakeLock: PowerManager.WakeLock? = null
    private var powerReceiver: BroadcastReceiver? = null
    private val rotateSegment = Runnable { onSegmentDue() }
    private val startTimeout = Runnable { onStartTimeout() }
    private val wakeLockRefresh = object : Runnable {
        override fun run() {
            if (recording == null) return
            acquireWakeLock()
            handler.postDelayed(this, WAKELOCK_REFRESH_MS)
        }
    }

    private var front = false
    private var quality = VideoQuality.FHD
    private var aspect = VideoAspect.RATIO_16_9
    private var orientationMode = VideoOrientation.AUTO
    /** Torch the user wants (settings default, or toggled on the camera screen); applied when the camera has a flash. */
    private var torchWanted = false
    /** Last physical orientation from the sensor as a Surface rotation (null = unknown / lying flat). */
    private var sensorRotation: Int? = null
    /** Rotation of the camera screen's display, when it is shown. */
    private var previewDisplayRotation: Int? = null

    private val orientationListener by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                VideoRotation.fromDegrees(orientation)?.let { sensorRotation = it }
            }
        }
    }

    private val storageCheck = object : Runnable {
        override fun run() {
            val dir = currentFile?.parentFile
            if (recording != null && dir != null && dir.usableSpace < MIN_FREE_WHILE_RECORDING) {
                if (autoTrigger != null || options.continuous) {
                    AutoRecord.notifyFailure(this@VideoRecordingService, ScheduleKind.VIDEO, AutoFailure.STORAGE_LOW)
                }
                stopRecording(R.string.err_storage_full_video, requested = true)
                return
            }
            if (recording != null) handler.postDelayed(this, 3000)
        }
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate() {
        super.onCreate()
        applySettings(VideoPrefs.read(this))
        publish(VideoRecorderState(front = front, quality = quality, aspect = aspect))
        try {
            if (orientationListener.canDetectOrientation()) orientationListener.enable()
        } catch (_: Exception) {
        }
        options = AutoRecPrefs.load(this, ScheduleKind.VIDEO)
        registerPowerReceiver()
        NotificationPrivacy.addListener(privacyListener)
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                cameraProvider = future.get()
                // 1.0.5: open the camera only for a preview or a recording, never while armed and idle.
                if (cameraWanted()) bindUseCases()
                if (pendingStart) {
                    pendingStart = false
                    startRecordingNow()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Camera provider unavailable", e)
                toast(R.string.err_camera_unavailable)
                if (pendingStart) {
                    pendingStart = false
                    failAuto(AutoFailure.CAMERA_IN_USE)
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
        val fgRequired = intent?.getBooleanExtra(AutoRecord.EXTRA_FG_REQUIRED, false) == true
        when (intent?.action) {
            AutoRecord.ACTION_ARM -> arm(fgRequired)
            AutoRecord.ACTION_DISARM -> disarm()
            ACTION_START -> onStartRequested(
                intent.getStringExtra(AutoRecord.EXTRA_TRIGGER)?.let { t -> AutoTrigger.entries.firstOrNull { it.name == t } },
            )
            ACTION_STOP -> {
                if (recording != null) stopRecording(R.string.video_saved, requested = true)
                else if (pendingStart) {
                    pendingStart = false
                    publish(state().copy(status = VideoStatus.IDLE, startedAt = 0))
                    leaveForeground()
                } else leaveForeground()
            }
            null -> onStickyRestart()
            else -> if (recording == null && !pendingStart) leaveForeground()
        }
        // Armed: ask the system to restart the service if it is killed (see onStickyRestart).
        return if (armed) START_STICKY else START_NOT_STICKY
    }

    // ---------------------------------------------------------------- armed mode (1.0.5)

    private fun arm(fgRequired: Boolean) {
        AutoRecord.armSettled(ScheduleKind.VIDEO)
        options = AutoRecPrefs.load(this, ScheduleKind.VIDEO)
        // 1.0.9: the Privacy switches do not disarm (they only minimise the armed notification).
        val wanted = AutoRecord.shouldArm(this, ScheduleKind.VIDEO)
        if (fgRequired && !inForeground) {
            // startForegroundService() must be answered with startForeground(), even when refusing.
            if (!startForegroundWith(AutoRecord.armedNotification(this, ScheduleKind.VIDEO))) {
                AutoRecord.notifyFailure(this, ScheduleKind.VIDEO, AutoFailure.START_BLOCKED)
                armed = false
                leaveForeground()
                return
            }
        }
        when {
            !wanted -> { armed = false; leaveForeground() }
            !hasPermission(Manifest.permission.CAMERA) -> {
                armed = false
                AutoRecord.notifyFailure(this, ScheduleKind.VIDEO, AutoFailure.PERMISSION)
                leaveForeground()
            }
            !inForeground -> { armed = false; leaveForeground() } // never armed without a foreground start
            else -> {
                armed = true
                armedInstance = this
                refreshArmed()
                if (!cameraWanted()) releaseCamera()
            }
        }
    }

    override fun refreshArmed() {
        options = AutoRecPrefs.load(this, ScheduleKind.VIDEO)
        if (armed && inForeground && recording == null && !pendingStart) notifyFg(AutoRecord.armedNotification(this, ScheduleKind.VIDEO))
    }

    override fun disarm() {
        armed = false
        if (armedInstance === this) armedInstance = null
        if (recording == null && !pendingStart) leaveForeground()
    }

    override fun startAuto(trigger: AutoTrigger): Boolean {
        if (recording != null || pendingStart) return true
        if (!inForeground) return false
        return beginStart(trigger)
    }

    /** The system restarted the (armed) service after killing it; the intent is null. */
    private fun onStickyRestart() {
        if (recording != null || pendingStart) return
        if (AutoRecPolicy.canArmFromBackground(Build.VERSION.SDK_INT) && AutoRecord.shouldArm(this, ScheduleKind.VIDEO) &&
            startForegroundWith(AutoRecord.armedNotification(this, ScheduleKind.VIDEO))
        ) {
            arm(fgRequired = false)
            return
        }
        // Android 11+: a background restart would not get camera access; recover from a visible
        // (invisible-window) screen where permitted, or say so (gated) instead of pretending.
        if (AutoRecord.shouldArm(this, ScheduleKind.VIDEO)) AutoRecord.rearmFromBackground(this)
        armed = false
        leaveForeground()
    }

    private fun registerPowerReceiver() {
        if (powerReceiver != null) return
        // Charger broadcasts are not delivered to manifest receivers on Android 8+, so they are only
        // seen while this service (armed or recording) is running.
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                options = AutoRecPrefs.load(this@VideoRecordingService, ScheduleKind.VIDEO)
                when (intent.action) {
                    Intent.ACTION_POWER_CONNECTED ->
                        if (options.powerStart && armed && recording == null && !pendingStart) {
                            AutoRecord.autoStart(this@VideoRecordingService, ScheduleKind.VIDEO, AutoTrigger.POWER)
                        }
                    Intent.ACTION_POWER_DISCONNECTED ->
                        if (options.powerStop && recording != null) stopRecording(R.string.video_saved, requested = true)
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

    private fun acquireWakeLock() {
        if (!options.wakeLock) return
        val wl = wakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BVVR:video-recording").apply { setReferenceCounted(false) }
        wakeLock = wl
        try { wl.acquire(WAKELOCK_TIMEOUT_MS) } catch (_: Exception) {} // timeout = safety net; refreshed hourly
    }

    private fun releaseWakeLock() {
        handler.removeCallbacks(wakeLockRefresh)
        wakeLock?.let { if (it.isHeld) try { it.release() } catch (_: Exception) {} }
        wakeLock = null
    }

    private fun onSegmentDue() {
        if (recording == null || !options.continuous || state().status != VideoStatus.RECORDING) return
        rotating = true
        stopRecording(R.string.video_saved)
    }

    /** CameraX never reported the start (camera busy / not opening): give up clearly. */
    private fun onStartTimeout() {
        if (recording == null || state().status != VideoStatus.STARTING) return
        Log.w(TAG, "Recording did not start in time")
        failAuto(AutoFailure.CAMERA_IN_USE)
        stopRecording(R.string.err_camera_unavailable, requested = true)
    }

    /** Posts the failure notification for an automatic start / continuous segment. */
    private fun failAuto(f: AutoFailure) {
        if (pendingTrigger != null || autoTrigger != null || pendingSegment) AutoRecord.notifyFailure(this, ScheduleKind.VIDEO, f)
    }

    /** True when the camera must be open: a preview is shown or a recording is starting / running. */
    private fun cameraWanted(): Boolean = surfaceProvider != null || recording != null || pendingStart

    /** Unbinds every use case: the camera device is closed. Never while recording. */
    private fun releaseCamera() {
        if (recording != null || pendingStart) return
        val provider = cameraProvider ?: return
        try {
            camera?.cameraInfo?.cameraState?.removeObservers(this)
            camera?.cameraInfo?.torchState?.removeObservers(this)
            provider.unbindAll()
        } catch (e: Exception) {
            Log.w(TAG, "unbind failed", e)
        }
        preview = null
        videoCapture = null
        camera = null
        if (state().torch) publish(state().copy(torch = false))
    }

    /** Swiped away from Recents: keep recording; release the camera only when idle. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (recording == null && !pendingStart) leaveForeground()
    }

    /**
     * A Privacy switch changed (applies at once): 1.0.9 — the idle armed service stays armed and
     * only re-posts its notification on the SAME id in its new form (full / minimal); a running
     * recording keeps its mandatory notification, re-posted on the SAME id in its new form.
     */
    private val privacyListener: () -> Unit = {
        if (armed && !AutoRecord.shouldArm(this, ScheduleKind.VIDEO)) disarm()
        if (inForeground) {
            if (recording != null || pendingStart) updateNotification()
            else if (armed) notifyFg(AutoRecord.armedNotification(this, ScheduleKind.VIDEO))
        }
    }

    override fun onDestroy() {
        NotificationPrivacy.removeListener(privacyListener)
        // The system or a stopService() is destroying us mid-recording: stop so CameraX finalises
        // a playable file (finalisation completes asynchronously; the row is completed on the app scope).
        if (recording != null) stopRecording(R.string.video_saved, requested = true)
        armed = false
        if (armedInstance === this) armedInstance = null
        releaseWakeLock()
        unregisterPowerReceiver()
        handler.removeCallbacksAndMessages(null)
        surfaceProvider = null
        try { orientationListener.disable() } catch (_: Exception) {}
        super.onDestroy() // lifecycle → DESTROYED: CameraX unbinds and closes the camera
    }

    // ---------------------------------------------------------------- preview (camera screen)

    /** The camera screen became visible: show the preview. Never affects an ongoing recording. */
    fun attachPreview(provider: Preview.SurfaceProvider, displayRotation: Int) {
        surfaceProvider = provider
        previewDisplayRotation = displayRotation
        // 1.0.6: the camera screen always opens with the saved default settings (Video settings page).
        if (recording == null && !pendingStart) {
            val s = VideoPrefs.read(this)
            val changed = s.front != front || s.quality != quality || s.aspect != aspect
            applySettings(s)
            publish(state().copy(front = front, quality = quality, aspect = aspect))
            if (changed) preview = null // force a rebind with the new settings
        }
        val p = preview
        if (p != null) {
            p.targetRotation = displayRotation
            p.setSurfaceProvider(provider)
        } else bindUseCases()
    }

    /** The camera screen rotated (it is recreated): keep the preview upright. */
    fun setPreviewRotation(displayRotation: Int) {
        previewDisplayRotation = displayRotation
        preview?.targetRotation = displayRotation
    }

    /** The camera screen was hidden: drop the preview surface only. VideoCapture keeps recording. */
    fun detachPreview(provider: Preview.SurfaceProvider) {
        if (surfaceProvider !== provider) return
        surfaceProvider = null
        previewDisplayRotation = null
        preview?.setSurfaceProvider(null)
        // 1.0.5: an armed (idle) service must not keep the camera open once the screen is gone.
        if (armed && recording == null && !pendingStart) releaseCamera()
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

    fun setAspect(a: VideoAspect): Boolean {
        if (state().isActive) return false
        if (a == aspect) return true
        aspect = a
        VideoPrefs.setAspect(this, a)
        publish(state().copy(aspect = a))
        bindUseCases()
        return true
    }

    /** Torch on/off; allowed during a recording. Only has an effect when the camera has a flash. */
    fun setTorch(on: Boolean): Boolean {
        val cam = camera ?: return false
        if (!cam.cameraInfo.hasFlashUnit()) return false
        torchWanted = on
        try {
            cam.cameraControl.enableTorch(on)
        } catch (e: Exception) {
            Log.w(TAG, "enableTorch failed", e)
            return false
        }
        publish(state().copy(torch = on))
        return true
    }

    private fun applySettings(s: VideoSettings) {
        front = s.front
        quality = s.quality
        aspect = s.aspect
        orientationMode = s.orientation
        torchWanted = s.torch
    }

    /**
     * Picks up the latest saved settings before a start (Auto record, widget, notification, camera
     * screen) and rebinds when needed. 1.0.6: also when the camera screen is showing — a long-lived
     * (armed) service kept the quality it was created with when the Video settings page changed it.
     */
    private fun reloadSettingsIfHeadless() {
        if (recording != null) return
        val screenTorch = torchWanted
        val s = VideoPrefs.read(this)
        val rebind = s.front != front || s.quality != quality || s.aspect != aspect
        applySettings(s)
        // The torch toggled on the camera screen wins over the saved default while that screen shows.
        if (surfaceProvider != null) torchWanted = screenTorch
        publish(state().copy(front = front, quality = quality, aspect = aspect))
        if ((rebind || videoCapture == null) && cameraProvider != null) bindUseCases() else applyTorch()
    }

    private fun applyTorch() {
        val cam = camera ?: return
        val hasFlash = try { cam.cameraInfo.hasFlashUnit() } catch (_: Exception) { false }
        val on = hasFlash && torchWanted
        if (hasFlash) {
            try { cam.cameraControl.enableTorch(on) } catch (_: Exception) {}
        }
        publish(state().copy(hasFlash = hasFlash, torch = on))
    }

    private fun displayRotation(): Int {
        previewDisplayRotation?.let { return it }
        return try {
            getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        } catch (_: Exception) {
            Surface.ROTATION_0
        }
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
            // 1.0.6 fix: the chosen quality is honoured for every start (camera screen, widget, Auto record).
            // - Codec capabilities: devices whose camcorder profiles lack 480p (many recent phones) can still
            //   record real SD instead of silently jumping to HD.
            // - Fallback is relative to the *chosen* quality (1.0.5 used lowerQualityOrHigherThan(SD), so any
            //   unsupported choice ended up as HD).
            // - A per-quality bitrate keeps the file size in line with the quality.
            val qualitySelector = QualitySelector.fromOrderedList(
                quality.fallbackOrder().map { it.cameraXQuality() },
                FallbackStrategy.lowerQualityOrHigherThan(quality.cameraXQuality()),
            )
            val recorder = Recorder.Builder()
                .setVideoCapabilitiesSource(Recorder.VIDEO_CAPABILITIES_SOURCE_CODEC_CAPABILITIES)
                .setQualitySelector(qualitySelector)
                .setAspectRatio(aspect.cameraXRatio())
                .setTargetVideoEncodingBitRate(quality.videoBitRate)
                .build()
            val vc = VideoCapture.Builder(recorder)
                .setTargetRotation(recordingRotation())
                .build()
            val ratioStrategy = if (aspect == VideoAspect.RATIO_4_3) AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            else AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
            val pv = Preview.Builder()
                .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratioStrategy).build())
                .setTargetRotation(displayRotation())
                .build()
            surfaceProvider?.let { pv.setSurfaceProvider(it) }
            provider.unbindAll()
            camera?.cameraInfo?.cameraState?.removeObservers(this)
            camera?.cameraInfo?.torchState?.removeObservers(this)
            val cam = provider.bindToLifecycle(this, selector, pv, vc)
            preview = pv
            videoCapture = vc
            camera = cam
            cam.cameraInfo.cameraState.observe(this) { onCameraState(it) }
            cam.cameraInfo.torchState.observe(this) { t ->
                val on = t == TorchState.ON
                if (state().torch != on) publish(state().copy(torch = on))
            }
            applyTorch()
        } catch (e: Exception) {
            Log.e(TAG, "Binding camera failed", e)
            preview = null
            videoCapture = null
            camera = null
            publish(state().copy(hasFlash = false, torch = false))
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
            val inUse = error.code == CameraState.ERROR_CAMERA_IN_USE || error.code == CameraState.ERROR_MAX_CAMERAS_IN_USE ||
                error.code == CameraState.ERROR_CAMERA_DISABLED
            if (inUse) failAuto(AutoFailure.CAMERA_IN_USE)
            // A camera taken by another app is not retried (the restart limiter also caps other errors).
            stopRecording(R.string.err_camera_disconnected, requested = inUse)
        }
    }

    // ---------------------------------------------------------------- start

    /** Rotation written into the next recording, from the Orientation setting and how the phone is held. */
    private fun recordingRotation(): Int =
        VideoRotation.targetRotation(orientationMode, sensorRotation, displayRotation())

    private fun onStartRequested(trigger: AutoTrigger? = null) {
        if (recording != null || pendingStart) {
            enterForeground()
            return
        }
        // startForegroundService() requires startForeground() promptly, even when we then refuse.
        // Already in the foreground (armed): only the notification changes, startForeground() is not repeated.
        if (!enterForeground()) {
            if (trigger != null) AutoRecord.notifyFailure(this, ScheduleKind.VIDEO, AutoFailure.START_BLOCKED)
            else toast(R.string.err_video_start)
            leaveForeground()
            return
        }
        beginStart(trigger)
    }

    /** Checks, then starts (or waits for the camera). [trigger] != null for automatic starts. */
    private fun beginStart(trigger: AutoTrigger?, segment: Boolean = false): Boolean {
        options = AutoRecPrefs.load(this, ScheduleKind.VIDEO)
        pendingTrigger = trigger
        pendingSegment = segment
        when {
            !hasPermission(Manifest.permission.CAMERA) -> refuse(R.string.err_camera_permission, AutoFailure.PERMISSION)
            RecorderController.state.value.isActive -> refuse(R.string.err_audio_active, AutoFailure.MIC_BUSY)
            !SegmentPolicy.canStartNext(VideoStorage.directory(this).usableSpace, MIN_FREE_TO_START) ->
                refuse(R.string.err_no_space, AutoFailure.STORAGE_LOW)
            else -> {
                if (!inForeground) {
                    refuse(R.string.err_video_start, AutoFailure.START_BLOCKED)
                    return false
                }
                notifyFg(buildNotification())
                reloadSettingsIfHeadless()
                startWhenBound()
                return true
            }
        }
        return false
    }

    private fun startWhenBound() {
        when {
            videoCapture == null -> {
                pendingStart = true
                publish(state().copy(status = VideoStatus.STARTING))
                if (cameraProvider != null) {
                    // Provider ready but nothing bound yet: bind now and start, or give up clearly.
                    bindUseCases()
                    pendingStart = false
                    if (videoCapture != null) startRecordingNow() else refuse(R.string.err_camera_unavailable, AutoFailure.CAMERA_IN_USE)
                }
            }
            else -> startRecordingNow()
        }
    }

    private fun refuse(@StringRes message: Int, failure: AutoFailure? = null) {
        val auto = pendingTrigger != null || pendingSegment
        if (auto && failure != null) AutoRecord.notifyFailure(this, ScheduleKind.VIDEO, failure) else toast(message)
        pendingTrigger = null
        pendingSegment = false
        autoTrigger = null
        publish(state().copy(status = VideoStatus.IDLE, startedAt = 0))
        leaveForeground()
    }

    @SuppressLint("MissingPermission") // RECORD_AUDIO is checked right before withAudioEnabled()
    private fun startRecordingNow() {
        val vc = videoCapture
        if (vc == null) {
            refuse(R.string.err_camera_unavailable, AutoFailure.CAMERA_IN_USE)
            return
        }
        if (RecorderController.state.value.isActive) {
            refuse(R.string.err_audio_active, AutoFailure.MIC_BUSY)
            return
        }
        val dir = VideoStorage.directory(this)
        if (dir.usableSpace < MIN_FREE_TO_START) {
            refuse(R.string.err_no_space, AutoFailure.STORAGE_LOW)
            return
        }
        AudioPlayer.release() // never play audio while recording
        // Orientation is fixed for the whole file at start (Portrait / Landscape / Auto from how the phone is held).
        orientationMode = VideoPrefs.orientation(this)
        try { vc.targetRotation = recordingRotation() } catch (_: Exception) {}

        val start = System.currentTimeMillis()
        val file = FileNames.uniqueFile(dir, start, FileNames.VIDEO_EXTENSION)
        val outputOptions = FileOutputOptions.Builder(file)
            .setFileSizeLimit((dir.usableSpace - MIN_FREE_WHILE_RECORDING).coerceAtLeast(5L * 1024 * 1024))
            .build()
        val rec = try {
            var pending = vc.output.prepareRecording(this, outputOptions)
            if (hasPermission(Manifest.permission.RECORD_AUDIO)) pending = pending.withAudioEnabled()
            pending.start(ContextCompat.getMainExecutor(this)) { onRecordEvent(it) }
        } catch (e: Exception) {
            Log.e(TAG, "Could not start recording", e)
            file.delete()
            refuse(R.string.err_video_start, AutoFailure.START_BLOCKED)
            return
        }
        recording = rec
        // 1.0.5: carry the automatic trigger over segments; a manual start clears it.
        autoTrigger = pendingTrigger ?: if (pendingSegment) autoTrigger else null
        if (!pendingSegment) startedNotified = false
        pendingTrigger = null
        pendingSegment = false
        rotating = false
        stopRequested = false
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
        handler.removeCallbacks(startTimeout)
        handler.postDelayed(startTimeout, START_TIMEOUT_MS)
        if (options.wakeLock) {
            acquireWakeLock()
            handler.removeCallbacks(wakeLockRefresh)
            handler.postDelayed(wakeLockRefresh, WAKELOCK_REFRESH_MS)
        }
    }

    private fun onRecordEvent(event: VideoRecordEvent) {
        when (event) {
            is VideoRecordEvent.Start -> {
                handler.removeCallbacks(startTimeout)
                publish(state().copy(status = VideoStatus.RECORDING, startedAt = SystemClock.elapsedRealtime()))
                updateNotification()
                handler.removeCallbacks(rotateSegment)
                if (options.continuous) handler.postDelayed(rotateSegment, SegmentPolicy.segmentMs(options.segmentMinutes))
                if (autoTrigger != null && !startedNotified) {
                    startedNotified = true
                    AutoRecord.onAutoStarted(this, ScheduleKind.VIDEO)
                }
            }
            is VideoRecordEvent.Finalize -> onFinalized(event)
            else -> Unit
        }
    }

    // ---------------------------------------------------------------- stop & save

    /** [requested] = user / Auto stop / charger / storage: the recording is not restarted. */
    private fun stopRecording(@StringRes message: Int, requested: Boolean = false) {
        val rec = recording ?: return
        if (requested) {
            stopRequested = true
            rotating = false
        }
        handler.removeCallbacks(rotateSegment)
        handler.removeCallbacks(startTimeout)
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

        handler.removeCallbacks(rotateSegment)
        handler.removeCallbacks(startTimeout)

        // 1.0.5 continuous recording: next segment after a rotation, or a limited restart after a
        // recoverable error. Storage / camera-in-use / user stops are never restarted.
        val storageError = event.error == VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED ||
            event.error == VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE
        if (storageError && (autoTrigger != null || options.continuous)) {
            AutoRecord.notifyFailure(this, ScheduleKind.VIDEO, AutoFailure.STORAGE_LOW)
        }
        val continueNext = options.continuous && !stopRequested && !storageError && (
            (rotating && event.error == VideoRecordEvent.Finalize.ERROR_NONE) ||
                (event.error != VideoRecordEvent.Finalize.ERROR_NONE && restartLimiter.tryAcquire(SystemClock.elapsedRealtime()))
            )
        rotating = false
        stopRequested = false

        if (file != null && entity != null && idDeferred != null) {
            val noData = event.error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA
            app.appScope.launch {
                val id = idDeferred.await()
                val saved = withContext(Dispatchers.IO) { finalizeRow(id, entity, file, end, recordedMs, noData) }
                if (!continueNext || !saved || message != R.string.video_saved) toast(if (saved) message else R.string.err_video_not_saved)
            }
        }

        if (continueNext) {
            // Same service, same foreground start: no new startForeground() from the background.
            beginStart(autoTrigger, segment = true) // on failure it notifies, publishes IDLE and re-arms / stops
            return
        }
        restartLimiter.reset()
        autoTrigger = null
        publish(state().copy(status = VideoStatus.IDLE, startedAt = 0))
        leaveForeground()
        if (surfaceProvider != null) {
            // The camera screen is still showing the preview; rebind lazily for the next recording.
            if (cameraProvider != null && videoCapture == null) bindUseCases()
        } else {
            releaseCamera() // 1.0.5: release the camera after each recording when no screen shows it
        }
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

    /**
     * Shows the recording notification. Already in the foreground (armed, or a second command): only
     * the notification is updated — startForeground() is not called again from the background.
     */
    private fun enterForeground(): Boolean {
        if (inForeground) {
            notifyFg(buildNotification())
            return true
        }
        return startForegroundWith(buildNotification())
    }

    /**
     * The ONLY place this service calls startForeground(). Android requires it (with a visible
     * notification and type camera|microphone, declared in the manifest with FOREGROUND_SERVICE_CAMERA
     * / FOREGROUND_SERVICE_MICROPHONE) while the camera records; BVVR never bypasses that. With
     * "Hide Video Notifications" ON this mandatory notification still appears — as a single silent
     * minimal "BVVR" notification on [NOTIFICATION_ID] — and only while a recording runs.
     */
    private fun startForegroundWith(n: Notification): Boolean = try {
        var type = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            if (hasPermission(Manifest.permission.RECORD_AUDIO)) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, n, type)
        inForeground = true
        true
    } catch (e: Exception) {
        // e.g. ForegroundServiceStartNotAllowedException / SecurityException when not started from a user action.
        Log.w(TAG, "startForeground refused", e)
        Log.w("BVVR-Auto", "video startForeground refused: ${e.javaClass.simpleName}: ${e.message}")
        false
    }

    /**
     * Not recording: back to the armed (idle) state, or leave the foreground and stop; the service
     * then stays alive only while a camera screen is bound.
     */
    private fun leaveForeground() {
        if (recording != null || pendingStart) return
        releaseWakeLock()
        if (armed && inForeground) {
            notifyFg(AutoRecord.armedNotification(this, ScheduleKind.VIDEO))
            if (surfaceProvider == null) releaseCamera()
            return
        }
        if (armedInstance === this) armedInstance = null
        armed = false
        if (inForeground) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            inForeground = false
        }
        stopSelf()
    }

    private fun updateNotification() {
        if (!inForeground || (recording == null && !pendingStart)) return
        notifyFg(buildNotification())
    }

    private fun notifyFg(n: Notification) {
        if (!inForeground) return
        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, n)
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
        val b = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_videocam)
            .setContentTitle(getString(R.string.video_notif_recording))
            .setContentText("$camera · ${s.quality.label} · ${s.aspect.label}")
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
        // Mandatory camera notification (Android requires it while recording): minimised, never
        // removed, when Hide Video Notifications is ON.
        return NotificationPrivacy.decorate(this, b, NotifKind.VIDEO_RECORDING).build()
    }

    // ---------------------------------------------------------------- helpers

    private fun state() = VideoRecorderController.state.value

    private fun publish(s: VideoRecorderState) {
        val before = state()
        VideoRecorderController.update(s)
        // Keep the 1x1 video widget in sync (start / stop / error); cheap, and only when it changes.
        if (before.isActive != s.isActive || before.status != s.status) BvvrWidget.updateVideo(this, s)
    }

    private fun hasPermission(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    /** Recording toasts (saved, errors) go through the gate: not shown while Hide Video is ON. */
    private fun toast(@StringRes res: Int) {
        NotificationPrivacy.toast(applicationContext, NotifCategory.VIDEO, res)
    }

    companion object {
        private const val TAG = "BVVR-Video"
        const val CHANNEL_ID = NotificationPrivacy.CHANNEL_VIDEO
        /** One stable id for this service's foreground notification (armed and recording share it). */
        const val NOTIFICATION_ID = NotifIds.VIDEO_FGS
        const val ACTION_START = "com.bvvr.icc.video.action.START"
        const val ACTION_STOP = "com.bvvr.icc.video.action.STOP"
        private const val MIN_FREE_TO_START = 50L * 1024 * 1024
        private const val MIN_FREE_WHILE_RECORDING = 20L * 1024 * 1024
        private const val START_TIMEOUT_MS = 15_000L
        private const val WAKELOCK_TIMEOUT_MS = 2 * 60 * 60_000L
        private const val WAKELOCK_REFRESH_MS = 60 * 60_000L

        /** The running service while it is armed (in the foreground, started from a visible screen). */
        @Volatile
        var armedInstance: VideoRecordingService? = null
            private set
    }
}
