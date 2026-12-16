package com.friday.assistant.providers

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject

data class ToolDeclaration(
    val name: String,
    val description: String,
    val parametersSchema: JsonObject
)

data class LiveSessionOptions(
    val model: String,
    val systemInstruction: String,
    val voiceName: String,
    val languageBcp47: String,
    val tools: List<ToolDeclaration> = emptyList(),
    val sessionResumptionHandle: String? = null,
    val recentTranscriptSummary: String = ""
)

sealed interface ProviderEvent {
    data object Connected : ProviderEvent
    data class AudioChunk(val pcm16Samples: ByteArray, val sampleRateHz: Int) : ProviderEvent
    data class TranscriptDelta(val text: String, val isUser: Boolean, val isFinal: Boolean) : ProviderEvent
    data class ToolCallRequested(val callId: String, val name: String, val arguments: JsonObject) : ProviderEvent
    data object Interrupted : ProviderEvent
    data class TurnCompleted(val isAssistantTurn: Boolean = true) : ProviderEvent
    data class SessionResumptionUpdated(val handle: String, val resumable: Boolean) : ProviderEvent
    data class GoAwayReceived(val timeLeft: String?) : ProviderEvent
    data class FailoverOccurred(
        val fromProviderName: String,
        val toProviderName: String,
        val reason: String
    ) : ProviderEvent
    data class Error(val message: String, val recoverable: Boolean) : ProviderEvent
    data object Disconnected : ProviderEvent
}

interface LlmProvider {
    val providerId: String
    val providerName: String
    val supportsDirectAudioStream: Boolean get() = true
    suspend fun connect(options: LiveSessionOptions): Flow<ProviderEvent>
    suspend fun sendUserAudio(pcm16Samples: ByteArray, sampleRateHz: Int)
    suspend fun finishUserAudioTurn() {}
    suspend fun sendUserText(text: String)
    suspend fun sendToolResult(callId: String, outputJson: String)
    suspend fun interrupt()
    suspend fun disconnect()
}
