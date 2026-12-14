package com.bvvr.icc

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Looper
import com.bvvr.icc.autorec.AutoRecPolicy
import com.bvvr.icc.autorec.AutoRecPolicy.Recovery
import com.bvvr.icc.autorec.AutoRecPolicy.StartPath
import com.bvvr.icc.autorec.AutoRecord
import com.bvvr.icc.autorec.AutoRecordActivity
import com.bvvr.icc.notify.NotifCategory
import com.bvvr.icc.notify.NotifKind
import com.bvvr.icc.notify.NotifPrivacySettings
import com.bvvr.icc.notify.NotifTreatment
import com.bvvr.icc.notify.NotificationPrivacy
import com.bvvr.icc.recorder.RecordingService
import com.bvvr.icc.schedule.ScheduleKind
import com.bvvr.icc.schedule.ScheduleManager
import com.bvvr.icc.schedule.ScheduleMath
import com.bvvr.icc.schedule.ScheduleReceiver
import com.bvvr.icc.schedule.ScheduleSettings
import com.bvvr.icc.schedule.ScheduleStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowSettings
import java.time.Duration

/**
 * 1.0.9: scheduled auto record with a Privacy switch ON (the 1.0.8 bug), on SDK 34, 35 and 36:
 * the start alarm is set (exact broadcast, never the BAL-blocked alarm-clock activity), the armed
 * service is started / kept in every switch combination, the gate never blocks the mandatory
 * startForeground() notification (it is only minimised), the alarm hands the start to the armed
 * service, and the optional overlay recovery launches the invisible screen without notifications.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 35, 36], application = TestApp::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
class HiddenAutoRecordTest {

    private lateinit var app: Application
    private lateinit var nm: NotificationManager

    private fun all8() = (0 until 8).map { NotifPrivacySettings(it and 1 != 0, it and 2 != 0, it and 4 != 0) }

    private fun apply(s: NotifPrivacySettings) {
        val p = app.getSharedPreferences(NotificationPrivacy.PREFS, Context.MODE_PRIVATE)
        NotificationPrivacy.write(p, NotifCategory.AUDIO, s.hideAudio)
        NotificationPrivacy.write(p, NotifCategory.VIDEO, s.hideVideo)
        NotificationPrivacy.write(p, NotifCategory.OTHER, s.hideOther)
    }

    private val hiddenAll = NotifPrivacySettings(hideAudio = true, hideVideo = true, hideOther = true)

    private fun alarms() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication()
        nm = app.getSystemService(NotificationManager::class.java)
        NotificationPrivacy.resetForTest()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        ShadowSettings.setCanDrawOverlays(false)
        ScheduleKind.entries.forEach { AutoRecord.armSettled(it) }
    }

    @After fun tearDown() {
        nm.cancelAll()
    }

    // ------------------------------------------------------------------ alarm is set when hidden

    @Test fun startAlarmIsAnExactBroadcastForEveryKindInEveryCombination() {
        ScheduleStore.save(app, ScheduleSettings(startEnabled = true, startMinutes = 7 * 60), ScheduleKind.AUDIO)
        ScheduleStore.save(app, ScheduleSettings(startEnabled = true, startMinutes = 8 * 60), ScheduleKind.VIDEO)
        for (s in all8()) {
            apply(s)
            ScheduleManager.reschedule(app)
            for (kind in ScheduleKind.entries) {
                val starts = alarms().filter { shadowOf(it.operation).savedIntent.action == kind.startAction }
                assertEquals("$s $kind exactly one start alarm", 1, starts.size)
                val a = starts.single()
                assertTrue(shadowOf(a.operation).isBroadcastIntent)
                assertNull("$s $kind no alarm clock", a.alarmClockInfo)
                assertEquals(AlarmManager.RTC_WAKEUP, a.type)
                val st = ScheduleStore.load(app, kind)
                val expected = ScheduleMath.next(System.currentTimeMillis(), st.startMinutes, st.days)!!
                assertTrue("$s $kind at the schedule time", kotlin.math.abs(a.triggerAtTime - expected) < 60_000L)
            }
            assertFalse("$s no activity alarm", alarms().any { shadowOf(it.operation).isActivityIntent })
        }
    }

    @Test fun legacyAlarmClockFrom108IsCancelledOnUpgrade() {
        ScheduleStore.save(app, ScheduleSettings(startEnabled = true), ScheduleKind.AUDIO)
        apply(hiddenAll)
        // What 1.0.8 left behind: an alarm clock whose operation opens the invisible screen.
        val legacy = PendingIntent.getActivity(
            app, ScheduleKind.AUDIO.startRequestCode + 1000,
            AutoRecordActivity.scheduledIntent(app, ScheduleKind.AUDIO, 1L),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val am = app.getSystemService(AlarmManager::class.java)
        am.setAlarmClock(AlarmManager.AlarmClockInfo(System.currentTimeMillis() + 3_600_000L, legacy), legacy)
        assertTrue(alarms().any { it.alarmClockInfo != null })
        com.bvvr.icc.schedule.ScheduleBootReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertFalse(alarms().any { it.alarmClockInfo != null })
        assertNull(am.nextAlarmClock)
        assertEquals(1, alarms().count { shadowOf(it.operation).savedIntent.action == ScheduleKind.AUDIO.startAction })
    }

    @Test fun withoutExactAccessTheStartAlarmIsStillSet() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        ScheduleStore.save(app, ScheduleSettings(startEnabled = true), ScheduleKind.VIDEO)
        apply(hiddenAll)
        ScheduleManager.reschedule(app)
        assertEquals(1, alarms().count { shadowOf(it.operation).savedIntent.action == ScheduleKind.VIDEO.startAction })
    }

    // ------------------------------------------------------------------ armed service when hidden

    @Test fun visibleScreenStartsTheArmedServiceEvenWhenHidden() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS) // never needed to record
        ScheduleStore.save(app, ScheduleSettings(startEnabled = true), ScheduleKind.AUDIO)
        ScheduleStore.save(app, ScheduleSettings(startEnabled = true), ScheduleKind.VIDEO)
        for (s in all8()) {
            apply(s)
            ScheduleKind.entries.forEach { AutoRecord.armSettled(it) }
            shadowOf(app).clearStartedServices()
            AutoRecord.syncAll(app, fromForeground = true)
            val started = generateSequence { shadowOf(app).nextStartedService }.toList()
            for (cls in listOf(RecordingService::class.java, com.bvvr.icc.video.VideoRecordingService::class.java)) {
                val i = started.firstOrNull { it.component?.className == cls.name }
                assertNotNull("$s ${cls.simpleName} armed", i)
                assertEquals(AutoRecord.ACTION_ARM, i!!.action)
                assertTrue(i.getBooleanExtra(AutoRecord.EXTRA_FG_REQUIRED, false))
            }
        }
    }

    private fun armedAudioService(): RecordingService {
        val c = Robolectric.buildService(
            RecordingService::class.java,
            Intent(app, RecordingService::class.java).setAction(AutoRecord.ACTION_ARM).putExtra(AutoRecord.EXTRA_FG_REQUIRED, true),
        ).create().startCommand(0, 1)
        return c.get()
    }

    @Test fun armedServiceStaysForegroundWithMinimalNotificationWhenHidden() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ScheduleStore.save(app, ScheduleSettings(startEnabled = true), ScheduleKind.AUDIO)
        apply(NotifPrivacySettings(hideAudio = true))
        val svc = armedAudioService()
        assertSame("armed with Hide Audio ON", svc, RecordingService.armedInstance)
        val sh = shadowOf(svc)
        assertFalse(sh.isForegroundStopped)
        assertEquals(NotifKind.AUDIO_ARMED.id, sh.lastForegroundNotificationId)
        val n = sh.lastForegroundNotification
        assertNotNull(n)
        assertEquals(NotificationPrivacy.CHANNEL_PRIVATE, n.channelId)
        assertEquals(0, n.actions?.size ?: 0)
        val ch = nm.getNotificationChannel(NotificationPrivacy.CHANNEL_PRIVATE)
        assertEquals(NotificationManager.IMPORTANCE_MIN, ch.importance)
        assertEquals(android.app.Notification.VISIBILITY_SECRET, ch.lockscreenVisibility)
        assertFalse(ch.canShowBadge())
        // The alarm is now handed to the running armed service (in process, no background FGS start).
        assertTrue(AutoRecord.armedRunning(ScheduleKind.AUDIO))
        assertEquals(StartPath.ARMED_SERVICE, AutoRecPolicy.startPath(Build.VERSION.SDK_INT, false, armedRunning = true, appVisible = false))
        svc.onDestroy()
    }

    @Test fun privacySwitchChangesOnlyTheFormNeverDisarms() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ScheduleStore.save(app, ScheduleSettings(startEnabled = true), ScheduleKind.AUDIO)
        apply(NotifPrivacySettings())
        val svc = armedAudioService()
        assertEquals(NotificationPrivacy.CHANNEL_ARMED, shadowOf(svc).lastForegroundNotification.channelId)
        NotificationPrivacy.setHidden(app, NotifCategory.AUDIO, true)
        shadowOf(Looper.getMainLooper()).idle()
        assertSame("still armed after Hide Audio ON", svc, RecordingService.armedInstance)
        assertFalse(shadowOf(svc).isForegroundStopped)
        assertEquals(NotificationPrivacy.CHANNEL_PRIVATE, shadowOf(nm).getNotification(NotifKind.AUDIO_ARMED.id).channelId)
        NotificationPrivacy.setHidden(app, NotifCategory.AUDIO, false)
        shadowOf(Looper.getMainLooper()).idle()
        assertSame(svc, RecordingService.armedInstance)
        assertEquals(NotificationPrivacy.CHANNEL_ARMED, shadowOf(nm).getNotification(NotifKind.AUDIO_ARMED.id).channelId)
        // Exactly one notification for the service, on its stable id.
        assertEquals(1, shadowOf(nm).allNotifications.size)
        svc.onDestroy()
    }

    // ------------------------------------------------------------------ gate vs mandatory startForeground

    @Test fun gateNeverBlocksTheMandatoryForegroundNotification() {
        for (s in all8()) {
            apply(s)
            for (video in listOf(false, true)) {
                for (k in listOf(NotifKind.armed(video), NotifKind.recording(video))) {
                    assertTrue("$s $k", k.mandatory)
                    assertTrue("$s $k never suppressed", s.treatment(k) != NotifTreatment.SUPPRESS)
                }
                assertTrue("$s armed service allowed", s.allowsArmedService(video))
                val kind = if (video) ScheduleKind.VIDEO else ScheduleKind.AUDIO
                val n = AutoRecord.armedNotification(app, kind)
                assertNotNull(n)
                val hidden = if (video) s.hideVideo || s.hideOther else s.hideAudio || s.hideOther
                assertEquals("$s video=$video", if (hidden) NotificationPrivacy.CHANNEL_PRIVATE else NotificationPrivacy.CHANNEL_ARMED, n.channelId)
            }
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun armedNotificationCannotGoThroughTheSuppressingPostPath() {
        NotificationPrivacy.post(app, AutoRecord.armedNotification(app, ScheduleKind.AUDIO), NotifKind.AUDIO_ARMED)
    }

    // ------------------------------------------------------------------ recovery without an armed service

    @Test fun recoveryPolicy() {
        assertEquals(Recovery.NONE, AutoRecPolicy.recovery(29, overlayGranted = true))
        for (sdk in listOf(30, 34, 35, 36)) {
            assertEquals(Recovery.OVERLAY_ACTIVITY, AutoRecPolicy.recovery(sdk, overlayGranted = true))
            assertEquals(Recovery.NOTIFICATION, AutoRecPolicy.recovery(sdk, overlayGranted = false))
        }
    }

    @Test fun missingArmedServiceWithOverlayPermissionLaunchesInvisibleScreenSilently() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ShadowSettings.setCanDrawOverlays(true)
        ScheduleStore.save(app, ScheduleSettings(startEnabled = true), ScheduleKind.AUDIO)
        apply(hiddenAll)
        ScheduleReceiver().onReceive(app, Intent(ScheduleKind.AUDIO.startAction))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val launched = shadowOf(app).nextStartedActivity
        assertNotNull("invisible Auto record screen launched", launched)
        assertEquals(AutoRecordActivity::class.java.name, launched.component?.className)
        assertTrue(launched.getBooleanExtra("from_background", false))
        assertEquals(ScheduleKind.AUDIO.name, launched.getStringExtra("kind"))
        assertTrue(launched.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertEquals("nothing posted", 0, shadowOf(nm).size())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4)) // overlay removed again
    }

    @Test fun missingArmedServiceWithoutOverlayPermissionStaysSilentWhenHidden() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ScheduleStore.save(app, ScheduleSettings(startEnabled = true), ScheduleKind.VIDEO)
        apply(hiddenAll)
        ScheduleReceiver().onReceive(app, Intent(ScheduleKind.VIDEO.startAction))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertNull(shadowOf(app).nextStartedActivity)
        assertEquals(0, shadowOf(nm).size())
        // and the next occurrence is armed again
        assertEquals(1, alarms().count { shadowOf(it.operation).savedIntent.action == ScheduleKind.VIDEO.startAction })
    }

    @Test fun backgroundLaunchedScreenComesUpOverTheLockScreen() {
        val a = Robolectric.buildActivity(AutoRecordActivity::class.java, AutoRecordActivity.backgroundIntent(app)).create().get()
        assertTrue(shadowOf(a).showWhenLocked)
        val normal = Robolectric.buildActivity(
            AutoRecordActivity::class.java, AutoRecordActivity.intent(app, ScheduleKind.AUDIO, start = false),
        ).create().get()
        assertFalse(shadowOf(normal).showWhenLocked)
    }

    @Test fun lateStartWindowUsesWallClockMillis() {
        val at = 1_800_000_000_000L
        assertTrue(AutoRecPolicy.scheduledStartStillDue(at, at))
        assertTrue(AutoRecPolicy.scheduledStartStillDue(at, at + 119_000L))
        assertFalse(AutoRecPolicy.scheduledStartStillDue(at, at + 121_000L))
        assertTrue(AutoRecPolicy.scheduledStartStillDue(at, at - 59_000L))
        assertFalse(AutoRecPolicy.scheduledStartStillDue(at, at - 61_000L))
    }
}
