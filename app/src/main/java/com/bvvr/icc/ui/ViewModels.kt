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
import kotlinx.coroutines.flow.SharingStarted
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

class DetailsViewModel(
    private val repository: RecordingRepository,
    savedState: SavedStateHandle,
) : ViewModel() {
    val id: Long = savedState.get<Long>(DetailsActivity.EXTRA_ID) ?: -1L

    val recording: StateFlow<RecordingEntity?> =
        repository.observe(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    suspend fun rename(name: String): RenameResult = repository.rename(id, name)
    suspend fun saveNote(note: String) = repository.updateNote(id, note)
    suspend fun delete(): Boolean = repository.delete(id)

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer { DetailsViewModel(BvvrApp.instance.repository, createSavedStateHandle()) }
        }
    }
}
