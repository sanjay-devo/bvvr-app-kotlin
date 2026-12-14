package com.bvvr.icc.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.bvvr.icc.R
import java.util.concurrent.CopyOnWriteArraySet

/** Which Profile → Privacy toggle a notification belongs to. */
enum class NotifCategory { AUDIO, VIDEO, OTHER }

/**
 * Every notification BVVR posts, with its toggle and whether Android makes it mandatory.
 * [mandatory] = it is a foreground-service notification (microphone / camera / media playback):
 * Android requires it while the service runs, so it can only be minimised, never removed.
 * [id] is the notification id for the suppressible ones (used to cancel what is already shown).
 */
enum class NotifKind(val category: NotifCategory, val mandatory: Boolean, val id: Int = 0) {
    AUDIO_RECORDING(NotifCategory.AUDIO, mandatory = true),
    AUDIO_ARMED(NotifCategory.AUDIO, mandatory = true),
    AUDIO_PLAYBACK(NotifCategory.AUDIO, mandatory = true),
    AUDIO_AUTO_STARTED(NotifCategory.AUDIO, mandatory = false, id = 3111),
    AUDIO_SCHEDULE_ALERT(NotifCategory.AUDIO, mandatory = false, id = 3003),

    VIDEO_RECORDING(NotifCategory.VIDEO, mandatory = true),
    VIDEO_ARMED(NotifCategory.VIDEO, mandatory = true),
    VIDEO_AUTO_STARTED(NotifCategory.VIDEO, mandatory = false, id = 3112),
    VIDEO_SCHEDULE_ALERT(NotifCategory.VIDEO, mandatory = false, id = 3004),

    /** "Tap to re-arm Auto record" after a reboot / update — not tied to one recorder. */
    REARM(NotifCategory.OTHER, mandatory = false, id = 3120),
}

/** What the policy does with one notification. */
enum class NotifTreatment { SHOW, MINIMIZE, SUPPRESS }

/** The three Profile → Privacy toggles. Pure data, so the policy is unit-testable. */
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

    fun treatment(kind: NotifKind): NotifTreatment = when {
        !hides(kind.category) -> NotifTreatment.SHOW
        kind.mandatory -> NotifTreatment.MINIMIZE // Android requires it: silent, collapsed, no details
        else -> NotifTreatment.SUPPRESS
    }
}

/**
 * 1.0.7: the single notification visibility policy. Every place that posts a notification goes
 * through [post] (regular notifications) or [decorate] (foreground-service notifications).
 *
 * - Suppressible notifications of a hidden category are not posted, and already-shown ones are cancelled.
 * - Mandatory foreground-service notifications cannot be hidden on Android (8+): when their category
 *   is hidden they are replaced by the most discreet form allowed — a silent, minimum-importance
 *   "BVVR" notification with no title, timer, file name, camera details or buttons, hidden on the
 *   lock screen and with no badge. Recording, Auto record and service lifecycles are untouched.
 *   The system microphone / camera privacy indicator is controlled by Android and stays.
 *
 * Settings live in the existing "bvvr_prefs" SharedPreferences; all default to off (1.0.6 behaviour).
 */
object NotificationPrivacy {
    const val PREFS = "bvvr_prefs"
    const val KEY_HIDE_AUDIO = "notif_hide_audio"
    const val KEY_HIDE_VIDEO = "notif_hide_video"
    const val KEY_HIDE_OTHER = "notif_hide_other"
    const val CHANNEL_PRIVATE = "bvvr_private"

    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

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

    /** Saves one toggle (synchronously, survives a process kill) and applies it at once. */
    fun setHidden(context: Context, category: NotifCategory, hidden: Boolean) {
        write(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE), category, hidden)
        applyNow(context.applicationContext)
    }

    fun treatment(context: Context, kind: NotifKind): NotifTreatment = load(context).treatment(kind)

    /**
     * Cancels every already-shown suppressible notification whose category is hidden and asks the
     * running services to re-post their foreground notification in the right form.
     */
    fun applyNow(context: Context) {
        cancelSuppressed(context)
        main.post { listeners.forEach { runCatching { it() } } }
    }

    /** Called on app start too, so the policy holds after restarts. */
    fun cancelSuppressed(context: Context) {
        val s = load(context)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        NotifKind.entries
            .filter { !it.mandatory && it.id != 0 && s.treatment(it) == NotifTreatment.SUPPRESS }
            .forEach { runCatching { nm.cancel(it.id) } }
    }

    /** Running services register to refresh their foreground notification when a toggle changes. */
    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    /** Posts a regular (suppressible) notification, or cancels it when its category is hidden. */
    fun post(context: Context, id: Int, n: Notification, kind: NotifKind) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        try {
            if (treatment(context, kind) == NotifTreatment.SUPPRESS) nm.cancel(id) else nm.notify(id, n)
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS denied: nothing can be shown.
        }
    }

    /**
     * Applies the policy to a foreground-service notification builder (call it last, after every
     * other setter). SHOW leaves it untouched; MINIMIZE strips it to the minimum Android allows.
     */
    fun decorate(context: Context, b: NotificationCompat.Builder, kind: NotifKind): NotificationCompat.Builder {
        if (treatment(context, kind) == NotifTreatment.SHOW) return b
        ensurePrivateChannel(context)
        return b.setChannelId(CHANNEL_PRIVATE)
            .setSmallIcon(R.drawable.ic_notification)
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

    /** Platform-builder variant (PlaybackService uses android.app.Notification.Builder). */
    fun minimalPlatform(context: Context, b: Notification.Builder): Notification.Builder {
        ensurePrivateChannel(context)
        return b.setChannelId(CHANNEL_PRIVATE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(context.getString(R.string.notif_private_text))
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_SECRET)
    }

    fun ensurePrivateChannel(context: Context) {
        val channel = NotificationChannel(
            CHANNEL_PRIVATE, context.getString(R.string.notif_private_channel), NotificationManager.IMPORTANCE_MIN,
        ).apply {
            description = context.getString(R.string.notif_private_channel_desc)
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }
        context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }
}
