package com.bvvr.icc.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateFormat
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.bvvr.icc.R
import com.bvvr.icc.databinding.ActivityAudioSettingsBinding
import com.bvvr.icc.schedule.RepeatMode
import com.bvvr.icc.schedule.ScheduleManager
import com.bvvr.icc.schedule.ScheduleMath
import com.bvvr.icc.schedule.ScheduleSettings
import com.bvvr.icc.schedule.ScheduleStore
import com.bvvr.icc.util.applySystemInsets
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Auto start / auto stop schedules with Repeat on days. Saved locally, re-armed on every change. */
class AudioSettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAudioSettingsBinding
    private lateinit var settings: ScheduleSettings
    private lateinit var dayViews: List<TextView>
    private var binding_ = false

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityAudioSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemInsets()
        binding.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }

        settings = ScheduleStore.load(this)
        dayViews = listOf(binding.day0, binding.day1, binding.day2, binding.day3, binding.day4, binding.day5, binding.day6)

        binding.startSwitch.setOnCheckedChangeListener { _, on ->
            if (binding_) return@setOnCheckedChangeListener
            update(settings.copy(startEnabled = on))
            if (on) askPermissionsForAutoStart()
        }
        binding.stopSwitch.setOnCheckedChangeListener { _, on ->
            if (!binding_) update(settings.copy(stopEnabled = on))
        }
        binding.startTime.setOnClickListener { pickTime(true) }
        binding.stopTime.setOnClickListener { pickTime(false) }
        binding.startRow.setOnClickListener { pickTime(true) }
        binding.stopRow.setOnClickListener { pickTime(false) }

        binding.chipAll.setOnClickListener { update(settings.copy(days = ScheduleMath.ALL_DAYS)) }
        binding.chipWeekdays.setOnClickListener { update(settings.copy(days = ScheduleMath.WEEKDAYS)) }
        binding.chipCustom.setOnClickListener {
            Toast.makeText(this, R.string.repeat_custom_hint, Toast.LENGTH_SHORT).show()
        }
        dayViews.forEachIndexed { i, v ->
            v.setOnClickListener {
                val next = ScheduleMath.toggle(settings.days, i)
                if (next and ScheduleMath.ALL_DAYS == 0) {
                    Toast.makeText(this, R.string.schedule_one_day, Toast.LENGTH_SHORT).show()
                } else {
                    update(settings.copy(days = next))
                }
            }
        }
        binding.btnExact.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
            }
        }
        render()
    }

    override fun onResume() {
        super.onResume()
        ScheduleManager.reschedule(this) // exact-alarm permission may have changed
        render()
    }

    private fun update(new: ScheduleSettings) {
        settings = new
        ScheduleStore.save(this, new)
        ScheduleManager.reschedule(this)
        render()
    }

    private fun askPermissionsForAutoStart() {
        val needed = buildList {
            if (!ScheduleManager.hasMic(this@AudioSettingsActivity)) add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this@AudioSettingsActivity, Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
            ) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) permissions.launch(needed.toTypedArray())
    }

    private fun pickTime(start: Boolean) {
        val minutes = if (start) settings.startMinutes else settings.stopMinutes
        val picker = MaterialTimePicker.Builder()
            .setTimeFormat(if (DateFormat.is24HourFormat(this)) TimeFormat.CLOCK_24H else TimeFormat.CLOCK_12H)
            .setHour(minutes / 60)
            .setMinute(minutes % 60)
            .setTitleText(if (start) R.string.auto_start else R.string.auto_stop)
            .build()
        picker.addOnPositiveButtonClickListener {
            val m = picker.hour * 60 + picker.minute
            // Picking a time turns that schedule on (the user can switch it off again).
            update(if (start) settings.copy(startMinutes = m, startEnabled = true) else settings.copy(stopMinutes = m, stopEnabled = true))
            if (start) askPermissionsForAutoStart()
        }
        picker.show(supportFragmentManager, "time")
    }

    // ---------------------------------------------------------------- rendering

    private fun render() {
        binding_ = true
        binding.startSwitch.isChecked = settings.startEnabled
        binding.stopSwitch.isChecked = settings.stopEnabled
        binding_ = false
        binding.startTime.text = formatTime(settings.startMinutes)
        binding.stopTime.text = formatTime(settings.stopMinutes)
        binding.startNext.text = nextLabel(settings.startEnabled, settings.startMinutes)
        binding.stopNext.text = nextLabel(settings.stopEnabled, settings.stopMinutes)
        binding.startTime.alpha = if (settings.startEnabled) 1f else 0.4f
        binding.stopTime.alpha = if (settings.stopEnabled) 1f else 0.4f

        val mode = ScheduleMath.mode(settings.days)
        chip(binding.chipAll, mode == RepeatMode.ALL)
        chip(binding.chipWeekdays, mode == RepeatMode.WEEKDAYS)
        chip(binding.chipCustom, mode == RepeatMode.CUSTOM)
        binding.repeatSummary.text = summary(settings.days)
        dayViews.forEachIndexed { i, v ->
            val on = ScheduleMath.isSelected(settings.days, i)
            v.setBackgroundResource(if (on) R.drawable.day_selected else R.drawable.day_unselected)
            v.setTextColor(ContextCompat.getColor(this, if (on) R.color.bg else R.color.text_primary))
            v.isSelected = on
            v.contentDescription = dayName(i) + if (on) ", selected" else ""
        }

        val anyOn = settings.startEnabled || settings.stopEnabled
        binding.exactCard.visibility =
            if (anyOn && !ScheduleManager.canExact(this)) android.view.View.VISIBLE else android.view.View.GONE
    }

    private fun chip(v: TextView, selected: Boolean) {
        v.setBackgroundResource(if (selected) R.drawable.chip_selected else R.drawable.chip_unselected)
        v.setTextColor(ContextCompat.getColor(this, if (selected) R.color.bg else R.color.text_primary))
        v.isSelected = selected
    }

    private fun formatTime(minutes: Int): String {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, minutes / 60)
            set(Calendar.MINUTE, minutes % 60)
        }
        return if (DateFormat.is24HourFormat(this)) SimpleDateFormat("HH:mm", Locale.US).format(cal.time)
        else SimpleDateFormat("h:mm a", Locale.US).format(cal.time).lowercase(Locale.US)
    }

    private fun nextLabel(enabled: Boolean, minutes: Int): String {
        if (!enabled) return getString(R.string.schedule_off)
        val now = System.currentTimeMillis()
        val at = ScheduleMath.next(now, minutes, settings.days) ?: return getString(R.string.schedule_off)
        val time = formatTime(minutes)
        val today = Calendar.getInstance()
        val target = Calendar.getInstance().apply { timeInMillis = at }
        val dayDiff = daysBetween(today, target)
        val whenText = when (dayDiff) {
            0 -> getString(R.string.schedule_today, time)
            1 -> getString(R.string.schedule_tomorrow, time)
            else -> SimpleDateFormat("EEE", Locale.getDefault()).format(Date(at)) + ", " + time
        }
        return getString(R.string.schedule_next, whenText)
    }

    private fun daysBetween(a: Calendar, b: Calendar): Int {
        val x = a.clone() as Calendar
        var n = 0
        while (n < 8 && (x.get(Calendar.YEAR) != b.get(Calendar.YEAR) || x.get(Calendar.DAY_OF_YEAR) != b.get(Calendar.DAY_OF_YEAR))) {
            x.add(Calendar.DAY_OF_YEAR, 1)
            n++
        }
        return n
    }

    private fun summary(days: Int): String = when (ScheduleMath.mode(days)) {
        RepeatMode.ALL -> getString(R.string.repeat_every_day)
        RepeatMode.WEEKDAYS -> getString(R.string.repeat_weekdays)
        RepeatMode.CUSTOM -> (0..6).filter { ScheduleMath.isSelected(days, it) }.joinToString(", ") { shortDay(it) }
    }

    private fun shortDay(i: Int) = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")[i]
    private fun dayName(i: Int) = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")[i]
}
