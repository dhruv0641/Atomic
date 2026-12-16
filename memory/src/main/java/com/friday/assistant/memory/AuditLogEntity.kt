package com.friday.assistant.memory

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.safety.RiskLevel

@Entity(tableName = "audit_logs")
data class AuditLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val timestampMs: Long,
    val category: String,
    val action: String,
    val summary: String,
    val riskLevel: String,
    val outcome: String
) {
    fun toDomain(): AuditEvent = AuditEvent(
        id = id,
        timestampMs = timestampMs,
        category = category,
        action = action,
        summary = summary,
        riskLevel = runCatching { RiskLevel.valueOf(riskLevel) }.getOrDefault(RiskLevel.HIGH),
        outcome = outcome
    )
}
