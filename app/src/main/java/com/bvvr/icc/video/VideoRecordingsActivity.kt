package com.bvvr.icc.video

import android.os.Bundle
import android.view.View
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.bvvr.icc.databinding.ActivityVideoRecordingsBinding
import com.bvvr.icc.util.applySystemInsets
import kotlinx.coroutines.launch

/** Video history, like the audio Recordings list. */
class VideoRecordingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityVideoRecordingsBinding
    private val viewModel: VideoListViewModel by viewModels { VideoListViewModel.Factory }
    private lateinit var adapter: VideoAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityVideoRecordingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemInsets()
        binding.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }

        adapter = VideoAdapter(lifecycleScope) { VideoDetailsActivity.open(this, it.id) }
        adapter.expandedIds.addAll(savedInstanceState?.getLongArray(KEY_EXPANDED)?.toList().orEmpty())
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.videos.collect { list ->
                    if (list == null) return@collect
                    adapter.submitList(list)
                    binding.emptyState.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
                    binding.list.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
                }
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
