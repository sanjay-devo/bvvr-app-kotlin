package com.bvvr.icc

import com.bvvr.icc.SchedulePersistenceTest.FakePrefs
import com.bvvr.icc.notify.NotifCategory
import com.bvvr.icc.notify.NotifKind
import com.bvvr.icc.notify.NotifPrivacySettings
import com.bvvr.icc.notify.NotifTreatment
import com.bvvr.icc.notify.NotificationPrivacy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.0.7 notification privacy policy: all 8 toggle combinations, persistence and restarts. */
class NotificationPrivacyTest {

    private fun all8() = (0 until 8).map { NotifPrivacySettings(it and 1 != 0, it and 2 != 0, it and 4 != 0) }

    @Test fun everyCombinationTreatsEveryNotificationCorrectly() {
        val combos = all8()
        assertEquals(8, combos.toSet().size)
        for (s in combos) {
            for (k in NotifKind.entries) {
                val hidden = when (k.category) {
                    NotifCategory.AUDIO -> s.hideAudio
                    NotifCategory.VIDEO -> s.hideVideo
                    NotifCategory.OTHER -> s.hideOther
                }
                val expected = when {
                    !hidden -> NotifTreatment.SHOW
                    k.mandatory -> NotifTreatment.MINIMIZE
                    else -> NotifTreatment.SUPPRESS
                }
                assertEquals("$s / $k", expected, s.treatment(k))
            }
        }
    }

    @Test fun togglesAreIndependent() {
        val audioOnly = NotifPrivacySettings(hideAudio = true)
        assertEquals(NotifTreatment.SUPPRESS, audioOnly.treatment(NotifKind.AUDIO_SCHEDULE_ALERT))
        assertEquals(NotifTreatment.SHOW, audioOnly.treatment(NotifKind.VIDEO_SCHEDULE_ALERT))
        assertEquals(NotifTreatment.SHOW, audioOnly.treatment(NotifKind.REARM))
        val videoOnly = NotifPrivacySettings(hideVideo = true)
        assertEquals(NotifTreatment.SHOW, videoOnly.treatment(NotifKind.AUDIO_AUTO_STARTED))
        assertEquals(NotifTreatment.SUPPRESS, videoOnly.treatment(NotifKind.VIDEO_AUTO_STARTED))
        val otherOnly = NotifPrivacySettings(hideOther = true)
        assertEquals(NotifTreatment.SUPPRESS, otherOnly.treatment(NotifKind.REARM))
        assertEquals(NotifTreatment.SHOW, otherOnly.treatment(NotifKind.AUDIO_RECORDING))
    }

    @Test fun allOnSuppressesEverySuppressibleAndNeverRemovesMandatory() {
        val all = NotifPrivacySettings(true, true, true)
        assertTrue(all.allHidden)
        for (k in NotifKind.entries) {
            if (k.mandatory) assertEquals(NotifTreatment.MINIMIZE, all.treatment(k))
            else assertEquals(NotifTreatment.SUPPRESS, all.treatment(k))
        }
    }

    @Test fun foregroundServiceNotificationsAreNeverSuppressed() {
        val mandatory = listOf(NotifKind.AUDIO_RECORDING, NotifKind.AUDIO_ARMED, NotifKind.AUDIO_PLAYBACK, NotifKind.VIDEO_RECORDING, NotifKind.VIDEO_ARMED)
        for (s in all8()) for (k in mandatory) {
            assertTrue(k.mandatory)
            assertTrue(s.treatment(k) != NotifTreatment.SUPPRESS)
        }
    }

    @Test fun suppressibleIdsMatchTheIdsTheyArePostedWith() {
        assertEquals(3111, NotifKind.AUDIO_AUTO_STARTED.id)
        assertEquals(3112, NotifKind.VIDEO_AUTO_STARTED.id)
        assertEquals(3120, NotifKind.REARM.id)
        assertEquals(com.bvvr.icc.schedule.ScheduleKind.AUDIO.notificationId, NotifKind.AUDIO_SCHEDULE_ALERT.id)
        assertEquals(com.bvvr.icc.schedule.ScheduleKind.VIDEO.notificationId, NotifKind.VIDEO_SCHEDULE_ALERT.id)
        NotifKind.entries.filter { !it.mandatory }.forEach { assertTrue(it.id != 0) }
    }

    @Test fun upgradeFrom106ShowsEverything() {
        val s = NotificationPrivacy.read(FakePrefs(mutableMapOf("app_icon_hidden" to true)))
        assertEquals(NotifPrivacySettings(), s)
        assertFalse(s.hides(NotifCategory.AUDIO) || s.hides(NotifCategory.VIDEO) || s.hides(NotifCategory.OTHER))
    }

    @Test fun everyCombinationSurvivesARestart() {
        for (s in all8()) {
            val p = FakePrefs()
            NotificationPrivacy.write(p, NotifCategory.AUDIO, s.hideAudio)
            NotificationPrivacy.write(p, NotifCategory.VIDEO, s.hideVideo)
            NotificationPrivacy.write(p, NotifCategory.OTHER, s.hideOther)
            // A new process reading the same storage sees the same toggles.
            assertEquals(s, NotificationPrivacy.read(FakePrefs(p.map)))
        }
    }

    @Test fun keysLiveInBvvrPrefs() {
        assertEquals("bvvr_prefs", NotificationPrivacy.PREFS)
        assertEquals(3, NotifCategory.entries.map { NotificationPrivacy.key(it) }.toSet().size)
    }
}
