package com.bvvr.icc.ui

import com.bvvr.icc.notify.NotifCategory
import com.bvvr.icc.notify.NotificationPrivacy
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.bvvr.icc.R
import com.bvvr.icc.autorec.AutoRecord
import com.bvvr.icc.databinding.ViewScheduleBinding
import com.bvvr.icc.schedule.RepeatMode
import com.bvvr.icc.schedule.ScheduleKind
import com.bvvr.icc.schedule.ScheduleManager
import com.bvvr.icc.schedule.ScheduleMath
import com.bvvr.icc.schedule.ScheduleSettings
import com.bvvr.icc.schedule.ScheduleStore
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Auto start / Auto stop + Repeat on days, shared by Audio Settings and Video Settings.
 * Saved locally and re-armed on every change.
 */
class ScheduleUi(
    private val activity: AppCompatActivity,
    private val b: ViewScheduleBinding,
    private val kind: ScheduleKind,
    @DrawableRes startIcon: Int,
    @DrawableRes stopIcon: Int,
    @StringRes footnote: Int,
    /** Runtime permissions this schedule needs (requested only once a schedule is enabled). */
    private val requiredPermissions: () -> List<String>,
    private val permissionLauncher: ActivityResultLauncher<Array<String>>,
) {
    private var settings: ScheduleSettings = ScheduleStore.load(activity, kind)
    private val dayViews: List<TextView> = listOf(b.day0, b.day1, b.day2, b.day3, b.day4, b.day5, b.day6)
    private var rendering = false
    private var exactPrompted = false

    init {
        b.startIcon.setImageResource(startIcon)
        b.stopIcon.setImageResource(stopIcon)
        b.footnote.setText(footnote)

        b.startSwitch.setOnCheckedChangeListener { _, on ->
            if (!rendering) update(settings.copy(startEnabled = on), enabling = on)
        }
        b.stopSwitch.setOnCheckedChangeListener { _, on ->
            if (!rendering) update(settings.copy(stopEnabled = on), enabling = on)
        }
        b.startTime.setOnClickListener { pickTime(true) }
        b.stopTime.setOnClickListener { pickTime(false) }
        b.startRow.setOnClickListener { pickTime(true) }
        b.stopRow.setOnClickListener { pickTime(false) }
        b.chipAll.setOnClickListener { update(settings.copy(days = ScheduleMath.ALL_DAYS)) }
        b.chipWeekdays.setOnClickListener { update(settings.copy(days = ScheduleMath.WEEKDAYS)) }
        b.chipCustom.setOnClickListener {
            NotificationPrivacy.toast(activity, NotifCategory.OTHER, R.string.repeat_custom_hint) // scheduler toast: Hide Other
        }
        dayViews.forEachIndexed { i, v ->
            v.setOnClickListener {
                val next = ScheduleMath.toggle(settings.days, i)
                if (next and ScheduleMath.ALL_DAYS == 0) {
                    NotificationPrivacy.toast(activity, NotifCategory.OTHER, R.string.schedule_one_day)
                } else {
                    update(settings.copy(days = next))
                }
            }
        }
        b.btnExact.setOnClickListener { openExactAlarmSettings() }
        render()
    }

    /** Call from onResume: permissions may have changed in Settings. */
    fun onResume() {
        settings = ScheduleStore.load(activity, kind)
        ScheduleManager.reschedule(activity, kind)
        AutoRecord.sync(activity, kind, fromForeground = true) // 1.0.5: (re)arm from this visible screen
        render()
    }

    fun render() {
        rendering = true
        b.startSwitch.isChecked = settings.startEnabled
        b.stopSwitch.isChecked = settings.stopEnabled
        rendering = false
        b.startTime.text = formatTime(settings.startMinutes)
        b.stopTime.text = formatTime(settings.stopMinutes)
        b.startNext.text = nextLabel(settings.startEnabled, settings.startMinutes)
        b.stopNext.text = nextLabel(settings.stopEnabled, settings.stopMinutes)
        b.startTime.alpha = if (settings.startEnabled) 1f else 0.4f
        b.stopTime.alpha = if (settings.stopEnabled) 1f else 0.4f

        val mode = ScheduleMath.mode(settings.days)
        chip(b.chipAll, mode == RepeatMode.ALL)
        chip(b.chipWeekdays, mode == RepeatMode.WEEKDAYS)
        chip(b.chipCustom, mode == RepeatMode.CUSTOM)
        b.repeatSummary.text = summary(settings.days)
        dayViews.forEachIndexed { i, v ->
            val on = ScheduleMath.isSelected(settings.days, i)
            v.setBackgroundResource(if (on) R.drawable.day_selected else R.drawable.day_unselected)
            v.setTextColor(ContextCompat.getColor(activity, if (on) R.color.bg else R.color.text_primary))
            v.isSelected = on
            v.contentDescription = dayName(i) + if (on) ", selected" else ""
        }
        b.exactCard.visibility = if (settings.anyEnabled && !ScheduleManager.canExact(activity)) View.VISIBLE else View.GONE
    }

    private fun update(new: ScheduleSettings, enabling: Boolean = false) {
        settings = new
        ScheduleStore.save(activity, new, kind)
        ScheduleManager.reschedule(activity, kind)
        AutoRecord.sync(activity, kind, fromForeground = true) // 1.0.5: Auto start arms / disarms auto record
        render()
        if (enabling) onScheduleEnabled()
    }

    /** Permissions are requested only once a schedule is switched on. */
    private fun onScheduleEnabled() {
        // Microphone/camera are needed only for Auto start; notifications for the start prompt.
        val base = if (settings.startEnabled) requiredPermissions() else emptyList()
        val needed = base.filter {
            ContextCompat.checkSelfPermission(activity, it) != PackageManager.PERMISSION_GRANTED
        }.toMutableList()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            && settings.startEnabled &&
            // 1.0.9: recording never needs notifications; with this kind's notifications hidden, don't ask.
            !NotificationPrivacy.load(activity).armedMinimised(kind == ScheduleKind.VIDEO)
        ) needed += Manifest.permission.POST_NOTIFICATIONS
        if (needed.isNotEmpty()) permissionLauncher.launch(needed.distinct().toTypedArray())

        if (!ScheduleManager.canExact(activity) && !exactPrompted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            exactPrompted = true
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.exact_alarm_title)
                .setMessage(R.string.exact_alarm_body)
                .setNegativeButton(R.string.not_now, null)
                .setPositiveButton(R.string.open_settings) { _, _ -> openExactAlarmSettings() }
                .show()
        }
    }

    private fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        try {
            activity.startActivity(
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${activity.packageName}"))
            )
        } catch (_: Exception) {
            activity.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null))
            )
        }
    }

    private fun pickTime(start: Boolean) {
        val minutes = if (start) settings.startMinutes else settings.stopMinutes
        val picker = MaterialTimePicker.Builder()
            .setTimeFormat(if (DateFormat.is24HourFormat(activity)) TimeFormat.CLOCK_24H else TimeFormat.CLOCK_12H)
            .setHour(minutes / 60)
            .setMinute(minutes % 60)
            .setTitleText(if (start) R.string.auto_start else R.string.auto_stop)
            .build()
        picker.addOnPositiveButtonClickListener {
            val m = picker.hour * 60 + picker.minute
            // Picking a time turns that schedule on (the user can switch it off again).
            update(
                if (start) settings.copy(startMinutes = m, startEnabled = true) else settings.copy(stopMinutes = m, stopEnabled = true),
                enabling = true,
            )
        }
        picker.show(activity.supportFragmentManager, "time_${kind.name}")
    }

    private fun chip(v: TextView, selected: Boolean) {
        v.setBackgroundResource(if (selected) R.drawable.chip_selected else R.drawable.chip_unselected)
        v.setTextColor(ContextCompat.getColor(activity, if (selected) R.color.bg else R.color.text_primary))
        v.isSelected = selected
    }

    private fun formatTime(minutes: Int): String {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, minutes / 60)
            set(Calendar.MINUTE, minutes % 60)
        }
        return if (DateFormat.is24HourFormat(activity)) SimpleDateFormat("HH:mm", Locale.US).format(cal.time)
        else SimpleDateFormat("h:mm a", Locale.US).format(cal.time).lowercase(Locale.US)
    }

    private fun nextLabel(enabled: Boolean, minutes: Int): String {
        if (!enabled) return activity.getString(R.string.schedule_off)
        val at = ScheduleMath.next(System.currentTimeMillis(), minutes, settings.days)
            ?: return activity.getString(R.string.schedule_off)
        val time = formatTime(minutes)
        val whenText = when (daysBetween(Calendar.getInstance(), Calendar.getInstance().apply { timeInMillis = at })) {
            0 -> activity.getString(R.string.schedule_today, time)
            1 -> activity.getString(R.string.schedule_tomorrow, time)
            else -> SimpleDateFormat("EEE", Locale.getDefault()).format(Date(at)) + ", " + time
        }
        return activity.getString(R.string.schedule_next, whenText)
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
        RepeatMode.ALL -> activity.getString(R.string.repeat_every_day)
        RepeatMode.WEEKDAYS -> activity.getString(R.string.repeat_weekdays)
        RepeatMode.CUSTOM -> (0..6).filter { ScheduleMath.isSelected(days, it) }.joinToString(", ") { shortDay(it) }
    }

    private fun shortDay(i: Int) = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")[i]
    private fun dayName(i: Int) = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")[i]
}
