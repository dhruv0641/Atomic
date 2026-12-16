package com.friday.assistant.settings

import kotlinx.serialization.Serializable

@Serializable
enum class LanguageOption(val bcp47: String, val label: String) {
    EN_IN("en-IN", "English (India)"),
    HI("hi-IN", "Hindi"),
    GU("gu-IN", "Gujarati")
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
data class ConfirmationRules(
    val confirmCalls: Boolean = true,
    val confirmMessages: Boolean = true,
    val confirmPosts: Boolean = true,
    val confirmDeletes: Boolean = true,
    val allowVoiceConfirmationAfterReadback: Boolean = true
)

@Serializable
data class FridaySettings(
    val language: LanguageOption = LanguageOption.EN_IN,
    val voiceName: String = "Default",
    val speechRate: Float = 1.0f,
    val wakeWordEnabled: Boolean = false,
    val wakePhrase: String = "Hey Friday",
    val wakeSensitivity: Float = 0.55f,
    val assistantName: String = "Friday",
    val personalityPrompt: String = "Concise, calm, practical personal assistant.",
    val confirmationRules: ConfirmationRules = ConfirmationRules(),
    val screenControlAllowlist: Set<String> = emptySet(),
    val memoryEnabled: Boolean = true,
    val privateMode: Boolean = false,
    val batteryMode: BatteryMode = BatteryMode.BALANCED,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val onboardingCompleted: Boolean = false
)
