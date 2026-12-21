package com.friday.assistant.providers

import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.logging.SecretRedactor
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.settings.ProviderConfig
import com.friday.assistant.settings.ProviderRepository
import com.friday.assistant.settings.ProviderType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates provider priority selection, per-provider timeout enforcement,
 * Gemini Live session resumption on GoAway/drop, and context-preserving automatic failover.
 */
@Singleton
class FailoverProviderCoordinator @Inject constructor(
    private val providerRepository: ProviderRepository,
    private val okHttpClient: OkHttpClient,
    private val sessionResumptionStore: SessionResumptionStore,
    private val auditLogger: AuditLogger? = null,
    private val settingsRepository: com.friday.assistant.settings.SettingsRepository? = null
) : LlmProvider {

    private val _activeProvider = MutableStateFlow<ProviderConfig?>(null)
    val activeProvider: StateFlow<ProviderConfig?> = _activeProvider.asStateFlow()

    private val _lastFailoverNotice = MutableStateFlow<String?>(null)
    val lastFailoverNotice: StateFlow<String?> = _lastFailoverNotice.asStateFlow()

    @Volatile
    private var currentDelegate: LlmProvider? = null
    private val closedByClient = AtomicBoolean(false)

    override val providerId: String
        get() = _activeProvider.value?.id ?: "coordinator"

    override val providerName: String
        get() = _activeProvider.value?.name ?: "Friday Coordinator"

    override val supportsDirectAudioStream: Boolean
        get() = _activeProvider.value?.type?.usesDirectAudioStream != false

    override suspend fun connect(options: LiveSessionOptions): Flow<ProviderEvent> = channelFlow {
        if (networkBlocked()) {
            clearConversationHistory()
            trySend(ProviderEvent.Error("Private Mode blocks cloud providers", recoverable = false))
            trySend(ProviderEvent.Disconnected)
            return@channelFlow
        }
        closedByClient.set(false)
        _lastFailoverNotice.value = null
        _activeProvider.value = null
        currentDelegate = null

        val enabledConfigs = providerRepository.providerConfigs.first()
            .filter { it.enabled }
            .sortedWith(compareBy<ProviderConfig> { it.priority }.thenBy { it.name.lowercase() })

        val candidates = enabledConfigs.mapNotNull { config ->
            val key = providerRepository.getDecryptedApiKey(config.id)?.trim()
            if (key.isNullOrBlank()) {
                SafeLog.w(TAG, "Skipping provider ${config.name}: missing API key in vault")
                null
            } else {
                config to key
            }
        }

        if (candidates.isEmpty()) {
            trySend(
                ProviderEvent.Error(
                    "No enabled AI provider with an API key configured. Add one in Settings.",
                    recoverable = false
                )
            )
            trySend(ProviderEvent.Disconnected)
            return@channelFlow
        }

        var failedFromProvider: ProviderConfig? = null
        var lastFailureReason = ""
        var emittedTerminalDisconnect = false

        candidateLoop@ for ((config, apiKey) in candidates) {
            if (closedByClient.get()) break@candidateLoop

            var sameProviderResumeUsed = false
            while (!closedByClient.get()) {
                val savedHandle = sessionResumptionStore.getValidHandle(config.id)
                val attemptOptions = options.copy(
                    model = config.model,
                    sessionResumptionHandle = savedHandle,
                    recentTranscriptSummary = sessionResumptionStore.formatContextSummary()
                )

                val delegate = createProvider(config, apiKey)
                currentDelegate = delegate

                val attemptOutcome = runSingleProviderAttempt(
                    delegate = delegate,
                    config = config,
                    apiKey = apiKey,
                    options = attemptOptions,
                    failedFromProvider = failedFromProvider,
                    lastFailureReason = lastFailureReason,
                    onClearedFailoverBanner = {
                        failedFromProvider = null
                        lastFailureReason = ""
                    },
                    emitEvent = { send(it) }
                )

                currentDelegate = null
                _activeProvider.value = null

                if (closedByClient.get() || attemptOutcome.cleanClientExit) {
                    emittedTerminalDisconnect = true
                    send(ProviderEvent.Disconnected)
                    break@candidateLoop
                }

                // If Gemini GoAway or transient drop happened *after* connecting and we have a
                // valid resumption handle, retry this same provider once before failing over.
                val hasValidHandle = sessionResumptionStore.getValidHandle(config.id) != null
                if ((attemptOutcome.goAwayReceived || attemptOutcome.wasConnected) &&
                    hasValidHandle &&
                    !sameProviderResumeUsed
                ) {
                    sameProviderResumeUsed = true
                    SafeLog.i(
                        TAG,
                        "Resuming ${config.name} session with stored resumption handle",
                        listOf(apiKey)
                    )
                    auditLogger?.log(
                        AuditEvent(
                            category = "PROVIDERS",
                            action = "SESSION_RESUMED",
                            summary = "Resumed ${config.name} session after ${attemptOutcome.reason}",
                            riskLevel = RiskLevel.LOW,
                            outcome = "SUCCESS"
                        )
                    )
                    continue
                }

                // Clear stale resumption handle if resumption failed or didn't apply
                sessionResumptionStore.clearHandle(config.id)
                failedFromProvider = config
                lastFailureReason = attemptOutcome.reason
                break
            }
        }

        if (!emittedTerminalDisconnect && !closedByClient.get()) {
            send(
                ProviderEvent.Error(
                    "All enabled AI providers failed. Last error: ${lastFailureReason.ifBlank { "Connection unavailable" }}",
                    recoverable = false
                )
            )
            send(ProviderEvent.Disconnected)
        }
    }.buffer(Channel.UNLIMITED)

    private data class AttemptOutcome(
        val wasConnected: Boolean,
        val cleanClientExit: Boolean,
        val goAwayReceived: Boolean,
        val reason: String
    )

    private suspend fun runSingleProviderAttempt(
        delegate: LlmProvider,
        config: ProviderConfig,
        apiKey: String,
        options: LiveSessionOptions,
        failedFromProvider: ProviderConfig?,
        lastFailureReason: String,
        onClearedFailoverBanner: () -> Unit,
        emitEvent: suspend (ProviderEvent) -> Unit
    ): AttemptOutcome = coroutineScope {
        val connectedSignal = CompletableDeferred<Boolean>()
        var wasConnected = false
        var goAwayReceived = false
        var failureReason = ""
        val partialUserBuffer = StringBuilder()
        val partialAssistantBuffer = StringBuilder()

        fun flushTurnBuffers() {
            val userText = partialUserBuffer.toString().trim()
            if (userText.isNotEmpty()) {
                sessionResumptionStore.appendTurn(isUser = true, text = userText)
                partialUserBuffer.clear()
            }
            val assistantText = partialAssistantBuffer.toString().trim()
            if (assistantText.isNotEmpty()) {
                sessionResumptionStore.appendTurn(isUser = false, text = assistantText)
                partialAssistantBuffer.clear()
            }
        }

        val collectorJob = launch {
            try {
                delegate.connect(options).collect { event ->
                    when (event) {
                        is ProviderEvent.Connected -> {
                            wasConnected = true
                            _activeProvider.value = config
                            if (!connectedSignal.isCompleted) {
                                connectedSignal.complete(true)
                            }
                            if (failedFromProvider != null && failedFromProvider.id != config.id) {
                                val notice = "Switched to ${config.name} (${failedFromProvider.name}: $lastFailureReason)"
                                _lastFailoverNotice.value = notice
                                emitEvent(
                                    ProviderEvent.FailoverOccurred(
                                        fromProviderName = failedFromProvider.name,
                                        toProviderName = config.name,
                                        reason = lastFailureReason
                                    )
                                )
                                auditLogger?.log(
                                    AuditEvent(
                                        category = "PROVIDERS",
                                        action = "PROVIDER_FAILOVER",
                                        summary = SecretRedactor.redact(notice, listOf(apiKey)),
                                        riskLevel = RiskLevel.LOW,
                                        outcome = "SUCCESS"
                                    )
                                )
                                onClearedFailoverBanner()
                            }
                            emitEvent(event)
                        }
                        is ProviderEvent.SessionResumptionUpdated -> {
                            if (event.resumable) {
                                sessionResumptionStore.putHandle(config.id, event.handle)
                            }
                            emitEvent(event)
                        }
                        is ProviderEvent.GoAwayReceived -> {
                            goAwayReceived = true
                            failureReason = "Server requested GoAway (${event.timeLeft ?: "soon"})"
                            emitEvent(event)
                        }
                        is ProviderEvent.TranscriptDelta -> {
                            if (event.isUser) {
                                if (event.isFinal && event.text.isNotBlank() && partialUserBuffer.isEmpty()) {
                                    sessionResumptionStore.appendTurn(true, event.text)
                                } else {
                                    if (event.text.isNotEmpty()) partialUserBuffer.append(event.text)
                                    if (event.isFinal) flushTurnBuffers()
                                }
                            } else {
                                if (event.isFinal && event.text.isNotBlank() && partialAssistantBuffer.isEmpty()) {
                                    sessionResumptionStore.appendTurn(false, event.text)
                                } else {
                                    if (event.text.isNotEmpty()) partialAssistantBuffer.append(event.text)
                                    if (event.isFinal) flushTurnBuffers()
                                }
                            }
                            emitEvent(event)
                        }
                        is ProviderEvent.TurnCompleted -> {
                            flushTurnBuffers()
                            emitEvent(event)
                        }
                        is ProviderEvent.Error -> {
                            val sanitized = SecretRedactor.redact(event.message, listOf(apiKey))
                            failureReason = sanitized
                            if (!wasConnected) {
                                if (!connectedSignal.isCompleted) connectedSignal.complete(false)
                                runCatching { delegate.disconnect() }
                            } else if (!event.recoverable) {
                                flushTurnBuffers()
                                runCatching { delegate.disconnect() }
                            } else {
                                // Recoverable mid-turn error (e.g. response failed or empty commit)
                                emitEvent(event.copy(message = sanitized))
                            }
                        }
                        is ProviderEvent.Disconnected -> {
                            flushTurnBuffers()
                            if (!connectedSignal.isCompleted) connectedSignal.complete(false)
                        }
                        else -> emitEvent(event)
                    }
                }
            } catch (t: Throwable) {
                if (!closedByClient.get()) {
                    failureReason = SecretRedactor.redact(
                        t.message ?: t::class.simpleName ?: "Provider failure",
                        listOf(apiKey)
                    )
                }
                if (!connectedSignal.isCompleted) connectedSignal.complete(false)
            }
        }

        val handshakeOk = withTimeoutOrNull(config.timeoutMs.coerceIn(2_000L, 120_000L)) {
            connectedSignal.await()
        }

        if (handshakeOk != true && !closedByClient.get()) {
            if (handshakeOk == null && failureReason.isBlank()) {
                failureReason = "Timed out after ${config.timeoutMs} ms"
            }
            runCatching { delegate.disconnect() }
            collectorJob.cancel()
            return@coroutineScope AttemptOutcome(
                wasConnected = false,
                cleanClientExit = false,
                goAwayReceived = false,
                reason = failureReason.ifBlank { "Handshake failed" }
            )
        }

        collectorJob.join()
        flushTurnBuffers()
        AttemptOutcome(
            wasConnected = wasConnected,
            cleanClientExit = closedByClient.get(),
            goAwayReceived = goAwayReceived,
            reason = failureReason.ifBlank { "Connection closed" }
        )
    }

    private fun createProvider(config: ProviderConfig, apiKey: String): LlmProvider {
        return when (config.type) {
            ProviderType.GEMINI_LIVE -> GeminiLiveProvider(config, apiKey, okHttpClient)
            ProviderType.OPENAI_REALTIME -> OpenAiRealtimeProvider(config, apiKey, okHttpClient)
            ProviderType.GEMINI_TEXT,
            ProviderType.NVIDIA_NIM,
            ProviderType.OPENAI_COMPATIBLE_TEXT -> OpenAiCompatibleTextProvider(config, apiKey, okHttpClient)
        }
    }

    private suspend fun networkBlocked(): Boolean = settingsRepository?.settings?.first()?.privateMode == true

    override suspend fun sendUserAudio(pcm16Samples: ByteArray, sampleRateHz: Int) {
        if (networkBlocked()) { disconnect(); clearConversationHistory(); return }
        currentDelegate?.sendUserAudio(pcm16Samples, sampleRateHz)
    }

    override suspend fun finishUserAudioTurn() {
        if (networkBlocked()) { disconnect(); clearConversationHistory(); return }
        currentDelegate?.finishUserAudioTurn()
    }

    override suspend fun sendUserText(text: String) {
        if (networkBlocked()) { disconnect(); clearConversationHistory(); return }
        currentDelegate?.sendUserText(text)
    }

    override suspend fun sendToolResult(callId: String, outputJson: String) {
        if (networkBlocked()) { disconnect(); clearConversationHistory(); return }
        currentDelegate?.sendToolResult(callId, outputJson)
    }

    override suspend fun interrupt() {
        currentDelegate?.interrupt()
    }

    override suspend fun disconnect() {
        closedByClient.set(true)
        val delegate = currentDelegate
        currentDelegate = null
        _activeProvider.value = null
        runCatching { delegate?.disconnect() }
    }

    fun clearConversationHistory() {
        sessionResumptionStore.clearConversation()
    }

    companion object {
        private const val TAG = "FailoverCoordinator"
    }
}
