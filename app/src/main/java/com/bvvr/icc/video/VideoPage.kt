package com.bvvr.icc.video

import android.content.Intent
import android.content.res.ColorStateList
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.bvvr.icc.R
import com.bvvr.icc.data.VideoEntity
import com.bvvr.icc.databinding.ItemRecentVideoBinding
import com.bvvr.icc.databinding.PageVideoBinding
import com.bvvr.icc.util.ButtonRow
import com.bvvr.icc.util.FileNames
import com.bvvr.icc.util.Format

/** The Video tab on the main screen (replaces "Coming soon"; bottom navigation unchanged). */
class VideoPage(private val activity: AppCompatActivity, private val b: PageVideoBinding) {

    init {
        b.btnOpenCamera.setOnClickListener { activity.startActivity(CameraActivity.intent(activity, autoRecord = false)) }
        b.btnVideoStop.setOnClickListener { VideoRecorderController.stop(activity) }
        b.btnVideoViewAll.setOnClickListener { activity.startActivity(Intent(activity, VideoRecordingsActivity::class.java)) }
    }

    fun render(s: VideoRecorderState) {
        val active = s.isActive
        b.videoStatusText.setText(
            when (s.status) {
                VideoStatus.IDLE -> R.string.status_ready
                VideoStatus.STARTING -> R.string.video_status_starting
                VideoStatus.RECORDING -> R.string.video_status_recording
                VideoStatus.STOPPING -> R.string.video_status_saving
            }
        )
        val dot = ContextCompat.getColor(activity, if (s.isRecording) R.color.semantic_recording else R.color.text_secondary)
        b.videoStatusDot.backgroundTintList = ColorStateList.valueOf(dot)
        b.btnVideoStop.visibility = if (active) View.VISIBLE else View.GONE
        // Side by side with Stop the shorter "Camera" label fits on one line; the row stacks if it still does not.
        b.btnOpenCamera.setText(if (active) R.string.camera_short else R.string.open_camera)
        b.btnOpenCamera.contentDescription = activity.getString(R.string.open_camera)
        ButtonRow.fit(b.videoButtonsRow)
        tick()
    }

    fun tick() {
        b.videoTimer.text = Format.timer(VideoRecorderController.state.value.elapsedMs())
    }

    fun renderRecent(items: List<VideoEntity>?) {
        if (items == null) return
        b.videoRecentList.removeAllViews()
        b.videoRecentCard.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        b.videoRecentEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        b.btnVideoViewAll.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        items.forEachIndexed { index, v ->
            if (index > 0) {
                val divider = View(activity).apply { setBackgroundColor(ContextCompat.getColor(activity, R.color.border)) }
                b.videoRecentList.addView(divider, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))
            }
            val row = ItemRecentVideoBinding.inflate(activity.layoutInflater, b.videoRecentList, false)
            row.name.text = FileNames.displayName(v.fileName)
            row.subtitle.text = "${Format.date(v.startTime)} · ${Format.clock(v.durationMs)}"
            Thumbnails.load(row.thumbnail, v.filePath, activity.lifecycleScope, R.drawable.thumb_bg)
            row.root.setOnClickListener { VideoDetailsActivity.open(activity, v.id) }
            b.videoRecentList.addView(row.root)
        }
    }
}
