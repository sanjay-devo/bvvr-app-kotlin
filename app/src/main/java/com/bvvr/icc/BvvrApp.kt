package com.bvvr.icc

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.bvvr.icc.data.AppDatabase
import com.bvvr.icc.data.RecordingRepository
import com.bvvr.icc.player.AudioPlayer
import com.bvvr.icc.recorder.RecordingService
import com.bvvr.icc.widget.BvvrWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class BvvrApp : Application() {

    /** Outlives screens and the service, so saves are never cut short. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    lateinit var database: AppDatabase
        private set
    lateinit var repository: RecordingRepository
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        val processStart = System.currentTimeMillis()
        database = AppDatabase.create(this)
        repository = RecordingRepository(database.recordingDao())
        AudioPlayer.init(this)
        createNotificationChannel()

        appScope.launch { repository.recover(processStart) }
        BvvrWidget.updateAll(this) // a fresh process is never recording; clear any stale widget state
        // Playback continues in the background through PlaybackService (1.0.2).
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            RecordingService.CHANNEL_ID,
            getString(R.string.notif_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notif_channel_desc)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    companion object {
        lateinit var instance: BvvrApp
            private set
    }
}
