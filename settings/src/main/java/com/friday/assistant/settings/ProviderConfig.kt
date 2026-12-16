package com.friday.assistant.settings

import com.friday.assistant.core.logging.SecretRedactor
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class ProviderType(
    val displayName: String,
    val defaultBaseUrl: String,
    val defaultModel: String
) {
    GEMINI_LIVE(
        displayName = "Gemini Live (WebSocket)",
        defaultBaseUrl = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent",
        defaultModel = "gemini-4-live"
    ),
    OPENAI_REALTIME(
        displayName = "OpenAI Realtime (WebSocket)",
        defaultBaseUrl = "wss://api.openai.com/v1/realtime",
        defaultModel = "gpt-realtime-2.1"
    ),
    OPENAI_COMPATIBLE_TEXT(
        displayName = "OpenAI-Compatible Text (REST + STT/TTS)",
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-4o-mini"
    )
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
