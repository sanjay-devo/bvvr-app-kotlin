package com.bvvr.icc.util

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Pure formatting helpers (no Android dependencies, unit tested). */
object Format {

    /** Large live timer: always HH:MM:SS. */
    fun timer(ms: Long): String {
        val total = (ms.coerceAtLeast(0)) / 1000
        return String.format(Locale.US, "%02d:%02d:%02d", total / 3600, (total % 3600) / 60, total % 60)
    }

    /** Compact clock used for playback positions and list subtitles: m:ss or h:mm:ss. */
    fun clock(ms: Long): String {
        val total = (ms.coerceAtLeast(0)) / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }

    /** "45 seconds", "12 minutes 35 seconds", "2 hours 15 minutes 20 seconds". */
    fun readableDuration(ms: Long): String {
        val total = (ms.coerceAtLeast(0)) / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        val parts = mutableListOf<String>()
        if (h > 0) parts += unit(h, "hour")
        if (m > 0) parts += unit(m, "minute")
        if (s > 0 || parts.isEmpty()) parts += unit(s, "second")
        return parts.joinToString(" ")
    }

    private fun unit(value: Long, name: String) = if (value == 1L) "1 $name" else "$value ${name}s"

    /** "13 December 2026" */
    fun date(time: Long): String = SimpleDateFormat("d MMMM yyyy", Locale.ENGLISH).format(Date(time))

    /** "05:16:59 PM" */
    fun time(time: Long): String = SimpleDateFormat("hh:mm:ss a", Locale.ENGLISH).format(Date(time))

    /** "13 December 2026, 05:16:59 PM" */
    fun dateTime(time: Long): String = "${date(time)}, ${time(time)}"

    /** End time; includes the date when the recording ended on a different day than it started. */
    fun endTime(start: Long, end: Long): String = if (sameDay(start, end)) time(end) else dateTime(end)

    fun sameDay(a: Long, b: Long): Boolean {
        val ca = Calendar.getInstance().apply { timeInMillis = a }
        val cb = Calendar.getInstance().apply { timeInMillis = b }
        return ca.get(Calendar.YEAR) == cb.get(Calendar.YEAR) &&
            ca.get(Calendar.DAY_OF_YEAR) == cb.get(Calendar.DAY_OF_YEAR)
    }

    fun fileSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
        return String.format(Locale.US, "%.2f GB", mb / 1024.0)
    }

    /** "1920 × 1080 (FHD)"; "—" when unknown. */
    fun resolution(width: Int, height: Int): String {
        if (width <= 0 || height <= 0) return "—"
        val short = minOf(width, height)
        val label = when {
            short >= 2160 -> "UHD"
            short >= 1080 -> "FHD"
            short >= 720 -> "HD"
            else -> "SD"
        }
        return "$width × $height ($label)"
    }
}
