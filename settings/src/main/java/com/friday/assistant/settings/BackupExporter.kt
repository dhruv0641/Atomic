package com.friday.assistant.settings

import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.safety.RiskLevel
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class FridayBackupPayload(
    val schemaVersion: Int = 1,
    val exportedAtMs: Long = System.currentTimeMillis(),
    val keysExcluded: Boolean = true,
    val settings: FridaySettings,
    val providers: List<ProviderConfig>
)

@Singleton
class BackupExporter @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val providerRepository: ProviderRepository,
    private val auditLogger: AuditLogger? = null
) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun exportJson(): String {
        val currentSettings = settingsRepository.settings.first()
        val currentProviders = providerRepository.providerConfigs.first()
        val payload = FridayBackupPayload(
            settings = currentSettings,
            providers = currentProviders
        )
        auditLogger?.log(
            AuditEvent(
                category = "BACKUP",
                action = "SETTINGS_EXPORTED",
                summary = "Exported settings and ${currentProviders.size} provider metadata entries (keys excluded)",
                riskLevel = RiskLevel.READ,
                outcome = "SUCCESS"
            )
        )
        return json.encodeToString(payload)
    }

    suspend fun importJson(rawJson: String): Result<FridayBackupPayload> = runCatching {
        val payload = json.decodeFromString<FridayBackupPayload>(rawJson)
        settingsRepository.restoreSettings(payload.settings)
        providerRepository.restoreConfigsWithoutKeys(payload.providers)
        auditLogger?.log(
            AuditEvent(
                category = "BACKUP",
                action = "SETTINGS_IMPORTED",
                summary = "Imported settings and ${payload.providers.size} provider configs (keys excluded)",
                riskLevel = RiskLevel.LOW,
                outcome = "SUCCESS"
            )
        )
        payload
    }
}
