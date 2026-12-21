package com.friday.assistant.settings

import kotlinx.serialization.Serializable

@Serializable
enum class LanguageOption(
    val bcp47: String,
    val label: String,
    val asrLocaleBcp47: String = bcp47,
    val supportsCodeSwitching: Boolean = false
) {
    EN_IN("en-IN", "English (India)"),
    HI("hi-IN", "Hindi"),
    GU("gu-IN", "Gujarati"),
    HINGLISH("hi-Latn-IN", "Hinglish", asrLocaleBcp47 = "en-IN", supportsCodeSwitching = true),
    GUJARATI_ENGLISH("gu-Latn-IN", "Gujarati-English", asrLocaleBcp47 = "en-IN", supportsCodeSwitching = true)
}

@Serializable
enum class BatteryMode(val label: String, val description: String) {
    BALANCED("Balanced", "Wake word active while screen on or charging; low-power VAD."),
    LOW_LATENCY("Low Latency", "Keep foreground wake listener active screen-off (higher drain)."),
    BATTERY_SAVER("Battery Saver", "Push-to-talk, Quick Settings tile, and Assistant trigger only.")
}

@Serializable
enum class ThemeMode(val label: String) {
    DARK("Dark"),
    AMOLED_DARK("AMOLED Black"),
    SYSTEM("System")
}

@Serializable
enum class SpeakingStyle(val label: String, val promptDirective: String) {
    NATURAL("Natural", "Speak naturally like a thoughtful human assistant."),
    CALM("Calm", "Keep a calm, measured, reassuring tone."),
    ENERGETIC("Energetic", "Sound crisp, upbeat, and attentive."),
    FORMAL("Formal", "Use formal, polite, executive phrasing.")
}

@Serializable
enum class ResponseLength(val label: String, val promptDirective: String) {
    CONCISE("Concise", "Keep spoken replies brief and to the point."),
    BALANCED("Balanced", "Give concise answers with essential context."),
    DETAILED("Detailed", "Provide thorough step-by-step explanations when helpful.")
}

@Serializable
enum class HumourLevel(val label: String, val promptDirective: String) {
    NONE("None", "Stay strictly matter-of-fact with no jokes."),
    SUBTLE("Subtle", "Use light, subtle wit only when natural."),
    WITTY("Witty", "Include warm, intelligent humour like JARVIS/FRIDAY when appropriate.")
}

@Serializable
data class ConfirmationRules(
    val confirmCalls: Boolean = true,
    val confirmMessages: Boolean = true,
    val confirmPosts: Boolean = true,
    val confirmDeletes: Boolean = true,
    val allowVoiceConfirmationAfterReadback: Boolean = true,
    val requireBiometricForSensitiveActions: Boolean = false
)

@Serializable
data class RouteBudgetConfig(
    val dailySpendCapUsd: Double = 2.0,
    val monthlySpendCapUsd: Double = 20.0,
    val localOnlyPrivacyEnforced: Boolean = false,
    val preferLocalRoutesWhenAvailable: Boolean = true,
    val localModelPath: String = "",
    val localModelBackend: String = "CPU"
)

@Serializable
data class FridaySettings(
    val language: LanguageOption = LanguageOption.EN_IN,
    val voiceName: String = "Default",
    val speechRate: Float = 1.0f,
    val voicePitch: Float = 1.0f,
    val speakingStyle: SpeakingStyle = SpeakingStyle.NATURAL,
    val pauseDurationMs: Long = 160L,
    val responseLength: ResponseLength = ResponseLength.CONCISE,
    val humourLevel: HumourLevel = HumourLevel.SUBTLE,
    val pronunciationOverrides: Map<String, String> = emptyMap(),
    val conversationWindowMs: Long = 12_000L,
    val persistentConversationEnabled: Boolean = true,
    val wakeWordEnabled: Boolean = false,
    val wakePhrase: String = "Hey Friday",
    val wakeSensitivity: Float = 0.55f,
    val assistantName: String = "Friday",
    val personalityPrompt: String = "Concise, calm, practical personal assistant.",
    val confirmationRules: ConfirmationRules = ConfirmationRules(),
    val routeBindings: Map<String, String> = emptyMap(),
    val routeBudget: RouteBudgetConfig = RouteBudgetConfig(),
    val screenControlAllowlist: Set<String> = emptySet(),
    val memoryEnabled: Boolean = true,
    val memoryLearningEnabled: Boolean = true,
    val memoryRetentionDays: Int = 0,
    val privateMode: Boolean = false,
    val automationsSuspended: Boolean = false,
    val automationResumeAfterMs: Long = 0,
    val batteryMode: BatteryMode = BatteryMode.BALANCED,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val onboardingCompleted: Boolean = false
)
