package com.bvvr.icc

import android.content.pm.PackageManager
import com.bvvr.icc.recorder.RecordingService
import com.bvvr.icc.util.AppIcon
import com.bvvr.icc.video.VideoQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.0.6: quality fallback, per-quality bitrate, audio format and Hide App Icon state mapping. */
class Release106Test {

    @Test
    fun fallbackStartsWithChosenQualityThenNearestLower() {
        assertEquals(listOf(VideoQuality.SD, VideoQuality.HD, VideoQuality.FHD), VideoQuality.SD.fallbackOrder())
        assertEquals(listOf(VideoQuality.HD, VideoQuality.SD, VideoQuality.FHD), VideoQuality.HD.fallbackOrder())
        assertEquals(listOf(VideoQuality.FHD, VideoQuality.HD, VideoQuality.SD), VideoQuality.FHD.fallbackOrder())
    }

    @Test
    fun bitrateFollowsQuality() {
        assertTrue(VideoQuality.SD.videoBitRate < VideoQuality.HD.videoBitRate)
        assertTrue(VideoQuality.HD.videoBitRate < VideoQuality.FHD.videoBitRate)
        // SD: ~2 Mbps video + audio ≈ 15 MB per minute (1.0.5 recorded ~125 MB/min)
        assertTrue(VideoQuality.SD.videoBitRate / 8 * 60 < 16 * 1024 * 1024)
    }

    @Test
    fun audioFormatIsMono24kHz48kbps() {
        assertEquals(1, RecordingService.AUDIO_CHANNELS)
        assertEquals(24_000, RecordingService.AUDIO_SAMPLE_RATE)
        assertEquals(48_000, RecordingService.AUDIO_BIT_RATE)
        // 48 kbps ≈ 21.6 MB per hour (128 kbps was ≈ 57.6 MB per hour)
        val bytesPerHour = RecordingService.AUDIO_BIT_RATE / 8L * 3600
        assertEquals(21_600_000L, bytesPerHour)
    }

    @Test
    fun hideIconBothStates() {
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, AppIcon.stateFor(hidden = true))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, AppIcon.stateFor(hidden = false))
        assertTrue(AppIcon.isHiddenState(AppIcon.stateFor(true)))
        assertFalse(AppIcon.isHiddenState(AppIcon.stateFor(false)))
        assertFalse(AppIcon.isHiddenState(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)) // fresh install: visible
    }
}
