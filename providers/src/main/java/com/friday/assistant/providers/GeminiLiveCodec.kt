package com.friday.assistant.providers

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Pure Kotlin wire encoder/decoder for the Gemini Live API BidiGenerateContent WebSocket protocol.
 */
object GeminiLiveCodec {

    const val INPUT_SAMPLE_RATE_HZ = 16_000
    const val DEFAULT_OUTPUT_SAMPLE_RATE_HZ = 24_000

    private val json = Json { ignoreUnknownKeys = true }

    fun buildWebsocketUrl(baseUrl: String, apiKey: String): String {
        val cleanBase = baseUrl.trim()
        val encodedKey = URLEncoder.encode(apiKey, StandardCharsets.UTF_8.name())
        val separator = if (cleanBase.contains("?")) "&" else "?"
        return "$cleanBase${separator}key=$encodedKey"
    }

    fun buildSetupMessage(options: LiveSessionOptions): String {
        val modelResource = if (options.model.startsWith("models/")) {
            options.model.trim()
        } else {
            "models/${options.model.trim()}"
        }
        val effectiveInstruction = buildString {
            append(options.systemInstruction.trim())
            if (options.languageBcp47.isNotBlank()) {
                append("\nPreferred user language locale: ${options.languageBcp47}.")
            }
            if (options.recentTranscriptSummary.isNotBlank() && options.sessionResumptionHandle.isNullOrBlank()) {
                append("\n\nRecent conversation context to continue seamlessly:\n")
                append(options.recentTranscriptSummary)
            }
        }

        val root = buildJsonObject {
            put("setup", buildJsonObject {
                put("model", modelResource)
                put("generationConfig", buildJsonObject {
                    put("responseModalities", buildJsonArray { add(JsonPrimitive("AUDIO")) })
                    val voice = options.voiceName.trim()
                    if (voice.isNotEmpty() && !voice.equals("Default", ignoreCase = true)) {
                        put("speechConfig", buildJsonObject {
                            put("voiceConfig", buildJsonObject {
                                put("prebuiltVoiceConfig", buildJsonObject {
                                    put("voiceName", voice)
                                })
                            })
                        })
                    }
                })
                if (effectiveInstruction.isNotBlank()) {
                    put("systemInstruction", buildJsonObject {
                        put("parts", buildJsonArray {
                            add(buildJsonObject { put("text", effectiveInstruction) })
                        })
                    })
                }
                put("inputAudioTranscription", buildJsonObject {})
                put("outputAudioTranscription", buildJsonObject {})
                put("contextWindowCompression", buildJsonObject {
                    put("slidingWindow", buildJsonObject {})
                })
                put("sessionResumption", buildJsonObject {
                    options.sessionResumptionHandle?.takeIf { it.isNotBlank() }?.let { handle ->
                        put("handle", handle)
                    }
                })
                if (options.tools.isNotEmpty()) {
                    put("tools", buildJsonArray {
                        add(buildJsonObject {
                            put("functionDeclarations", buildJsonArray {
                                options.tools.forEach { tool ->
                                    add(buildJsonObject {
                                        put("name", tool.name)
                                        put("description", tool.description)
                                        put("parameters", tool.parametersSchema)
                                    })
                                }
                            })
                        })
                    })
                }
            })
        }
        return json.encodeToString(JsonObject.serializer(), root)
    }

    fun buildAudioChunkMessage(base64Pcm16k: String): String {
        val root = buildJsonObject {
            put("realtimeInput", buildJsonObject {
                put("audio", buildJsonObject {
                    put("data", base64Pcm16k)
                    put("mimeType", "audio/pcm;rate=$INPUT_SAMPLE_RATE_HZ")
                })
            })
        }
        return json.encodeToString(JsonObject.serializer(), root)
    }

    fun buildAudioStreamEndMessage(): String {
        val root = buildJsonObject {
            put("realtimeInput", buildJsonObject {
                put("audioStreamEnd", true)
            })
        }
        return json.encodeToString(JsonObject.serializer(), root)
    }

    fun buildTextInputMessage(text: String): String {
        val root = buildJsonObject {
            put("realtimeInput", buildJsonObject {
                put("text", text)
            })
        }
        return json.encodeToString(JsonObject.serializer(), root)
    }

    fun buildToolResponseMessage(callId: String, name: String, outputJson: String): String {
        val parsedResult: JsonElement = runCatching {
            json.parseToJsonElement(outputJson)
        }.getOrElse {
            JsonPrimitive(outputJson)
        }
        val responseObj = if (parsedResult is JsonObject) {
            parsedResult
        } else {
            buildJsonObject { put("result", parsedResult) }
        }
        val root = buildJsonObject {
            put("toolResponse", buildJsonObject {
                put("functionResponses", buildJsonArray {
                    add(buildJsonObject {
                        put("id", callId)
                        put("name", name)
                        put("response", responseObj)
                    })
                })
            })
        }
        return json.encodeToString(JsonObject.serializer(), root)
    }

    fun parseServerMessage(rawText: String): List<ProviderEvent> {
        val root = runCatching { json.parseToJsonElement(rawText).jsonObject }.getOrNull()
            ?: return emptyList()

        val events = mutableListOf<ProviderEvent>()

        if (root.containsKey("setupComplete")) {
            events += ProviderEvent.Connected
        }

        root["sessionResumptionUpdate"]?.jsonObjectOrNull()?.let { update ->
            val newHandle = update["newHandle"]?.jsonPrimitive?.contentOrNull
            val resumable = update["resumable"]?.jsonPrimitive?.booleanOrNull ?: true
            if (!newHandle.isNullOrBlank()) {
                events += ProviderEvent.SessionResumptionUpdated(
                    handle = newHandle,
                    resumable = resumable
                )
            }
        }

        root["goAway"]?.jsonObjectOrNull()?.let { goAway ->
            val timeLeft = goAway["timeLeft"]?.jsonPrimitive?.contentOrNull
            events += ProviderEvent.GoAwayReceived(timeLeft)
        }

        root["error"]?.jsonObjectOrNull()?.let { errObj ->
            val msg = errObj["message"]?.jsonPrimitive?.contentOrNull ?: "Gemini Live server error"
            events += ProviderEvent.Error(msg, recoverable = false)
        }

        root["serverContent"]?.jsonObjectOrNull()?.let { content ->
            content["inputTranscription"]?.jsonObjectOrNull()?.let { tr ->
                val text = tr["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val finished = tr["finished"]?.jsonPrimitive?.booleanOrNull ?: false
                if (text.isNotEmpty() || finished) {
                    events += ProviderEvent.TranscriptDelta(
                        text = text,
                        isUser = true,
                        isFinal = finished
                    )
                }
            }

            content["outputTranscription"]?.jsonObjectOrNull()?.let { tr ->
                val text = tr["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val finished = tr["finished"]?.jsonPrimitive?.booleanOrNull ?: false
                if (text.isNotEmpty() || finished) {
                    events += ProviderEvent.TranscriptDelta(
                        text = text,
                        isUser = false,
                        isFinal = finished
                    )
                }
            }

            content["modelTurn"]?.jsonObjectOrNull()?.let { modelTurn ->
                val parts = modelTurn["parts"]?.jsonArrayOrNull() ?: emptyList()
                for (partEl in parts) {
                    val part = partEl.jsonObjectOrNull() ?: continue
                    part["inlineData"]?.jsonObjectOrNull()?.let { inlineData ->
                        val mimeType = inlineData["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val dataB64 = inlineData["data"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (mimeType.startsWith("audio/pcm", ignoreCase = true) && dataB64.isNotEmpty()) {
                            val bytes = runCatching { PcmResampler.decodeBase64(dataB64) }.getOrNull()
                            if (bytes != null && bytes.isNotEmpty()) {
                                val rate = parseSampleRate(mimeType)
                                events += ProviderEvent.AudioChunk(bytes, rate)
                            }
                        }
                    }
                }
            }

            if (content["interrupted"]?.jsonPrimitive?.booleanOrNull == true) {
                events += ProviderEvent.Interrupted
            }
            if (content["turnComplete"]?.jsonPrimitive?.booleanOrNull == true) {
                events += ProviderEvent.TurnCompleted(isAssistantTurn = true)
            }
        }

        root["toolCall"]?.jsonObjectOrNull()?.let { toolCall ->
            val calls = toolCall["functionCalls"]?.jsonArrayOrNull() ?: emptyList()
            for (callEl in calls) {
                val callObj = callEl.jsonObjectOrNull() ?: continue
                val id = callObj["id"]?.jsonPrimitive?.contentOrNull ?: continue
                val name = callObj["name"]?.jsonPrimitive?.contentOrNull ?: continue
                val args = callObj["args"]?.jsonObjectOrNull() ?: JsonObject(emptyMap())
                events += ProviderEvent.ToolCallRequested(
                    callId = id,
                    name = name,
                    arguments = args
                )
            }
        }

        return events
    }

    private fun parseSampleRate(mimeType: String): Int {
        val match = RATE_REGEX.find(mimeType) ?: return DEFAULT_OUTPUT_SAMPLE_RATE_HZ
        return match.groupValues[1].toIntOrNull()?.takeIf { it > 0 } ?: DEFAULT_OUTPUT_SAMPLE_RATE_HZ
    }

    private fun JsonElement.jsonObjectOrNull(): JsonObject? = this as? JsonObject
    private fun JsonElement.jsonArrayOrNull(): JsonArray? = this as? JsonArray
    private val JsonPrimitive.contentOrNull: String?
        get() = if (isString) content else toString()

    private val RATE_REGEX = Regex("""rate=(\d+)""", RegexOption.IGNORE_CASE)
}
