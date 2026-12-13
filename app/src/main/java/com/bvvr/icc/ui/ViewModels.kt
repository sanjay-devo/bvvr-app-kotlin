package com.bvvr.icc.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.bvvr.icc.BvvrApp
import com.bvvr.icc.data.RecordingEntity
import com.bvvr.icc.data.RecordingRepository
import com.bvvr.icc.data.RenameResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

class RecordingsViewModel(repository: RecordingRepository) : ViewModel() {
    /** null until the first load, so the empty state never flashes. */
    val recordings: StateFlow<List<RecordingEntity>?> =
        repository.recordings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val recent: StateFlow<List<RecordingEntity>?> =
        repository.recordings.map { it.take(RECENT_COUNT) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    companion object {
        const val RECENT_COUNT = 3
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer { RecordingsViewModel(BvvrApp.instance.repository) }
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class DetailsViewModel(
    private val repository: RecordingRepository,
    private val savedState: SavedStateHandle,
) : ViewModel() {

    /** The recording on screen; changes when the user swipes to the next/previous one. */
    val currentId: StateFlow<Long> = savedState.getStateFlow(KEY_CURRENT, savedState.get<Long>(DetailsActivity.EXTRA_ID) ?: -1L)
    val id: Long get() = currentId.value

    val recording: StateFlow<RecordingEntity?> =
        currentId.flatMapLatest { repository.observe(it) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Same order as the Recordings list: newest first. */
    private val all: StateFlow<List<RecordingEntity>> =
        repository.recordings.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** +1 = next (older), -1 = previous (newer). Returns false when there is no recording that way. */
    fun move(direction: Int): Boolean {
        val list = all.value
        val index = list.indexOfFirst { it.id == id }
        if (index < 0) return false
        val target = list.getOrNull(index + direction) ?: return false
        savedState[KEY_CURRENT] = target.id
        return true
    }

    fun hasNeighbour(direction: Int): Boolean {
        val list = all.value
        val index = list.indexOfFirst { it.id == id }
        return index >= 0 && list.getOrNull(index + direction) != null
    }

    suspend fun rename(name: String): RenameResult = repository.rename(id, name)
    suspend fun delete(): Boolean = repository.delete(id)

    /** Saved on the app scope so a note is never lost when the screen closes or changes recording. */
    fun saveNote(recordingId: Long, note: String) {
        BvvrApp.instance.appScope.launch { repository.updateNote(recordingId, note) }
    }

    companion object {
        private const val KEY_CURRENT = "current_id"
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer { DetailsViewModel(BvvrApp.instance.repository, createSavedStateHandle()) }
        }
    }
}
