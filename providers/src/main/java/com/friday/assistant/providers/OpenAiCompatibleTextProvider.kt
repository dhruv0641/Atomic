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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val requestMutex = Mutex()
    private val stateLock = Any()
    private val messages = mutableListOf<JsonObject>()
    private val pendingToolCallIds = linkedSetOf<String>()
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
        synchronized(stateLock) {
            messages.clear()
            pendingToolCallIds.clear()
            if (systemText.isNotBlank()) {
                messages += buildJsonObject {
                    put("role", "system")
                    put("content", systemText)
                }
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
            synchronized(stateLock) {
                pendingToolCallIds.clear()
            }
            job.cancel()
        }
    }.buffer(Channel.UNLIMITED)

    override suspend fun sendUserAudio(pcm16Samples: ByteArray, sampleRateHz: Int) {
        // Text API uses on-device SpeechRecognizer transcripts via sendUserText().
    }

    override suspend fun sendUserText(text: String) {
        val trimmed = text.trim()
        if (!active.get() || trimmed.isEmpty()) return
        requestMutex.withLock {
            if (!active.get()) return
            synchronized(stateLock) {
                pendingToolCallIds.clear()
                messages += buildJsonObject {
                    put("role", "user")
                    put("content", trimmed)
                }
            }
            executeChatCompletionLocked()
        }
    }

    override suspend fun sendToolResult(callId: String, outputJson: String) {
        if (!active.get()) return
        requestMutex.withLock {
            if (!active.get()) return
            val allBatchResultsCollected = synchronized(stateLock) {
                messages += buildJsonObject {
                    put("role", "tool")
                    put("tool_call_id", callId)
                    put("content", outputJson)
                }
                pendingToolCallIds.remove(callId)
                pendingToolCallIds.isEmpty()
            }
            if (allBatchResultsCollected) {
                executeChatCompletionLocked()
            }
        }
    }

    override suspend fun interrupt() {
        inFlightCall?.cancel()
        inFlightCall = null
        synchronized(stateLock) {
            pendingToolCallIds.clear()
        }
        if (active.get()) {
            eventSink.tryEmit(ProviderEvent.Interrupted)
        }
    }

    override suspend fun disconnect() {
        active.set(false)
        inFlightCall?.cancel()
        inFlightCall = null
        synchronized(stateLock) {
            pendingToolCallIds.clear()
        }
        activeChannelClose?.invoke()
        activeChannelClose = null
    }

    private suspend fun executeChatCompletionLocked() = withContext(Dispatchers.IO) {
        val opts = currentOptions ?: return@withContext
        val endpoint = normalizeChatCompletionsUrl(config.baseUrl)
        val snapshotMessages = synchronized(stateLock) { messages.toList() }
        val payload = buildJsonObject {
            put("model", opts.model.trim())
            put("stream", true)
            put("messages", buildJsonArray {
                snapshotMessages.forEach { add(it) }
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
                    handleStreamingResponse(body.source())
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

    private suspend fun handleStreamingResponse(source: okio.BufferedSource) {
        val fullAssistantText = StringBuilder()
        val reasoningContent = StringBuilder()
        val assistantExtraFields = linkedMapOf<String, JsonElement>()
        val toolAccumulators = sortedMapOf<Int, MutableToolCall>()

        while (active.get() && !source.exhausted()) {
            val line = source.readUtf8Line() ?: break
            if (!line.startsWith("data:")) continue
            val data = line.removePrefix("data:").trim()
            if (data == "[DONE]") break
            if (data.isEmpty()) continue

            val chunk = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull()
                ?: continue
            val choice = (chunk["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
                ?: continue

            // Preserve any choice-level opaque provider metadata if emitted (without fabricating anything).
            choice["extra_content"]?.let { assistantExtraFields["extra_content"] = it }
            choice["thought_signature"]?.let { assistantExtraFields["thought_signature"] = it }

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

            (delta["reasoning_content"] ?: delta["reasoning"]).safeStringOrNull()?.let { rToken ->
                if (rToken.isNotEmpty()) {
                    reasoningContent.append(rToken)
                }
            }

            delta.forEach { (key, value) ->
                if (key !in STANDARD_DELTA_KEYS && value !is JsonNull) {
                    assistantExtraFields[key] = value
                }
            }

            val toolCallsDelta = delta["tool_calls"] as? JsonArray
            toolCallsDelta?.forEach { tcEl ->
                val tcObj = tcEl as? JsonObject ?: return@forEach
                val idx = (tcObj["index"] as? JsonPrimitive)?.intOrNull ?: 0
                val acc = toolAccumulators.getOrPut(idx) { MutableToolCall() }
                tcObj["id"].safeStringOrNull()?.let { if (it.isNotBlank()) acc.id = it }
                tcObj["type"].safeStringOrNull()?.let { if (it.isNotBlank()) acc.type = it }
                // Preserve provider metadata such as Gemini's `extra_content` / `thought_signature`.
                tcObj.forEach { (key, value) ->
                    if (key !in STANDARD_TOOL_CALL_KEYS && value !is JsonNull) {
                        acc.extraFields[key] = value
                    }
                }
                val fn = tcObj["function"] as? JsonObject
                fn?.get("name").safeStringOrNull()?.let { acc.name += it }
                fn?.get("arguments").safeStringOrNull()?.let { acc.arguments.append(it) }
                fn?.forEach { (key, value) ->
                    if (key !in STANDARD_FUNCTION_KEYS && value !is JsonNull) {
                        acc.functionExtraFields[key] = value
                    }
                }
            }
        }

        if (!active.get()) return

        val assistantString = fullAssistantText.toString()
        if (assistantString.isNotEmpty()) {
            eventSink.emit(
                ProviderEvent.TranscriptDelta(
                    text = assistantString,
                    isUser = false,
                    isFinal = true
                )
            )
        }

        // Normalize tool call IDs once so history and emitted events match identically.
        toolAccumulators.entries.forEach { (idx, tc) ->
            if (tc.id.isBlank()) {
                tc.id = "call_${idx}_${System.nanoTime()}"
            }
        }

        val hasAssistantPayload = assistantString.isNotEmpty() ||
            toolAccumulators.isNotEmpty() ||
            reasoningContent.isNotEmpty() ||
            assistantExtraFields.isNotEmpty()

        if (hasAssistantPayload) {
            val combinedAssistantMessage = buildJsonObject {
                put("role", "assistant")
                if (assistantString.isNotEmpty()) {
                    put("content", assistantString)
                }
                if (reasoningContent.isNotEmpty()) {
                    put("reasoning_content", reasoningContent.toString())
                }
                assistantExtraFields.forEach { (key, value) ->
                    put(key, value)
                }
                if (toolAccumulators.isNotEmpty()) {
                    put("tool_calls", buildJsonArray {
                        toolAccumulators.values.forEach { tc ->
                            add(buildJsonObject {
                                put("id", tc.id)
                                put("type", tc.type.ifBlank { "function" })
                                tc.extraFields.forEach { (key, value) ->
                                    put(key, value)
                                }
                                put("function", buildJsonObject {
                                    put("name", tc.name)
                                    put("arguments", tc.arguments.toString())
                                    tc.functionExtraFields.forEach { (key, value) ->
                                        put(key, value)
                                    }
                                })
                            })
                        }
                    })
                }
            }

            synchronized(stateLock) {
                messages += combinedAssistantMessage
                toolAccumulators.values.forEach { tc ->
                    pendingToolCallIds += tc.id
                }
            }

            toolAccumulators.values.forEach { tc ->
                val argsObj = runCatching {
                    json.parseToJsonElement(tc.arguments.toString()).jsonObject
                }.getOrElse { JsonObject(emptyMap()) }
                eventSink.emit(
                    ProviderEvent.ToolCallRequested(
                        callId = tc.id,
                        name = tc.name,
                        arguments = argsObj
                    )
                )
            }
        }

        eventSink.emit(ProviderEvent.TurnCompleted(isAssistantTurn = true))
    }

    private suspend fun handleNonStreamingResponse(rawJson: String) {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return
        val choice = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject ?: return
        val message = choice["message"]?.jsonObject ?: return

        val resolvedCalls = mutableListOf<ProviderEvent.ToolCallRequested>()
        val rawToolCalls = message["tool_calls"] as? JsonArray
        val normalizedToolCalls = rawToolCalls?.let { arr ->
            buildJsonArray {
                arr.forEachIndexed { idx, tcEl ->
                    val tc = tcEl as? JsonObject ?: return@forEachIndexed
                    val id = tc["id"].safeStringOrNull()?.takeIf { it.isNotBlank() }
                        ?: "call_${idx}_${System.nanoTime()}"
                    val fn = tc["function"] as? JsonObject
                    val name = fn?.get("name").safeStringOrNull().orEmpty()
                    val argsStr = fn?.get("arguments").safeStringOrNull().orEmpty()
                    val argsObj = runCatching { json.parseToJsonElement(argsStr).jsonObject }
                        .getOrElse { JsonObject(emptyMap()) }
                    if (name.isNotBlank()) {
                        resolvedCalls += ProviderEvent.ToolCallRequested(id, name, argsObj)
                    }
                    add(buildJsonObject {
                        tc.forEach { (k, v) -> put(k, v) }
                        if (!tc.containsKey("id")) put("id", id)
                    })
                }
            }
        }

        // Preserve the complete assistant message, including tool_calls and provider metadata.
        val preservedMessage = buildJsonObject {
            message.forEach { (key, value) ->
                if (key == "tool_calls" && normalizedToolCalls != null) {
                    put("tool_calls", normalizedToolCalls)
                } else {
                    put(key, value)
                }
            }
            choice["extra_content"]?.let { if (!message.containsKey("extra_content")) put("extra_content", it) }
            choice["thought_signature"]?.let { if (!message.containsKey("thought_signature")) put("thought_signature", it) }
        }

        synchronized(stateLock) {
            messages += preservedMessage
            resolvedCalls.forEach { call ->
                pendingToolCallIds += call.callId
            }
        }

        val content = message["content"].safeStringOrNull().orEmpty()
        if (content.isNotEmpty()) {
            eventSink.emit(ProviderEvent.TranscriptDelta(content, isUser = false, isFinal = true))
        }
        resolvedCalls.forEach { call ->
            eventSink.emit(call)
        }
        eventSink.emit(ProviderEvent.TurnCompleted(isAssistantTurn = true))
    }

    private class MutableToolCall(
        var id: String = "",
        var type: String = "function",
        var name: String = "",
        val extraFields: LinkedHashMap<String, JsonElement> = linkedMapOf(),
        val functionExtraFields: LinkedHashMap<String, JsonElement> = linkedMapOf(),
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
        private val STANDARD_DELTA_KEYS = setOf("role", "content", "tool_calls", "refusal", "reasoning_content", "reasoning")
        private val STANDARD_TOOL_CALL_KEYS = setOf("index", "id", "type", "function")
        private val STANDARD_FUNCTION_KEYS = setOf("name", "arguments")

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
