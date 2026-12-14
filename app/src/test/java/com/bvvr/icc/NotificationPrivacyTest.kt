package com.bvvr.icc

import com.bvvr.icc.SchedulePersistenceTest.FakePrefs
import com.bvvr.icc.notify.NotifCategory
import com.bvvr.icc.notify.NotifEvent
import com.bvvr.icc.notify.NotifKind
import com.bvvr.icc.notify.NotifPrivacySettings
import com.bvvr.icc.notify.NotifTreatment
import com.bvvr.icc.notify.NotificationPrivacy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Notification privacy gate (1.0.7, reworked in 1.0.8): all 8 switch combinations, persistence, restarts. */
class NotificationPrivacyTest {

    private fun all8() = (0 until 8).map { NotifPrivacySettings(it and 1 != 0, it and 2 != 0, it and 4 != 0) }

    @Test fun everyCombinationTreatsEveryNotificationCorrectly() {
        val combos = all8()
        assertEquals(8, combos.toSet().size)
        for (s in combos) {
            for (k in NotifKind.entries) {
                val mediaHidden = when (k.media) {
                    NotifCategory.AUDIO -> s.hideAudio
                    NotifCategory.VIDEO -> s.hideVideo
                    else -> false
                }
                val hidden = when (k.event) {
                    NotifEvent.RECORDING, NotifEvent.PLAYBACK, NotifEvent.DUPLICATE -> mediaHidden
                    NotifEvent.REARM -> s.hideOther
                    else -> mediaHidden || s.hideOther
                }
                val expected = when {
                    k.event == NotifEvent.DUPLICATE -> NotifTreatment.SUPPRESS
                    !hidden -> NotifTreatment.SHOW
                    k.mandatory -> NotifTreatment.MINIMIZE
                    else -> NotifTreatment.SUPPRESS
                }
                assertEquals("$s / $k", expected, s.treatment(k))
            }
        }
    }

    @Test fun switchesAreIndependentForMedia() {
        val audioOnly = NotifPrivacySettings(hideAudio = true)
        assertEquals(NotifTreatment.SUPPRESS, audioOnly.treatment(NotifKind.AUDIO_FAILURE))
        assertEquals(NotifTreatment.SHOW, audioOnly.treatment(NotifKind.VIDEO_FAILURE))
        assertEquals(NotifTreatment.SHOW, audioOnly.treatment(NotifKind.REARM))
        val videoOnly = NotifPrivacySettings(hideVideo = true)
        assertEquals(NotifTreatment.SHOW, videoOnly.treatment(NotifKind.AUDIO_ARMED))
        // 1.0.9: the armed FGS notification is mandatory → minimised, never suppressed.
        assertEquals(NotifTreatment.MINIMIZE, videoOnly.treatment(NotifKind.VIDEO_ARMED))
        val otherOnly = NotifPrivacySettings(hideOther = true)
        assertEquals(NotifTreatment.SUPPRESS, otherOnly.treatment(NotifKind.REARM))
        assertEquals(NotifTreatment.SUPPRESS, otherOnly.treatment(NotifKind.AUDIO_SCHEDULED))
        assertEquals(NotifTreatment.SHOW, otherOnly.treatment(NotifKind.AUDIO_RECORDING))
    }

    @Test fun allOnPostsNothingButTheMandatoryForegroundNotifications() {
        val all = NotifPrivacySettings(true, true, true)
        assertTrue(all.allHidden)
        for (k in NotifKind.entries) {
            if (k.mandatory) assertEquals(NotifTreatment.MINIMIZE, all.treatment(k))
            else assertEquals(NotifTreatment.SUPPRESS, all.treatment(k))
        }
        // 1.0.9: the armed service keeps running (minimised notification) so auto record still works.
        assertTrue(all.allowsArmedService(video = false))
        assertTrue(all.allowsArmedService(video = true))
        assertTrue(all.armedMinimised(video = false))
        assertTrue(all.armedMinimised(video = true))
        assertFalse(all.allowsPlaybackService())
    }

    @Test fun onlyTheRecordingAndArmedForegroundNotificationsAreMandatory() {
        assertEquals(
            setOf(NotifKind.AUDIO_RECORDING, NotifKind.VIDEO_RECORDING, NotifKind.AUDIO_ARMED, NotifKind.VIDEO_ARMED),
            NotifKind.entries.filter { it.mandatory }.toSet(),
        )
        for (s in all8()) for (k in NotifKind.entries.filter { it.mandatory }) {
            assertTrue(s.treatment(k) != NotifTreatment.SUPPRESS)
        }
    }

    @Test fun stableIds() {
        assertEquals(NotifKind.AUDIO_ARMED.id, NotifKind.AUDIO_RECORDING.id)
        assertEquals(NotifKind.VIDEO_ARMED.id, NotifKind.VIDEO_RECORDING.id)
        assertEquals(3111, NotifKind.AUDIO_STARTED.id)
        assertEquals(3112, NotifKind.VIDEO_STARTED.id)
        assertEquals(3120, NotifKind.REARM.id)
        assertEquals(com.bvvr.icc.schedule.ScheduleKind.AUDIO.notificationId, NotifKind.AUDIO_SCHEDULED.id)
        assertEquals(com.bvvr.icc.schedule.ScheduleKind.VIDEO.notificationId, NotifKind.VIDEO_FAILURE.id)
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
            assertEquals(s, NotificationPrivacy.read(FakePrefs(p.map)))
        }
    }

    @Test fun keysLiveInBvvrPrefs() {
        assertEquals("bvvr_prefs", NotificationPrivacy.PREFS)
        assertEquals(3, NotifCategory.entries.map { NotificationPrivacy.key(it) }.toSet().size)
    }
}
