package com.friday.assistant.core.audit

import com.friday.assistant.core.safety.RiskLevel

data class AuditEvent(
    val id: Long = 0L,
    val timestampMs: Long = System.currentTimeMillis(),
    val category: String,
    val action: String,
    val summary: String,
    val riskLevel: RiskLevel,
    val outcome: String
)
