package com.friday.assistant.memory

import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.logging.SecretRedactor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class AuditLoggerImpl(
    private val auditLogDao: AuditLogDao,
    private val isPrivateMode: suspend () -> Boolean = { false }
) : AuditLogger {

    override fun observeRecent(limit: Int): Flow<List<AuditEvent>> =
        auditLogDao.observeRecent(limit).map { rows ->
            rows.map { it.toDomain() }
        }

    override suspend fun log(event: AuditEvent) {
        if (isPrivateMode() && event.category.uppercase() in PRIVATE_SUPPRESSED_CATEGORIES) {
            return
        }
        auditLogDao.insert(
            AuditLogEntity(
                timestampMs = event.timestampMs,
                category = SecretRedactor.redact(event.category),
                action = SecretRedactor.redact(event.action),
                summary = SecretRedactor.redact(event.summary),
                riskLevel = event.riskLevel.name,
                outcome = SecretRedactor.redact(event.outcome)
            )
        )
    }

    override suspend fun clearAll() {
        auditLogDao.deleteAll()
    }

    companion object {
        private val PRIVATE_SUPPRESSED_CATEGORIES = setOf("MEMORY", "VOICE", "CONVERSATION")
    }
}
