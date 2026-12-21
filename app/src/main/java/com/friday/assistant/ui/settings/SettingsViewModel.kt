package com.friday.assistant.ui.settings

import android.Manifest
import android.app.StatusBarManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.friday.assistant.core.diagnostics.CrashReport
import com.friday.assistant.core.diagnostics.CrashReportStore
import com.friday.assistant.core.memory.MemoryStore
import com.friday.assistant.core.metrics.LatencySummary
import com.friday.assistant.core.metrics.LatencyTracker
import com.friday.assistant.core.safety.ScreenControlPolicy
import com.friday.assistant.providers.ProviderConnectionTester
import com.friday.assistant.providers.ProviderTestResult
import com.friday.assistant.settings.BackupExporter
import com.friday.assistant.settings.BatteryMode
import com.friday.assistant.wake.WakeKeywords
import com.friday.assistant.settings.ConfirmationRules
import com.friday.assistant.settings.FridaySettings
import com.friday.assistant.settings.HumourLevel
import com.friday.assistant.settings.LanguageOption
import com.friday.assistant.settings.ProviderConfig
import com.friday.assistant.settings.ProviderRepository
import com.friday.assistant.settings.ProviderType
import com.friday.assistant.settings.ProviderView
import com.friday.assistant.settings.ResponseLength
import com.friday.assistant.settings.SettingsRepository
import com.friday.assistant.settings.SpeakingStyle
import com.friday.assistant.settings.ThemeMode
import com.friday.assistant.system.FridayAssistantService
import com.friday.assistant.system.OxygenOsGuideHelper
import com.friday.assistant.system.SystemIntegrationSnapshot
import com.friday.assistant.voice.LanguageAsrCapabilityReport
import com.friday.assistant.voice.MultilingualAsrRouter
import com.friday.assistant.voice.TtsSpeechEngine
import com.friday.assistant.wake.SherpaWakeWordEngine
import com.friday.assistant.wake.WakeCaptureDiagnostics
import com.friday.assistant.wake.WakeRuntimeRegistry
import com.friday.assistant.wake.WakeRuntimeSnapshot
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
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

data class DraftProviderTestState(
    val isTesting: Boolean = false,
    val result: ProviderTestResult? = null
)

data class SettingsUiState(
    val settings: FridaySettings = FridaySettings(),
    val providers: List<ProviderView> = emptyList(),
    val installedApps: List<InstalledAppInfo> = emptyList(),
    val testingProviderIds: Set<String> = emptySet(),
    val providerTestResults: Map<String, ProviderTestResult> = emptyMap(),
    val draftProviderTest: DraftProviderTestState = DraftProviderTestState(),
    val statusBanner: String? = null,
    val exportedBackupJson: String? = null,
    val systemIntegration: SystemIntegrationSnapshot = SystemIntegrationSnapshot(),
    val latencySummaries: List<LatencySummary> = emptyList(),
    val lastCrashReport: CrashReport? = null,
    val availableVoices: List<String> = emptyList(),
    val asrLanguageReports: List<LanguageAsrCapabilityReport> = emptyList()
)

private data class SettingsAuxState(
    val apps: List<InstalledAppInfo>,
    val testingIds: Set<String>,
    val testResults: Map<String, ProviderTestResult>,
    val draftTest: DraftProviderTestState,
    val banner: String?,
    val backupJson: String?,
    val systemIntegration: SystemIntegrationSnapshot
)

private data class DiagnosticsBundle(
    val summaries: List<LatencySummary>,
    val crash: CrashReport?,
    val voices: List<String>,
    val asrReports: List<LanguageAsrCapabilityReport>
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val providerRepository: ProviderRepository,
    private val providerConnectionTester: ProviderConnectionTester,
    private val backupExporter: BackupExporter,
    private val wakeRuntimeRegistry: WakeRuntimeRegistry,
    private val wakeWordEngine: SherpaWakeWordEngine,
    private val memoryStore: MemoryStore,
    private val latencyTracker: LatencyTracker,
    private val crashReportStore: CrashReportStore,
    private val ttsSpeechEngine: TtsSpeechEngine,
    private val multilingualAsrRouter: MultilingualAsrRouter
) : ViewModel() {

    private val installedAppsFlow = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    private val testingProviderIdsFlow = MutableStateFlow<Set<String>>(emptySet())
    private val providerTestResultsFlow = MutableStateFlow<Map<String, ProviderTestResult>>(emptyMap())
    private val draftProviderTestFlow = MutableStateFlow(DraftProviderTestState())
    private val statusBannerFlow = MutableStateFlow<String?>(null)
    private val exportedBackupJsonFlow = MutableStateFlow<String?>(null)
    private val systemIntegrationFlow = MutableStateFlow(OxygenOsGuideHelper.inspect(context))
    private val latencySummariesFlow = MutableStateFlow(latencyTracker.allSummaries())
    private val availableVoicesFlow = MutableStateFlow<List<String>>(emptyList())
    private val asrLanguageReportsFlow = MutableStateFlow<List<LanguageAsrCapabilityReport>>(emptyList())

    val wakeRuntimeState: StateFlow<WakeRuntimeSnapshot> = wakeRuntimeRegistry.state
    val wakeDiagnostics: StateFlow<WakeCaptureDiagnostics> = wakeWordEngine.diagnostics

    private val auxStateFlow = combine(
        installedAppsFlow,
        testingProviderIdsFlow,
        providerTestResultsFlow,
        draftProviderTestFlow,
        statusBannerFlow,
        exportedBackupJsonFlow,
        systemIntegrationFlow
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        SettingsAuxState(
            apps = values[0] as List<InstalledAppInfo>,
            testingIds = values[1] as Set<String>,
            testResults = values[2] as Map<String, ProviderTestResult>,
            draftTest = values[3] as DraftProviderTestState,
            banner = values[4] as String?,
            backupJson = values[5] as String?,
            systemIntegration = values[6] as SystemIntegrationSnapshot
        )
    }

    private val diagnosticsFlow = combine(
        latencySummariesFlow,
        crashReportStore.lastCrash,
        availableVoicesFlow,
        asrLanguageReportsFlow
    ) { summaries, crash, voices, asrReports ->
        DiagnosticsBundle(summaries, crash, voices, asrReports)
    }

    val uiState: StateFlow<SettingsUiState> = combine(
        settingsRepository.settings,
        providerRepository.providers,
        auxStateFlow,
        diagnosticsFlow
    ) { settings, providers, aux, diagnostics ->
        SettingsUiState(
            settings = settings,
            providers = providers,
            installedApps = aux.apps,
            testingProviderIds = aux.testingIds,
            providerTestResults = aux.testResults,
            draftProviderTest = aux.draftTest,
            statusBanner = aux.banner,
            exportedBackupJson = aux.backupJson,
            systemIntegration = aux.systemIntegration,
            latencySummaries = diagnostics.summaries,
            lastCrashReport = diagnostics.crash,
            availableVoices = diagnostics.voices,
            asrLanguageReports = diagnostics.asrReports
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SettingsUiState()
    )

    init {
        loadInstalledApps()
        refreshSystemIntegration()
        refreshDiagnostics()
        refreshVoiceAndAsrCapabilities()
    }

    fun refreshVoiceAndAsrCapabilities() {
        viewModelScope.launch {
            val currentSettings = settingsRepository.settings.first()
            val providers = providerRepository.providers.first()
            val hasStreamingAudioProvider = providers.any {
                it.config.enabled && it.hasApiKey &&
                    (it.config.type == ProviderType.GEMINI_LIVE || it.config.type == ProviderType.OPENAI_REALTIME)
            }
            availableVoicesFlow.value = runCatching {
                ttsSpeechEngine.availableVoices(currentSettings.language.bcp47)
            }.getOrDefault(emptyList())
            asrLanguageReportsFlow.value = runCatching {
                multilingualAsrRouter.evaluateAllLanguages(hasStreamingAudioProvider)
            }.getOrDefault(emptyList())
        }
    }

    fun refreshSystemIntegration() {
        systemIntegrationFlow.value = OxygenOsGuideHelper.inspect(context)
        latencySummariesFlow.value = latencyTracker.allSummaries()
    }

    fun refreshDiagnostics() {
        latencySummariesFlow.value = latencyTracker.allSummaries()
        crashReportStore.load()
    }

    fun clearCrashReport() {
        crashReportStore.clear()
        statusBannerFlow.value = "Redacted crash report cleared."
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
            statusBannerFlow.value = "Please fill in Provider Name, Model, and Server URL."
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
            draftProviderTestFlow.value = DraftProviderTestState()
            val roleLabel = if (config.priority == 1) "Primary" else "Fallback #${config.priority - 1}"
            statusBannerFlow.value = "Saved ${config.name} as $roleLabel (API key encrypted on device)."
        }
    }

    fun clearDraftProviderTest() {
        draftProviderTestFlow.value = DraftProviderTestState()
    }

    fun testDraftProvider(
        existingId: String?,
        name: String,
        type: ProviderType,
        baseUrl: String,
        apiKey: String,
        model: String,
        timeoutMs: Long
    ) {
        if (draftProviderTestFlow.value.isTesting) return
        if (baseUrl.isBlank() || model.isBlank()) {
            draftProviderTestFlow.value = DraftProviderTestState(
                isTesting = false,
                result = ProviderTestResult(
                    providerId = existingId ?: "draft",
                    providerName = name.ifBlank { type.shortLabel },
                    success = false,
                    latencyMs = 0L,
                    detail = "Enter a Model name and Server URL first."
                )
            )
            return
        }
        viewModelScope.launch {
            draftProviderTestFlow.value = DraftProviderTestState(isTesting = true, result = null)
            try {
                val draftConfig = ProviderConfig(
                    id = existingId ?: "draft-test",
                    name = name.trim().ifBlank { type.defaultName },
                    type = type,
                    baseUrl = baseUrl.trim(),
                    model = model.trim(),
                    timeoutMs = timeoutMs.coerceIn(2_000L, 60_000L)
                )
                val result = providerConnectionTester.testProvider(
                    config = draftConfig,
                    apiKeyOverride = apiKey.takeIf { it.isNotBlank() }
                )
                draftProviderTestFlow.value = DraftProviderTestState(isTesting = false, result = result)
            } catch (t: Throwable) {
                draftProviderTestFlow.value = DraftProviderTestState(
                    isTesting = false,
                    result = ProviderTestResult(
                        providerId = existingId ?: "draft",
                        providerName = name.ifBlank { type.shortLabel },
                        success = false,
                        latencyMs = 0L,
                        detail = t.message ?: "Key test failed."
                    )
                )
            }
        }
    }

    fun setProviderPriority(providerId: String, targetPriority: Int) {
        viewModelScope.launch {
            providerRepository.setProviderPriorityRole(providerId, targetPriority)
            statusBannerFlow.value = if (targetPriority == 1) {
                "Updated Primary AI provider."
            } else {
                "Moved provider to Fallback #${targetPriority - 1}."
            }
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
            refreshVoiceAndAsrCapabilities()
        }
    }

    fun setVoiceName(voiceName: String) {
        viewModelScope.launch {
            settingsRepository.update {
                it.copy(voiceName = voiceName.trim().ifBlank { "Default" })
            }
        }
    }

    fun setSpeechRate(rate: Float) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(speechRate = rate.coerceIn(0.6f, 1.8f)) }
        }
    }

    fun setVoicePitch(pitch: Float) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(voicePitch = pitch.coerceIn(0.65f, 1.5f)) }
        }
    }

    fun setPauseDurationMs(pauseMs: Long) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(pauseDurationMs = pauseMs.coerceIn(0L, 600L)) }
        }
    }

    fun setSpeakingStyle(style: SpeakingStyle) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(speakingStyle = style) }
        }
    }

    fun setResponseLength(length: ResponseLength) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(responseLength = length) }
        }
    }

    fun setHumourLevel(level: HumourLevel) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(humourLevel = level) }
        }
    }

    fun setConversationWindowMs(windowMs: Long) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(conversationWindowMs = windowMs.coerceIn(5_000L, 35_000L)) }
        }
    }

    fun setPersistentConversationEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(persistentConversationEnabled = enabled) }
        }
    }

    fun setWakeWordEnabled(enabled: Boolean) {
        viewModelScope.launch {
            val hasMic = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (enabled && !hasMic) {
                statusBannerFlow.value = "Grant Microphone permission before enabling 'Hey Friday' wake listening."
                return@launch
            }
            settingsRepository.update { it.copy(wakeWordEnabled = enabled) }
            val current = settingsRepository.settings.first()
            if (enabled) {
                if (current.batteryMode == BatteryMode.BATTERY_SAVER) {
                    statusBannerFlow.value = "Wake enabled, but Battery Saver mode keeps wake service off. Switch to Balanced or Low Latency."
                } else {
                    FridayAssistantService.startOrSync(context)
                    statusBannerFlow.value = "Hey Friday wake listener started."
                }
            } else {
                FridayAssistantService.stopService(context)
                statusBannerFlow.value = "Hey Friday wake listener stopped."
            }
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
            if (!WakeKeywords.supports(phrase.ifBlank { "Hey Friday" })) {
                statusBannerFlow.value = "Supported wake phrases: Atomic, Hey Atomic, Friday, Hey Friday."
                return@launch
            }
            settingsRepository.update {
                it.copy(
                    wakePhrase = phrase.trim().ifBlank { "Hey Friday" },
                    wakeSensitivity = sensitivity.coerceIn(0.1f, 0.95f)
                )
            }
            val current = settingsRepository.settings.first()
            if (current.wakeWordEnabled && current.batteryMode != BatteryMode.BATTERY_SAVER) {
                FridayAssistantService.startOrSync(context)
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
            val current = settingsRepository.settings.first()
            if (current.wakeWordEnabled && mode != BatteryMode.BATTERY_SAVER) {
                FridayAssistantService.startOrSync(context)
            } else if (mode == BatteryMode.BATTERY_SAVER) {
                FridayAssistantService.stopService(context)
            }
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

    fun allowAllNonSensitiveApps() {
        viewModelScope.launch {
            val apps = installedAppsFlow.value
            val safePackages = apps.filterNot { it.isHardBlocked }.map { it.packageName }.toSet()
            val blockedCount = apps.count { it.isHardBlocked }
            settingsRepository.update { current ->
                current.copy(
                    screenControlAllowlist = ScreenControlPolicy.sanitizeAllowlist(
                        current.screenControlAllowlist + safePackages
                    )
                )
            }
            val finalCount = settingsRepository.settings.first().screenControlAllowlist.size
            statusBannerFlow.value =
                "Allowlisted $finalCount safe apps ($blockedCount sensitive/system apps remain hard-blocked)."
        }
    }

    fun clearAllowedApps() {
        viewModelScope.launch {
            settingsRepository.update { it.copy(screenControlAllowlist = emptySet()) }
            statusBannerFlow.value = "Screen Control allowlist cleared (deny-by-default)."
        }
    }

    fun requestAddQuickSettingsTile() {
        OxygenOsGuideHelper.requestAddQuickSettingsTile(context) { status ->
            statusBannerFlow.value = when (status) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ->
                    "Friday Quick Settings tile added."
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                    "Friday Quick Settings tile is already in Quick Settings."
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED ->
                    "Quick Settings tile request dismissed."
                else -> "You can add the Friday tile from Quick Settings edit mode."
            }
        }
    }

    fun setMemoryEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(memoryEnabled = enabled) }
        }
    }

    fun setPrivateMode(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(privateMode = enabled) }
            statusBannerFlow.value = if (enabled) {
                "Private Mode ON — zero writes to memory or history."
            } else {
                "Private Mode OFF — encrypted memory active."
            }
        }
    }

    fun wipeAllStoredData() {
        viewModelScope.launch {
            memoryStore.wipeAllData()
            statusBannerFlow.value = "All encrypted memories, conversation history, and audit logs wiped."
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
