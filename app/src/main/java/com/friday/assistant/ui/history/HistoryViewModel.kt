package com.friday.assistant.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HistoryViewModel @Inject constructor(
    private val auditLogger: AuditLogger
) : ViewModel() {

    val auditEvents: StateFlow<List<AuditEvent>> = auditLogger
        .observeRecent(limit = 100)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    fun clearAuditLog() {
        viewModelScope.launch {
            auditLogger.clearAll()
        }
    }
}
