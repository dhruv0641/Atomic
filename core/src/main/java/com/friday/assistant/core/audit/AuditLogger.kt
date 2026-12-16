package com.friday.assistant.core.audit

import kotlinx.coroutines.flow.Flow

interface AuditLogger {
    fun observeRecent(limit: Int = 100): Flow<List<AuditEvent>>
    suspend fun log(event: AuditEvent)
    suspend fun clearAll()
}
