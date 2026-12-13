package com.bvvr.icc.video

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.bvvr.icc.BvvrApp
import com.bvvr.icc.data.RenameResult
import com.bvvr.icc.data.VideoEntity
import com.bvvr.icc.data.VideoRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class VideoListViewModel(repository: VideoRepository) : ViewModel() {
    /** null until the first load, so the empty state never flashes. */
    val videos: StateFlow<List<VideoEntity>?> =
        repository.videos.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val recent: StateFlow<List<VideoEntity>?> =
        repository.videos.map { it.take(RECENT_COUNT) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    companion object {
        const val RECENT_COUNT = 3
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer { VideoListViewModel(BvvrApp.instance.videoRepository) }
        }
    }
}

class VideoDetailsViewModel(
    private val repository: VideoRepository,
    savedState: SavedStateHandle,
) : ViewModel() {
    val id: Long = savedState.get<Long>(VideoDetailsActivity.EXTRA_ID) ?: -1L

    val video: StateFlow<VideoEntity?> =
        repository.observe(id).stateIn(viewModelScope, SharingStarted.Eagerly, null)

    suspend fun rename(name: String): RenameResult = repository.rename(id, name)
    suspend fun delete(): Boolean = repository.delete(id)

    /** Saved on the app scope so a note is never lost when the screen closes. */
    fun saveNote(note: String) {
        BvvrApp.instance.appScope.launch { repository.updateNote(id, note) }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer { VideoDetailsViewModel(BvvrApp.instance.videoRepository, createSavedStateHandle()) }
        }
    }
}
