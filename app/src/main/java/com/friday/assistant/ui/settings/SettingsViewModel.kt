package com.friday.assistant.ui.settings

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.friday.assistant.core.safety.ScreenControlPolicy
import com.friday.assistant.providers.ProviderConnectionTester
import com.friday.assistant.providers.ProviderTestResult
import com.friday.assistant.settings.BackupExporter
import com.friday.assistant.settings.BatteryMode
import com.friday.assistant.settings.ConfirmationRules
import com.friday.assistant.settings.FridaySettings
import com.friday.assistant.settings.LanguageOption
import com.friday.assistant.settings.ProviderConfig
import com.friday.assistant.settings.ProviderRepository
import com.friday.assistant.settings.ProviderType
import com.friday.assistant.settings.ProviderView
import com.friday.assistant.settings.SettingsRepository
import com.friday.assistant.settings.ThemeMode
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

data class InstalledAppInfo(
    val packageName: String,
    val label: String,
    val isHardBlocked: Boolean
)

data class SettingsUiState(
    val settings: FridaySettings = FridaySettings(),
    val providers: List<ProviderView> = emptyList(),
    val installedApps: List<InstalledAppInfo> = emptyList(),
    val testingProviderIds: Set<String> = emptySet(),
    val providerTestResults: Map<String, ProviderTestResult> = emptyMap(),
    val statusBanner: String? = null,
    val exportedBackupJson: String? = null
)

private data class SettingsAuxState(
    val apps: List<InstalledAppInfo>,
    val testingIds: Set<String>,
    val testResults: Map<String, ProviderTestResult>,
    val banner: String?,
    val backupJson: String?
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val providerRepository: ProviderRepository,
    private val providerConnectionTester: ProviderConnectionTester,
    private val backupExporter: BackupExporter
) : ViewModel() {

    private val installedAppsFlow = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    private val testingProviderIdsFlow = MutableStateFlow<Set<String>>(emptySet())
    private val providerTestResultsFlow = MutableStateFlow<Map<String, ProviderTestResult>>(emptyMap())
    private val statusBannerFlow = MutableStateFlow<String?>(null)
    private val exportedBackupJsonFlow = MutableStateFlow<String?>(null)

    private val auxStateFlow = combine(
        installedAppsFlow,
        testingProviderIdsFlow,
        providerTestResultsFlow,
        statusBannerFlow,
        exportedBackupJsonFlow
    ) { apps, testingIds, testResults, banner, backupJson ->
        SettingsAuxState(
            apps = apps,
            testingIds = testingIds,
            testResults = testResults,
            banner = banner,
            backupJson = backupJson
        )
    }

    val uiState: StateFlow<SettingsUiState> = combine(
        settingsRepository.settings,
        providerRepository.providers,
        auxStateFlow
    ) { settings, providers, aux ->
        SettingsUiState(
            settings = settings,
            providers = providers,
            installedApps = aux.apps,
            testingProviderIds = aux.testingIds,
            providerTestResults = aux.testResults,
            statusBanner = aux.banner,
            exportedBackupJson = aux.backupJson
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SettingsUiState()
    )

    init {
        loadInstalledApps()
    }

    private fun loadInstalledApps() {
        viewModelScope.launch {
            val apps = withContext(Dispatchers.IO) {
                val pm = context.packageManager
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                pm.queryIntentActivities(intent, 0)
                    .mapNotNull { resolveInfo ->
                        val pkg = resolveInfo.activityInfo?.packageName ?: return@mapNotNull null
                        if (pkg == context.packageName) return@mapNotNull null
                        val label = resolveInfo.loadLabel(pm)?.toString().orEmpty().ifBlank { pkg }
                        InstalledAppInfo(
                            packageName = pkg,
                            label = label,
                            isHardBlocked = ScreenControlPolicy.isHardBlocked(pkg)
                        )
                    }
                    .distinctBy { it.packageName }
                    .sortedBy { it.label.lowercase() }
            }
            installedAppsFlow.value = apps
        }
    }

    fun saveProvider(
        existingId: String?,
        name: String,
        type: ProviderType,
        baseUrl: String,
        apiKey: String,
        model: String,
        priority: Int,
        timeoutMs: Long,
        enabled: Boolean
    ) {
        if (name.isBlank() || baseUrl.isBlank() || model.isBlank()) {
            statusBannerFlow.value = "Name, Base URL, and Model are required."
            return
        }
        viewModelScope.launch {
            val config = ProviderConfig(
                id = existingId ?: UUID.randomUUID().toString(),
                name = name.trim(),
                type = type,
                baseUrl = baseUrl.trim(),
                model = model.trim(),
                priority = priority.coerceIn(1, 99),
                timeoutMs = timeoutMs.coerceIn(2_000L, 120_000L),
                enabled = enabled
            )
            providerRepository.saveProvider(config, apiKey.takeIf { it.isNotBlank() })
            providerTestResultsFlow.update { it - config.id }
            statusBannerFlow.value = "Saved ${config.name} (API key encrypted in Android Keystore)."
        }
    }

    fun testProvider(provider: ProviderView) {
        val id = provider.config.id
        if (id in testingProviderIdsFlow.value) return
        viewModelScope.launch {
            testingProviderIdsFlow.update { it + id }
            try {
                val result = providerConnectionTester.testProvider(provider.config)
                providerTestResultsFlow.update { it + (id to result) }
                statusBannerFlow.value = if (result.success) {
                    "${result.providerName}: ${result.detail}"
                } else {
                    "${result.providerName} test failed: ${result.detail}"
                }
            } finally {
                testingProviderIdsFlow.update { it - id }
            }
        }
    }

    fun toggleProviderEnabled(providerId: String, enabled: Boolean) {
        viewModelScope.launch {
            providerRepository.setProviderEnabled(providerId, enabled)
        }
    }

    fun deleteProvider(providerId: String) {
        viewModelScope.launch {
            providerRepository.deleteProvider(providerId)
            providerTestResultsFlow.update { it - providerId }
            statusBannerFlow.value = "Provider deleted and key removed from Keystore vault."
        }
    }

    fun setLanguage(language: LanguageOption) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(language = language) }
        }
    }

    fun updateAssistantProfile(name: String, personality: String) {
        viewModelScope.launch {
            settingsRepository.update {
                it.copy(
                    assistantName = name.trim().ifBlank { "Friday" },
                    personalityPrompt = personality.trim()
                )
            }
            statusBannerFlow.value = "Assistant profile updated."
        }
    }

    fun updateWakeSettings(phrase: String, sensitivity: Float) {
        viewModelScope.launch {
            settingsRepository.update {
                it.copy(
                    wakePhrase = phrase.trim().ifBlank { "Hey Friday" },
                    wakeSensitivity = sensitivity.coerceIn(0.1f, 0.95f)
                )
            }
        }
    }

    fun updateConfirmationRules(rules: ConfirmationRules) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(confirmationRules = rules) }
        }
    }

    fun setBatteryMode(mode: BatteryMode) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(batteryMode = mode) }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(themeMode = mode) }
        }
    }

    fun addAllowedApp(packageName: String) {
        viewModelScope.launch {
            val res = settingsRepository.addAllowedApp(packageName)
            statusBannerFlow.value = res.fold(
                onSuccess = { "Added $packageName to Screen Control allowlist." },
                onFailure = { it.message ?: "Blocked by safety policy." }
            )
        }
    }

    fun removeAllowedApp(packageName: String) {
        viewModelScope.launch {
            settingsRepository.removeAllowedApp(packageName)
        }
    }

    fun exportBackup() {
        viewModelScope.launch {
            exportedBackupJsonFlow.value = backupExporter.exportJson()
        }
    }

    fun dismissBackupExport() {
        exportedBackupJsonFlow.value = null
    }

    fun dismissBanner() {
        statusBannerFlow.value = null
    }

    fun markOnboardingCompleted() {
        viewModelScope.launch {
            settingsRepository.update { it.copy(onboardingCompleted = true) }
        }
    }
}
