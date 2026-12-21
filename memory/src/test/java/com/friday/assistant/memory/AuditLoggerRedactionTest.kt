package com.friday.assistant.memory

import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.safety.RiskLevel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AuditLoggerRedactionTest {

    @Test
    fun `audit logger redacts secrets and websocket URLs before storage`() = runTest {
        val inserted = MutableStateFlow<List<AuditLogEntity>>(emptyList())
        val fakeDao = object : AuditLogDao {
            override fun observeRecent(limit: Int): Flow<List<AuditLogEntity>> = inserted
            override suspend fun insert(entity: AuditLogEntity): Long {
                inserted.value = inserted.value + entity
                return 1L
            }
            override suspend fun deleteAll() {
                inserted.value = emptyList()
            }
        }

        val logger = AuditLoggerImpl(fakeDao)
        logger.log(
            AuditEvent(
                category = "PROVIDERS",
                action = "CONNECT",
                summary = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=AIzaSySecret1234567890",
                riskLevel = RiskLevel.LOW,
                outcome = "Bearer sk-proj-secret9876543210"
            )
        )

        val privateLogger = AuditLoggerImpl(fakeDao) { true }
        listOf("PROVIDERS", "TOOLS", "MEMORY", "VOICE", "SECURITY", "PLUGINS").forEach {
            privateLogger.log(AuditEvent(category = it, action = "PRIVATE", summary = "Never persist", riskLevel = RiskLevel.LOW, outcome = "SUCCESS"))
        }
        val stored = inserted.first().single()
        assertFalse(stored.summary.contains("AIzaSySecret1234567890"))
        assertFalse(stored.summary.contains("BidiGenerateContent"))
        assertFalse(stored.outcome.contains("sk-proj-secret9876543210"))
        assertEquals("Bearer [REDACTED]", stored.outcome)
    }
}
