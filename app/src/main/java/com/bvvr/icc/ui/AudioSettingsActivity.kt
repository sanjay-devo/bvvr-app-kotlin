package com.bvvr.icc.ui

import android.Manifest
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.bvvr.icc.R
import com.bvvr.icc.databinding.ActivityAudioSettingsBinding
import com.bvvr.icc.schedule.ScheduleKind
import com.bvvr.icc.util.applySystemInsets

/** Audio Auto start / Auto stop schedules with Repeat on days. */
class AudioSettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAudioSettingsBinding
    private lateinit var scheduleUi: ScheduleUi

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        scheduleUi.render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityAudioSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemInsets()
        binding.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }

        scheduleUi = ScheduleUi(
            activity = this,
            b = binding.schedule,
            kind = ScheduleKind.AUDIO,
            startIcon = R.drawable.ic_mic_on,
            stopIcon = R.drawable.ic_mic_off,
            footnote = R.string.schedule_footnote,
            requiredPermissions = { listOf(Manifest.permission.RECORD_AUDIO) },
            permissionLauncher = permissions,
        )
    }

    override fun onResume() {
        super.onResume()
        scheduleUi.onResume() // exact-alarm permission may have changed
    }
}
