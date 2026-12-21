package com.friday.assistant

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.memory.MemoryStore
import com.friday.assistant.core.memory.MemoryWriteResult
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.settings.SettingsRepository
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrivateModeBoundaryInstrumentedTest {
    @Test fun productionBindingsBlockNetworkMemoryHistoryAndAllAuditCategories(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val deps = EntryPointAccessors.fromApplication(context, PrivacyBoundaryDependencies::class.java)
        val settings = deps.settingsRepository()
        val original = settings.settings.first()
        val marker = "PRIVATE_BOUNDARY_${java.util.UUID.randomUUID()}"
        try {
            settings.update { it.copy(privateMode = true) }
            val failure = runCatching {
                deps.httpClient().newCall(Request.Builder().url("http://127.0.0.1:1/").build()).execute().close()
            }.exceptionOrNull()
            assertTrue(failure is java.io.IOException)
            assertTrue(failure?.message.orEmpty().contains("Private Mode") || failure?.message.equals("Canceled", true))
            assertTrue(deps.memoryStore().saveFact(marker, "Must never be persisted") is MemoryWriteResult.Blocked)
            assertFalse(deps.memoryStore().saveHistoryTurn(marker, true, marker, "Local"))
            listOf("TOOLS", "PROVIDERS", "PLUGINS", "SECURITY", "MEMORY").forEach {
                deps.auditLogger().log(AuditEvent(category = it, action = marker, summary = marker,
                    riskLevel = RiskLevel.LOW, outcome = "SUCCESS"))
            }
            assertTrue(deps.memoryStore().getRelevantMemories(marker).isEmpty())
            assertFalse(deps.auditLogger().observeRecent(1000).first().any { it.action == marker })
            assertFalse(deps.memoryStore().observeHistory(1000).first().any { it.sessionId == marker })
        } finally {
            settings.update { original }
        }
    }
}
