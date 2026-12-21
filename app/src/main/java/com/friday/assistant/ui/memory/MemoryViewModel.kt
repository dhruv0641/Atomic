package com.friday.assistant.ui.memory

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.friday.assistant.core.memory.MemoryCategory
import com.friday.assistant.core.memory.MemoryItem
import com.friday.assistant.core.memory.MemorySource
import com.friday.assistant.core.memory.MemoryStore
import com.friday.assistant.core.memory.MemoryWriteResult
import com.friday.assistant.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class MemoryUiState(
    val privateMode: Boolean = false,
    val memoryEnabled: Boolean = true,
    val memoryLearningEnabled: Boolean = true,
    val memoryRetentionDays: Int = 0,
    val searchQuery: String = "",
    val selectedCategory: MemoryCategory? = null,
    val items: List<MemoryItem> = emptyList(),
    val totalCount: Int = 0,
    val exportedJson: String? = null,
    val statusBanner: String? = null
)

private data class MemoryUiControls(
    val searchQuery: String,
    val selectedCategory: MemoryCategory?,
    val exportedJson: String?,
    val statusBanner: String?
)

@HiltViewModel
class MemoryViewModel @Inject constructor(
    private val memoryStore: MemoryStore,
    private val settingsRepository: SettingsRepository
) : ViewModel() {

    private val searchQueryFlow = MutableStateFlow("")
    private val selectedCategoryFlow = MutableStateFlow<MemoryCategory?>(null)
    private val exportedJsonFlow = MutableStateFlow<String?>(null)
    private val statusBannerFlow = MutableStateFlow<String?>(null)

    private val controlsFlow = combine(
        searchQueryFlow,
        selectedCategoryFlow,
        exportedJsonFlow,
        statusBannerFlow
    ) { query, cat, exportJson, banner ->
        MemoryUiControls(query, cat, exportJson, banner)
    }

    val uiState: StateFlow<MemoryUiState> = combine(
        settingsRepository.settings,
        memoryStore.observeAllMemories(),
        controlsFlow
    ) { settings, allItems, controls ->
        val query = controls.searchQuery.trim()
        val filtered = allItems.filter { item ->
            val catOk = controls.selectedCategory == null || item.category == controls.selectedCategory
            val queryOk = query.isEmpty() ||
                item.key.contains(query, ignoreCase = true) ||
                item.content.contains(query, ignoreCase = true) ||
                item.category.label.contains(query, ignoreCase = true)
            catOk && queryOk
        }
        MemoryUiState(
            privateMode = settings.privateMode,
            memoryEnabled = settings.memoryEnabled,
            memoryLearningEnabled = settings.memoryLearningEnabled,
            memoryRetentionDays = settings.memoryRetentionDays,
            searchQuery = controls.searchQuery,
            selectedCategory = controls.selectedCategory,
            items = filtered,
            totalCount = allItems.size,
            exportedJson = if (settings.privateMode) null else controls.exportedJson,
            statusBanner = controls.statusBanner
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = MemoryUiState()
    )

    init {
        viewModelScope.launch {
            var previous: Boolean? = null
            settingsRepository.settings.collect {
                if (previous != it.privateMode) exportedJsonFlow.value = null
                previous = it.privateMode
            }
        }
    }

    fun setMemoryLearningEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.update { it.copy(memoryLearningEnabled = enabled) } }
    }

    fun setMemoryRetentionDays(days: Int) {
        viewModelScope.launch { settingsRepository.update { it.copy(memoryRetentionDays = days.coerceIn(0, 365)) } }
    }

    fun togglePrivateMode() {
        viewModelScope.launch {
            settingsRepository.update { it.copy(privateMode = !it.privateMode) }
        }
    }

    fun setMemoryEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(memoryEnabled = enabled) }
        }
    }

    fun setSearchQuery(query: String) {
        searchQueryFlow.value = query
    }

    fun selectCategory(category: MemoryCategory?) {
        selectedCategoryFlow.value = category
    }

    fun saveMemory(
        editingId: Long?,
        category: MemoryCategory,
        key: String,
        content: String,
        pinned: Boolean
    ) {
        viewModelScope.launch {
            val result = if (editingId == null) {
                memoryStore.saveFact(
                    key = key,
                    content = content,
                    category = category,
                    source = MemorySource.USER_MANUAL,
                    pinned = pinned
                )
            } else {
                memoryStore.updateMemory(
                    id = editingId,
                    category = category,
                    key = key,
                    content = content,
                    pinned = pinned
                )
            }
            statusBannerFlow.value = when (result) {
                is MemoryWriteResult.Saved -> buildString {
                    append(if (result.wasUpdated) "Updated '${result.item.key}'." else "Saved '${result.item.key}'.")
                    if (result.redactedPii) append(" Sensitive values were automatically redacted.")
                }
                is MemoryWriteResult.Blocked -> result.reason
            }
        }
    }

    fun togglePin(item: MemoryItem) {
        viewModelScope.launch {
            val ok = memoryStore.setPinned(item.id, !item.pinned)
            if (!ok) {
                statusBannerFlow.value = "Disable Private Mode to edit pinned state."
            }
        }
    }

    fun deleteMemory(id: Long) {
        viewModelScope.launch {
            if (memoryStore.deleteMemory(id)) {
                statusBannerFlow.value = "Memory deleted."
            }
        }
    }

    fun wipeAllMemories() {
        viewModelScope.launch {
            memoryStore.wipeAllMemories()
            statusBannerFlow.value = "All stored memories wiped."
        }
    }

    fun exportMemories() {
        viewModelScope.launch {
            exportedJsonFlow.value = memoryStore.exportMemoriesJson()
        }
    }

    fun dismissExport() {
        exportedJsonFlow.value = null
    }

    fun dismissBanner() {
        statusBannerFlow.value = null
    }
}
