package com.friday.assistant.voice

/**
 * Strips leading wake phrase artifacts captured inside the pre-roll ring buffer
 * when the user speaks continuously right after saying the wake phrase
 * (e.g., "Hey Friday turn on the flashlight" -> "turn on the flashlight").
 */
object WakePhrasePrefixStripper {
    private val WAKE_PREFIXES = listOf(
        Regex("^(?:hey|ok|okay|hi)\\s+friday(?:[,.:;!?\\s-]+)", RegexOption.IGNORE_CASE),
        Regex("^friday(?:[,.:;!?\\s-]+)", RegexOption.IGNORE_CASE),
        Regex("^(?:hey|ok|okay|hi)\\s+atomic(?:[,.:;!?\\s-]+)", RegexOption.IGNORE_CASE),
        Regex("^atomic(?:[,.:;!?\\s-]+)", RegexOption.IGNORE_CASE)
    )

    fun stripIfFollowedByCommand(transcript: String, expectedWakePhrase: String? = null): String {
        val trimmed = transcript.trim()
        if (trimmed.isEmpty()) return ""

        val customPrefix = expectedWakePhrase?.trim()?.takeIf { it.isNotBlank() }?.let { phrase ->
            Regex("^${Regex.escape(phrase)}(?:[,.:;!?\\s-]+)", RegexOption.IGNORE_CASE)
        }
        val matchers = if (customPrefix != null) listOf(customPrefix) + WAKE_PREFIXES else WAKE_PREFIXES

        for (regex in matchers) {
            val match = regex.find(trimmed) ?: continue
            val remainder = trimmed.substring(match.range.last + 1).trim()
            if (remainder.isNotBlank()) {
                return remainder
            }
        }
        return trimmed
    }
}
