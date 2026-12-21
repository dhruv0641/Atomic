package com.friday.assistant.wake

object WakeKeywords {
    fun supports(phrase: String): Boolean = phrase.trim().lowercase() in
        setOf("atomic", "hey atomic", "friday", "hey friday")

    fun isAtomicPhrase(phrase: String): Boolean =
        phrase.trim().lowercase() in setOf("atomic", "hey atomic")

    /**
     * Standby wake detection runs exclusively via Sherpa-ONNX KWS phonemes,
     * never via continuous Android SpeechRecognizer + partial wakelock loops.
     */
    fun usesSpeechRecognition(phrase: String): Boolean = false

    /** null means no wake phrase; empty means wake phrase without a following command. */
    fun commandAfterWake(phrase: String, transcript: String): String? {
        if (!isAtomicPhrase(phrase)) return null
        return Regex("^\\s*(?:hey\\s+)?atomic\\b[\\s,!.:;-]*(.*)$", RegexOption.IGNORE_CASE)
            .matchEntire(transcript.trim())?.groupValues?.get(1)?.trim()
    }

    fun accepts(phrase: String, result: String): Boolean {
        val clean = result.trim()
        return if (isAtomicPhrase(phrase)) {
            clean.equals("Atomic", ignoreCase = true) || clean.equals("Hey_Atomic", ignoreCase = true)
        } else {
            clean.equals("Hey_Friday", ignoreCase = true)
        }
    }

    fun phonemes(phrase: String): String {
        val normalized = phrase.trim().lowercase()
        return if (normalized == "atomic" || normalized == "hey atomic") {
            val onsets = listOf("AH0", "AH1", "AE0", "AE1", "AA0", "AY1")
            val stops = listOf("T", "D")
            val stressed = listOf("AA1", "AO1")
            val endings = listOf("IH0", "AH0")
            val stems = buildList {
                for (o in onsets) {
                    for (s in stops) {
                        for (v in stressed) {
                            for (e in endings) {
                                add("$o $s $v M $e K")
                            }
                        }
                    }
                }
            }
            val heys = listOf("HH EY1", "HH IY1")
            stems.flatMap { stem ->
                if (normalized == "atomic") {
                    listOf("$stem @Atomic") + heys.map { hey -> "$hey $stem @Atomic" }
                } else {
                    heys.map { hey -> "$hey $stem @Atomic" }
                }
            }.joinToString("\n")
        } else {
            listOf("IY0", "EY2", "EY0", "EY1").flatMap { ending ->
                val phones = "F R AY1 D $ending @Hey_Friday"
                if (normalized == "friday") listOf(phones, "HH EY1 $phones")
                else listOf("HH EY1 $phones")
            }.joinToString("\n")
        }
    }
}
