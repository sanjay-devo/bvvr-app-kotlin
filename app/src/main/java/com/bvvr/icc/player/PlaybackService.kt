package com.bvvr.icc.player

import android.app.Notification
import com.bvvr.icc.notify.NotifKind
import com.bvvr.icc.notify.NotifTreatment
import com.bvvr.icc.notify.NotificationPrivacy
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.TaskStackBuilder
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.bvvr.icc.R
import com.bvvr.icc.ui.DetailsActivity
import com.bvvr.icc.util.FileNames
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs

/**
 * Foreground "mediaPlayback" service with a MediaSession, so a recording keeps playing when the
 * user presses Home, switches apps or locks the screen. It mirrors [AudioPlayer] and stops itself
 * once nothing is loaded. Playback itself stays in [AudioPlayer].
 */
class PlaybackService : Service() {

    private lateinit var session: MediaSession
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var inForeground = false
    private var lastNotified: Triple<Long, Boolean, String>? = null
    private var lastSessionPos = -1L
    private var lastSessionAt = 0L
    private var lastSessionPlaying: Boolean? = null
    private var noisyRegistered = false

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Headphones unplugged / Bluetooth disconnected: pause instead of blasting the speaker.
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) AudioPlayer.pause()
        }
    }

    override fun onCreate() {
        super.onCreate()
        running = true
        createChannel()
        session = MediaSession(this, "BVVR").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = AudioPlayer.play()
                override fun onPause() = AudioPlayer.pause()
                override fun onStop() = AudioPlayer.release()
                override fun onSeekTo(pos: Long) = AudioPlayer.seekCurrent(pos.toInt())
                override fun onRewind() = AudioPlayer.skipCurrent(-SKIP_MS)
                override fun onFastForward() = AudioPlayer.skipCurrent(SKIP_MS)
                override fun onSkipToPrevious() = AudioPlayer.skipCurrent(-SKIP_MS)
                override fun onSkipToNext() = AudioPlayer.skipCurrent(SKIP_MS)
            })
            isActive = true
        }
        ContextCompat.registerReceiver(
            this, noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        noisyRegistered = true
        scope.launch { AudioPlayer.state.collect { onPlayerState(it) } }
        NotificationPrivacy.addListener(privacyListener)
    }

    /** 1.0.7: a Privacy toggle changed — re-post the playback notification in its new form. */
    private val privacyListener: () -> Unit = {
        val st = AudioPlayer.state.value
        if (st.recordingId >= 0 && AudioPlayer.hasLoaded()) {
            lastNotified = null
            goForeground(buildNotification(st))
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Satisfy startForegroundService() straight away.
        val st = AudioPlayer.state.value
        goForeground(buildNotification(st))
        when (intent?.action) {
            ACTION_PLAY -> AudioPlayer.play()
            ACTION_PAUSE -> AudioPlayer.pause()
            ACTION_REWIND -> AudioPlayer.skipCurrent(-SKIP_MS)
            ACTION_FORWARD -> AudioPlayer.skipCurrent(SKIP_MS)
            ACTION_CLOSE -> AudioPlayer.release()
        }
        if (AudioPlayer.state.value.recordingId < 0 || !AudioPlayer.hasLoaded()) shutdown()
        return START_NOT_STICKY
    }

    private fun onPlayerState(st: PlayerState) {
        if (st.recordingId < 0 || !AudioPlayer.hasLoaded()) {
            shutdown()
            return
        }
        updateSession(st)
        val title = title(st)
        val key = Triple(st.recordingId, st.playing, title)
        if (key != lastNotified) {
            lastNotified = key
            goForeground(buildNotification(st))
        }
    }

    private fun updateSession(st: PlayerState) {
        val now = SystemClock.elapsedRealtime()
        // Only push a new state on play/pause or a jump (seek); normal progress is extrapolated.
        val expected = if (lastSessionPlaying == true) lastSessionPos + (now - lastSessionAt) else lastSessionPos
        if (lastSessionPlaying == st.playing && abs(expected - st.positionMs) < 1500) return
        lastSessionPlaying = st.playing
        lastSessionPos = st.positionMs.toLong()
        lastSessionAt = now
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title(st))
                .putString(MediaMetadata.METADATA_KEY_ARTIST, getString(R.string.app_name))
                .putLong(MediaMetadata.METADATA_KEY_DURATION, st.durationMs.toLong())
                .build()
        )
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_REWIND or
                        PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_STOP
                )
                .setState(
                    if (st.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    st.positionMs.toLong(), if (st.playing) 1f else 0f, now,
                )
                .build()
        )
    }

    private fun title(st: PlayerState): String =
        if (st.path.isEmpty()) getString(R.string.app_name) else FileNames.displayName(File(st.path).name)

    private fun buildNotification(st: PlayerState): Notification {
        val playing = st.playing
        // 1.0.7: Audio hidden — the mandatory media-playback notification becomes the minimal,
        // silent one: no file name, no media controls (so no lock-screen / Quick Settings player).
        if (NotificationPrivacy.treatment(this, NotifKind.AUDIO_PLAYBACK) != NotifTreatment.SHOW) {
            val m = NotificationPrivacy.minimalPlatform(this, Notification.Builder(this, NotificationPrivacy.CHANNEL_PRIVATE))
                .setOngoing(playing)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setDeleteIntent(action(ACTION_CLOSE, 5))
            if (st.recordingId >= 0) {
                val open = Intent(this, DetailsActivity::class.java).putExtra(DetailsActivity.EXTRA_ID, st.recordingId)
                TaskStackBuilder.create(this).addNextIntentWithParentStack(open)
                    .getPendingIntent(6, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                    ?.let { m.setContentIntent(it) }
            }
            return m.build()
        }
        val b = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title(st))
            .setContentText(getString(R.string.app_name))
            .setOngoing(playing)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setDeleteIntent(action(ACTION_CLOSE, 5))
            .addAction(Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_replay_10), getString(R.string.rewind_10),
                action(ACTION_REWIND, 1)).build())
            .addAction(
                if (playing) Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_notif_pause), getString(R.string.pause),
                    action(ACTION_PAUSE, 2)).build()
                else Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_notif_play), getString(R.string.play),
                    action(ACTION_PLAY, 3)).build()
            )
            .addAction(Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_forward_10), getString(R.string.forward_10),
                action(ACTION_FORWARD, 4)).build())
            .addAction(Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_notif_close), getString(R.string.close),
                action(ACTION_CLOSE, 5)).build())
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
        if (st.recordingId >= 0) {
            val open = Intent(this, DetailsActivity::class.java).putExtra(DetailsActivity.EXTRA_ID, st.recordingId)
            TaskStackBuilder.create(this).addNextIntentWithParentStack(open)
                .getPendingIntent(6, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                ?.let { b.setContentIntent(it) }
        }
        return b.build()
    }

    private fun action(action: String, code: Int): PendingIntent = PendingIntent.getService(
        this, code, Intent(this, PlaybackService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun goForeground(n: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIFICATION_ID, n)
            }
            inForeground = true
        } catch (e: Exception) {
            // Foreground not allowed right now: still show the controls.
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, n)
        }
    }

    private fun shutdown() {
        if (inForeground) stopForeground(STOP_FOREGROUND_REMOVE)
        inForeground = false
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        stopSelf()
    }

    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL_ID, getString(R.string.playback_channel), NotificationManager.IMPORTANCE_LOW)
            .apply {
                description = getString(R.string.playback_channel_desc)
                setShowBadge(false)
            }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    override fun onDestroy() {
        NotificationPrivacy.removeListener(privacyListener)
        running = false
        scope.cancel()
        if (noisyRegistered) unregisterReceiver(noisyReceiver)
        session.isActive = false
        session.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_ID = "bvvr_playback"
        private const val NOTIFICATION_ID = 2002
        private const val SKIP_MS = 10_000
        private const val ACTION_PLAY = "com.bvvr.icc.playback.PLAY"
        private const val ACTION_PAUSE = "com.bvvr.icc.playback.PAUSE"
        private const val ACTION_REWIND = "com.bvvr.icc.playback.REWIND"
        private const val ACTION_FORWARD = "com.bvvr.icc.playback.FORWARD"
        private const val ACTION_CLOSE = "com.bvvr.icc.playback.CLOSE"

        @Volatile
        private var running = false

        /** Starts the service when playback begins (always from a user action). */
        fun ensureRunning(context: Context) {
            if (running) return
            try {
                ContextCompat.startForegroundService(context, Intent(context, PlaybackService::class.java))
            } catch (_: Exception) {
            }
        }
    }
}
