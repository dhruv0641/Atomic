package com.friday.assistant.providers

import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.logging.SecretRedactor
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.settings.ProviderConfig
import com.friday.assistant.settings.ProviderRepository
import com.friday.assistant.settings.ProviderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class ProviderTestResult(
    val providerId: String,
    val providerName: String,
    val success: Boolean,
    val latencyMs: Long,
    val detail: String
)

@Singleton
class ProviderConnectionTester @Inject constructor(
    private val providerRepository: ProviderRepository,
    private val okHttpClient: OkHttpClient,
    private val auditLogger: AuditLogger? = null
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun testProvider(
        config: ProviderConfig,
        apiKeyOverride: String? = null
    ): ProviderTestResult {
        val apiKey = apiKeyOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: providerRepository.getDecryptedApiKey(config.id)?.trim()

        if (apiKey.isNullOrBlank()) {
            return ProviderTestResult(
                providerId = config.id,
                providerName = config.name,
                success = false,
                latencyMs = 0L,
                detail = "No API key stored in Keystore vault for ${config.name}."
            )
        }
        if (config.baseUrl.isBlank() || config.model.isBlank()) {
            return ProviderTestResult(
                providerId = config.id,
                providerName = config.name,
                success = false,
                latencyMs = 0L,
                detail = "Base URL and Model must not be blank."
            )
        }

        val startNs = System.nanoTime()
        val result = when (config.type) {
            ProviderType.GEMINI_LIVE -> testWebSocketHandshake(
                provider = GeminiLiveProvider(config, apiKey, okHttpClient),
                config = config,
                apiKey = apiKey,
                startNs = startNs
            )
            ProviderType.OPENAI_REALTIME -> testWebSocketHandshake(
                provider = OpenAiRealtimeProvider(config, apiKey, okHttpClient),
                config = config,
                apiKey = apiKey,
                startNs = startNs
            )
            ProviderType.GEMINI_TEXT,
            ProviderType.NVIDIA_NIM,
            ProviderType.OPENAI_COMPATIBLE_TEXT -> testOpenAiCompatibleRest(
                config = config,
                apiKey = apiKey,
                startNs = startNs
            )
        }

        val sanitizedResult = result.copy(
            detail = SecretRedactor.redact(result.detail, listOf(apiKey))
        )
        SafeLog.i(
            TAG,
            "Provider test ${config.name} (${config.type}) success=${sanitizedResult.success} latency=${sanitizedResult.latencyMs}ms detail=${sanitizedResult.detail}",
            listOf(apiKey)
        )
        auditLogger?.log(
            AuditEvent(
                category = "PROVIDERS",
                action = "PROVIDER_TEST",
                summary = "${config.name} (${config.model}): ${if (sanitizedResult.success) "OK" else "FAIL"} in ${sanitizedResult.latencyMs}ms",
                riskLevel = RiskLevel.LOW,
                outcome = if (sanitizedResult.success) "SUCCESS" else "FAILED"
            )
        )
        return sanitizedResult
    }

    /**
     * Validates that [config] satisfies the specific capability required for [route]
     * (e.g. text generation does not validate REALTIME_VOICE or TOOL_CALLING).
     */
    suspend fun testProviderForRoute(
        config: ProviderConfig,
        route: ModelRoute,
        modelRouter: ModelRouter,
        apiKeyOverride: String? = null
    ): ProviderTestResult {
        val capabilityReq = RouteSelectionRequest(
            route = route,
            requiresToolCalling = route == ModelRoute.TOOL_CALLING,
            requiresVision = route == ModelRoute.VISION
        )
        if (!modelRouter.supportsRoute(config, capabilityReq)) {
            return ProviderTestResult(
                providerId = config.id,
                providerName = config.name,
                success = false,
                latencyMs = 0L,
                detail = "Model '${config.model}' (${config.type.shortLabel}) does not support ${route.label}."
            )
        }
        val baseResult = testProvider(config, apiKeyOverride)
        if (baseResult.success) {
            modelRouter.recordSuccess(config.id, baseResult.latencyMs)
        } else {
            modelRouter.recordFailure(config.id, baseResult.detail)
        }
        return baseResult
    }

    private suspend fun testWebSocketHandshake(
        provider: LlmProvider,
        config: ProviderConfig,
        apiKey: String,
        startNs: Long
    ): ProviderTestResult {
        val timeoutMs = config.timeoutMs.coerceIn(2_000L, 60_000L)
        val options = LiveSessionOptions(
            model = config.model,
            systemInstruction = "Connection verification check.",
            voiceName = "Default",
            languageBcp47 = "en-IN"
        )
        var terminalEvent: ProviderEvent? = null
        try {
            terminalEvent = withTimeoutOrNull(timeoutMs) {
                provider.connect(options)
                    .mapNotNull { event ->
                        when (event) {
                            is ProviderEvent.Connected,
                            is ProviderEvent.Error,
                            is ProviderEvent.Disconnected -> event
                            else -> null
                        }
                    }
                    .firstOrNull()
            }
        } finally {
            runCatching { provider.disconnect() }
        }
        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
        return when (terminalEvent) {
            is ProviderEvent.Connected -> ProviderTestResult(
                providerId = config.id,
                providerName = config.name,
                success = true,
                latencyMs = elapsedMs,
                detail = "Key & Live connection OK for ${config.model} (${elapsedMs} ms)"
            )
            is ProviderEvent.Error -> ProviderTestResult(
                providerId = config.id,
                providerName = config.name,
                success = false,
                latencyMs = elapsedMs,
                detail = formatFriendlyError(config, null, terminalEvent.message, apiKey)
            )
            is ProviderEvent.Disconnected -> ProviderTestResult(
                providerId = config.id,
                providerName = config.name,
                success = false,
                latencyMs = elapsedMs,
                detail = "Disconnected before handshake completed."
            )
            null -> ProviderTestResult(
                providerId = config.id,
                providerName = config.name,
                success = false,
                latencyMs = elapsedMs,
                detail = "Timed out after $timeoutMs ms waiting for handshake."
            )
            else -> ProviderTestResult(
                providerId = config.id,
                providerName = config.name,
                success = false,
                latencyMs = elapsedMs,
                detail = "Unexpected test state."
            )
        }
    }

    private suspend fun testOpenAiCompatibleRest(
        config: ProviderConfig,
        apiKey: String,
        startNs: Long
    ): ProviderTestResult = withContext(Dispatchers.IO) {
        val timeoutMs = config.timeoutMs.coerceIn(2_000L, 60_000L)
        val client = okHttpClient.newBuilder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()

        val chatUrl = OpenAiCompatibleTextProvider.normalizeChatCompletionsUrl(config.baseUrl)
        try {
            val bodyJson = buildJsonObject {
                put("model", config.model.trim())
                put("max_tokens", 8)
                put("stream", false)
                put("messages", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "user")
                        put("content", "ping")
                    })
                })
            }
            val chatReq = Request.Builder()
                .url(chatUrl)
                .header("Authorization", "Bearer $apiKey")
                .post(json.encodeToString(JsonObject.serializer(), bodyJson).toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(chatReq).execute().use { resp ->
                val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                if (resp.isSuccessful) {
                    return@withContext ProviderTestResult(
                        providerId = config.id,
                        providerName = config.name,
                        success = true,
                        latencyMs = elapsedMs,
                        detail = "Key & model '${config.model}' verified (${elapsedMs} ms)"
                    )
                }
                val rawBody = resp.body.string().take(240)
                if (resp.code == 400 && rawBody.contains("max_tokens", ignoreCase = true) &&
                    rawBody.contains("max_completion_tokens", ignoreCase = true)
                ) {
                    val retryJson = buildJsonObject {
                        put("model", config.model.trim())
                        put("max_completion_tokens", 8)
                        put("stream", false)
                        put("messages", buildJsonArray {
                            add(buildJsonObject {
                                put("role", "user")
                                put("content", "ping")
                            })
                        })
                    }
                    val retryReq = Request.Builder()
                        .url(chatUrl)
                        .header("Authorization", "Bearer $apiKey")
                        .post(json.encodeToString(JsonObject.serializer(), retryJson).toRequestBody(JSON_MEDIA_TYPE))
                        .build()
                    client.newCall(retryReq).execute().use { retryResp ->
                        val retryMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                        if (retryResp.isSuccessful) {
                            return@withContext ProviderTestResult(
                                providerId = config.id,
                                providerName = config.name,
                                success = true,
                                latencyMs = retryMs,
                                detail = "Key & model '${config.model}' verified (${retryMs} ms)"
                            )
                        }
                        val retryBody = retryResp.body.string().take(240)
                        return@withContext ProviderTestResult(
                            providerId = config.id,
                            providerName = config.name,
                            success = false,
                            latencyMs = retryMs,
                            detail = formatFriendlyError(config, retryResp.code, retryBody, apiKey)
                        )
                    }
                }
                ProviderTestResult(
                    providerId = config.id,
                    providerName = config.name,
                    success = false,
                    latencyMs = elapsedMs,
                    detail = formatFriendlyError(config, resp.code, rawBody, apiKey)
                )
            }
        } catch (t: Throwable) {
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            val msg = SecretRedactor.redact(t.message ?: t::class.simpleName ?: "Request failed", listOf(apiKey))
            ProviderTestResult(
                providerId = config.id,
                providerName = config.name,
                success = false,
                latencyMs = elapsedMs,
                detail = msg
            )
        }
    }

    private fun formatFriendlyError(
        config: ProviderConfig,
        httpCode: Int?,
        rawMessage: String,
        apiKey: String
    ): String {
        val clean = SecretRedactor.redact(rawMessage, listOf(apiKey)).trim()
        if (config.type == ProviderType.GEMINI_LIVE &&
            (clean.contains("bidiGenerateContent", ignoreCase = true) ||
                clean.contains("not found for API version", ignoreCase = true))
        ) {
            return "Model '${config.model}' doesn't support Gemini Live voice. Pick 'gemini-live-1' or 'gemini-4-live', or switch provider type to 'Gemini Text'."
        }
        return when (httpCode) {
            401 -> "Invalid API key (HTTP 401). Check your key and try again."
            403 -> "Access denied (HTTP 403). Your key may not have access to '${config.model}'."
            404 -> "Model '${config.model}' or endpoint URL not found (HTTP 404). Check the model name."
            429 -> "Rate limit or quota reached (HTTP 429). Wait a moment or set another provider as Primary."
            else -> if (httpCode != null) "HTTP $httpCode: $clean" else clean
        }
    }

    companion object {
        private const val TAG = "ProviderTester"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
