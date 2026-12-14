package com.bvvr.icc

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.bvvr.icc.autorec.AutoRecord
import com.bvvr.icc.autorec.AutoRecordActivity
import com.bvvr.icc.notify.NotifCategory
import com.bvvr.icc.notify.NotifEvent
import com.bvvr.icc.notify.NotifKind
import com.bvvr.icc.notify.NotifPrivacySettings
import com.bvvr.icc.notify.NotificationPrivacy
import com.bvvr.icc.schedule.ScheduleBootReceiver
import com.bvvr.icc.schedule.ScheduleKind
import com.bvvr.icc.schedule.ScheduleReceiver
import com.bvvr.icc.schedule.ScheduleSettings
import com.bvvr.icc.schedule.ScheduleStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowToast

/** Plain Application: BvvrApp opens Room / Media3, which these tests do not need. */
class TestApp : Application()

/**
 * 1.0.8 notification / toast gate on a real (Robolectric) Android framework, SDK 34, 35 and 36:
 * all 8 switch combinations × every notification type, the mandatory recording-FGS exception,
 * toast gating, persistence across a recreated context, live switch changes, channels created once,
 * and boot / package-replaced rescheduling.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 35, 36], application = TestApp::class)
// No native libraries needed (none exist for linux-aarch64): no TLS, no real graphics, no SQLite here.
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
class NotificationGateRobolectricTest {

    private lateinit var app: Application
    private lateinit var nm: NotificationManager

    private fun all8() = (0 until 8).map { NotifPrivacySettings(it and 1 != 0, it and 2 != 0, it and 4 != 0) }

    private fun apply(s: NotifPrivacySettings) {
        val p = app.getSharedPreferences(NotificationPrivacy.PREFS, Context.MODE_PRIVATE)
        NotificationPrivacy.write(p, NotifCategory.AUDIO, s.hideAudio)
        NotificationPrivacy.write(p, NotifCategory.VIDEO, s.hideVideo)
        NotificationPrivacy.write(p, NotifCategory.OTHER, s.hideOther)
    }

    private fun builder(channel: String = NotificationPrivacy.CHANNEL_SCHEDULE) =
        NotificationCompat.Builder(app, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("BVVR test")
            .setContentText("detail")
            .addAction(R.drawable.ic_stop, "Stop", null)

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication()
        nm = app.getSystemService(NotificationManager::class.java)
        NotificationPrivacy.resetForTest()
        ShadowToast.reset()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After fun tearDown() {
        nm.cancelAll()
    }

    // ------------------------------------------------------------------ notifications

    @Test fun allEightCombinationsForEveryPostableType() {
        val postable = NotifKind.entries.filter { !it.mandatory }
        // started, failure, scheduled, duplicate (+ playback, re-arm) for audio and video
        // (1.0.9: ARMED is a mandatory foreground-service notification, like RECORDING)
        assertTrue(postable.map { it.event }.containsAll(listOf(NotifEvent.STARTED, NotifEvent.FAILURE, NotifEvent.SCHEDULED, NotifEvent.DUPLICATE)))
        assertFalse(postable.any { it.event == NotifEvent.ARMED })
        for (s in all8()) {
            apply(s)
            for (k in postable) {
                for (fgsShowing in listOf(false, true)) {
                    nm.cancelAll()
                    val posted = NotificationPrivacy.post(app, builder().build(), k, fgsShowing)
                    val hiddenBySwitch = k.categories.any { s.hides(it) }
                    val expected = !hiddenBySwitch && k.event != NotifEvent.DUPLICATE &&
                        !(k.event == NotifEvent.STARTED && fgsShowing)
                    assertEquals("$s $k fgs=$fgsShowing", expected, posted)
                    assertEquals("$s $k fgs=$fgsShowing shade", expected, shadowOf(nm).getNotification(k.id) != null)
                }
            }
        }
    }

    @Test fun mandatoryRecordingNotificationIsNeverRemovedOnlyMinimised() {
        for (s in all8()) {
            apply(s)
            for (video in listOf(false, true)) {
                val kind = NotifKind.recording(video)
                val hidden = if (video) s.hideVideo else s.hideAudio
                val n = NotificationPrivacy.decorate(app, builder(NotificationPrivacy.CHANNEL_RECORDING), kind).build()
                assertNotNull(n)
                if (hidden) {
                    assertEquals(NotificationPrivacy.CHANNEL_PRIVATE, n.channelId)
                    assertEquals(0, n.actions?.size ?: 0)
                    assertEquals(NotificationCompat.PRIORITY_MIN, @Suppress("DEPRECATION") n.priority)
                } else {
                    assertEquals(NotificationPrivacy.CHANNEL_RECORDING, n.channelId)
                    assertEquals(1, n.actions.size)
                }
            }
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun mandatoryNotificationCannotGoThroughPost() {
        NotificationPrivacy.post(app, builder().build(), NotifKind.AUDIO_RECORDING)
    }

    @Test fun duplicateNeverCancelsTheRunningRecordingNotification() {
        nm.notify(NotifKind.AUDIO_RECORDING.id, builder(NotificationPrivacy.CHANNEL_RECORDING).build())
        assertFalse(NotificationPrivacy.post(app, builder().build(), NotifKind.AUDIO_DUPLICATE))
        NotificationPrivacy.cancel(app, NotifKind.AUDIO_DUPLICATE)
        apply(NotifPrivacySettings(true, true, true))
        NotificationPrivacy.applyNow(app)
        assertNotNull(shadowOf(nm).getNotification(NotifKind.AUDIO_RECORDING.id))
    }

    @Test fun switchOnCancelsShownNotificationsImmediatelyAndOffRestores() {
        apply(NotifPrivacySettings())
        assertTrue(NotificationPrivacy.post(app, builder().build(), NotifKind.AUDIO_FAILURE))
        assertTrue(NotificationPrivacy.post(app, builder().build(), NotifKind.REARM))
        NotificationPrivacy.setHidden(app, NotifCategory.AUDIO, true)
        assertNull(shadowOf(nm).getNotification(NotifKind.AUDIO_FAILURE.id))
        assertNotNull(shadowOf(nm).getNotification(NotifKind.REARM.id))
        NotificationPrivacy.setHidden(app, NotifCategory.OTHER, true)
        assertNull(shadowOf(nm).getNotification(NotifKind.REARM.id))
        // OFF again: the very next post shows, no restart needed.
        NotificationPrivacy.setHidden(app, NotifCategory.AUDIO, false)
        NotificationPrivacy.setHidden(app, NotifCategory.OTHER, false)
        assertTrue(NotificationPrivacy.post(app, builder().build(), NotifKind.AUDIO_FAILURE))
    }

    @Test fun autoRecordFailureAndRearmPostNothingWhenHidden() {
        for (s in all8()) {
            apply(s)
            nm.cancelAll()
            AutoRecord.notifyFailure(app, ScheduleKind.AUDIO, com.bvvr.icc.autorec.AutoFailure.NOT_ARMED)
            AutoRecord.notifyFailure(app, ScheduleKind.VIDEO, com.bvvr.icc.autorec.AutoFailure.PERMISSION)
            AutoRecord.notifyRearm(app)
            assertEquals("$s audio", !(s.hideAudio || s.hideOther), shadowOf(nm).getNotification(ScheduleKind.AUDIO.notificationId) != null)
            assertEquals("$s video", !(s.hideVideo || s.hideOther), shadowOf(nm).getNotification(ScheduleKind.VIDEO.notificationId) != null)
            assertEquals("$s rearm", !s.hideOther, shadowOf(nm).getNotification(NotifKind.REARM.id) != null)
            if (s.allHidden) assertEquals(0, shadowOf(nm).size())
        }
    }

    @Test fun oneNotificationPerTypeOnAStableId() {
        apply(NotifPrivacySettings())
        repeat(3) { AutoRecord.notifyFailure(app, ScheduleKind.AUDIO, com.bvvr.icc.autorec.AutoFailure.STORAGE_LOW) }
        repeat(3) { AutoRecord.notifyRearm(app) }
        assertEquals(2, shadowOf(nm).size())
    }

    @Test fun channelsAreCreatedOnceWithStableIds() {
        NotificationPrivacy.ensureChannels(app)
        NotificationPrivacy.ensureChannels(app)
        val ids = nm.notificationChannels.map { it.id }
        for (id in listOf(
            NotificationPrivacy.CHANNEL_PRIVATE, NotificationPrivacy.CHANNEL_RECORDING, NotificationPrivacy.CHANNEL_VIDEO,
            NotificationPrivacy.CHANNEL_SCHEDULE, NotificationPrivacy.CHANNEL_ARMED, NotificationPrivacy.CHANNEL_PLAYBACK,
        )) assertTrue(id, ids.contains(id))
        assertEquals(ids.size, ids.toSet().size)
    }

    // ------------------------------------------------------------------ toasts

    @Test fun toastsFollowTheSwitchesInAllEightCombinations() {
        for (s in all8()) {
            apply(s)
            for (c in NotifCategory.entries) {
                ShadowToast.reset()
                NotificationPrivacy.toast(app, c, R.string.saved)
                NotificationPrivacy.toast(app, c, "text toast")
                assertEquals("$s $c", if (s.hides(c)) 0 else 2, ShadowToast.shownToastCount())
            }
        }
    }

    // ------------------------------------------------------------------ armed service policy

    @Test fun armedServiceRunsInEveryCombinationWhenAutoRecordIsScheduled() {
        // 1.0.9 (was the 1.0.8 bug): the Privacy switches never stop the armed service.
        ScheduleStore.save(app, ScheduleSettings(startEnabled = true), ScheduleKind.AUDIO)
        ScheduleStore.save(app, ScheduleSettings(startEnabled = true), ScheduleKind.VIDEO)
        for (s in all8()) {
            apply(s)
            assertTrue("$s audio", AutoRecord.shouldArm(app, ScheduleKind.AUDIO))
            assertTrue("$s video", AutoRecord.shouldArm(app, ScheduleKind.VIDEO))
            assertTrue(AutoRecord.autoRecordWanted(app, ScheduleKind.AUDIO))
        }
        ScheduleStore.save(app, ScheduleSettings(startEnabled = false), ScheduleKind.AUDIO)
        assertFalse(AutoRecord.shouldArm(app, ScheduleKind.AUDIO)) // nothing scheduled → nothing runs
    }

    // ------------------------------------------------------------------ persistence

    @Test fun switchesPersistAcrossARecreatedAppContext() {
        for (s in all8()) {
            NotificationPrivacy.setHidden(app, NotifCategory.AUDIO, s.hideAudio)
            NotificationPrivacy.setHidden(app, NotifCategory.VIDEO, s.hideVideo)
            NotificationPrivacy.setHidden(app, NotifCategory.OTHER, s.hideOther)
            NotificationPrivacy.resetForTest() // nothing cached in the gate: a fresh process reads storage
            val fresh = app.createPackageContext(app.packageName, 0)
            assertEquals(s, NotificationPrivacy.load(fresh))
        }
    }

    @Test fun defaultsAreOffAndOtherSettingsUntouched() {
        val p = app.getSharedPreferences(NotificationPrivacy.PREFS, Context.MODE_PRIVATE)
        p.edit().putBoolean("app_icon_hidden", true).commit()
        assertEquals(NotifPrivacySettings(), NotificationPrivacy.load(app))
        NotificationPrivacy.setHidden(app, NotifCategory.VIDEO, true)
        assertTrue(p.getBoolean("app_icon_hidden", false))
    }

    // ------------------------------------------------------------------ boot / update rescheduling

    private fun alarms() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms

    private fun startAlarm(kind: ScheduleKind) = alarms().firstOrNull { a ->
        val i = shadowOf(a.operation).savedIntent
        i.action == kind.startAction || i.component?.className == AutoRecordActivity::class.java.name && i.action?.endsWith(kind.name) == true
    }

    @Test fun bootRescheduleKeepsBroadcastAlarmsAndRearmPromptWhenShown() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        ScheduleStore.save(app, ScheduleSettings(startEnabled = true, stopEnabled = true), ScheduleKind.AUDIO)
        apply(NotifPrivacySettings())
        ScheduleBootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        val start = startAlarm(ScheduleKind.AUDIO)
        assertNotNull(start)
        assertTrue(shadowOf(start!!.operation).isBroadcastIntent)
        assertNull(start.alarmClockInfo)
        assertTrue(alarms().any { shadowOf(it.operation).savedIntent.action == ScheduleKind.AUDIO.stopAction })
        // Android 11+: the armed service cannot be restarted from BOOT_COMPLETED → re-arm prompt (shown).
        assertNotNull(shadowOf(nm).getNotification(NotifKind.REARM.id))
    }

    @Test fun bootRescheduleWithHiddenSwitchUsesExactBroadcastAlarmAndPostsNothing() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        ScheduleStore.save(app, ScheduleSettings(startEnabled = true, stopEnabled = true), ScheduleKind.AUDIO)
        ScheduleStore.save(app, ScheduleSettings(startEnabled = true), ScheduleKind.VIDEO)
        apply(NotifPrivacySettings(hideAudio = true, hideVideo = true, hideOther = true))
        for (action in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) {
            nm.cancelAll()
            ScheduleBootReceiver().onReceive(app, Intent(action))
            for (kind in ScheduleKind.entries) {
                val start = startAlarm(kind)
                assertNotNull("$action $kind", start)
                // 1.0.9: never the alarm-clock activity form (Android 13+ blocks its activity launch)
                assertNull(start!!.alarmClockInfo)
                assertTrue(shadowOf(start.operation).isBroadcastIntent)
                assertEquals(1, alarms().count { shadowOf(it.operation).savedIntent.action == kind.startAction })
                assertFalse(alarms().any { shadowOf(it.operation).isActivityIntent })
            }
            assertTrue(alarms().any { shadowOf(it.operation).savedIntent.action == ScheduleKind.AUDIO.stopAction })
            assertEquals("$action posts nothing", 0, shadowOf(nm).size())
        }
    }

    @Test fun withoutExactAlarmAccessFallsBackToBroadcastAlarm() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        ScheduleStore.save(app, ScheduleSettings(startEnabled = true), ScheduleKind.AUDIO)
        apply(NotifPrivacySettings(hideAudio = true))
        ScheduleBootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        val start = startAlarm(ScheduleKind.AUDIO)
        assertNotNull(start)
        assertTrue(shadowOf(start!!.operation).isBroadcastIntent)
        assertEquals(0, shadowOf(nm).size())
    }

    @Test fun rescheduleTwiceNeverDuplicatesAlarms() {
        ScheduleStore.save(app, ScheduleSettings(startEnabled = true, stopEnabled = true), ScheduleKind.AUDIO)
        apply(NotifPrivacySettings(hideAudio = true))
        repeat(3) { ScheduleBootReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED)) }
        assertEquals(2, alarms().size) // one start (exact broadcast) + one stop
        assertNull(startAlarm(ScheduleKind.AUDIO)!!.alarmClockInfo)
        apply(NotifPrivacySettings())
        repeat(2) { ScheduleBootReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED)) }
        assertEquals(2, alarms().size) // switched back: one start (broadcast) + one stop
        assertNull(startAlarm(ScheduleKind.AUDIO)!!.alarmClockInfo)
    }

    @Test fun hiddenScheduledStartInBackgroundFailsSilently() {
        // Android 11+ with BVVR not visible and no armed service: the start cannot record; with the
        // switches ON nothing is posted (and nothing is started).
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ScheduleStore.save(app, ScheduleSettings(startEnabled = true), ScheduleKind.AUDIO)
        apply(NotifPrivacySettings(hideAudio = true, hideOther = true))
        ScheduleReceiver().onReceive(app, Intent(ScheduleKind.AUDIO.startAction))
        assertEquals(0, shadowOf(nm).size())
        assertNull(shadowOf(app).nextStartedService)
        // Shown: the same situation explains itself.
        apply(NotifPrivacySettings())
        ScheduleReceiver().onReceive(app, Intent(ScheduleKind.AUDIO.startAction))
        assertNotNull(shadowOf(nm).getNotification(ScheduleKind.AUDIO.notificationId))
    }
}
