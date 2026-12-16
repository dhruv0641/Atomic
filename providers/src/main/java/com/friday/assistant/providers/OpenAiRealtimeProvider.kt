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
import java.util.concurrent.atomic.AtomicBoolean

class OpenAiRealtimeProvider(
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
    private val sessionReady = AtomicBoolean(false)
    private val closedByClient = AtomicBoolean(false)
    private val retriedWithoutTranscription = AtomicBoolean(false)

    override suspend fun connect(options: LiveSessionOptions): Flow<ProviderEvent> = callbackFlow {
        closedByClient.set(false)
        sessionReady.set(false)
        retriedWithoutTranscription.set(false)
        activeChannelClose = {
            trySend(ProviderEvent.Disconnected)
            close()
        }

        val wsUrl = OpenAiRealtimeCodec.buildWebsocketUrl(config.baseUrl, options.model)
        val request = Request.Builder()
            .url(wsUrl)
            .header("Authorization", "Bearer $apiKey")
            .build()

        SafeLog.i(
            TAG,
            "Connecting OpenAI Realtime provider=${config.name} model=${options.model} endpoint=${config.redactedEndpoint()}",
            listOf(apiKey)
        )

        val ws = okHttpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                SafeLog.d(TAG, "OpenAI Realtime socket open; awaiting session.created", listOf(apiKey))
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleServerPayload(webSocket, text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handleServerPayload(webSocket, bytes.utf8())
            }

            private fun handleServerPayload(wsConn: WebSocket, payload: String) {
                when (val frame = OpenAiRealtimeCodec.parseServerMessage(payload)) {
                    is OpenAiRealtimeFrame.SessionCreated -> {
                        val updateMsg = OpenAiRealtimeCodec.buildSessionUpdateMessage(
                            options = options,
                            includeTranscription = true
                        )
                        wsConn.send(updateMsg)
                    }
                    is OpenAiRealtimeFrame.Emitted -> {
                        for (event in frame.events) {
                            when (event) {
                                is ProviderEvent.Connected -> {
                                    sessionReady.set(true)
                                    trySend(event)
                                }
                                is ProviderEvent.Error -> {
                                    val sanitized = SecretRedactor.redact(event.message, listOf(apiKey))
                                    if (!sessionReady.get() &&
                                        !retriedWithoutTranscription.getAndSet(true) &&
                                        sanitized.contains("transcription", ignoreCase = true)
                                    ) {
                                        SafeLog.w(TAG, "Retrying session.update without transcription config")
                                        wsConn.send(
                                            OpenAiRealtimeCodec.buildSessionUpdateMessage(
                                                options = options,
                                                includeTranscription = false
                                            )
                                        )
                                    } else {
                                        trySend(event.copy(message = sanitized))
                                    }
                                }
                                else -> trySend(event)
                            }
                        }
                    }
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                val sanitizedReason = SecretRedactor.redact(reason, listOf(apiKey))
                SafeLog.i(TAG, "OpenAI Realtime closed code=$code reason=$sanitizedReason", listOf(apiKey))
                if (!closedByClient.get() && code != 1000) {
                    val detail = if (sanitizedReason.isNotBlank()) {
                        "OpenAI Realtime closed ($code): $sanitizedReason"
                    } else {
                        "OpenAI Realtime closed ($code)"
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
                SafeLog.w(TAG, "OpenAI Realtime failure: $sanitized", knownSecrets = listOf(apiKey))
                if (!closedByClient.get()) {
                    trySend(ProviderEvent.Error("OpenAI Realtime error: $sanitized", recoverable = true))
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
        if (!sessionReady.get() || pcm16Samples.isEmpty()) return
        val pcm24k = if (sampleRateHz == OpenAiRealtimeCodec.PCM_SAMPLE_RATE_HZ) {
            pcm16Samples
        } else {
            PcmResampler.resamplePcm16Bytes(
                pcm16Bytes = pcm16Samples,
                fromRateHz = sampleRateHz,
                toRateHz = OpenAiRealtimeCodec.PCM_SAMPLE_RATE_HZ
            )
        }
        val b64 = PcmResampler.encodeBase64(pcm24k)
        ws.send(OpenAiRealtimeCodec.buildAudioAppendMessage(b64))
    }

    override suspend fun finishUserAudioTurn() {
        val ws = webSocket ?: return
        if (!sessionReady.get()) return
        ws.send(OpenAiRealtimeCodec.buildAudioCommitMessage())
    }

    override suspend fun sendUserText(text: String) {
        val ws = webSocket ?: return
        if (!sessionReady.get() || text.isBlank()) return
        OpenAiRealtimeCodec.buildUserTextMessages(text).forEach { ws.send(it) }
    }

    override suspend fun sendToolResult(callId: String, outputJson: String) {
        val ws = webSocket ?: return
        if (!sessionReady.get()) return
        OpenAiRealtimeCodec.buildToolOutputMessages(callId, outputJson).forEach { ws.send(it) }
    }

    override suspend fun interrupt() {
        val ws = webSocket ?: return
        if (!sessionReady.get()) return
        ws.send(OpenAiRealtimeCodec.buildResponseCancelMessage())
    }

    override suspend fun disconnect() {
        closedByClient.set(true)
        sessionReady.set(false)
        val ws = webSocket
        webSocket = null
        runCatching { ws?.close(1000, "Client ended session") }
        activeChannelClose?.invoke()
        activeChannelClose = null
    }

    companion object {
        private const val TAG = "OpenAiRealtimeProvider"
    }
}
