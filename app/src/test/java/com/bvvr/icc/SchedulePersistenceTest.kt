package com.bvvr.icc

import android.content.SharedPreferences
import com.bvvr.icc.schedule.ScheduleMath
import com.bvvr.icc.schedule.ScheduleSettings
import com.bvvr.icc.schedule.ScheduleStore
import org.junit.Assert.assertEquals
import org.junit.Test

/** Schedule persistence round trip with an in-memory SharedPreferences. */
class SchedulePersistenceTest {

    @Test fun defaultsWhenEmpty() {
        assertEquals(ScheduleSettings(), ScheduleStore.read(FakePrefs()))
    }

    @Test fun roundTrip() {
        val p = FakePrefs()
        val s = ScheduleSettings(startEnabled = true, startMinutes = 7 * 60 + 5, stopEnabled = true, stopMinutes = 23 * 60 + 59, days = 0b1010101)
        ScheduleStore.write(p, s)
        assertEquals(s, ScheduleStore.read(p))
        // A second instance reading the same storage (e.g. after a reboot) sees the same values.
        assertEquals(s, ScheduleStore.read(FakePrefs(p.map)))
    }

    @Test fun reads103KeysUnchanged() {
        // Values written by 1.0.3 use the same keys.
        val p = FakePrefs(mutableMapOf("start_enabled" to true, "start_minutes" to 600, "stop_enabled" to false, "stop_minutes" to 1080, "days" to ScheduleMath.WEEKDAYS))
        assertEquals(ScheduleSettings(true, 600, false, 1080, ScheduleMath.WEEKDAYS), ScheduleStore.read(p))
    }

    @Test fun sanitisesCorruptValues() {
        val p = FakePrefs(mutableMapOf("days" to 0, "start_minutes" to 5000, "stop_minutes" to -3))
        val s = ScheduleStore.read(p)
        assertEquals(ScheduleMath.ALL_DAYS, s.days)
        assertEquals(24 * 60 - 1, s.startMinutes)
        assertEquals(0, s.stopMinutes)
    }

    /** Minimal SharedPreferences backed by a map. */
    class FakePrefs(val map: MutableMap<String, Any?> = mutableMapOf()) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String, defValue: String?) = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String, defValues: MutableSet<String>?) = map[key] as? MutableSet<String> ?: defValues
        override fun getInt(key: String, defValue: Int) = map[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long) = map[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float) = map[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean) = map[key] as? Boolean ?: defValue
        override fun contains(key: String) = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            val pending = mutableMapOf<String, Any?>()
            var clear = false
            override fun putString(key: String, value: String?) = apply { pending[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { pending[key] = values }
            override fun putInt(key: String, value: Int) = apply { pending[key] = value }
            override fun putLong(key: String, value: Long) = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
            override fun remove(key: String) = apply { pending[key] = null }
            override fun clear() = apply { clear = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clear) map.clear()
                pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
    }
}
