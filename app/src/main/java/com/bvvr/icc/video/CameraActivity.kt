package com.bvvr.icc.video

import com.bvvr.icc.notify.NotifCategory
import com.bvvr.icc.notify.NotificationPrivacy
import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.bvvr.icc.BvvrApp
import com.bvvr.icc.R
import com.bvvr.icc.data.VideoStorage
import com.bvvr.icc.databinding.ActivityCameraBinding
import com.bvvr.icc.recorder.RecorderController
import com.bvvr.icc.util.Format
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Camera screen (Video mode only). Shows the preview from [VideoRecordingService] and sends user
 * commands to it. Leaving this screen never stops a recording; only Stop does.
 */
class CameraActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCameraBinding
    private var service: VideoRecordingService? = null
    private var bound = false
    private var autoRecordPending = false
    private val prefs by lazy { getSharedPreferences("bvvr_prefs", MODE_PRIVATE) }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val s = (binder as? VideoRecordingService.LocalBinder)?.service ?: return
            service = s
            s.attachPreview(binding.previewView.surfaceProvider, displayRotation())
            render(VideoRecorderController.state.value)
            maybeAutoRecord()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
        }
    }

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        prefs.edit().putBoolean(KEY_CAMERA_ASKED, true).apply()
        updatePermissionUi()
        if (hasCamera() && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) bindCamera()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        // 1.0.5: Orientation setting — Auto follows the phone (respecting rotation lock), or fixed.
        requestedOrientation = VideoRotation.screenOrientation(VideoPrefs.orientation(this))
        binding = ActivityCameraBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Full-bleed preview; only the controls are kept clear of system bars and cutouts.
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            binding.topBar.updatePadding(top = bars.top + dp(8), left = bars.left + dp(12), right = bars.right + dp(12))
            if (landscape) {
                binding.bottomBar.updatePadding(top = bars.top, bottom = bars.bottom, left = dp(20), right = bars.right + dp(20))
            } else {
                binding.bottomBar.updatePadding(bottom = bars.bottom + dp(24), left = bars.left, right = bars.right)
            }
            insets
        }

        autoRecordPending = savedInstanceState == null && intent.getBooleanExtra(EXTRA_AUTO_RECORD, false)

        binding.btnClose.setOnClickListener { finish() }
        binding.btnRecord.setOnClickListener { onRecordClicked() }
        binding.btnFlip.setOnClickListener {
            val s = service ?: return@setOnClickListener
            if (!s.flipCamera()) toast(R.string.flip_while_recording)
        }
        binding.btnTorch.setOnClickListener {
            val s = service ?: return@setOnClickListener
            s.setTorch(!VideoRecorderController.state.value.torch) // allowed while recording
        }
        mapOf(binding.aspect169 to VideoAspect.RATIO_16_9, binding.aspect43 to VideoAspect.RATIO_4_3)
            .forEach { (view, a) ->
                view.setOnClickListener {
                    val s = service
                    if (VideoRecorderController.state.value.isActive) toast(R.string.aspect_while_recording)
                    else if (s == null) VideoPrefs.setAspect(this, a).also { renderAspect(a) }
                    else if (!s.setAspect(a)) toast(R.string.aspect_while_recording)
                }
                view.contentDescription = getString(R.string.aspect_content_description, a.label)
            }
        binding.btnGallery.setOnClickListener { startActivity(Intent(this, VideoRecordingsActivity::class.java)) }
        mapOf(binding.qualitySd to VideoQuality.SD, binding.qualityHd to VideoQuality.HD, binding.qualityFhd to VideoQuality.FHD)
            .forEach { (view, q) ->
                view.setOnClickListener {
                    val s = service
                    if (s == null) VideoPrefs.setQuality(this, q).also { renderQuality(q) }
                    else if (!s.setQuality(q)) toast(R.string.quality_while_recording)
                }
                view.contentDescription = getString(R.string.quality_content_description, q.label, q.description)
            }
        binding.btnPermission.setOnClickListener {
            if (isPermanentlyDenied()) {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            } else requestPermissions()
        }

        if (!hasCamera() || !hasMic()) requestPermissions()
        updatePermissionUi()
        renderQuality(VideoPrefs.quality(this))
        renderAspect(VideoPrefs.aspect(this))

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { VideoRecorderController.state.collect { render(it) } }
                launch {
                    BvvrApp.instance.videoRepository.videos.collect { list -> loadThumbnail(list.firstOrNull()?.filePath) }
                }
                launch {
                    while (true) {
                        binding.timerText.text = Format.timer(VideoRecorderController.state.value.elapsedMs())
                        delay(250)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_AUTO_RECORD, false)) {
            autoRecordPending = true
            maybeAutoRecord()
        }
    }

    override fun onStart() {
        super.onStart()
        if (hasCamera()) bindCamera()
    }

    override fun onStop() {
        // Hide the preview only. A running recording continues in the foreground service.
        service?.detachPreview(binding.previewView.surfaceProvider)
        if (bound) {
            unbindService(connection)
            bound = false
        }
        service = null
        if (VideoRecorderController.state.value.isActive && !isChangingConfigurations) {
            toast(R.string.video_continues_background)
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        updatePermissionUi()
    }

    private fun bindCamera() {
        if (bound) return
        bound = bindService(Intent(this, VideoRecordingService::class.java), connection, Context.BIND_AUTO_CREATE)
    }

    // ---------------------------------------------------------------- recording

    private fun onRecordClicked() {
        val state = VideoRecorderController.state.value
        if (state.isActive) {
            VideoRecorderController.stop(this)
            return
        }
        startRecording()
    }

    private fun startRecording() {
        when {
            !hasCamera() -> { requestPermissions(); return }
            RecorderController.state.value.isActive -> { toast(R.string.err_audio_active); return }
        }
        if (!hasMic()) toast(R.string.video_without_sound)
        VideoRecorderController.start(this) // user tap on a visible screen: allowed to start the camera service
    }

    private fun maybeAutoRecord() {
        if (!autoRecordPending || service == null) return
        autoRecordPending = false
        if (!VideoRecorderController.state.value.isActive) startRecording()
    }

    // ---------------------------------------------------------------- rendering

    private fun render(s: VideoRecorderState) {
        val active = s.isActive
        binding.qualityGroup.visibility = if (active) View.GONE else View.VISIBLE
        binding.aspectGroup.visibility = if (active) View.GONE else View.VISIBLE
        // Torch: only when the active camera has a flash; can be toggled during a recording.
        val showTorch = service != null && s.hasFlash
        binding.btnTorch.visibility = if (showTorch) View.VISIBLE else View.GONE
        binding.btnTorch.setImageResource(if (s.torch) R.drawable.ic_flash_on else R.drawable.ic_flash_off)
        binding.btnTorch.isSelected = s.torch
        binding.btnTorch.contentDescription = getString(if (s.torch) R.string.torch_turn_off else R.string.torch_turn_on)
        binding.timerPill.visibility = if (active) View.VISIBLE else View.GONE
        binding.recordInner.setBackgroundResource(if (active) R.drawable.camera_record_active else R.drawable.camera_record_idle)
        val size = dp(if (active) 34 else 62)
        binding.recordInner.layoutParams = binding.recordInner.layoutParams.apply { width = size; height = size }
        binding.btnRecord.contentDescription =
            getString(if (active) R.string.stop_video_recording else R.string.start_video_recording)
        binding.btnFlip.alpha = if (active) 0.4f else 1f
        binding.btnFlip.contentDescription = getString(
            R.string.flip_camera_state, getString(if (s.front) R.string.camera_front else R.string.camera_back)
        )
        binding.modeLabel.visibility = if (active) View.INVISIBLE else View.VISIBLE
        // Until the service is connected, show the saved preference rather than the default state.
        renderQuality(if (service != null || active) s.quality else VideoPrefs.quality(this))
        renderAspect(if (service != null || active) s.aspect else VideoPrefs.aspect(this))
    }

    private fun renderAspect(a: VideoAspect) {
        listOf(binding.aspect169 to VideoAspect.RATIO_16_9, binding.aspect43 to VideoAspect.RATIO_4_3)
            .forEach { (v: TextView, value) ->
                val on = value == a
                v.setBackgroundResource(if (on) R.drawable.camera_chip_selected else 0)
                v.setTextColor(if (on) 0xFF0D0D0D.toInt() else 0xFFFFFFFF.toInt())
                v.isSelected = on
            }
    }

    @Suppress("DEPRECATION")
    private fun displayRotation(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display?.rotation ?: 0 else windowManager.defaultDisplay.rotation

    private fun renderQuality(q: VideoQuality) {
        listOf(binding.qualitySd to VideoQuality.SD, binding.qualityHd to VideoQuality.HD, binding.qualityFhd to VideoQuality.FHD)
            .forEach { (v: TextView, value) ->
                val on = value == q
                v.setBackgroundResource(if (on) R.drawable.camera_chip_selected else 0)
                v.setTextColor(if (on) 0xFF0D0D0D.toInt() else 0xFFFFFFFF.toInt())
                v.isSelected = on
            }
    }

    private fun loadThumbnail(path: String?) {
        lifecycleScope.launch {
            val bmp = if (path == null) null else withContext(Dispatchers.IO) {
                VideoStorage.thumbnail(this@CameraActivity, path)?.let { BitmapFactory.decodeFile(it.absolutePath) }
            }
            binding.galleryThumb.setImageBitmap(bmp)
            binding.galleryThumb.visibility = if (bmp != null) View.VISIBLE else View.GONE
            binding.galleryIcon.visibility = if (bmp != null) View.GONE else View.VISIBLE
        }
    }

    // ---------------------------------------------------------------- permissions

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
    private fun hasCamera() = granted(Manifest.permission.CAMERA)
    private fun hasMic() = granted(Manifest.permission.RECORD_AUDIO)

    private fun requestPermissions() {
        val needed = buildList {
            if (!hasCamera()) add(Manifest.permission.CAMERA)
            if (!hasMic()) add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !granted(Manifest.permission.POST_NOTIFICATIONS)) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (needed.isNotEmpty()) permissionLauncher.launch(needed.toTypedArray())
    }

    private fun isPermanentlyDenied() =
        !hasCamera() && prefs.getBoolean(KEY_CAMERA_ASKED, false) &&
            !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)

    private fun updatePermissionUi() {
        val missing = !hasCamera()
        binding.permissionPanel.visibility = if (missing) View.VISIBLE else View.GONE
        binding.btnPermission.setText(if (isPermanentlyDenied()) R.string.open_settings else R.string.allow_camera)
        binding.btnRecord.isEnabled = !missing
        binding.btnRecord.alpha = if (missing) 0.4f else 1f
    }

    /** 1.0.8: camera / video-recording toasts are gated by Hide Video Notifications. */
    private fun toast(res: Int) = NotificationPrivacy.toast(this, NotifCategory.VIDEO, res)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_AUTO_RECORD = "auto_record"
        private const val KEY_CAMERA_ASKED = "camera_asked"

        fun intent(context: Context, autoRecord: Boolean): Intent =
            Intent(context, CameraActivity::class.java).putExtra(EXTRA_AUTO_RECORD, autoRecord)
    }
}
