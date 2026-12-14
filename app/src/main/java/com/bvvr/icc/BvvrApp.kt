package com.bvvr.icc

import android.app.Application
import com.bvvr.icc.notify.NotificationPrivacy
import com.bvvr.icc.data.AppDatabase
import com.bvvr.icc.data.RecordingRepository
import com.bvvr.icc.data.VideoRepository
import com.bvvr.icc.player.AudioPlayer
import com.bvvr.icc.schedule.ScheduleManager
import com.bvvr.icc.util.AppTheme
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
    lateinit var videoRepository: VideoRepository
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        AppTheme.apply(this) // manual Light/Dark, default Light
        val processStart = System.currentTimeMillis()
        database = AppDatabase.create(this)
        repository = RecordingRepository(database.recordingDao())
        videoRepository = VideoRepository(this, database.videoDao())
        AudioPlayer.init(this)
        // 1.0.8: every notification channel is created once, in one place (no per-post re-creation).
        NotificationPrivacy.ensureChannels(this)
        NotificationPrivacy.cancelSuppressed(this) // the Privacy switches hold across restarts; clears stale ones

        appScope.launch { repository.recover(processStart) }
        appScope.launch { videoRepository.recover(processStart) }
        ScheduleManager.reschedule(this) // keep auto start / stop armed after restarts
        BvvrWidget.updateAll(this) // a fresh process is never recording; clear any stale widget state
        // Playback continues in the background through PlaybackService (1.0.2).
    }

    companion object {
        lateinit var instance: BvvrApp
            private set
    }
}
