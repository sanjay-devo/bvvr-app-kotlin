package com.bvvr.icc.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.view.View
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.bvvr.icc.R
import com.bvvr.icc.autorec.AutoRecOptions
import com.bvvr.icc.autorec.AutoRecPrefs
import com.bvvr.icc.autorec.AutoRecord
import com.bvvr.icc.databinding.ViewAutorecBinding
import com.bvvr.icc.schedule.ScheduleKind
import com.google.android.material.materialswitch.MaterialSwitch

/**
 * 1.0.5 "Auto record" section (7 switches + segment length), shared by Audio Settings and Video
 * Settings. Saved per kind; every change re-syncs the armed service from this visible screen.
 */
class AutoRecUi(
    private val activity: AppCompatActivity,
    private val b: ViewAutorecBinding,
    private val kind: ScheduleKind,
    private val requiredPermissions: () -> List<String>,
    private val permissionLauncher: ActivityResultLauncher<Array<String>>,
) {
    private var options: AutoRecOptions = AutoRecPrefs.load(activity, kind)
    private var rendering = false

    private val switches: List<Triple<View, MaterialSwitch, (AutoRecOptions, Boolean) -> AutoRecOptions>> = listOf(
        Triple(b.rowBoot, b.switchBoot) { o, on -> o.copy(bootStart = on) },
        Triple(b.rowWakeLock, b.switchWakeLock) { o, on -> o.copy(wakeLock = on) },
        Triple(b.rowSystemEvents, b.switchSystemEvents) { o, on -> o.copy(systemEvents = on) },
        Triple(b.rowPowerStart, b.switchPowerStart) { o, on -> o.copy(powerStart = on) },
        Triple(b.rowPowerStop, b.switchPowerStop) { o, on -> o.copy(powerStop = on) },
        Triple(b.rowLaunch, b.switchLaunch) { o, on -> o.copy(launchActivity = on) },
        Triple(b.rowContinuous, b.switchContinuous) { o, on -> o.copy(continuous = on) },
    )

    init {
        switches.forEach { (row, sw, apply) ->
            sw.setOnCheckedChangeListener { _, on -> if (!rendering) update(apply(options, on), enabling = on) }
            row.setOnClickListener { sw.toggle() }
        }
        mapOf(b.segment15 to 15, b.segment30 to 30, b.segment60 to 60).forEach { (v, m) ->
            v.setOnClickListener { update(options.copy(segmentMinutes = m)) }
        }
        render()
    }

    fun onResume() {
        options = AutoRecPrefs.load(activity, kind)
        render()
    }

    fun render() {
        rendering = true
        b.switchBoot.isChecked = options.bootStart
        b.switchWakeLock.isChecked = options.wakeLock
        b.switchSystemEvents.isChecked = options.systemEvents
        b.switchPowerStart.isChecked = options.powerStart
        b.switchPowerStop.isChecked = options.powerStop
        b.switchLaunch.isChecked = options.launchActivity
        b.switchContinuous.isChecked = options.continuous
        rendering = false
        b.segmentGroup.visibility = if (options.continuous) View.VISIBLE else View.GONE
        chip(b.segment15, options.segmentMinutes == 15)
        chip(b.segment30, options.segmentMinutes == 30)
        chip(b.segment60, options.segmentMinutes == 60)
    }

    private fun update(new: AutoRecOptions, enabling: Boolean = false) {
        options = new
        AutoRecPrefs.save(activity, kind, new)
        render()
        AutoRecord.sync(activity, kind, fromForeground = true) // e.g. "Start when charging" arms / disarms
        if (enabling) requestPermissions()
    }

    /** An automatic start needs the microphone (and camera for video), and notifications to report it. */
    private fun requestPermissions() {
        val needed = requiredPermissions().toMutableList()
        // 1.0.9: recording never needs notifications; with this kind's notifications hidden, don't ask.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !com.bvvr.icc.notify.NotificationPrivacy.load(activity).armedMinimised(kind == ScheduleKind.VIDEO)
        ) needed += Manifest.permission.POST_NOTIFICATIONS
        val missing = needed.distinct().filter {
            ContextCompat.checkSelfPermission(activity, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
    }

    private fun chip(v: TextView, selected: Boolean) {
        v.setBackgroundResource(if (selected) R.drawable.chip_selected else R.drawable.chip_unselected)
        v.setTextColor(ContextCompat.getColor(activity, if (selected) R.color.bg else R.color.text_primary))
        v.isSelected = selected
    }
}
