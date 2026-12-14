package com.bvvr.icc.ui

import com.bvvr.icc.notify.NotifCategory
import com.bvvr.icc.notify.NotificationPrivacy
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.bvvr.icc.R
import com.bvvr.icc.databinding.ActivityRecordingsBinding
import com.bvvr.icc.player.AudioPlayer
import com.bvvr.icc.recorder.RecorderController
import com.bvvr.icc.util.applySystemInsets
import kotlinx.coroutines.launch
import java.io.File

class RecordingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityRecordingsBinding
    private val viewModel: RecordingsViewModel by viewModels { RecordingsViewModel.Factory }
    private lateinit var adapter: RecordingAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityRecordingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemInsets()
        binding.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }

        adapter = RecordingAdapter(
            onOpen = { DetailsActivity.open(this, it.id) },
            onPlay = { rec ->
                when {
                    RecorderController.state.value.isActive || com.bvvr.icc.video.VideoRecorderController.state.value.isActive ->
                        NotificationPrivacy.toast(this, NotifCategory.AUDIO, R.string.stop_recording_to_play)
                    !File(rec.filePath).exists() ->
                        Toast.makeText(this, R.string.file_missing, Toast.LENGTH_SHORT).show()
                    !AudioPlayer.toggle(rec.id, rec.filePath) ->
                        NotificationPrivacy.toast(this, NotifCategory.AUDIO, R.string.playback_failed)
                }
            },
        )
        adapter.expandedIds.addAll(savedInstanceState?.getLongArray(KEY_EXPANDED)?.toList().orEmpty())
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.recordings.collect { list ->
                        if (list == null) return@collect
                        adapter.submitList(list)
                        binding.emptyState.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
                        binding.list.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
                    }
                }
                launch { AudioPlayer.state.collect { adapter.playerState = it } }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLongArray(KEY_EXPANDED, adapter.expandedIds.toLongArray())
    }

    companion object {
        private const val KEY_EXPANDED = "expanded"
    }
}
