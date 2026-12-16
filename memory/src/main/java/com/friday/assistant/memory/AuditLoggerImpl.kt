package com.friday.assistant.memory

import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.logging.SecretRedactor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AuditLoggerImpl @Inject constructor(
    private val auditLogDao: AuditLogDao
) : AuditLogger {

    override fun observeRecent(limit: Int): Flow<List<AuditEvent>> =
        auditLogDao.observeRecent(limit).map { rows ->
            rows.map { it.toDomain() }
        }

    override suspend fun log(event: AuditEvent) {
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
}
