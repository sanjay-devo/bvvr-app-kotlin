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
import com.bvvr.icc.util.Neighbours
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flatMapLatest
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

@OptIn(ExperimentalCoroutinesApi::class)
class VideoDetailsViewModel(
    private val repository: VideoRepository,
    private val savedState: SavedStateHandle,
) : ViewModel() {

    /** The video on screen; changes when the user swipes to the next/previous one (1.0.5, like Audio Details). */
    val currentId: StateFlow<Long> = savedState.getStateFlow(KEY_CURRENT, savedState.get<Long>(VideoDetailsActivity.EXTRA_ID) ?: -1L)
    val id: Long get() = currentId.value

    val video: StateFlow<VideoEntity?> =
        currentId.flatMapLatest { repository.observe(it) }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Same order as the Videos list: newest first. */
    private val all: StateFlow<List<VideoEntity>> =
        repository.videos.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** +1 = next (older), -1 = previous (newer). Returns false when there is no video that way. */
    fun move(direction: Int): Boolean {
        val target = Neighbours.target(all.value.map { it.id }, id, direction) ?: return false
        savedState[KEY_CURRENT] = target
        return true
    }

    fun hasNeighbour(direction: Int): Boolean = Neighbours.target(all.value.map { it.id }, id, direction) != null

    suspend fun rename(name: String): RenameResult = repository.rename(id, name)
    suspend fun delete(): Boolean = repository.delete(id)

    /** Saved on the app scope so a note is never lost when the screen closes or changes video. */
    fun saveNote(videoId: Long, note: String) {
        BvvrApp.instance.appScope.launch { repository.updateNote(videoId, note) }
    }

    companion object {
        private const val KEY_CURRENT = "current_id"
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer { VideoDetailsViewModel(BvvrApp.instance.videoRepository, createSavedStateHandle()) }
        }
    }
}
