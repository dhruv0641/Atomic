package com.friday.assistant.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.logging.SecretRedactor
import com.friday.assistant.core.safety.RiskLevel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class ProviderRepository(
    private val dataStore: DataStore<Preferences>,
    private val keyVault: EncryptedKeyVault,
    private val auditLogger: AuditLogger? = null,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {
    private val keyRefreshTick = MutableStateFlow(0L)

    val providerConfigs: Flow<List<ProviderConfig>> = dataStore.data.map { prefs ->
        val raw = prefs[PROVIDERS_JSON_KEY] ?: return@map emptyList()
        runCatching {
            json.decodeFromString<List<ProviderConfig>>(raw)
                .sortedWith(compareBy<ProviderConfig> { it.priority }.thenBy { it.name.lowercase() })
        }.getOrElse {
            SafeLog.e(TAG, "Failed to decode provider configs", it)
            emptyList()
        }
    }

    val providers: Flow<List<ProviderView>> = combine(providerConfigs, keyRefreshTick) { configs, _ ->
        val keys = keyVault.getAllKeysSnapshot()
        configs.map { config ->
            val key = keys[config.id].orEmpty()
            ProviderView(
                config = config,
                hasApiKey = key.isNotBlank(),
                maskedKey = SecretRedactor.maskForDisplay(key)
            )
        }
    }

    suspend fun saveProvider(config: ProviderConfig, newApiKey: String?) {
        val sanitizedConfig = config.copy(
            name = config.name.trim(),
            baseUrl = stripQuerySecretIfAny(config.baseUrl.trim()),
            model = config.model.trim()
        )
        val existingList = providerConfigs.first()
        val isUpdate = existingList.any { it.id == sanitizedConfig.id }
        val others = existingList
            .filterNot { it.id == sanitizedConfig.id }
            .sortedWith(compareBy<ProviderConfig> { it.priority }.thenBy { it.name.lowercase() })

        val updatedList = if (others.any { it.priority == sanitizedConfig.priority }) {
            val targetIdx = (sanitizedConfig.priority - 1).coerceIn(0, others.size)
            val reordered = others.toMutableList().apply {
                add(targetIdx, sanitizedConfig)
            }
            reordered.mapIndexed { index, item ->
                item.copy(priority = index + 1)
            }
        } else {
            others.plus(sanitizedConfig)
                .sortedWith(compareBy<ProviderConfig> { it.priority }.thenBy { it.name.lowercase() })
        }

        dataStore.edit { prefs ->
            prefs[PROVIDERS_JSON_KEY] = json.encodeToString(updatedList)
        }

        if (!newApiKey.isNullOrBlank()) {
            keyVault.putKey(sanitizedConfig.id, newApiKey.trim())
            keyRefreshTick.value += 1
        }

        SafeLog.i(
            TAG,
            "Saved provider ${sanitizedConfig.name} (${sanitizedConfig.type}) endpoint=${sanitizedConfig.redactedEndpoint()}"
        )
        auditLogger?.log(
            AuditEvent(
                category = "PROVIDERS",
                action = if (isUpdate) "PROVIDER_UPDATED" else "PROVIDER_ADDED",
                summary = "${sanitizedConfig.name} (${sanitizedConfig.model})",
                riskLevel = RiskLevel.LOW,
                outcome = "SUCCESS"
            )
        )
    }

    suspend fun setProviderPriorityRole(providerId: String, targetPriority: Int) {
        val existingList = providerConfigs.first()
            .sortedWith(compareBy<ProviderConfig> { it.priority }.thenBy { it.name.lowercase() })
        val target = existingList.firstOrNull { it.id == providerId } ?: return
        val others = existingList.filterNot { it.id == providerId }.toMutableList()
        val targetIdx = (targetPriority - 1).coerceIn(0, others.size)
        others.add(targetIdx, target)
        val reordered = others.mapIndexed { index, item ->
            item.copy(priority = index + 1)
        }
        dataStore.edit { prefs ->
            prefs[PROVIDERS_JSON_KEY] = json.encodeToString(reordered)
        }
        auditLogger?.log(
            AuditEvent(
                category = "PROVIDERS",
                action = "PROVIDER_PRIORITY_CHANGED",
                summary = "${target.name} moved to priority ${targetIdx + 1}",
                riskLevel = RiskLevel.LOW,
                outcome = "SUCCESS"
            )
        )
    }

    suspend fun setProviderEnabled(providerId: String, enabled: Boolean) {
        val existingList = providerConfigs.first()
        val updatedList = existingList.map {
            if (it.id == providerId) it.copy(enabled = enabled) else it
        }
        dataStore.edit { prefs ->
            prefs[PROVIDERS_JSON_KEY] = json.encodeToString(updatedList)
        }
        auditLogger?.log(
            AuditEvent(
                category = "PROVIDERS",
                action = if (enabled) "PROVIDER_ENABLED" else "PROVIDER_DISABLED",
                summary = "Provider $providerId enabled=$enabled",
                riskLevel = RiskLevel.LOW,
                outcome = "SUCCESS"
            )
        )
    }

    suspend fun deleteProvider(providerId: String) {
        val existingList = providerConfigs.first()
        val target = existingList.firstOrNull { it.id == providerId }
        val updatedList = existingList.filterNot { it.id == providerId }
        dataStore.edit { prefs ->
            prefs[PROVIDERS_JSON_KEY] = json.encodeToString(updatedList)
        }
        keyVault.removeKey(providerId)
        keyRefreshTick.value += 1
        auditLogger?.log(
            AuditEvent(
                category = "PROVIDERS",
                action = "PROVIDER_DELETED",
                summary = target?.name ?: providerId,
                riskLevel = RiskLevel.HIGH,
                outcome = "SUCCESS"
            )
        )
    }

    suspend fun getDecryptedApiKey(providerId: String): String? = keyVault.getKey(providerId)

    suspend fun restoreConfigsWithoutKeys(configs: List<ProviderConfig>) {
        dataStore.edit { prefs ->
            prefs[PROVIDERS_JSON_KEY] = json.encodeToString(
                configs.map {
                    it.copy(baseUrl = stripQuerySecretIfAny(it.baseUrl.trim()))
                }
            )
        }
        keyRefreshTick.value += 1
    }

    private fun stripQuerySecretIfAny(url: String): String {
        val qIdx = url.indexOf('?')
        if (qIdx == -1) return url
        val query = url.substring(qIdx + 1)
        return if (query.contains("key=", ignoreCase = true) ||
            query.contains("token=", ignoreCase = true) ||
            query.contains("secret=", ignoreCase = true)
        ) {
            url.substring(0, qIdx)
        } else {
            url
        }
    }

    companion object {
        private const val TAG = "ProviderRepository"
        private val PROVIDERS_JSON_KEY = stringPreferencesKey("providers_json")
    }
}
