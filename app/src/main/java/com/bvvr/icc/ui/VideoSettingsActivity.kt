package com.bvvr.icc.ui

import android.Manifest
import android.os.Bundle
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.bvvr.icc.R
import com.bvvr.icc.databinding.ActivityVideoSettingsBinding
import com.bvvr.icc.schedule.ScheduleKind
import com.bvvr.icc.util.applySystemInsets
import com.bvvr.icc.video.VideoPrefs
import com.bvvr.icc.video.VideoQuality
import com.bvvr.icc.video.VideoRecorderController

/** Video settings: Auto start / Auto stop with days (same engine as audio), quality, default camera. */
class VideoSettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityVideoSettingsBinding
    private lateinit var scheduleUi: ScheduleUi

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        scheduleUi.render()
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

        mapOf(binding.qualitySd to VideoQuality.SD, binding.qualityHd to VideoQuality.HD, binding.qualityFhd to VideoQuality.FHD)
            .forEach { (v, q) ->
                v.setOnClickListener {
                    if (VideoRecorderController.state.value.isActive) {
                        android.widget.Toast.makeText(this, R.string.quality_while_recording, android.widget.Toast.LENGTH_SHORT).show()
                    } else {
                        VideoPrefs.setQuality(this, q)
                        renderRecording()
                    }
                }
            }
        binding.cameraBack.setOnClickListener { VideoPrefs.setFront(this, false); renderRecording() }
        binding.cameraFront.setOnClickListener { VideoPrefs.setFront(this, true); renderRecording() }
        renderRecording()
    }

    override fun onResume() {
        super.onResume()
        scheduleUi.onResume()
        renderRecording()
    }

    private fun renderRecording() {
        val q = VideoPrefs.quality(this)
        chip(binding.qualitySd, q == VideoQuality.SD)
        chip(binding.qualityHd, q == VideoQuality.HD)
        chip(binding.qualityFhd, q == VideoQuality.FHD)
        val front = VideoPrefs.front(this)
        chip(binding.cameraBack, !front)
        chip(binding.cameraFront, front)
    }

    private fun chip(v: TextView, selected: Boolean) {
        v.setBackgroundResource(if (selected) R.drawable.chip_selected else R.drawable.chip_unselected)
        v.setTextColor(ContextCompat.getColor(this, if (selected) R.color.bg else R.color.text_primary))
        v.isSelected = selected
    }
}
