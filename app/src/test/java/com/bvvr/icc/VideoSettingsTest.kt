package com.bvvr.icc

import android.content.pm.ActivityInfo
import android.media.MediaMetadataRetriever
import android.view.Surface
import androidx.camera.core.AspectRatio
import com.bvvr.icc.data.Thumbs
import com.bvvr.icc.util.Neighbours
import com.bvvr.icc.video.SettingsStore
import com.bvvr.icc.video.VideoAspect
import com.bvvr.icc.video.VideoOrientation
import com.bvvr.icc.video.VideoPrefs
import com.bvvr.icc.video.VideoQuality
import com.bvvr.icc.video.VideoRotation
import com.bvvr.icc.video.VideoSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.0.5: video settings persistence, aspect / orientation mapping, details navigation, thumbnails. */
class VideoSettingsTest {

    private class MapStore : SettingsStore {
        val map = mutableMapOf<String, Any>()
        override fun getString(key: String) = map[key] as? String
        override fun getBoolean(key: String, default: Boolean) = map[key] as? Boolean ?: default
        override fun putString(key: String, value: String) { map[key] = value }
        override fun putBoolean(key: String, value: Boolean) { map[key] = value }
    }

    // ---------------------------------------------------------------- settings persistence

    @Test fun defaultsWhenNothingSaved() {
        assertEquals(VideoSettings(), VideoPrefs.read(MapStore()))
        val d = VideoPrefs.read(MapStore())
        assertEquals(VideoQuality.FHD, d.quality)
        assertEquals(VideoAspect.RATIO_16_9, d.aspect)
        assertEquals(VideoOrientation.AUTO, d.orientation)
        assertFalse(d.torch)
        assertFalse(d.front)
    }

    @Test fun settingsRoundTrip() {
        val store = MapStore()
        val s = VideoSettings(VideoQuality.SD, front = true, aspect = VideoAspect.RATIO_4_3, orientation = VideoOrientation.LANDSCAPE, torch = true)
        VideoPrefs.write(store, s)
        assertEquals(s, VideoPrefs.read(store))
        val p = VideoSettings(VideoQuality.HD, front = false, aspect = VideoAspect.RATIO_16_9, orientation = VideoOrientation.PORTRAIT, torch = false)
        VideoPrefs.write(store, p)
        assertEquals(p, VideoPrefs.read(store))
    }

    /** 1.0.4 stored only quality + camera under the same keys; upgrading keeps them. */
    @Test fun upgradeFrom104KeepsQualityAndCamera() {
        val store = MapStore()
        store.putString("quality", "HD")
        store.putBoolean("front_camera", true)
        val s = VideoPrefs.read(store)
        assertEquals(VideoQuality.HD, s.quality)
        assertTrue(s.front)
        assertEquals(VideoAspect.RATIO_16_9, s.aspect)
        assertEquals(VideoOrientation.AUTO, s.orientation)
    }

    @Test fun unknownValuesFallBackToDefaults() {
        val store = MapStore()
        store.putString(VideoPrefs.KEY_ASPECT, "RATIO_1_1")
        store.putString(VideoPrefs.KEY_ORIENTATION, "SIDEWAYS")
        store.putString(VideoPrefs.KEY_QUALITY, "8K")
        val s = VideoPrefs.read(store)
        assertEquals(VideoAspect.RATIO_16_9, s.aspect)
        assertEquals(VideoOrientation.AUTO, s.orientation)
        assertEquals(VideoQuality.FHD, s.quality)
    }

    // ---------------------------------------------------------------- aspect / orientation mapping

    @Test fun aspectMapsToCameraX() {
        assertEquals(AspectRatio.RATIO_16_9, VideoAspect.RATIO_16_9.cameraXRatio())
        assertEquals(AspectRatio.RATIO_4_3, VideoAspect.RATIO_4_3.cameraXRatio())
        assertEquals("16:9", VideoAspect.RATIO_16_9.label)
        assertEquals("4:3", VideoAspect.RATIO_4_3.label)
    }

    @Test fun sensorDegreesToSurfaceRotation() {
        assertNull(VideoRotation.fromDegrees(-1)) // ORIENTATION_UNKNOWN (flat)
        assertEquals(Surface.ROTATION_0, VideoRotation.fromDegrees(0))
        assertEquals(Surface.ROTATION_0, VideoRotation.fromDegrees(30))
        assertEquals(Surface.ROTATION_0, VideoRotation.fromDegrees(340))
        assertEquals(Surface.ROTATION_270, VideoRotation.fromDegrees(90)) // top of phone turned right
        assertEquals(Surface.ROTATION_180, VideoRotation.fromDegrees(180))
        assertEquals(Surface.ROTATION_90, VideoRotation.fromDegrees(270)) // top of phone turned left
        assertEquals(Surface.ROTATION_270, VideoRotation.fromDegrees(45))
        assertEquals(Surface.ROTATION_180, VideoRotation.fromDegrees(135))
        assertEquals(Surface.ROTATION_90, VideoRotation.fromDegrees(225))
        assertEquals(Surface.ROTATION_0, VideoRotation.fromDegrees(315))
    }

    @Test fun recordingRotationPerMode() {
        // Portrait is always upright portrait.
        assertEquals(Surface.ROTATION_0, VideoRotation.targetRotation(VideoOrientation.PORTRAIT, Surface.ROTATION_90, Surface.ROTATION_90))
        // Landscape: the side the phone is turned to, left by default.
        assertEquals(Surface.ROTATION_90, VideoRotation.targetRotation(VideoOrientation.LANDSCAPE, null, Surface.ROTATION_0))
        assertEquals(Surface.ROTATION_90, VideoRotation.targetRotation(VideoOrientation.LANDSCAPE, Surface.ROTATION_0, Surface.ROTATION_0))
        assertEquals(Surface.ROTATION_270, VideoRotation.targetRotation(VideoOrientation.LANDSCAPE, Surface.ROTATION_270, Surface.ROTATION_0))
        // Auto follows how the phone is held, else the screen.
        assertEquals(Surface.ROTATION_270, VideoRotation.targetRotation(VideoOrientation.AUTO, Surface.ROTATION_270, Surface.ROTATION_0))
        assertEquals(Surface.ROTATION_90, VideoRotation.targetRotation(VideoOrientation.AUTO, null, Surface.ROTATION_90))
        assertTrue(VideoRotation.isLandscape(Surface.ROTATION_90))
        assertFalse(VideoRotation.isLandscape(Surface.ROTATION_180))
    }

    @Test fun cameraScreenOrientationPerMode() {
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_USER, VideoRotation.screenOrientation(VideoOrientation.AUTO))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, VideoRotation.screenOrientation(VideoOrientation.PORTRAIT))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, VideoRotation.screenOrientation(VideoOrientation.LANDSCAPE))
    }

    // ---------------------------------------------------------------- details navigation ordering

    @Test fun detailsNavigationFollowsListOrder() {
        val newestFirst = listOf(30L, 20L, 10L)
        assertEquals(20L, Neighbours.target(newestFirst, 30L, +1)) // swipe left → older
        assertEquals(10L, Neighbours.target(newestFirst, 20L, +1))
        assertNull(Neighbours.target(newestFirst, 10L, +1)) // oldest
        assertEquals(20L, Neighbours.target(newestFirst, 10L, -1)) // swipe right → newer
        assertNull(Neighbours.target(newestFirst, 30L, -1)) // newest
        assertNull(Neighbours.target(newestFirst, 99L, +1)) // deleted / unknown
        assertNull(Neighbours.target(emptyList(), 1L, +1))
        assertNull(Neighbours.target(newestFirst, 20L, 0))
    }

    // ---------------------------------------------------------------- thumbnails

    @Test fun thumbnailCandidatesAvoidFirstFrameForShortClips() {
        val c = Thumbs.candidates(5_000)
        assertEquals(1_000_000L to MediaMetadataRetriever.OPTION_CLOSEST, c.first()) // ~1 s, exact frame
        assertTrue(c.contains(2_500_000L to MediaMetadataRetriever.OPTION_CLOSEST)) // middle
        assertEquals(0L, c.last().first) // frame 0 only as a last resort
        assertEquals(c.size, c.distinct().size)
        // Very short clip: middle instead of 1 s.
        assertEquals(400_000L, Thumbs.candidates(800).first().first)
        // Unknown duration still tries 1 s then frame 0.
        assertEquals(1_000_000L, Thumbs.candidates(0).first().first)
    }

    @Test fun blackFrameDetection() {
        val black = IntArray(144) { 0xFF000000.toInt() }
        val nearlyBlack = IntArray(144) { 0xFF0A0A0A.toInt() }
        val real = IntArray(144) { if (it == 70) 0xFF8090A0.toInt() else 0xFF050505.toInt() }
        assertTrue(Thumbs.isBlack(black))
        assertTrue(Thumbs.isBlack(nearlyBlack))
        assertFalse(Thumbs.isBlack(real))
        assertEquals(255, Thumbs.maxLuma(intArrayOf(0xFFFFFFFF.toInt())))
    }
}
