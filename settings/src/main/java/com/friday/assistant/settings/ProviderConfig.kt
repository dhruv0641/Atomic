package com.friday.assistant.settings

import com.friday.assistant.core.logging.SecretRedactor
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class ProviderType(
    val displayName: String,
    val shortLabel: String,
    val defaultName: String,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val suggestedModels: List<String>,
    val keyHint: String,
    val requirementSummary: String,
    val usesDirectAudioStream: Boolean
) {
    GEMINI_TEXT(
        displayName = "Gemini Text (Normal Models + Voice)",
        shortLabel = "Gemini Text",
        defaultName = "Gemini Text",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
        defaultModel = "gemini-2.5-flash",
        suggestedModels = listOf(
            "gemini-2.5-flash",
            "gemini-2.5-flash-lite",
            "gemini-3.5-flash-lite",
            "gemini-4-hydrogen"
        ),
        keyHint = "AIza...",
        requirementSummary = "Needs a Google AI Studio key (AIza...). Works with all normal Gemini models using your phone's mic and voice.",
        usesDirectAudioStream = false
    ),
    GEMINI_LIVE(
        displayName = "Gemini Live (Real-Time Voice)",
        shortLabel = "Gemini Live",
        defaultName = "Gemini Live",
        defaultBaseUrl = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent",
        defaultModel = "gemini-live-1",
        suggestedModels = listOf(
            "gemini-live-1",
            "gemini-4-live",
            "gemini-2.5-flash-native-audio-preview-12-2025"
        ),
        keyHint = "AIza...",
        requirementSummary = "Needs a Google AI Studio key (AIza...) and a Live model only. Normal models like flash-lite do not work here — choose Gemini Text for those.",
        usesDirectAudioStream = true
    ),
    NVIDIA_NIM(
        displayName = "NVIDIA NIM (API + Voice)",
        shortLabel = "NVIDIA",
        defaultName = "NVIDIA NIM",
        defaultBaseUrl = "https://integrate.api.nvidia.com/v1",
        defaultModel = "meta/llama-3.3-70b-instruct",
        suggestedModels = listOf(
            "meta/llama-3.3-70b-instruct",
            "nvidia/llama-3.1-nemotron-70b-instruct",
            "meta/llama-3.1-8b-instruct",
            "qwen/qwen2.5-72b-instruct"
        ),
        keyHint = "nvapi-...",
        requirementSummary = "Needs an NVIDIA API key (nvapi-...) from build.nvidia.com. Uses NVIDIA NIM models with your phone's mic and voice.",
        usesDirectAudioStream = false
    ),
    OPENAI_REALTIME(
        displayName = "OpenAI Realtime (Voice)",
        shortLabel = "OpenAI Live",
        defaultName = "OpenAI Realtime",
        defaultBaseUrl = "wss://api.openai.com/v1/realtime",
        defaultModel = "gpt-realtime-2.1",
        suggestedModels = listOf(
            "gpt-realtime",
            "gpt-4o-realtime-preview",
            "gpt-realtime-2.1"
        ),
        keyHint = "sk-...",
        requirementSummary = "Needs an OpenAI API key (sk-...) with Realtime voice access.",
        usesDirectAudioStream = true
    ),
    OPENAI_COMPATIBLE_TEXT(
        displayName = "OpenAI / Custom API",
        shortLabel = "OpenAI / Custom",
        defaultName = "OpenAI Text",
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-4o-mini",
        suggestedModels = listOf(
            "gpt-4o-mini",
            "gpt-4.1-mini",
            "gpt-4o"
        ),
        keyHint = "sk-...",
        requirementSummary = "Needs an API key and any OpenAI-compatible URL (OpenAI, Groq, OpenRouter, or local server).",
        usesDirectAudioStream = false
    );

    val isRestTextProvider: Boolean
        get() = !usesDirectAudioStream
}

@Serializable
data class ProviderConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val type: ProviderType,
    val baseUrl: String,
    val model: String,
    val priority: Int = 1,
    val timeoutMs: Long = 15_000L,
    val enabled: Boolean = true
) {
    fun redactedEndpoint(): String = SecretRedactor.redact(baseUrl)
}

data class ProviderView(
    val config: ProviderConfig,
    val hasApiKey: Boolean,
    val maskedKey: String
) {
    val redactedEndpoint: String
        get() = config.redactedEndpoint()

    override fun toString(): String =
        "ProviderView(id=${config.id}, name=${config.name}, type=${config.type}, model=${config.model}, hasApiKey=$hasApiKey)"
}
