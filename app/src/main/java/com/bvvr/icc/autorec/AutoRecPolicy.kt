package com.bvvr.icc.autorec

import android.content.Context
import android.os.Build
import com.bvvr.icc.schedule.ScheduleKind
import com.bvvr.icc.schedule.ScheduleSettings
import com.bvvr.icc.video.SettingsStore
import com.bvvr.icc.video.VideoPrefs

/**
 * 1.0.5 "Auto record" options, one set per recording kind (audio / video), saved locally.
 * Keys match the option names used in the README.
 */
data class AutoRecOptions(
    /** autoRecBootStart: start recording after the phone boots (Android 11+: a Start notification). */
    val bootStart: Boolean = false,
    /** autoRecServiceWakeLock: hold a partial wake lock while recording. */
    val wakeLock: Boolean = false,
    /** autoRecStartOnSystemEvents: after boot / app update / clock change, resume a schedule window in progress. */
    val systemEvents: Boolean = false,
    /** autoRecPowerStart: start when the charger is connected. */
    val powerStart: Boolean = false,
    /** autoRecPowerStop: stop when the charger is disconnected. */
    val powerStop: Boolean = false,
    /** launchActivityOnAutoRecStart: bring BVVR forward (or a tap-to-open notification) when auto record starts. */
    val launchActivity: Boolean = false,
    /** continuousRecording: split into segments and keep going; restart after recoverable errors. */
    val continuous: Boolean = false,
    /** Segment length for continuous recording, minutes (15 / 30 / 60). */
    val segmentMinutes: Int = SegmentPolicy.DEFAULT_MINUTES,
)

object AutoRecPrefs {
    const val KEY_BOOT = "autoRecBootStart"
    const val KEY_WAKELOCK = "autoRecServiceWakeLock"
    const val KEY_SYSTEM_EVENTS = "autoRecStartOnSystemEvents"
    const val KEY_POWER_START = "autoRecPowerStart"
    const val KEY_POWER_STOP = "autoRecPowerStop"
    const val KEY_LAUNCH = "launchActivityOnAutoRecStart"
    const val KEY_CONTINUOUS = "continuousRecording"
    const val KEY_SEGMENT = "continuousSegmentMinutes"

    fun prefsName(kind: ScheduleKind) = if (kind == ScheduleKind.AUDIO) "bvvr_autorec_audio" else "bvvr_autorec_video"

    fun read(s: SettingsStore) = AutoRecOptions(
        bootStart = s.getBoolean(KEY_BOOT, false),
        wakeLock = s.getBoolean(KEY_WAKELOCK, false),
        systemEvents = s.getBoolean(KEY_SYSTEM_EVENTS, false),
        powerStart = s.getBoolean(KEY_POWER_START, false),
        powerStop = s.getBoolean(KEY_POWER_STOP, false),
        launchActivity = s.getBoolean(KEY_LAUNCH, false),
        continuous = s.getBoolean(KEY_CONTINUOUS, false),
        segmentMinutes = SegmentPolicy.normalize(s.getString(KEY_SEGMENT)?.toIntOrNull()),
    )

    fun write(s: SettingsStore, o: AutoRecOptions) {
        s.putBoolean(KEY_BOOT, o.bootStart)
        s.putBoolean(KEY_WAKELOCK, o.wakeLock)
        s.putBoolean(KEY_SYSTEM_EVENTS, o.systemEvents)
        s.putBoolean(KEY_POWER_START, o.powerStart)
        s.putBoolean(KEY_POWER_STOP, o.powerStop)
        s.putBoolean(KEY_LAUNCH, o.launchActivity)
        s.putBoolean(KEY_CONTINUOUS, o.continuous)
        s.putString(KEY_SEGMENT, SegmentPolicy.normalize(o.segmentMinutes).toString())
    }

    fun load(context: Context, kind: ScheduleKind): AutoRecOptions = read(VideoPrefs.storeFor(context, prefsName(kind)))
    fun save(context: Context, kind: ScheduleKind, o: AutoRecOptions) = write(VideoPrefs.storeFor(context, prefsName(kind)), o)
}

/** What started a recording automatically. */
enum class AutoTrigger { SCHEDULE, POWER, BOOT, SYSTEM_EVENT }

/** Why an automatic start did not happen (each has a clear notification). */
enum class AutoFailure { NOT_ARMED, PERMISSION, MIC_BUSY, CAMERA_IN_USE, STORAGE_LOW, START_BLOCKED }

/** Pure decision logic for the armed-service architecture (unit tested). */
object AutoRecPolicy {

    /**
     * The armed foreground service is needed whenever something may start a recording while BVVR
     * is in the background: an Auto start schedule or "start when charging".
     */
    fun shouldArm(schedule: ScheduleSettings, o: AutoRecOptions): Boolean = schedule.startEnabled || o.powerStart

    /**
     * 1.0.8: the idle armed foreground service runs only when Auto record wants it AND its
     * notification is allowed ([armedNotificationAllowed] = the Privacy switches are OFF for it).
     * With the switch ON there is no idle foreground service; AlarmManager drives scheduled starts.
     */
    fun shouldArmService(schedule: ScheduleSettings, o: AutoRecOptions, armedNotificationAllowed: Boolean): Boolean =
        armedNotificationAllowed && shouldArm(schedule, o)

    /**
     * 1.0.8: how a scheduled auto start is woken when no armed service may run.
     * - ALARM_CLOCK_ACTIVITY: exact alarm clock that opens the invisible Auto record screen at the start
     *   time; BVVR is then visible, so the microphone / camera service may start (Android 11-16).
     * - BROADCAST: the classic exact (or inexact) broadcast alarm; used when the armed service runs, or
     *   when exact alarms are not allowed (then the start works only if BVVR is visible or on Android ≤ 10).
     */
    enum class Wake { BROADCAST, ALARM_CLOCK_ACTIVITY }

    /** A scheduled start opened late (phone locked until long after) is not started any more. */
    const val SCHEDULED_START_GRACE_MS = 2 * 60_000L

    fun scheduledStartStillDue(scheduledAt: Long, now: Long): Boolean =
        now >= scheduledAt - 60_000L && now - scheduledAt <= SCHEDULED_START_GRACE_MS

    fun startWake(armedServiceAllowed: Boolean, canExact: Boolean, sdk: Int): Wake = when {
        armedServiceAllowed -> Wake.BROADCAST
        sdk < Build.VERSION_CODES.R -> Wake.BROADCAST // no while-in-use rule: the receiver starts it directly
        canExact -> Wake.ALARM_CLOCK_ACTIVITY
        else -> Wake.BROADCAST
    }

    enum class StartPath {
        /** Record inside the already-running armed service (keeps its while-in-use mic/camera access). */
        ARMED_SERVICE,
        /** Start the recording service directly (app visible, or Android 10 and lower for audio). */
        DIRECT,
        /** Not possible in the background on this Android version: post a notification to tap. */
        NOTIFY,
    }

    /**
     * How an automatic start is carried out.
     * - Armed service running → record there (works with the app closed and screen off, Android 8–16).
     * - App visible → start normally.
     * - Android ≤ 10 (no while-in-use microphone/camera rule; a foreground service counts as a
     *   foreground app for camera access) → direct start.
     * - Otherwise Android blocks a background microphone/camera start: notification.
     * [video] is kept so the rule can differ per kind if Android changes it again.
     */
    @Suppress("UNUSED_PARAMETER")
    fun startPath(sdk: Int, video: Boolean, armedRunning: Boolean, appVisible: Boolean): StartPath = when {
        armedRunning -> StartPath.ARMED_SERVICE
        appVisible -> StartPath.DIRECT
        sdk < Build.VERSION_CODES.R -> StartPath.DIRECT
        else -> StartPath.NOTIFY
    }

    /**
     * Whether a *background* event (boot, app update, sticky restart) may (re)start the armed service
     * itself with real microphone/camera access. From Android 11 a foreground service started from the
     * background does not get while-in-use access, and Android 14+ forbids starting microphone/camera
     * services from BOOT_COMPLETED at all, so there it is re-armed only from a visible screen.
     */
    fun canArmFromBackground(sdk: Int): Boolean = sdk < Build.VERSION_CODES.R
}
