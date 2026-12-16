package com.friday.assistant.providers

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

sealed interface OpenAiRealtimeFrame {
    data object SessionCreated : OpenAiRealtimeFrame
    data class Emitted(val events: List<ProviderEvent>) : OpenAiRealtimeFrame
}

/**
 * Pure Kotlin wire encoder/decoder for the OpenAI GA Realtime WebSocket protocol.
 */
object OpenAiRealtimeCodec {

    const val PCM_SAMPLE_RATE_HZ = 24_000

    private val validVoices = setOf(
        "alloy", "ash", "ballad", "coral", "echo", "sage", "shimmer", "verse", "marin", "cedar"
    )

    private val json = Json { ignoreUnknownKeys = true }

    fun buildWebsocketUrl(baseUrl: String, model: String): String {
        val cleanBase = baseUrl.trim()
        if (cleanBase.contains("model=", ignoreCase = true)) {
            return cleanBase
        }
        val encodedModel = URLEncoder.encode(model.trim(), StandardCharsets.UTF_8.name())
        val separator = if (cleanBase.contains("?")) "&" else "?"
        return "$cleanBase${separator}model=$encodedModel"
    }

    fun resolveVoice(voiceName: String): String {
        val candidate = voiceName.trim().lowercase()
        return if (candidate in validVoices) candidate else "marin"
    }

    fun buildSessionUpdateMessage(
        options: LiveSessionOptions,
        includeTranscription: Boolean = true
    ): String {
        val instructions = buildString {
            append(options.systemInstruction.trim())
            if (options.languageBcp47.isNotBlank()) {
                append("\nPreferred user language locale: ${options.languageBcp47}.")
            }
            if (options.recentTranscriptSummary.isNotBlank()) {
                append("\n\nRecent conversation context to continue seamlessly:\n")
                append(options.recentTranscriptSummary)
            }
        }

        val root = buildJsonObject {
            put("type", "session.update")
            put("session", buildJsonObject {
                put("type", "realtime")
                put("model", options.model.trim())
                // GA docs: Choose ["audio"] or ["text"]; do not combine them.
                put("output_modalities", buildJsonArray { add(JsonPrimitive("audio")) })
                if (instructions.isNotBlank()) {
                    put("instructions", instructions)
                }
                put("audio", buildJsonObject {
                    put("input", buildJsonObject {
                        put("format", buildJsonObject {
                            put("type", "audio/pcm")
                            put("rate", PCM_SAMPLE_RATE_HZ)
                        })
                        if (includeTranscription) {
                            put("transcription", buildJsonObject {
                                put("model", "gpt-4o-mini-transcribe")
                            })
                        }
                        put("turn_detection", buildJsonObject {
                            put("type", "semantic_vad")
                        })
                    })
                    put("output", buildJsonObject {
                        put("format", buildJsonObject {
                            put("type", "audio/pcm")
                            put("rate", PCM_SAMPLE_RATE_HZ)
                        })
                        put("voice", resolveVoice(options.voiceName))
                    })
                })
                if (options.tools.isNotEmpty()) {
                    put("tools", buildJsonArray {
                        options.tools.forEach { tool ->
                            add(buildJsonObject {
                                put("type", "function")
                                put("name", tool.name)
                                put("description", tool.description)
                                put("parameters", tool.parametersSchema)
                            })
                        }
                    })
                    put("tool_choice", "auto")
                }
            })
        }
        return json.encodeToString(JsonObject.serializer(), root)
    }

    fun buildAudioAppendMessage(base64Pcm24k: String): String {
        val root = buildJsonObject {
            put("type", "input_audio_buffer.append")
            put("audio", base64Pcm24k)
        }
        return json.encodeToString(JsonObject.serializer(), root)
    }

    fun buildAudioCommitMessage(): String {
        val root = buildJsonObject {
            put("type", "input_audio_buffer.commit")
        }
        return json.encodeToString(JsonObject.serializer(), root)
    }

    fun buildUserTextMessages(text: String): List<String> {
        val itemCreate = buildJsonObject {
            put("type", "conversation.item.create")
            put("item", buildJsonObject {
                put("type", "message")
                put("role", "user")
                put("content", buildJsonArray {
                    add(buildJsonObject {
                        put("type", "input_text")
                        put("text", text)
                    })
                })
            })
        }
        val responseCreate = buildJsonObject {
            put("type", "response.create")
        }
        return listOf(
            json.encodeToString(JsonObject.serializer(), itemCreate),
            json.encodeToString(JsonObject.serializer(), responseCreate)
        )
    }

    fun buildToolOutputMessages(callId: String, outputJson: String): List<String> {
        val itemCreate = buildJsonObject {
            put("type", "conversation.item.create")
            put("item", buildJsonObject {
                put("type", "function_call_output")
                put("call_id", callId)
                put("output", outputJson)
            })
        }
        val responseCreate = buildJsonObject {
            put("type", "response.create")
        }
        return listOf(
            json.encodeToString(JsonObject.serializer(), itemCreate),
            json.encodeToString(JsonObject.serializer(), responseCreate)
        )
    }

    fun buildResponseCancelMessage(): String {
        val root = buildJsonObject {
            put("type", "response.cancel")
        }
        return json.encodeToString(JsonObject.serializer(), root)
    }

    fun parseServerMessage(rawText: String): OpenAiRealtimeFrame {
        val root = runCatching { json.parseToJsonElement(rawText).jsonObject }.getOrNull()
            ?: return OpenAiRealtimeFrame.Emitted(emptyList())
        val type = root["type"]?.jsonPrimitive?.contentOrNull.orEmpty()

        return when (type) {
            "session.created" -> OpenAiRealtimeFrame.SessionCreated
            "session.updated" -> OpenAiRealtimeFrame.Emitted(listOf(ProviderEvent.Connected))
            "response.output_audio.delta", "response.audio.delta" -> {
                val delta = root["delta"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val bytes = if (delta.isNotEmpty()) {
                    runCatching { PcmResampler.decodeBase64(delta) }.getOrNull()
                } else null
                if (bytes != null && bytes.isNotEmpty()) {
                    OpenAiRealtimeFrame.Emitted(listOf(ProviderEvent.AudioChunk(bytes, PCM_SAMPLE_RATE_HZ)))
                } else {
                    OpenAiRealtimeFrame.Emitted(emptyList())
                }
            }
            "response.output_audio_transcript.delta", "response.audio_transcript.delta", "response.output_text.delta" -> {
                val delta = root["delta"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (delta.isNotEmpty()) {
                    OpenAiRealtimeFrame.Emitted(
                        listOf(ProviderEvent.TranscriptDelta(delta, isUser = false, isFinal = false))
                    )
                } else {
                    OpenAiRealtimeFrame.Emitted(emptyList())
                }
            }
            "response.output_audio_transcript.done", "response.audio_transcript.done", "response.output_text.done" -> {
                val transcript = root["transcript"]?.jsonPrimitive?.contentOrNull
                    ?: root["text"]?.jsonPrimitive?.contentOrNull
                    ?: ""
                OpenAiRealtimeFrame.Emitted(
                    listOf(ProviderEvent.TranscriptDelta(transcript, isUser = false, isFinal = true))
                )
            }
            "conversation.item.input_audio_transcription.delta" -> {
                val delta = root["delta"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (delta.isNotEmpty()) {
                    OpenAiRealtimeFrame.Emitted(
                        listOf(ProviderEvent.TranscriptDelta(delta, isUser = true, isFinal = false))
                    )
                } else {
                    OpenAiRealtimeFrame.Emitted(emptyList())
                }
            }
            "conversation.item.input_audio_transcription.completed" -> {
                val transcript = root["transcript"]?.jsonPrimitive?.contentOrNull.orEmpty()
                OpenAiRealtimeFrame.Emitted(
                    listOf(ProviderEvent.TranscriptDelta(transcript, isUser = true, isFinal = true))
                )
            }
            "input_audio_buffer.speech_started" -> {
                OpenAiRealtimeFrame.Emitted(listOf(ProviderEvent.Interrupted))
            }
            "response.done" -> {
                val events = mutableListOf<ProviderEvent>()
                val response = root["response"] as? JsonObject
                val status = response?.get("status")?.jsonPrimitive?.contentOrNull
                if (status == "failed") {
                    val errMsg = response["status_details"]
                        ?.let { it as? JsonObject }
                        ?.get("error")
                        ?.let { it as? JsonObject }
                        ?.get("message")?.jsonPrimitive?.contentOrNull
                        ?: "OpenAI Realtime response failed"
                    events += ProviderEvent.Error(errMsg, recoverable = true)
                }
                val outputItems = response?.get("output") as? JsonArray
                outputItems?.forEach { itemEl ->
                    val item = itemEl as? JsonObject ?: return@forEach
                    if (item["type"]?.jsonPrimitive?.contentOrNull == "function_call") {
                        val callId = item["call_id"]?.jsonPrimitive?.contentOrNull
                            ?: item["id"]?.jsonPrimitive?.contentOrNull
                            ?: return@forEach
                        val name = item["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                        val argsStr = item["arguments"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val argsObj = runCatching {
                            json.parseToJsonElement(argsStr).jsonObject
                        }.getOrElse { JsonObject(emptyMap()) }
                        events += ProviderEvent.ToolCallRequested(
                            callId = callId,
                            name = name,
                            arguments = argsObj
                        )
                    }
                }
                events += ProviderEvent.TurnCompleted(isAssistantTurn = true)
                OpenAiRealtimeFrame.Emitted(events)
            }
            "error" -> {
                val errObj = root["error"] as? JsonObject
                val code = errObj?.get("code")?.jsonPrimitive?.contentOrNull.orEmpty()
                val msg = errObj?.get("message")?.jsonPrimitive?.contentOrNull
                    ?: "OpenAI Realtime error"
                if (code == "input_audio_buffer_commit_empty") {
                    OpenAiRealtimeFrame.Emitted(emptyList())
                } else {
                    OpenAiRealtimeFrame.Emitted(
                        listOf(
                            ProviderEvent.Error(
                                message = if (code.isNotBlank()) "[$code] $msg" else msg,
                                recoverable = code == "response_cancel_not_active"
                            )
                        )
                    )
                }
            }
            else -> OpenAiRealtimeFrame.Emitted(emptyList())
        }
    }

    private val JsonPrimitive.contentOrNull: String?
        get() = if (isString) content else toString()
}
