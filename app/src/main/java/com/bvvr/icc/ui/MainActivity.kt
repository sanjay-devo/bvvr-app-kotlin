package com.bvvr.icc.ui

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.bvvr.icc.R
import com.bvvr.icc.data.RecordingEntity
import com.bvvr.icc.databinding.ActivityMainBinding
import com.bvvr.icc.databinding.ItemRecentBinding
import com.bvvr.icc.recorder.RecStatus
import com.bvvr.icc.recorder.RecorderController
import com.bvvr.icc.recorder.RecorderState
import com.bvvr.icc.util.FileNames
import com.bvvr.icc.util.Format
import com.bvvr.icc.util.applySystemInsets
import com.bvvr.icc.widget.BvvrWidget
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: RecordingsViewModel by viewModels { RecordingsViewModel.Factory }
    private val prefs by lazy { getSharedPreferences("bvvr_prefs", MODE_PRIVATE) }
    private var dotAnimator: ObjectAnimator? = null

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        prefs.edit { putBoolean(KEY_MIC_ASKED, true) }
        updatePermissionUi()
    }

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        prefs.edit { putBoolean(KEY_NOTIF_ASKED, true) }
        updatePermissionUi()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemInsets()

        binding.btnStart.setOnClickListener {
            if (hasMic()) RecorderController.start(this) else updatePermissionUi()
        }
        binding.btnPauseResume.setOnClickListener {
            when (RecorderController.state.value.status) {
                RecStatus.RECORDING -> RecorderController.pause(this)
                RecStatus.PAUSED -> RecorderController.resume(this)
                RecStatus.IDLE -> Unit
            }
        }
        binding.btnStop.setOnClickListener { RecorderController.stop(this) }
        binding.btnViewAll.setOnClickListener { startActivity(Intent(this, RecordingsActivity::class.java)) }

        binding.btnMic.setOnClickListener {
            if (isPermanentlyDenied(Manifest.permission.RECORD_AUDIO, KEY_MIC_ASKED)) openAppSettings()
            else micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
        binding.btnNotif.setOnClickListener {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return@setOnClickListener
            if (isPermanentlyDenied(Manifest.permission.POST_NOTIFICATIONS, KEY_NOTIF_ASKED)) openAppSettings()
            else notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { RecorderController.state.collect { render(it) } }
                launch { viewModel.recent.collect { renderRecent(it) } }
                launch {
                    while (true) {
                        binding.timer.text = Format.timer(RecorderController.state.value.elapsedMs())
                        delay(250)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Re-check every time the app returns to the foreground (e.g. back from Settings).
        updatePermissionUi()
        BvvrWidget.updateAll(this) // reflect permission changes on the widget
    }

    // ---------------------------------------------------------------- permissions

    private fun hasMic() = isGranted(Manifest.permission.RECORD_AUDIO)

    private fun needsNotificationPermission() =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !isGranted(Manifest.permission.POST_NOTIFICATIONS)

    private fun isGranted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun isPermanentlyDenied(permission: String, askedKey: String) =
        !isGranted(permission) && prefs.getBoolean(askedKey, false) && !shouldShowRequestPermissionRationale(permission)

    private fun updatePermissionUi() {
        val micMissing = !hasMic()
        val notifMissing = needsNotificationPermission()
        binding.cardMic.visibility = if (micMissing) View.VISIBLE else View.GONE
        binding.cardNotif.visibility = if (notifMissing) View.VISIBLE else View.GONE
        binding.permissionSection.visibility = if (micMissing || notifMissing) View.VISIBLE else View.GONE

        binding.btnMic.setText(
            if (isPermanentlyDenied(Manifest.permission.RECORD_AUDIO, KEY_MIC_ASKED)) R.string.open_settings
            else R.string.perm_mic_allow
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            binding.btnNotif.setText(
                if (isPermanentlyDenied(Manifest.permission.POST_NOTIFICATIONS, KEY_NOTIF_ASKED)) R.string.open_settings
                else R.string.perm_notif_allow
            )
        }
        binding.btnStart.isEnabled = !micMissing
    }

    private fun openAppSettings() {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    // ---------------------------------------------------------------- rendering

    private fun render(state: RecorderState) {
        val active = state.isActive
        binding.btnStart.visibility = if (active) View.GONE else View.VISIBLE
        binding.controlsRow.visibility = if (active) View.VISIBLE else View.GONE
        binding.timer.text = Format.timer(state.elapsedMs())

        val statusRes = when (state.status) {
            RecStatus.IDLE -> R.string.status_ready
            RecStatus.RECORDING -> R.string.status_recording
            RecStatus.PAUSED -> if (state.interrupted) R.string.status_paused_interrupted else R.string.status_paused
        }
        binding.statusText.setText(statusRes)

        val dotColor = ContextCompat.getColor(
            this, if (state.status == RecStatus.RECORDING) R.color.semantic_recording else R.color.text_secondary
        )
        binding.statusDot.backgroundTintList = ColorStateList.valueOf(dotColor)
        if (state.status == RecStatus.RECORDING) startPulse() else stopPulse()

        if (state.status == RecStatus.PAUSED) {
            binding.btnPauseResume.setText(R.string.resume)
            binding.btnPauseResume.setIconResource(R.drawable.ic_mic)
        } else {
            binding.btnPauseResume.setText(R.string.pause)
            binding.btnPauseResume.setIconResource(R.drawable.ic_pause)
        }
    }

    private fun startPulse() {
        if (dotAnimator?.isRunning == true) return
        dotAnimator = ObjectAnimator.ofFloat(binding.statusDot, View.ALPHA, 1f, 0.25f).apply {
            duration = 700
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            start()
        }
    }

    private fun stopPulse() {
        dotAnimator?.cancel()
        dotAnimator = null
        binding.statusDot.alpha = 1f
    }

    private fun renderRecent(items: List<RecordingEntity>?) {
        if (items == null) return
        binding.recentList.removeAllViews()
        binding.recentCard.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        binding.recentEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        binding.btnViewAll.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        items.forEachIndexed { index, rec ->
            if (index > 0) {
                val divider = View(this).apply {
                    setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.border))
                }
                binding.recentList.addView(divider, android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 1
                ))
            }
            val row = ItemRecentBinding.inflate(layoutInflater, binding.recentList, false)
            row.name.text = FileNames.displayName(rec.fileName)
            row.subtitle.text = "${Format.date(rec.startTime)} · ${Format.clock(rec.durationMs)}"
            row.root.setOnClickListener { DetailsActivity.open(this, rec.id) }
            binding.recentList.addView(row.root)
        }
    }

    override fun onDestroy() {
        stopPulse()
        super.onDestroy()
    }

    companion object {
        private const val KEY_MIC_ASKED = "mic_asked"
        private const val KEY_NOTIF_ASKED = "notif_asked"
    }
}
