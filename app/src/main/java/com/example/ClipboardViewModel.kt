package com.example

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.ClipItem
import com.example.data.ClipRepository
import com.example.data.PromptTemplateEntity
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ClipboardViewModel(private val repository: ClipRepository) : ViewModel() {

    val allClips: StateFlow<List<ClipItem>> = repository.allClips.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val customTemplates: StateFlow<List<PromptTemplateEntity>> =
        (repository.allTemplates ?: emptyFlow()).stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val unsyncedCount: StateFlow<Int> = repository.unsyncedCount.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = 0
    )

    fun saveClip(text: String) {
        if (text.isBlank()) return
        viewModelScope.launch {
            repository.insert(text)
        }
    }

    fun deleteClip(id: Int) {
        viewModelScope.launch {
            repository.deleteById(id)
        }
    }

    fun restoreClip(clip: ClipItem) {
        viewModelScope.launch {
            repository.restoreClip(clip)
        }
    }

    fun deleteAllClips() {
        viewModelScope.launch {
            repository.deleteAll()
        }
    }

    fun deleteAllUnpinned() {
        viewModelScope.launch {
            repository.deleteAllUnpinned()
        }
    }

    fun togglePin(clip: ClipItem) {
        viewModelScope.launch {
            repository.togglePin(clip.id, clip.isPinned)
        }
    }

    fun updateCategory(clipId: Int, category: String) {
        viewModelScope.launch {
            repository.updateCategory(clipId, category)
        }
    }

    fun updateClipText(
        clipId: Int,
        text: String,
        categoryOverride: String? = null,
        onComplete: (String) -> Unit = {}
    ) {
        viewModelScope.launch {
            val result = repository.updateClipText(clipId, text, categoryOverride)
            onComplete(result.getOrElse { it.message ?: "Could not update clip" })
        }
    }

    fun cleanUpDuplicatesAndOld(olderThanMillis: Long, onResult: (Pair<Int, Int>) -> Unit) {
        viewModelScope.launch {
            val result = repository.cleanUpDuplicatesAndOldItems(olderThanMillis)
            onResult(result)
        }
    }

    fun saveCustomTemplate(title: String, category: String, description: String, templateText: String) {
        if (title.isBlank() || templateText.isBlank()) return
        viewModelScope.launch {
            repository.saveCustomTemplate(title, category, description, templateText)
        }
    }

    fun deleteCustomTemplate(id: String) {
        viewModelScope.launch {
            repository.deleteCustomTemplate(id)
        }
    }
}

class ClipboardViewModelFactory(private val repository: ClipRepository) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ClipboardViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return ClipboardViewModel(repository) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
