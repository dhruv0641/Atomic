package com.friday.assistant.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.memory.ConversationHistoryEntry
import com.friday.assistant.core.memory.MemoryStore
import com.friday.assistant.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HistoryViewModel @Inject constructor(
    private val auditLogger: AuditLogger,
    private val memoryStore: MemoryStore,
    settingsRepository: SettingsRepository
) : ViewModel() {

    val privateMode: StateFlow<Boolean> = settingsRepository.settings
        .map { it.privateMode }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = false
        )

    val conversationHistory: StateFlow<List<ConversationHistoryEntry>> = memoryStore
        .observeHistory(limit = 200)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    val auditEvents: StateFlow<List<AuditEvent>> = auditLogger
        .observeRecent(limit = 100)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    fun clearConversations() {
        viewModelScope.launch {
            memoryStore.clearHistory()
        }
    }

    fun clearAuditLog() {
        viewModelScope.launch {
            auditLogger.clearAll()
        }
    }
}
