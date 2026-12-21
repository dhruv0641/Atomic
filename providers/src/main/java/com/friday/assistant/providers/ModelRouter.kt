package com.friday.assistant.providers

import com.friday.assistant.core.intelligence.LocalInferenceBackend
import com.friday.assistant.settings.FridaySettings
import com.friday.assistant.settings.ProviderConfig
import com.friday.assistant.settings.ProviderRepository
import com.friday.assistant.settings.ProviderType
import com.friday.assistant.settings.RouteBudgetConfig
import kotlinx.coroutines.flow.first
import java.time.LocalDate
import java.time.YearMonth
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * §10 independently configurable capability routes.
 */
enum class ModelRoute(
    val label: String,
    val supportsLocalExecution: Boolean,
    val requiresCloudFallbackAuthorization: Boolean
) {
    WAKE_WORD("Wake Word Detection", supportsLocalExecution = true, requiresCloudFallbackAuthorization = false),
    ASR("Speech Recognition (ASR)", supportsLocalExecution = true, requiresCloudFallbackAuthorization = true),
    TTS("Speech Synthesis (TTS)", supportsLocalExecution = true, requiresCloudFallbackAuthorization = true),
    INTENT_CLASSIFICATION("Intent Classification", supportsLocalExecution = true, requiresCloudFallbackAuthorization = true),
    TOOL_CALLING("Tool Calling", supportsLocalExecution = false, requiresCloudFallbackAuthorization = true),
    GENERAL_CONVERSATION("General Conversation", supportsLocalExecution = false, requiresCloudFallbackAuthorization = true),
    COMPLEX_REASONING("Complex Reasoning", supportsLocalExecution = false, requiresCloudFallbackAuthorization = true),
    EMBEDDINGS("Embeddings & Similarity", supportsLocalExecution = true, requiresCloudFallbackAuthorization = true),
    VISION("Vision & Screen Understanding", supportsLocalExecution = true, requiresCloudFallbackAuthorization = true),
    DOCUMENT_PROCESSING("Document & PDF Processing", supportsLocalExecution = true, requiresCloudFallbackAuthorization = true),
    REALTIME_VOICE("Realtime Streaming Voice", supportsLocalExecution = false, requiresCloudFallbackAuthorization = true)
}

enum class CircuitState {
    CLOSED,
    OPEN,
    HALF_OPEN
}

data class ProviderHealthStatus(
    val providerId: String,
    val circuitState: CircuitState = CircuitState.CLOSED,
    val consecutiveFailures: Int = 0,
    val lastFailureReason: String? = null,
    val openedUntilMs: Long = 0L,
    val lastSuccessLatencyMs: Long? = null
)

data class UsageSnapshot(
    val dateKey: String,
    val monthKey: String,
    val dailyCostUsd: Double,
    val monthlyCostUsd: Double,
    val dailyInputTokens: Long,
    val dailyOutputTokens: Long
)

data class RouteSelectionRequest(
    val route: ModelRoute,
    val languageBcp47: String = "en-IN",
    val privacySensitive: Boolean = false,
    val offlineOnly: Boolean = false,
    val requiresToolCalling: Boolean = false,
    val requiresVision: Boolean = false
)

sealed interface RouteSelectionDecision {
    val route: ModelRoute
    val reason: String

    data class LocalSelected(
        override val route: ModelRoute,
        val runtimeLabel: String,
        override val reason: String
    ) : RouteSelectionDecision

    data class CloudSelected(
        override val route: ModelRoute,
        val candidates: List<ProviderConfig>,
        override val reason: String
    ) : RouteSelectionDecision

    data class Blocked(
        override val route: ModelRoute,
        override val reason: String
    ) : RouteSelectionDecision
}

/**
 * Capability-driven ModelRouter with circuit breakers, usage & spend caps,
 * capability negotiation, and strict local-to-cloud privacy boundary (P3-8, §10).
 */
@Singleton
class ModelRouter @Inject constructor(
    private val providerRepository: ProviderRepository,
    private val localInferenceBackend: LocalInferenceBackend?
) {
    constructor(providerRepository: ProviderRepository) : this(providerRepository, null)
    private val healthByProvider = ConcurrentHashMap<String, ProviderHealthStatus>()
    private val lock = Any()
    private var currentDayKey: String = LocalDate.now().toString()
    private var currentMonthKey: String = YearMonth.now().toString()
    private var dailyCostUsd: Double = 0.0
    private var monthlyCostUsd: Double = 0.0
    private var dailyInputTokens: Long = 0L
    private var dailyOutputTokens: Long = 0L

    suspend fun selectRoute(
        request: RouteSelectionRequest,
        settings: FridaySettings,
        nowMs: Long = System.currentTimeMillis()
    ): RouteSelectionDecision {
        val configs = providerRepository.providerConfigs.first()
        val withKeys = configs.filter { cfg ->
            cfg.enabled && !providerRepository.getDecryptedApiKey(cfg.id).isNullOrBlank()
        }
        return selectRouteFromProviders(request, settings, withKeys, nowMs)
    }

    fun selectRouteFromProviders(
        request: RouteSelectionRequest,
        settings: FridaySettings,
        availableProviders: List<ProviderConfig>,
        nowMs: Long = System.currentTimeMillis()
    ): RouteSelectionDecision {
        val route = request.route
        val privacyBlocksCloud = settings.privateMode ||
            settings.routeBudget.localOnlyPrivacyEnforced ||
            request.privacySensitive

        if (route == ModelRoute.WAKE_WORD) {
            return RouteSelectionDecision.LocalSelected(
                route = route,
                runtimeLabel = "sherpa-onnx-kws",
                reason = "Wake word stays strictly local"
            )
        }

        val binding = settings.routeBindings[route.name]
        val preferLocal = binding == LOCAL_BINDING ||
            (settings.routeBudget.preferLocalRoutesWhenAvailable &&
                route in setOf(
                ModelRoute.ASR,
                ModelRoute.TTS,
                ModelRoute.INTENT_CLASSIFICATION,
                ModelRoute.EMBEDDINGS
            ))

        val localModelLoaded = localInferenceBackend?.isLoaded == true
        val routeSupportsLocalNow = route.supportsLocalExecution ||
            (localModelLoaded && route in setOf(
                ModelRoute.GENERAL_CONVERSATION,
                ModelRoute.COMPLEX_REASONING,
                ModelRoute.TOOL_CALLING
            ))

        if (privacyBlocksCloud || request.offlineOnly || (preferLocal && routeSupportsLocalNow)) {
            if (routeSupportsLocalNow) {
                val loadedLabel = localInferenceBackend?.takeIf { it.isLoaded }?.let {
                    "${it.backendName}:${it.activeBackendType?.name?.lowercase() ?: "cpu"}"
                }
                val localRuntime = when (route) {
                    ModelRoute.ASR -> "on-device-asr-and-sherpa"
                    ModelRoute.TTS -> "android-offline-tts"
                    ModelRoute.INTENT_CLASSIFICATION -> loadedLabel ?: "intent-router-layers-1-3"
                    ModelRoute.EMBEDDINGS -> "local-token-similarity"
                    ModelRoute.VISION -> "on-device-tesseract-and-zxing"
                    ModelRoute.DOCUMENT_PROCESSING -> loadedLabel ?: "on-device-pdf-extractor"
                    ModelRoute.GENERAL_CONVERSATION,
                    ModelRoute.COMPLEX_REASONING,
                    ModelRoute.TOOL_CALLING -> loadedLabel ?: "local-runtime"
                    else -> "local-runtime"
                }
                return RouteSelectionDecision.LocalSelected(
                    route = route,
                    runtimeLabel = localRuntime,
                    reason = when {
                        privacyBlocksCloud -> "Privacy boundary enforced: local-only execution"
                        request.offlineOnly -> "Offline mode requested"
                        else -> "Configured for local-first routing"
                    }
                )
            }
            return if (privacyBlocksCloud) {
                RouteSelectionDecision.Blocked(
                    route = route,
                    reason = "Privacy boundary prevents cloud routing for ${route.label}"
                )
            } else {
                RouteSelectionDecision.Blocked(
                    route = route,
                    reason = "Offline mode active and ${route.label} has no local model configured"
                )
            }
        }

        // Check configurable spending caps before selecting paid cloud providers
        val budget = settings.routeBudget
        val usage = currentUsageSnapshot()
        if (usage.dailyCostUsd >= budget.dailySpendCapUsd) {
            return RouteSelectionDecision.Blocked(
                route = route,
                reason = "Daily spending cap reached (\$${"%.2f".format(budget.dailySpendCapUsd)})"
            )
        }
        if (usage.monthlyCostUsd >= budget.monthlySpendCapUsd) {
            return RouteSelectionDecision.Blocked(
                route = route,
                reason = "Monthly spending cap reached (\$${"%.2f".format(budget.monthlySpendCapUsd)})"
            )
        }

        val capable = availableProviders
            .filter { it.enabled && supportsRoute(it, request) }
            .filter { isCircuitPermitted(it.id, nowMs) }
            .sortedWith(
                compareByDescending<ProviderConfig> { it.id == binding }
                    .thenBy { it.priority }
                    .thenBy { healthByProvider[it.id]?.lastSuccessLatencyMs ?: Long.MAX_VALUE }
            )

        if (capable.isEmpty()) {
            val allDisabledOrOpen = availableProviders.any { it.enabled && supportsRoute(it, request) }
            return RouteSelectionDecision.Blocked(
                route = route,
                reason = if (allDisabledOrOpen) {
                    "All capable providers for ${route.label} are in circuit-breaker cooldown"
                } else {
                    "No enabled provider with valid capabilities for ${route.label}"
                }
            )
        }

        return RouteSelectionDecision.CloudSelected(
            route = route,
            candidates = capable,
            reason = "Selected ${capable.first().name} (${capable.first().model}) for ${route.label}"
        )
    }

    fun supportsRoute(config: ProviderConfig, request: RouteSelectionRequest): Boolean {
        if (request.requiresVision && !supportsVision(config)) return false
        if (request.requiresToolCalling && !supportsToolCalling(config)) return false
        return when (request.route) {
            ModelRoute.WAKE_WORD -> false
            ModelRoute.REALTIME_VOICE -> config.type.usesDirectAudioStream
            ModelRoute.VISION -> supportsVision(config)
            ModelRoute.TOOL_CALLING -> supportsToolCalling(config)
            ModelRoute.EMBEDDINGS -> config.model.contains("embed", ignoreCase = true) ||
                config.type == ProviderType.OPENAI_COMPATIBLE_TEXT
            ModelRoute.ASR,
            ModelRoute.TTS,
            ModelRoute.INTENT_CLASSIFICATION,
            ModelRoute.GENERAL_CONVERSATION,
            ModelRoute.COMPLEX_REASONING,
            ModelRoute.DOCUMENT_PROCESSING -> true
        }
    }

    fun recordSuccess(providerId: String, latencyMs: Long) {
        healthByProvider[providerId] = ProviderHealthStatus(
            providerId = providerId,
            circuitState = CircuitState.CLOSED,
            consecutiveFailures = 0,
            lastFailureReason = null,
            openedUntilMs = 0L,
            lastSuccessLatencyMs = latencyMs.coerceAtLeast(1L)
        )
    }

    fun recordFailure(
        providerId: String,
        reason: String,
        nowMs: Long = System.currentTimeMillis()
    ): ProviderHealthStatus {
        val prev = healthByProvider[providerId] ?: ProviderHealthStatus(providerId)
        val failures = prev.consecutiveFailures + 1
        val nextState = if (failures >= CIRCUIT_FAILURE_THRESHOLD) CircuitState.OPEN else CircuitState.CLOSED
        val cooldownEnd = if (nextState == CircuitState.OPEN) nowMs + CIRCUIT_COOLDOWN_MS else 0L
        val updated = prev.copy(
            circuitState = nextState,
            consecutiveFailures = failures,
            lastFailureReason = reason,
            openedUntilMs = cooldownEnd
        )
        healthByProvider[providerId] = updated
        return updated
    }

    fun getHealth(providerId: String, nowMs: Long = System.currentTimeMillis()): ProviderHealthStatus {
        val status = healthByProvider[providerId] ?: return ProviderHealthStatus(providerId)
        if (status.circuitState == CircuitState.OPEN && nowMs >= status.openedUntilMs) {
            val halfOpen = status.copy(circuitState = CircuitState.HALF_OPEN)
            healthByProvider[providerId] = halfOpen
            return halfOpen
        }
        return status
    }

    fun resetHealth(providerId: String? = null) {
        if (providerId == null) healthByProvider.clear() else healthByProvider.remove(providerId)
    }

    fun recordUsage(
        inputTokens: Long,
        outputTokens: Long,
        estimatedCostUsd: Double,
        dayKey: String = LocalDate.now().toString(),
        monthKey: String = YearMonth.now().toString()
    ) = synchronized(lock) {
        rollPeriodIfNeededLocked(dayKey, monthKey)
        dailyInputTokens += inputTokens.coerceAtLeast(0L)
        dailyOutputTokens += outputTokens.coerceAtLeast(0L)
        val safeCost = estimatedCostUsd.coerceAtLeast(0.0)
        dailyCostUsd += safeCost
        monthlyCostUsd += safeCost
    }

    /** Reserve an app-side estimate before dispatch; failed requests can still incur provider charges. */
    fun reserveEstimatedCost(amountUsd: Double, budget: RouteBudgetConfig): Boolean = synchronized(lock) {
        require(amountUsd.isFinite() && amountUsd > 0)
        rollPeriodIfNeededLocked(LocalDate.now().toString(), YearMonth.now().toString())
        if (!budget.dailySpendCapUsd.isFinite() || !budget.monthlySpendCapUsd.isFinite() ||
            dailyCostUsd + amountUsd > budget.dailySpendCapUsd ||
            monthlyCostUsd + amountUsd > budget.monthlySpendCapUsd) return@synchronized false
        dailyCostUsd += amountUsd
        monthlyCostUsd += amountUsd
        true
    }

    fun isWithinBudget(
        budget: RouteBudgetConfig,
        dayKey: String = LocalDate.now().toString(),
        monthKey: String = YearMonth.now().toString()
    ): Boolean = synchronized(lock) {
        rollPeriodIfNeededLocked(dayKey, monthKey)
        dailyCostUsd < budget.dailySpendCapUsd && monthlyCostUsd < budget.monthlySpendCapUsd
    }

    fun currentUsageSnapshot(
        dayKey: String = LocalDate.now().toString(),
        monthKey: String = YearMonth.now().toString()
    ): UsageSnapshot = synchronized(lock) {
        rollPeriodIfNeededLocked(dayKey, monthKey)
        UsageSnapshot(
            dateKey = currentDayKey,
            monthKey = currentMonthKey,
            dailyCostUsd = dailyCostUsd,
            monthlyCostUsd = monthlyCostUsd,
            dailyInputTokens = dailyInputTokens,
            dailyOutputTokens = dailyOutputTokens
        )
    }

    fun resetUsageForTest() = synchronized(lock) {
        dailyCostUsd = 0.0
        monthlyCostUsd = 0.0
        dailyInputTokens = 0L
        dailyOutputTokens = 0L
    }

    private fun rollPeriodIfNeededLocked(dayKey: String, monthKey: String) {
        if (dayKey != currentDayKey) {
            currentDayKey = dayKey
            dailyCostUsd = 0.0
            dailyInputTokens = 0L
            dailyOutputTokens = 0L
        }
        if (monthKey != currentMonthKey) {
            currentMonthKey = monthKey
            monthlyCostUsd = 0.0
        }
    }

    private fun isCircuitPermitted(providerId: String, nowMs: Long): Boolean {
        val status = getHealth(providerId, nowMs)
        return status.circuitState != CircuitState.OPEN
    }

    private fun supportsVision(config: ProviderConfig): Boolean {
        val m = config.model.lowercase()
        return m.contains("gemini") ||
            m.contains("gpt-4o") ||
            m.contains("gpt-4.1") ||
            m.contains("gpt-realtime") ||
            m.contains("vision") ||
            m.contains("-vl") ||
            m.contains("pixtral")
    }

    private fun supportsToolCalling(config: ProviderConfig): Boolean {
        val m = config.model.lowercase()
        if (m.contains("embed") || m.contains("rerank") || m.contains("tts") || m.contains("whisper")) {
            return false
        }
        return config.type == ProviderType.GEMINI_LIVE ||
            config.type == ProviderType.GEMINI_TEXT ||
            config.type == ProviderType.OPENAI_REALTIME ||
            config.type == ProviderType.OPENAI_COMPATIBLE_TEXT ||
            config.type == ProviderType.NVIDIA_NIM
    }

    companion object {
        const val LOCAL_BINDING = "local"
        const val CIRCUIT_FAILURE_THRESHOLD = 3
        const val CIRCUIT_COOLDOWN_MS = 30_000L
    }
}
