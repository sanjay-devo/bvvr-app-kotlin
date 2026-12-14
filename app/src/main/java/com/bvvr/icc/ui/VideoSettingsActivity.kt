package com.bvvr.icc.ui

import com.bvvr.icc.notify.NotifCategory
import com.bvvr.icc.notify.NotificationPrivacy
import android.Manifest
import android.os.Bundle
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.bvvr.icc.R
import com.bvvr.icc.autorec.AutoRecord
import com.bvvr.icc.databinding.ActivityVideoSettingsBinding
import com.bvvr.icc.schedule.ScheduleKind
import com.bvvr.icc.util.applySystemInsets
import com.bvvr.icc.video.VideoAspect
import com.bvvr.icc.video.VideoOrientation
import com.bvvr.icc.video.VideoPrefs
import com.bvvr.icc.video.VideoQuality
import com.bvvr.icc.video.VideoRecorderController

/**
 * Video settings: Auto start / Auto stop with days (same engine as audio), default quality, camera,
 * aspect ratio, orientation and torch (1.0.5). Saved locally; applied when the camera opens and to
 * recordings started from the widget or a schedule notification.
 */
class VideoSettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityVideoSettingsBinding
    private lateinit var scheduleUi: ScheduleUi
    private lateinit var autoRecUi: AutoRecUi

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        scheduleUi.render()
        AutoRecord.sync(this, ScheduleKind.VIDEO, fromForeground = true) // arm now that access may be granted
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityVideoSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemInsets()
        binding.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }

        scheduleUi = ScheduleUi(
            activity = this,
            b = binding.schedule,
            kind = ScheduleKind.VIDEO,
            startIcon = R.drawable.ic_videocam,
            stopIcon = R.drawable.ic_videocam_off,
            footnote = R.string.video_schedule_footnote,
            requiredPermissions = { listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO) },
            permissionLauncher = permissions,
        )
        autoRecUi = AutoRecUi(
            activity = this,
            b = binding.autorec,
            kind = ScheduleKind.VIDEO,
            requiredPermissions = { listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO) },
            permissionLauncher = permissions,
        )

        mapOf(binding.qualitySd to VideoQuality.SD, binding.qualityHd to VideoQuality.HD, binding.qualityFhd to VideoQuality.FHD)
            .forEach { (v, q) ->
                v.setOnClickListener {
                    if (VideoRecorderController.state.value.isActive) {
                        NotificationPrivacy.toast(this, NotifCategory.VIDEO, R.string.quality_while_recording)
                    } else {
                        VideoPrefs.setQuality(this, q)
                        renderRecording()
                    }
                }
            }
        mapOf(binding.aspect169 to VideoAspect.RATIO_16_9, binding.aspect43 to VideoAspect.RATIO_4_3)
            .forEach { (v, a) ->
                v.setOnClickListener {
                    if (VideoRecorderController.state.value.isActive) {
                        NotificationPrivacy.toast(this, NotifCategory.VIDEO, R.string.aspect_while_recording)
                    } else {
                        VideoPrefs.setAspect(this, a)
                        renderRecording()
                    }
                }
            }
        mapOf(
            binding.orientationAuto to VideoOrientation.AUTO,
            binding.orientationPortrait to VideoOrientation.PORTRAIT,
            binding.orientationLandscape to VideoOrientation.LANDSCAPE,
        ).forEach { (v, o) -> v.setOnClickListener { VideoPrefs.setOrientation(this, o); renderRecording() } }
        binding.torchOff.setOnClickListener { VideoPrefs.setTorch(this, false); renderRecording() }
        binding.torchOn.setOnClickListener { VideoPrefs.setTorch(this, true); renderRecording() }
        binding.cameraBack.setOnClickListener { VideoPrefs.setFront(this, false); renderRecording() }
        binding.cameraFront.setOnClickListener { VideoPrefs.setFront(this, true); renderRecording() }
        renderRecording()
    }

    override fun onResume() {
        super.onResume()
        scheduleUi.onResume()
        autoRecUi.onResume()
        renderRecording()
    }

    private fun renderRecording() {
        val s = VideoPrefs.read(this)
        chip(binding.qualitySd, s.quality == VideoQuality.SD)
        chip(binding.qualityHd, s.quality == VideoQuality.HD)
        chip(binding.qualityFhd, s.quality == VideoQuality.FHD)
        chip(binding.cameraBack, !s.front)
        chip(binding.cameraFront, s.front)
        chip(binding.aspect169, s.aspect == VideoAspect.RATIO_16_9)
        chip(binding.aspect43, s.aspect == VideoAspect.RATIO_4_3)
        chip(binding.orientationAuto, s.orientation == VideoOrientation.AUTO)
        chip(binding.orientationPortrait, s.orientation == VideoOrientation.PORTRAIT)
        chip(binding.orientationLandscape, s.orientation == VideoOrientation.LANDSCAPE)
        chip(binding.torchOff, !s.torch)
        chip(binding.torchOn, s.torch)
    }

    private fun chip(v: TextView, selected: Boolean) {
        v.setBackgroundResource(if (selected) R.drawable.chip_selected else R.drawable.chip_unselected)
        v.setTextColor(ContextCompat.getColor(this, if (selected) R.color.bg else R.color.text_primary))
        v.isSelected = selected
    }
}
