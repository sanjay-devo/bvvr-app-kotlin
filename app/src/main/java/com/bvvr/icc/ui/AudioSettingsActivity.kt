package com.bvvr.icc.ui

import android.Manifest
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.bvvr.icc.R
import com.bvvr.icc.autorec.AutoRecord
import com.bvvr.icc.databinding.ActivityAudioSettingsBinding
import com.bvvr.icc.schedule.ScheduleKind
import com.bvvr.icc.util.applySystemInsets

/** Audio Auto start / Auto stop schedules with Repeat on days. */
class AudioSettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAudioSettingsBinding
    private lateinit var scheduleUi: ScheduleUi
    private lateinit var autoRecUi: AutoRecUi

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        scheduleUi.render()
        AutoRecord.sync(this, ScheduleKind.AUDIO, fromForeground = true) // arm now that access may be granted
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
        autoRecUi = AutoRecUi(
            activity = this,
            b = binding.autorec,
            kind = ScheduleKind.AUDIO,
            requiredPermissions = { listOf(Manifest.permission.RECORD_AUDIO) },
            permissionLauncher = permissions,
        )
    }

    override fun onResume() {
        super.onResume()
        scheduleUi.onResume()
        autoRecUi.onResume() // exact-alarm permission may have changed
    }
}
