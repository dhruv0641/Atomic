package com.friday.assistant.wake

object WakeKeywords {
    fun supports(phrase: String): Boolean = phrase.trim().lowercase() in
        setOf("atomic", "hey atomic", "friday", "hey friday")

    fun usesSpeechRecognition(phrase: String): Boolean =
        phrase.trim().lowercase() in setOf("atomic", "hey atomic")

    /** null means no wake phrase; empty means wake phrase without a following command. */
    fun commandAfterWake(phrase: String, transcript: String): String? {
        if (!usesSpeechRecognition(phrase)) return null
        return Regex("^\\s*(?:hey\\s+)?atomic\\b[\\s,!.:;-]*(.*)$", RegexOption.IGNORE_CASE)
            .matchEntire(transcript.trim())?.groupValues?.get(1)?.trim()
    }

    fun accepts(phrase: String, result: String): Boolean =
        !usesSpeechRecognition(phrase) && result.equals("Hey_Friday", ignoreCase = true)

    fun phonemes(phrase: String): String =
        listOf("IY0", "EY2", "EY0", "EY1").flatMap { ending ->
            val phones = "F R AY1 D $ending @Hey_Friday"
            if (phrase.trim().equals("Friday", ignoreCase = true)) listOf(phones, "HH EY1 $phones")
            else listOf("HH EY1 $phones")
        }.joinToString("\n")
}
