package com.friday.assistant.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.core.safety.ScreenControlPolicy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class SettingsRepository(
    private val dataStore: DataStore<Preferences>,
    private val auditLogger: AuditLogger? = null,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {

    val settings: Flow<FridaySettings> = dataStore.data.map { prefs ->
        val raw = prefs[SETTINGS_JSON_KEY] ?: return@map FridaySettings()
        runCatching {
            val decoded = json.decodeFromString<FridaySettings>(raw)
            decoded.copy(
                screenControlAllowlist = ScreenControlPolicy.sanitizeAllowlist(decoded.screenControlAllowlist)
            )
        }.getOrElse {
            SafeLog.e(TAG, "Failed to decode settings, using defaults", it)
            FridaySettings()
        }
    }

    suspend fun update(transform: (FridaySettings) -> FridaySettings) {
        val current = settings.first()
        val updated = transform(current).let {
            it.copy(
                screenControlAllowlist = ScreenControlPolicy.sanitizeAllowlist(it.screenControlAllowlist)
            )
        }
        dataStore.edit { prefs ->
            prefs[SETTINGS_JSON_KEY] = json.encodeToString(updated)
        }
    }

    suspend fun addAllowedApp(packageName: String): Result<Unit> {
        val current = settings.first()
        val result = ScreenControlPolicy.addToAllowlist(current.screenControlAllowlist, packageName)
        return result.fold(
            onSuccess = { nextSet ->
                update { it.copy(screenControlAllowlist = nextSet) }
                auditLogger?.log(
                    AuditEvent(
                        category = "SAFETY",
                        action = "ALLOWLIST_ADD",
                        summary = "Added $packageName to screen control allowlist",
                        riskLevel = RiskLevel.LOW,
                        outcome = "SUCCESS"
                    )
                )
                Result.success(Unit)
            },
            onFailure = { error ->
                auditLogger?.log(
                    AuditEvent(
                        category = "SAFETY",
                        action = "ALLOWLIST_BLOCKED",
                        summary = "Blocked attempt to allowlist $packageName",
                        riskLevel = RiskLevel.HIGH,
                        outcome = "REJECTED"
                    )
                )
                Result.failure(error)
            }
        )
    }

    suspend fun removeAllowedApp(packageName: String) {
        update { current ->
            current.copy(
                screenControlAllowlist = current.screenControlAllowlist
                    .filterNot { it.equals(packageName, ignoreCase = true) }
                    .toSet()
            )
        }
        auditLogger?.log(
            AuditEvent(
                category = "SAFETY",
                action = "ALLOWLIST_REMOVE",
                summary = "Removed $packageName from screen control allowlist",
                riskLevel = RiskLevel.LOW,
                outcome = "SUCCESS"
            )
        )
    }

    suspend fun restoreSettings(restored: FridaySettings) {
        update { restored }
    }

    companion object {
        private const val TAG = "SettingsRepository"
        private val SETTINGS_JSON_KEY = stringPreferencesKey("friday_settings_json")
    }
}
