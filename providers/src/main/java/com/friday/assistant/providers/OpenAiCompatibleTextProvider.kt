package com.friday.assistant.providers

import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.logging.SecretRedactor
import com.friday.assistant.settings.ProviderConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * OpenAI-compatible REST + SSE chat completions adapter.
 * Paired by `:voice` with on-device SpeechRecognizer and TextToSpeech.
 */
class OpenAiCompatibleTextProvider(
    private val config: ProviderConfig,
    private val apiKey: String,
    private val okHttpClient: OkHttpClient
) : LlmProvider {

    override val providerId: String = config.id
    override val providerName: String = config.name
    override val supportsDirectAudioStream: Boolean = false

    private val json = Json { ignoreUnknownKeys = true }
    private val active = AtomicBoolean(false)
    private val eventSink = MutableSharedFlow<ProviderEvent>(extraBufferCapacity = 128)
    private val messages = Collections.synchronizedList(mutableListOf<JsonObject>())
    private var currentOptions: LiveSessionOptions? = null

    @Volatile
    private var inFlightCall: Call? = null
    @Volatile
    private var activeChannelClose: (() -> Unit)? = null

    override suspend fun connect(options: LiveSessionOptions): Flow<ProviderEvent> = callbackFlow {
        activeChannelClose = {
            trySend(ProviderEvent.Disconnected)
            close()
        }
        currentOptions = options
        messages.clear()
        val systemText = buildString {
            append(options.systemInstruction.trim())
            if (options.languageBcp47.isNotBlank()) {
                append("\nRespond in locale ${options.languageBcp47} unless the user speaks another language.")
            }
            if (options.recentTranscriptSummary.isNotBlank()) {
                append("\n\nRecent conversation context:\n")
                append(options.recentTranscriptSummary)
            }
        }
        if (systemText.isNotBlank()) {
            messages += buildJsonObject {
                put("role", "system")
                put("content", systemText)
            }
        }

        active.set(true)
        SafeLog.i(
            TAG,
            "OpenAI-compatible text provider ready: name=${config.name} model=${options.model} endpoint=${config.redactedEndpoint()}",
            listOf(apiKey)
        )
        trySend(ProviderEvent.Connected)

        val job = launch {
            eventSink.collect { event ->
                trySend(event)
            }
        }

        awaitClose {
            active.set(false)
            activeChannelClose = null
            inFlightCall?.cancel()
            job.cancel()
        }
    }.buffer(Channel.UNLIMITED)

    override suspend fun sendUserAudio(pcm16Samples: ByteArray, sampleRateHz: Int) {
        // Text API uses on-device SpeechRecognizer transcripts via sendUserText().
    }

    override suspend fun sendUserText(text: String) {
        val trimmed = text.trim()
        if (!active.get() || trimmed.isEmpty()) return
        messages += buildJsonObject {
            put("role", "user")
            put("content", trimmed)
        }
        executeChatCompletion()
    }

    override suspend fun sendToolResult(callId: String, outputJson: String) {
        if (!active.get()) return
        messages += buildJsonObject {
            put("role", "tool")
            put("tool_call_id", callId)
            put("content", outputJson)
        }
        executeChatCompletion()
    }

    override suspend fun interrupt() {
        inFlightCall?.cancel()
        inFlightCall = null
        if (active.get()) {
            eventSink.tryEmit(ProviderEvent.Interrupted)
        }
    }

    override suspend fun disconnect() {
        active.set(false)
        inFlightCall?.cancel()
        inFlightCall = null
        activeChannelClose?.invoke()
        activeChannelClose = null
    }

    private suspend fun executeChatCompletion() = withContext(Dispatchers.IO) {
        val opts = currentOptions ?: return@withContext
        val endpoint = normalizeChatCompletionsUrl(config.baseUrl)
        val payload = buildJsonObject {
            put("model", opts.model.trim())
            put("stream", true)
            put("messages", buildJsonArray {
                synchronized(messages) {
                    messages.forEach { add(it) }
                }
            })
            if (opts.tools.isNotEmpty()) {
                put("tools", buildJsonArray {
                    opts.tools.forEach { tool ->
                        add(buildJsonObject {
                            put("type", "function")
                            put("function", buildJsonObject {
                                put("name", tool.name)
                                put("description", tool.description)
                                put("parameters", tool.parametersSchema)
                            })
                        })
                    }
                })
                put("tool_choice", "auto")
            }
        }

        val request = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "text/event-stream")
            .post(json.encodeToString(JsonObject.serializer(), payload).toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val callClient = okHttpClient.newBuilder()
            .readTimeout(config.timeoutMs.coerceAtLeast(5_000L), TimeUnit.MILLISECONDS)
            .callTimeout(config.timeoutMs.coerceAtLeast(5_000L), TimeUnit.MILLISECONDS)
            .build()

        val call = callClient.newCall(request)
        inFlightCall = call
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val errBody = response.body.string().take(300)
                    val sanitized = SecretRedactor.redact(
                        "HTTP ${response.code}: $errBody",
                        listOf(apiKey)
                    )
                    eventSink.emit(ProviderEvent.Error("Text API error: $sanitized", recoverable = true))
                    return@withContext
                }

                val body = response.body

                val contentType = response.header("Content-Type").orEmpty()
                if (contentType.contains("application/json", ignoreCase = true)) {
                    val rawJson = body.string()
                    handleNonStreamingResponse(rawJson)
                } else {
                    val source = body.source()
                    val fullAssistantText = StringBuilder()
                    val toolAccumulators = sortedMapOf<Int, MutableToolCall>()

                    while (active.get() && !source.exhausted()) {
                        val line = source.readUtf8Line() ?: break
                        if (!line.startsWith("data:")) continue
                        val data = line.removePrefix("data:").trim()
                        if (data == "[DONE]") break
                        if (data.isEmpty()) continue

                        val chunk = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull()
                            ?: continue
                        val choice = chunk["choices"]?.let { it as? JsonArray }?.firstOrNull() as? JsonObject
                            ?: continue
                        val delta = choice["delta"] as? JsonObject ?: continue

                        delta["content"].safeStringOrNull()?.let { token ->
                            if (token.isNotEmpty()) {
                                fullAssistantText.append(token)
                                eventSink.emit(
                                    ProviderEvent.TranscriptDelta(
                                        text = token,
                                        isUser = false,
                                        isFinal = false
                                    )
                                )
                            }
                        }

                        val toolCallsDelta = delta["tool_calls"] as? JsonArray
                        toolCallsDelta?.forEach { tcEl ->
                            val tcObj = tcEl as? JsonObject ?: return@forEach
                            val idx = (tcObj["index"] as? JsonPrimitive)?.intOrNull ?: 0
                            val acc = toolAccumulators.getOrPut(idx) { MutableToolCall() }
                            tcObj["id"].safeStringOrNull()?.let { acc.id = it }
                            (tcObj["extra_content"] as? JsonObject)?.let { acc.extraContent = it }
                            val fn = tcObj["function"] as? JsonObject
                            fn?.get("name").safeStringOrNull()?.let { acc.name += it }
                            fn?.get("arguments").safeStringOrNull()?.let { acc.arguments.append(it) }
                        }
                    }

                    val assistantString = fullAssistantText.toString()
                    if (assistantString.isNotEmpty()) {
                        messages += buildJsonObject {
                            put("role", "assistant")
                            put("content", assistantString)
                        }
                        eventSink.emit(
                            ProviderEvent.TranscriptDelta(
                                text = assistantString,
                                isUser = false,
                                isFinal = true
                            )
                        )
                    }

                    if (toolAccumulators.isNotEmpty()) {
                        val toolCallsJson = buildJsonArray {
                            toolAccumulators.values.forEach { tc ->
                                add(buildJsonObject {
                                    if (tc.id.isBlank()) tc.id = "call_${System.nanoTime()}"
                                    put("id", tc.id)
                                    put("type", "function")
                                    // Gemini validates this opaque signature on the next tool turn.
                                    tc.extraContent?.let { put("extra_content", it) }
                                    put("function", buildJsonObject {
                                        put("name", tc.name)
                                        put("arguments", tc.arguments.toString())
                                    })
                                })
                            }
                        }
                        messages += buildJsonObject {
                            put("role", "assistant")
                            put("tool_calls", toolCallsJson)
                        }
                        toolAccumulators.values.forEach { tc ->
                            val argsObj = runCatching {
                                json.parseToJsonElement(tc.arguments.toString()).jsonObject
                            }.getOrElse { JsonObject(emptyMap()) }
                            eventSink.emit(
                                ProviderEvent.ToolCallRequested(
                                    callId = tc.id.ifBlank { "call_${System.nanoTime()}" },
                                    name = tc.name,
                                    arguments = argsObj
                                )
                            )
                        }
                    }

                    eventSink.emit(ProviderEvent.TurnCompleted(isAssistantTurn = true))
                }
            }
        } catch (t: Throwable) {
            if (!call.isCanceled()) {
                val sanitized = SecretRedactor.redact(
                    t.message ?: t::class.simpleName ?: "Network failure",
                    listOf(apiKey)
                )
                SafeLog.w(TAG, "Text completion failed: $sanitized", knownSecrets = listOf(apiKey))
                eventSink.emit(ProviderEvent.Error("Text provider failed: $sanitized", recoverable = true))
            }
        } finally {
            if (inFlightCall === call) {
                inFlightCall = null
            }
        }
    }

    private suspend fun handleNonStreamingResponse(rawJson: String) {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return
        val message = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject
            ?: return
        // Preserve the complete assistant message, including tool calls and provider metadata.
        messages += message
        val content = message["content"].safeStringOrNull().orEmpty()
        if (content.isNotEmpty()) {
            eventSink.emit(ProviderEvent.TranscriptDelta(content, isUser = false, isFinal = true))
        }
        val toolCalls = message["tool_calls"] as? JsonArray
        toolCalls?.forEach { tcEl ->
            val tc = tcEl as? JsonObject ?: return@forEach
            val id = tc["id"].safeStringOrNull() ?: "call_${System.nanoTime()}"
            val fn = tc["function"] as? JsonObject ?: return@forEach
            val name = fn["name"].safeStringOrNull() ?: return@forEach
            val argsStr = fn["arguments"].safeStringOrNull().orEmpty()
            val argsObj = runCatching { json.parseToJsonElement(argsStr).jsonObject }
                .getOrElse { JsonObject(emptyMap()) }
            eventSink.emit(ProviderEvent.ToolCallRequested(id, name, argsObj))
        }
        eventSink.emit(ProviderEvent.TurnCompleted(isAssistantTurn = true))
    }

    private class MutableToolCall(
        var id: String = "",
        var name: String = "",
        var extraContent: JsonObject? = null,
        val arguments: StringBuilder = StringBuilder()
    )

    private fun JsonElement?.safeStringOrNull(): String? {
        val prim = this as? JsonPrimitive ?: return null
        if (prim is JsonNull) return null
        return if (prim.isString) prim.content else prim.toString()
    }

    companion object {
        private const val TAG = "OpenAiTextProvider"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun normalizeChatCompletionsUrl(baseUrl: String): String {
            val trimmed = baseUrl.trim().trimEnd('/')
            return if (trimmed.endsWith("/chat/completions", ignoreCase = true)) {
                trimmed
            } else {
                "$trimmed/chat/completions"
            }
        }
    }
}
