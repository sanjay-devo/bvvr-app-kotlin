package com.bvvr.icc

import com.bvvr.icc.autorec.AutoRecOptions
import com.bvvr.icc.autorec.AutoRecPolicy
import com.bvvr.icc.autorec.AutoRecPolicy.StartPath
import com.bvvr.icc.autorec.AutoRecPrefs
import com.bvvr.icc.autorec.SegmentPolicy
import com.bvvr.icc.schedule.ScheduleKind
import com.bvvr.icc.schedule.ScheduleMath
import com.bvvr.icc.schedule.ScheduleSettings
import com.bvvr.icc.video.SettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/** 1.0.5: Auto record options, armed-service policy, continuous segments and schedule windows. */
class AutoRecTest {

    private class MapStore : SettingsStore {
        val map = mutableMapOf<String, Any>()
        override fun getString(key: String) = map[key] as? String
        override fun getBoolean(key: String, default: Boolean) = map[key] as? Boolean ?: default
        override fun putString(key: String, value: String) { map[key] = value }
        override fun putBoolean(key: String, value: Boolean) { map[key] = value }
    }

    // ---------------------------------------------------------------- AutoRecPrefs

    @Test fun prefsDefaultsAllOff() {
        val o = AutoRecPrefs.read(MapStore())
        assertEquals(AutoRecOptions(), o)
        assertFalse(o.bootStart || o.wakeLock || o.systemEvents || o.powerStart || o.powerStop || o.launchActivity || o.continuous)
        assertEquals(30, o.segmentMinutes)
    }

    @Test fun prefsRoundTripAndKeys() {
        val store = MapStore()
        val o = AutoRecOptions(true, true, true, true, true, true, true, 60)
        AutoRecPrefs.write(store, o)
        assertEquals(o, AutoRecPrefs.read(store))
        listOf(
            "autoRecBootStart", "autoRecServiceWakeLock", "autoRecStartOnSystemEvents", "autoRecPowerStart",
            "autoRecPowerStop", "launchActivityOnAutoRecStart", "continuousRecording",
        ).forEach { assertEquals(it, true, store.map[it]) }
        val off = AutoRecOptions(segmentMinutes = 15)
        AutoRecPrefs.write(store, off)
        assertEquals(off, AutoRecPrefs.read(store))
    }

    @Test fun prefsInvalidSegmentFallsBack() {
        val store = MapStore()
        store.putString(AutoRecPrefs.KEY_SEGMENT, "45")
        assertEquals(30, AutoRecPrefs.read(store).segmentMinutes)
        store.putString(AutoRecPrefs.KEY_SEGMENT, "abc")
        assertEquals(30, AutoRecPrefs.read(store).segmentMinutes)
    }

    @Test fun prefsSeparateFilesPerKind() {
        assertNotEquals(AutoRecPrefs.prefsName(ScheduleKind.AUDIO), AutoRecPrefs.prefsName(ScheduleKind.VIDEO))
    }

    // ---------------------------------------------------------------- AutoRecPolicy

    @Test fun armOnlyForAutoStartOrPowerStart() {
        assertFalse(AutoRecPolicy.shouldArm(ScheduleSettings(), AutoRecOptions()))
        assertFalse(AutoRecPolicy.shouldArm(ScheduleSettings(stopEnabled = true), AutoRecOptions(bootStart = true, continuous = true)))
        assertTrue(AutoRecPolicy.shouldArm(ScheduleSettings(startEnabled = true), AutoRecOptions()))
        assertTrue(AutoRecPolicy.shouldArm(ScheduleSettings(), AutoRecOptions(powerStart = true)))
    }

    @Test fun startPathArmedServiceWinsEverywhere() {
        for (sdk in listOf(26, 29, 30, 34, 35, 36)) for (video in listOf(false, true)) {
            assertEquals(StartPath.ARMED_SERVICE, AutoRecPolicy.startPath(sdk, video, armedRunning = true, appVisible = false))
        }
    }

    @Test fun startPathWithoutArmedService() {
        assertEquals(StartPath.DIRECT, AutoRecPolicy.startPath(34, true, armedRunning = false, appVisible = true))
        assertEquals(StartPath.DIRECT, AutoRecPolicy.startPath(29, false, armedRunning = false, appVisible = false))
        assertEquals(StartPath.DIRECT, AutoRecPolicy.startPath(29, true, armedRunning = false, appVisible = false))
        assertEquals(StartPath.NOTIFY, AutoRecPolicy.startPath(30, false, armedRunning = false, appVisible = false))
        assertEquals(StartPath.NOTIFY, AutoRecPolicy.startPath(35, true, armedRunning = false, appVisible = false))
    }

    @Test fun backgroundArmingOnlyBeforeAndroid11() {
        assertTrue(AutoRecPolicy.canArmFromBackground(29))
        assertFalse(AutoRecPolicy.canArmFromBackground(30))
        assertFalse(AutoRecPolicy.canArmFromBackground(34))
    }

    // ---------------------------------------------------------------- SegmentPolicy

    @Test fun segmentChoices() {
        assertEquals(listOf(15, 30, 60), SegmentPolicy.CHOICES)
        assertEquals(15, SegmentPolicy.normalize(15))
        assertEquals(30, SegmentPolicy.normalize(null))
        assertEquals(30, SegmentPolicy.normalize(0))
        assertEquals(60 * 60_000L, SegmentPolicy.segmentMs(60))
    }

    @Test fun segmentRotation() {
        assertFalse(SegmentPolicy.shouldRotate(false, 99 * 60_000L, 15))
        assertFalse(SegmentPolicy.shouldRotate(true, 14 * 60_000L, 15))
        assertTrue(SegmentPolicy.shouldRotate(true, 15 * 60_000L, 15))
        assertEquals(60_000L, SegmentPolicy.msUntilRotation(29 * 60_000L, 30))
        assertEquals(0L, SegmentPolicy.msUntilRotation(31 * 60_000L, 30))
    }

    @Test fun storageGuard() {
        assertTrue(SegmentPolicy.canStartNext(100, 100))
        assertFalse(SegmentPolicy.canStartNext(99, 100))
    }

    @Test fun restartLimiterSlidingWindow() {
        val l = SegmentPolicy.RestartLimiter(max = 3, windowMs = 1000)
        assertTrue(l.tryAcquire(0))
        assertTrue(l.tryAcquire(10))
        assertTrue(l.tryAcquire(20))
        assertFalse(l.tryAcquire(30))
        assertTrue(l.tryAcquire(1000)) // first one left the window
        assertFalse(l.tryAcquire(1001))
        l.reset()
        assertTrue(l.tryAcquire(1002))
    }

    // ---------------------------------------------------------------- ScheduleMath.previous / isInWindow

    private val tz = TimeZone.getTimeZone("Asia/Kolkata")
    private fun cal() = Calendar.getInstance(tz)
    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int): Long = cal().apply { clear(); set(y, m - 1, d, h, min, 0) }.timeInMillis

    @Test fun previousSameDayAndYesterday() {
        // Monday 14 Dec 2026
        assertEquals(at(2026, 12, 14, 10, 0), ScheduleMath.previous(at(2026, 12, 14, 11, 0), 600, ScheduleMath.ALL_DAYS, cal()))
        assertEquals(at(2026, 12, 14, 10, 0), ScheduleMath.previous(at(2026, 12, 14, 10, 0), 600, ScheduleMath.ALL_DAYS, cal()))
        assertEquals(at(2026, 12, 13, 10, 0), ScheduleMath.previous(at(2026, 12, 14, 9, 0), 600, ScheduleMath.ALL_DAYS, cal()))
        // Weekdays only: Monday 09:00 → previous is Friday 11 Dec
        assertEquals(at(2026, 12, 11, 10, 0), ScheduleMath.previous(at(2026, 12, 14, 9, 0), 600, ScheduleMath.WEEKDAYS, cal()))
        assertEquals(null, ScheduleMath.previous(at(2026, 12, 14, 9, 0), 600, 0, cal()))
    }

    @Test fun inWindowDaytime() {
        val s = ScheduleSettings(startEnabled = true, startMinutes = 9 * 60, stopEnabled = true, stopMinutes = 17 * 60)
        assertTrue(ScheduleMath.isInWindow(at(2026, 12, 14, 12, 0), s, cal()))
        assertFalse(ScheduleMath.isInWindow(at(2026, 12, 14, 8, 0), s, cal()))
        assertFalse(ScheduleMath.isInWindow(at(2026, 12, 14, 18, 0), s, cal()))
        assertFalse(ScheduleMath.isInWindow(at(2026, 12, 14, 17, 0), s, cal()))
    }

    @Test fun inWindowOvernight() {
        val s = ScheduleSettings(startEnabled = true, startMinutes = 22 * 60, stopEnabled = true, stopMinutes = 6 * 60)
        assertTrue(ScheduleMath.isInWindow(at(2026, 12, 14, 23, 0), s, cal()))
        assertTrue(ScheduleMath.isInWindow(at(2026, 12, 15, 3, 0), s, cal()))
        assertFalse(ScheduleMath.isInWindow(at(2026, 12, 15, 7, 0), s, cal()))
    }

    @Test fun notInWindowWithoutBothSwitches() {
        val base = ScheduleSettings(startMinutes = 9 * 60, stopMinutes = 17 * 60)
        val noon = at(2026, 12, 14, 12, 0)
        assertFalse(ScheduleMath.isInWindow(noon, base.copy(startEnabled = true), cal()))
        assertFalse(ScheduleMath.isInWindow(noon, base.copy(stopEnabled = true), cal()))
    }

    @Test fun weekdayWindowNotOnWeekend() {
        val s = ScheduleSettings(true, 9 * 60, true, 17 * 60, ScheduleMath.WEEKDAYS)
        // Sunday 13 Dec 2026 noon: last start was Friday 09:00, its stop Friday 17:00 has passed.
        assertFalse(ScheduleMath.isInWindow(at(2026, 12, 13, 12, 0), s, cal()))
        assertTrue(ScheduleMath.isInWindow(at(2026, 12, 14, 12, 0), s, cal()))
    }
}
