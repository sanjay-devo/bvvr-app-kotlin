package com.bvvr.icc.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import com.bvvr.icc.R
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

/** Which Profile → Privacy switch a notification or toast belongs to. */
enum class NotifCategory { AUDIO, VIDEO, OTHER }

/** What a notification is about. */
enum class NotifEvent {
    /** Idle "Auto record armed — next at …" (foreground service waiting for an automatic start). */
    ARMED,
    /** The microphone / camera foreground-service notification while a recording is actually running. */
    RECORDING,
    /** "Auto record started — tap to open". */
    STARTED,
    /** An automatic start could not happen (permission, storage, microphone busy, camera in use …). */
    FAILURE,
    /** A scheduled start that needs a tap ("Start" button) because Android blocked it in the background. */
    SCHEDULED,
    /** A second notification for something that already has one (e.g. a start notice next to the recording notification). */
    DUPLICATE,
    /** "Tap to re-arm Auto record" after a reboot / update. */
    REARM,
    /** The media-playback foreground-service notification (player controls). */
    PLAYBACK,
}

/** Stable notification ids, one per type. Updates of a type always reuse its id (never a second notify). */
object NotifIds {
    const val AUDIO_FGS = 1001 // RecordingService: armed and recording share it (one service, one notification)
    const val VIDEO_FGS = 1002 // VideoRecordingService: armed and recording share it
    const val PLAYBACK = 2002
    const val AUDIO_ALERT = 3003 // scheduled / failure alerts for audio (newest replaces the previous one)
    const val VIDEO_ALERT = 3004
    const val AUDIO_STARTED = 3111 // legacy (≤ 1.0.7) — never posted since 1.0.8, only cancelled
    const val VIDEO_STARTED = 3112
    const val REARM = 3120
}

/** Every notification BVVR can post, with the media it belongs to and its stable id. */
enum class NotifKind(val event: NotifEvent, val media: NotifCategory?, val id: Int) {
    AUDIO_ARMED(NotifEvent.ARMED, NotifCategory.AUDIO, NotifIds.AUDIO_FGS),
    AUDIO_RECORDING(NotifEvent.RECORDING, NotifCategory.AUDIO, NotifIds.AUDIO_FGS),
    AUDIO_STARTED(NotifEvent.STARTED, NotifCategory.AUDIO, NotifIds.AUDIO_STARTED),
    AUDIO_FAILURE(NotifEvent.FAILURE, NotifCategory.AUDIO, NotifIds.AUDIO_ALERT),
    AUDIO_SCHEDULED(NotifEvent.SCHEDULED, NotifCategory.AUDIO, NotifIds.AUDIO_ALERT),
    AUDIO_DUPLICATE(NotifEvent.DUPLICATE, NotifCategory.AUDIO, NotifIds.AUDIO_FGS),
    AUDIO_PLAYBACK(NotifEvent.PLAYBACK, NotifCategory.AUDIO, NotifIds.PLAYBACK),

    VIDEO_ARMED(NotifEvent.ARMED, NotifCategory.VIDEO, NotifIds.VIDEO_FGS),
    VIDEO_RECORDING(NotifEvent.RECORDING, NotifCategory.VIDEO, NotifIds.VIDEO_FGS),
    VIDEO_STARTED(NotifEvent.STARTED, NotifCategory.VIDEO, NotifIds.VIDEO_STARTED),
    VIDEO_FAILURE(NotifEvent.FAILURE, NotifCategory.VIDEO, NotifIds.VIDEO_ALERT),
    VIDEO_SCHEDULED(NotifEvent.SCHEDULED, NotifCategory.VIDEO, NotifIds.VIDEO_ALERT),
    VIDEO_DUPLICATE(NotifEvent.DUPLICATE, NotifCategory.VIDEO, NotifIds.VIDEO_FGS),

    /** Not tied to one recorder: only "Hide Other Notifications" controls it. */
    REARM(NotifEvent.REARM, null, NotifIds.REARM),
    ;

    /**
     * The switches that hide it — any one of them ON hides it.
     * - Recording / playback / duplicate: their media switch (Audio or Video).
     * - Auto record & scheduler messages (armed, started, failure, scheduled): their media switch
     *   AND "Hide Other" (they are scheduler / auto-record / failure messages too).
     * - Re-arm: "Hide Other" only.
     */
    val categories: Set<NotifCategory>
        get() = when (event) {
            NotifEvent.RECORDING, NotifEvent.PLAYBACK, NotifEvent.DUPLICATE -> setOfNotNull(media)
            NotifEvent.ARMED, NotifEvent.STARTED, NotifEvent.FAILURE, NotifEvent.SCHEDULED -> setOfNotNull(media, NotifCategory.OTHER)
            NotifEvent.REARM -> setOf(NotifCategory.OTHER)
        }

    /**
     * Foreground-service notifications Android makes mandatory (startForeground() must get one):
     * - RECORDING: the microphone / camera notification while a recording is really running;
     * - ARMED (1.0.9): the idle armed Auto record service. It is the only legal way for Android 11-16
     *   to let BVVR start the microphone / camera later from the background (alarm, charger), so it
     *   keeps running while its switch is ON — its notification is then minimised (silent, MIN,
     *   secret on the lock screen, no icon / badge), never suppressed (that would stop auto record).
     * Everything else (including the playback service, which BVVR does not run when hidden) can be
     * suppressed.
     */
    val mandatory: Boolean get() = event == NotifEvent.RECORDING || event == NotifEvent.ARMED

    companion object {
        fun armed(video: Boolean) = if (video) VIDEO_ARMED else AUDIO_ARMED
        fun recording(video: Boolean) = if (video) VIDEO_RECORDING else AUDIO_RECORDING
        fun started(video: Boolean) = if (video) VIDEO_STARTED else AUDIO_STARTED
        fun failure(video: Boolean) = if (video) VIDEO_FAILURE else AUDIO_FAILURE
        fun scheduled(video: Boolean) = if (video) VIDEO_SCHEDULED else AUDIO_SCHEDULED
    }
}

/** What the gate does with one notification. */
enum class NotifTreatment {
    /** Post normally. */
    SHOW,
    /** Mandatory FGS notification of a running recording while its switch is ON: the single, silent, minimal form. */
    MINIMIZE,
    /** Not posted at all (and cancelled if it is showing). */
    SUPPRESS,
}

/** The three Profile → Privacy switches. Pure data, so the gate is unit-testable. */
data class NotifPrivacySettings(
    val hideAudio: Boolean = false,
    val hideVideo: Boolean = false,
    val hideOther: Boolean = false,
) {
    fun hides(category: NotifCategory): Boolean = when (category) {
        NotifCategory.AUDIO -> hideAudio
        NotifCategory.VIDEO -> hideVideo
        NotifCategory.OTHER -> hideOther
    }

    val allHidden: Boolean get() = hideAudio && hideVideo && hideOther

    fun hides(kind: NotifKind): Boolean = kind.categories.any { hides(it) }

    /**
     * The gate.
     * - DUPLICATE is never posted: an update reuses the existing notification id instead.
     * - [fgsShowing] = the recording's own foreground notification is already up: a "started" notice
     *   would be a second notification for the same recording, so it is a duplicate and not posted.
     * - A hidden mandatory recording notification is minimised (Android requires it); every other
     *   hidden notification is not posted at all.
     */
    fun treatment(kind: NotifKind, fgsShowing: Boolean = false): NotifTreatment = when {
        kind.event == NotifEvent.DUPLICATE -> NotifTreatment.SUPPRESS
        kind.event == NotifEvent.STARTED && fgsShowing -> NotifTreatment.SUPPRESS
        !hides(kind) -> NotifTreatment.SHOW
        kind.mandatory -> NotifTreatment.MINIMIZE
        else -> NotifTreatment.SUPPRESS
    }

    fun allows(kind: NotifKind, fgsShowing: Boolean = false): Boolean = treatment(kind, fgsShowing) != NotifTreatment.SUPPRESS

    /** Toast gate: a toast of a hidden category is not shown. */
    fun allowsToast(category: NotifCategory): Boolean = !hides(category)

    /**
     * 1.0.9: the idle armed foreground service always may run (its notification is mandatory and is
     * only minimised when hidden). 1.0.8 returned false here with a switch ON, which disarmed the
     * service and made every background auto start impossible on Android 11-16.
     */
    fun allowsArmedService(video: Boolean): Boolean = treatment(NotifKind.armed(video)) != NotifTreatment.SUPPRESS

    /** The armed notification is shown in its minimal private form (its switch is ON). */
    fun armedMinimised(video: Boolean): Boolean = treatment(NotifKind.armed(video)) == NotifTreatment.MINIMIZE

    /** The playback foreground service (and its notification) only runs while Audio notifications are shown. */
    fun allowsPlaybackService(): Boolean = treatment(NotifKind.AUDIO_PLAYBACK) == NotifTreatment.SHOW
}

/**
 * 1.0.8: the single notification / toast gate (BvvrNotifier). Every non-mandatory notify() goes
 * through [post], every recording foreground-service notification through [decorate], and every
 * background / recording toast through [toast]. Settings are read from storage at post time, so a
 * switch change applies immediately without a restart.
 *
 * - A hidden notification is NOT POSTED (not merely silenced), and an already-shown one is cancelled.
 * - The only notifications that can exist with a switch ON are the foreground-service ones Android
 *   makes mandatory: a running microphone / camera recording, and (1.0.9) the idle armed Auto record
 *   service while an automatic start is scheduled. Both use the single silent minimal "BVVR" form on
 *   the service's own id, in the IMPORTANCE_MIN private channel (no status-bar icon, no sound, no
 *   badge, hidden on the lock screen). If the user turns BVVR notifications off in Android settings
 *   (POST_NOTIFICATIONS denied) even that is not shown, and recording still works.
 *
 * Settings live in the existing "bvvr_prefs" SharedPreferences; all default to OFF.
 */
object NotificationPrivacy {
    const val PREFS = "bvvr_prefs"
    const val KEY_HIDE_AUDIO = "notif_hide_audio"
    const val KEY_HIDE_VIDEO = "notif_hide_video"
    const val KEY_HIDE_OTHER = "notif_hide_other"
    const val CHANNEL_PRIVATE = "bvvr_private"
    // Channel ids are unchanged from earlier versions so the user's channel settings are kept.
    const val CHANNEL_RECORDING = "recording"
    const val CHANNEL_VIDEO = "video_recording"
    const val CHANNEL_SCHEDULE = "bvvr_schedule"
    const val CHANNEL_ARMED = "bvvr_autorec_armed"
    const val CHANNEL_PLAYBACK = "bvvr_playback"

    private val FGS_EVENTS = setOf(NotifEvent.RECORDING, NotifEvent.ARMED, NotifEvent.PLAYBACK, NotifEvent.DUPLICATE)
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val channelsCreated = AtomicBoolean(false)

    fun load(context: Context): NotifPrivacySettings =
        read(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE))

    /** Missing keys (1.0.6 and older installs) read as "shown". */
    fun read(p: SharedPreferences) = NotifPrivacySettings(
        hideAudio = p.getBoolean(KEY_HIDE_AUDIO, false),
        hideVideo = p.getBoolean(KEY_HIDE_VIDEO, false),
        hideOther = p.getBoolean(KEY_HIDE_OTHER, false),
    )

    fun write(p: SharedPreferences, category: NotifCategory, hidden: Boolean): Boolean =
        p.edit().putBoolean(key(category), hidden).commit()

    fun key(category: NotifCategory) = when (category) {
        NotifCategory.AUDIO -> KEY_HIDE_AUDIO
        NotifCategory.VIDEO -> KEY_HIDE_VIDEO
        NotifCategory.OTHER -> KEY_HIDE_OTHER
    }

    /** Saves one switch (synchronously, survives a process kill) and applies it at once. */
    fun setHidden(context: Context, category: NotifCategory, hidden: Boolean) {
        write(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE), category, hidden)
        applyNow(context.applicationContext)
    }

    fun treatment(context: Context, kind: NotifKind, fgsShowing: Boolean = false): NotifTreatment =
        load(context).treatment(kind, fgsShowing)

    fun allows(context: Context, kind: NotifKind, fgsShowing: Boolean = false): Boolean =
        load(context).allows(kind, fgsShowing)

    /**
     * Cancels every already-shown notification whose type is now hidden and lets running services
     * re-post (or drop) their foreground notification.
     */
    fun applyNow(context: Context) {
        cancelSuppressed(context)
        main.post { listeners.forEach { runCatching { it() } } }
    }

    /** Called on app start too, so the switches hold across restarts; also clears legacy leftovers. */
    fun cancelSuppressed(context: Context) {
        val s = load(context)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        NotifKind.entries
            // Foreground-service ids (recording / armed / playback, and DUPLICATE which shares the
            // recorder's id) belong to running services and are never cancelled from here.
            .filter { it.event !in FGS_EVENTS }
            .filter { it.event == NotifEvent.STARTED || s.treatment(it) == NotifTreatment.SUPPRESS }
            .forEach { runCatching { nm.cancel(it.id) } }
    }

    /** Running services register to refresh their foreground notification when a switch changes. */
    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    /**
     * Posts a regular (non-foreground-service) notification on its stable id, or — when the gate
     * says SUPPRESS — posts nothing and cancels whatever is showing on that id.
     * Returns true when it was posted.
     */
    fun post(context: Context, n: Notification, kind: NotifKind, fgsShowing: Boolean = false): Boolean {
        require(!kind.mandatory) { "Foreground-service notifications go through startForeground / decorate" }
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        return try {
            if (treatment(context, kind, fgsShowing) == NotifTreatment.SUPPRESS) {
                // Hidden: cancel what shows on that id — but a duplicate shares the running
                // recording's id, and that mandatory notification must stay.
                if (kind.event !in FGS_EVENTS) nm.cancel(kind.id)
                false
            } else {
                ensureChannels(context)
                nm.notify(kind.id, n)
                true
            }
        } catch (_: SecurityException) {
            false // POST_NOTIFICATIONS denied: nothing can be shown.
        }
    }

    fun cancel(context: Context, kind: NotifKind) {
        if (kind.event in FGS_EVENTS) return // owned by a running foreground service
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(kind.id) }
    }

    /**
     * Toast gate: shows the toast only when its category's switch is OFF. Background / recording
     * toasts (services, receivers, widgets, Auto record, scheduler) all go through here.
     */
    fun toast(context: Context, category: NotifCategory, @StringRes res: Int, long: Boolean = false) {
        if (!load(context).allowsToast(category)) return
        val show = { runCatching { Toast.makeText(context.applicationContext, res, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show() } }
        if (Looper.myLooper() == Looper.getMainLooper()) show() else main.post { show() }
    }

    fun toast(context: Context, category: NotifCategory, text: CharSequence) {
        if (!load(context).allowsToast(category)) return
        val show = { runCatching { Toast.makeText(context.applicationContext, text, Toast.LENGTH_SHORT).show() } }
        if (Looper.myLooper() == Looper.getMainLooper()) show() else main.post { show() }
    }

    /**
     * Applies the gate to a recording foreground-service notification builder (call it last).
     * SHOW leaves it untouched. MINIMIZE (switch ON) strips it to the minimum Android allows: this
     * notification is MANDATORY while the microphone / camera records (startForeground with type
     * microphone / camera) and is never removed — it is the one notification that can still appear
     * with a switch ON, and only for as long as the recording runs.
     */
    fun decorate(context: Context, b: NotificationCompat.Builder, kind: NotifKind): NotificationCompat.Builder {
        if (treatment(context, kind) == NotifTreatment.SHOW) return b
        return minimal(context, b)
    }

    /** The single silent minimal "BVVR" form of a foreground-service notification. */
    fun minimal(context: Context, b: NotificationCompat.Builder): NotificationCompat.Builder {
        ensureChannels(context)
        return b.setChannelId(CHANNEL_PRIVATE)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(context.getString(R.string.notif_private_text))
            .setSubText(null)
            .setStyle(null)
            .setTicker(null)
            .setUsesChronometer(false)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setPublicVersion(null)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
            .also { it.clearActions() }
    }

    /** Creates every BVVR channel once per process (createNotificationChannel is idempotent anyway). */
    fun ensureChannels(context: Context) {
        if (!channelsCreated.compareAndSet(false, true)) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val private = NotificationChannel(
            CHANNEL_PRIVATE, context.getString(R.string.notif_private_channel), NotificationManager.IMPORTANCE_MIN,
        ).apply {
            description = context.getString(R.string.notif_private_channel_desc)
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }
        fun channel(id: String, @StringRes name: Int, @StringRes desc: Int, importance: Int, badge: Boolean = false) =
            NotificationChannel(id, context.getString(name), importance).apply {
                description = context.getString(desc)
                setShowBadge(badge)
            }
        val all = listOf(
            private,
            channel(CHANNEL_RECORDING, R.string.notif_channel, R.string.notif_channel_desc, NotificationManager.IMPORTANCE_LOW),
            channel(CHANNEL_VIDEO, R.string.video_notif_channel, R.string.video_notif_channel_desc, NotificationManager.IMPORTANCE_LOW),
            channel(CHANNEL_SCHEDULE, R.string.schedule_channel, R.string.schedule_channel_desc, NotificationManager.IMPORTANCE_HIGH, badge = true),
            channel(CHANNEL_ARMED, R.string.autorec_armed_channel, R.string.autorec_armed_channel_desc, NotificationManager.IMPORTANCE_MIN),
            channel(CHANNEL_PLAYBACK, R.string.playback_channel, R.string.playback_channel_desc, NotificationManager.IMPORTANCE_LOW),
        )
        runCatching { nm.createNotificationChannels(all) }
    }

    /** Test hook: forget that channels were created (a new process). */
    fun resetForTest() {
        channelsCreated.set(false)
        listeners.clear()
    }
}
