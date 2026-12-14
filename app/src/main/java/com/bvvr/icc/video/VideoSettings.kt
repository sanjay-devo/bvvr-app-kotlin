package com.bvvr.icc.video

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.view.OrientationEventListener
import android.view.Surface
import androidx.camera.core.AspectRatio

/** 1.0.5: aspect ratio of recorded videos. */
enum class VideoAspect(val label: String) {
    RATIO_16_9("16:9"),
    RATIO_4_3("4:3");

    /** CameraX [AspectRatio] constant. */
    fun cameraXRatio(): Int = when (this) {
        RATIO_16_9 -> AspectRatio.RATIO_16_9
        RATIO_4_3 -> AspectRatio.RATIO_4_3
    }

    companion object {
        fun parse(name: String?): VideoAspect = entries.firstOrNull { it.name == name } ?: RATIO_16_9
    }
}

/** 1.0.5: orientation of recorded videos (and of the camera screen). */
enum class VideoOrientation {
    /** Follows how the phone is held when the recording starts. */
    AUTO,
    PORTRAIT,
    LANDSCAPE;

    companion object {
        fun parse(name: String?): VideoOrientation = entries.firstOrNull { it.name == name } ?: AUTO
    }
}

/** Pure rotation logic (unit tested): sensor degrees → Surface rotation, and the rotation a recording uses. */
object VideoRotation {

    /**
     * Converts [OrientationEventListener] degrees to a [Surface] rotation for CameraX targetRotation.
     * Returns null for [OrientationEventListener.ORIENTATION_UNKNOWN] (phone lying flat).
     */
    fun fromDegrees(degrees: Int): Int? {
        if (degrees == OrientationEventListener.ORIENTATION_UNKNOWN || degrees < 0) return null
        return when (degrees % 360) {
            in 45 until 135 -> Surface.ROTATION_270
            in 135 until 225 -> Surface.ROTATION_180
            in 225 until 315 -> Surface.ROTATION_90
            else -> Surface.ROTATION_0
        }
    }

    /**
     * Rotation written into a new recording.
     * - PORTRAIT: always upright portrait.
     * - LANDSCAPE: landscape on the side the phone is turned to (left by default).
     * - AUTO: how the phone is physically held; falls back to the screen rotation when unknown.
     */
    fun targetRotation(mode: VideoOrientation, sensorRotation: Int?, displayRotation: Int): Int = when (mode) {
        VideoOrientation.PORTRAIT -> Surface.ROTATION_0
        VideoOrientation.LANDSCAPE -> if (sensorRotation == Surface.ROTATION_270) Surface.ROTATION_270 else Surface.ROTATION_90
        VideoOrientation.AUTO -> sensorRotation ?: displayRotation
    }

    /** Requested orientation of the camera screen for a mode. AUTO respects the system rotation lock. */
    fun screenOrientation(mode: VideoOrientation): Int = when (mode) {
        VideoOrientation.AUTO -> ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        VideoOrientation.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        VideoOrientation.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    fun isLandscape(rotation: Int): Boolean = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
}

/** All video settings, applied when the camera opens and to widget / notification-started recordings. */
data class VideoSettings(
    val quality: VideoQuality = VideoQuality.FHD,
    val front: Boolean = false,
    val aspect: VideoAspect = VideoAspect.RATIO_16_9,
    val orientation: VideoOrientation = VideoOrientation.AUTO,
    /** Turn the torch on by default where the camera has a flash. */
    val torch: Boolean = false,
)

/** Minimal key-value store so settings persistence can be unit tested without Android. */
interface SettingsStore {
    fun getString(key: String): String?
    fun getBoolean(key: String, default: Boolean): Boolean
    fun putString(key: String, value: String)
    fun putBoolean(key: String, value: Boolean)
}

private class SharedPrefsStore(private val p: SharedPreferences) : SettingsStore {
    override fun getString(key: String) = p.getString(key, null)
    override fun getBoolean(key: String, default: Boolean) = p.getBoolean(key, default)
    override fun putString(key: String, value: String) { p.edit().putString(key, value).apply() }
    override fun putBoolean(key: String, value: Boolean) { p.edit().putBoolean(key, value).apply() }
}

/** Video preferences, stored locally in the same SharedPreferences file as 1.0.4 (keys unchanged). */
object VideoPrefs {
    private const val PREFS = "bvvr_video"
    const val KEY_QUALITY = "quality"
    const val KEY_FRONT = "front_camera"
    const val KEY_ASPECT = "aspect_ratio"
    const val KEY_ORIENTATION = "orientation"
    const val KEY_TORCH = "torch_default"

    fun store(context: Context): SettingsStore = storeFor(context, PREFS)

    /** A [SettingsStore] over any app-private SharedPreferences file. */
    fun storeFor(context: Context, name: String): SettingsStore =
        SharedPrefsStore(context.getSharedPreferences(name, Context.MODE_PRIVATE))

    fun read(store: SettingsStore) = VideoSettings(
        quality = VideoQuality.parse(store.getString(KEY_QUALITY)),
        front = store.getBoolean(KEY_FRONT, false),
        aspect = VideoAspect.parse(store.getString(KEY_ASPECT)),
        orientation = VideoOrientation.parse(store.getString(KEY_ORIENTATION)),
        torch = store.getBoolean(KEY_TORCH, false),
    )

    fun write(store: SettingsStore, s: VideoSettings) {
        store.putString(KEY_QUALITY, s.quality.name)
        store.putBoolean(KEY_FRONT, s.front)
        store.putString(KEY_ASPECT, s.aspect.name)
        store.putString(KEY_ORIENTATION, s.orientation.name)
        store.putBoolean(KEY_TORCH, s.torch)
    }

    fun read(context: Context): VideoSettings = read(store(context))

    fun quality(context: Context): VideoQuality = read(context).quality
    fun setQuality(context: Context, q: VideoQuality) = store(context).putString(KEY_QUALITY, q.name)

    fun front(context: Context): Boolean = read(context).front
    fun setFront(context: Context, front: Boolean) = store(context).putBoolean(KEY_FRONT, front)

    fun aspect(context: Context): VideoAspect = read(context).aspect
    fun setAspect(context: Context, a: VideoAspect) = store(context).putString(KEY_ASPECT, a.name)

    fun orientation(context: Context): VideoOrientation = read(context).orientation
    fun setOrientation(context: Context, o: VideoOrientation) = store(context).putString(KEY_ORIENTATION, o.name)

    fun torch(context: Context): Boolean = read(context).torch
    fun setTorch(context: Context, on: Boolean) = store(context).putBoolean(KEY_TORCH, on)
}
