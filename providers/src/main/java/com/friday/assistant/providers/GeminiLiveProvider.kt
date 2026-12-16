package com.friday.assistant.providers

import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.logging.SecretRedactor
import com.friday.assistant.settings.ProviderConfig
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class GeminiLiveProvider(
    private val config: ProviderConfig,
    private val apiKey: String,
    private val okHttpClient: OkHttpClient
) : LlmProvider {

    override val providerId: String = config.id
    override val providerName: String = config.name
    override val supportsDirectAudioStream: Boolean = true

    @Volatile
    private var webSocket: WebSocket? = null
    @Volatile
    private var activeChannelClose: (() -> Unit)? = null
    private val setupComplete = AtomicBoolean(false)
    private val closedByClient = AtomicBoolean(false)
    private val pendingToolNames = ConcurrentHashMap<String, String>()

    override suspend fun connect(options: LiveSessionOptions): Flow<ProviderEvent> = callbackFlow {
        closedByClient.set(false)
        setupComplete.set(false)
        pendingToolNames.clear()
        activeChannelClose = {
            trySend(ProviderEvent.Disconnected)
            close()
        }

        val fullUrl = GeminiLiveCodec.buildWebsocketUrl(config.baseUrl, apiKey)
        val request = Request.Builder()
            .url(fullUrl)
            .build()

        SafeLog.i(
            TAG,
            "Connecting Gemini Live provider=${config.name} model=${options.model} endpoint=${config.redactedEndpoint()}",
            listOf(apiKey)
        )

        val ws = okHttpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val setupPayload = GeminiLiveCodec.buildSetupMessage(options)
                val sent = webSocket.send(setupPayload)
                if (!sent) {
                    trySend(ProviderEvent.Error("Failed to transmit Gemini setup payload.", recoverable = true))
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleServerPayload(text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handleServerPayload(bytes.utf8())
            }

            private fun handleServerPayload(payload: String) {
                val events = GeminiLiveCodec.parseServerMessage(payload)
                for (event in events) {
                    when (event) {
                        is ProviderEvent.Connected -> {
                            setupComplete.set(true)
                            trySend(event)
                        }
                        is ProviderEvent.ToolCallRequested -> {
                            pendingToolNames[event.callId] = event.name
                            trySend(event)
                        }
                        is ProviderEvent.Error -> {
                            trySend(
                                event.copy(
                                    message = SecretRedactor.redact(event.message, listOf(apiKey))
                                )
                            )
                        }
                        else -> trySend(event)
                    }
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                val sanitizedReason = SecretRedactor.redact(reason, listOf(apiKey))
                SafeLog.i(TAG, "Gemini WebSocket closed code=$code reason=$sanitizedReason", listOf(apiKey))
                if (!closedByClient.get() && code != 1000) {
                    val detail = if (sanitizedReason.isNotBlank()) {
                        "Gemini closed ($code): $sanitizedReason"
                    } else {
                        "Gemini connection closed ($code)"
                    }
                    trySend(ProviderEvent.Error(detail, recoverable = true))
                }
                trySend(ProviderEvent.Disconnected)
                close()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val httpInfo = response?.let { " HTTP ${it.code}" }.orEmpty()
                val rawMessage = t.message ?: t::class.simpleName ?: "WebSocket failure"
                val sanitized = SecretRedactor.redact("$rawMessage$httpInfo", listOf(apiKey))
                SafeLog.w(TAG, "Gemini WebSocket failure: $sanitized", knownSecrets = listOf(apiKey))
                if (!closedByClient.get()) {
                    trySend(ProviderEvent.Error("Gemini Live error: $sanitized", recoverable = true))
                    trySend(ProviderEvent.Disconnected)
                }
                close()
            }
        })

        webSocket = ws

        awaitClose {
            closedByClient.set(true)
            activeChannelClose = null
            runCatching { ws.close(1000, "Flow closed") }
            if (webSocket === ws) {
                webSocket = null
            }
        }
    }.buffer(Channel.UNLIMITED)

    override suspend fun sendUserAudio(pcm16Samples: ByteArray, sampleRateHz: Int) {
        val ws = webSocket ?: return
        if (!setupComplete.get() || pcm16Samples.isEmpty()) return
        val pcm16k = if (sampleRateHz == GeminiLiveCodec.INPUT_SAMPLE_RATE_HZ) {
            pcm16Samples
        } else {
            PcmResampler.resamplePcm16Bytes(
                pcm16Bytes = pcm16Samples,
                fromRateHz = sampleRateHz,
                toRateHz = GeminiLiveCodec.INPUT_SAMPLE_RATE_HZ
            )
        }
        val b64 = PcmResampler.encodeBase64(pcm16k)
        ws.send(GeminiLiveCodec.buildAudioChunkMessage(b64))
    }

    override suspend fun finishUserAudioTurn() {
        val ws = webSocket ?: return
        if (!setupComplete.get()) return
        ws.send(GeminiLiveCodec.buildAudioStreamEndMessage())
    }

    override suspend fun sendUserText(text: String) {
        val ws = webSocket ?: return
        if (!setupComplete.get() || text.isBlank()) return
        ws.send(GeminiLiveCodec.buildTextInputMessage(text))
    }

    override suspend fun sendToolResult(callId: String, outputJson: String) {
        val ws = webSocket ?: return
        if (!setupComplete.get()) return
        val toolName = pendingToolNames.remove(callId) ?: "tool"
        ws.send(GeminiLiveCodec.buildToolResponseMessage(callId, toolName, outputJson))
    }

    override suspend fun interrupt() {
        // Gemini Live handles barge-in automatically when new user audio arrives.
    }

    override suspend fun disconnect() {
        closedByClient.set(true)
        setupComplete.set(false)
        val ws = webSocket
        webSocket = null
        runCatching { ws?.close(1000, "Client ended session") }
        activeChannelClose?.invoke()
        activeChannelClose = null
    }

    companion object {
        private const val TAG = "GeminiLiveProvider"
    }
}
