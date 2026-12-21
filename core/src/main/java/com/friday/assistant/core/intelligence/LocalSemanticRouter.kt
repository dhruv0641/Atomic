package com.friday.assistant.core.intelligence

import java.text.Normalizer
import java.util.Locale

enum class LocalIntentDomain {
    BRIEFING,
    AUTOMATION,
    MEMORY_RECALL,
    MEMORY_UPDATE,
    DOCUMENT_QA,
    CALENDAR_CONFLICT,
    DEVICE_STATUS,
    PRIVACY_CONTROL,
    UNKNOWN
}

data class LocalSemanticMatch(
    val domain: LocalIntentDomain,
    val confidence: Float,
    val matchedTerms: List<String>,
    val extractedEntity: String? = null
)

/**
 * Zero-network Layer 3 semantic intent/entity router (P8-4).
 * Uses normalized token + phrase matching across English, Hindi/Hinglish, and Gujarati/Gujarati-English cues.
 */
object LocalSemanticRouter {
    private val domainLexicons: Map<LocalIntentDomain, List<Pair<String, Float>>> = mapOf(
        LocalIntentDomain.BRIEFING to listOf(
            "morning briefing" to 1.0f, "evening briefing" to 1.0f, "daily summary" to 0.9f,
            "end of day" to 0.85f, "catch me up" to 0.75f, "briefing" to 0.65f,
            "subah ka update" to 0.9f, "savar ni briefing" to 0.9f
        ),
        LocalIntentDomain.AUTOMATION to listOf(
            "every day at" to 0.95f, "every weekday" to 0.95f, "when battery" to 0.95f,
            "when connected to" to 0.9f, "good night friday" to 0.9f, "automate" to 0.85f,
            "routine" to 0.7f, "reminder every" to 0.9f
        ),
        LocalIntentDomain.MEMORY_RECALL to listOf(
            "what do you remember" to 1.0f, "do you remember" to 0.9f, "what did i tell you" to 0.95f,
            "my preferred" to 0.8f, "remember about" to 0.85f, "yaad hai" to 0.85f, "yaad che" to 0.85f
        ),
        LocalIntentDomain.MEMORY_UPDATE to listOf(
            "update my" to 0.9f, "forget what i told you" to 1.0f, "forget that" to 0.85f,
            "change my preference" to 0.95f, "don t remember" to 0.8f, "bhul jao" to 0.85f, "bhuli ja" to 0.85f
        ),
        LocalIntentDomain.DOCUMENT_QA to listOf(
            "summarize pdf" to 1.0f, "read pdf" to 0.95f, "downloaded pdf" to 0.95f,
            "scan document" to 0.9f, "ocr" to 0.8f, "pdf" to 0.65f, "document" to 0.6f
        ),
        LocalIntentDomain.CALENDAR_CONFLICT to listOf(
            "calendar conflict" to 1.0f, "schedule overlap" to 0.95f, "am i free" to 0.9f,
            "next meeting" to 0.85f, "meetings today" to 0.85f, "calendar" to 0.65f
        ),
        LocalIntentDomain.DEVICE_STATUS to listOf(
            "battery level" to 0.95f, "how much battery" to 0.95f, "storage left" to 0.9f,
            "device health" to 0.9f, "thermal" to 0.8f, "battery percentage" to 0.95f,
            "battery kitni" to 0.9f, "battery ketli" to 0.9f
        ),
        LocalIntentDomain.PRIVACY_CONTROL to listOf(
            "private mode" to 1.0f, "turn off cloud" to 0.95f, "local only" to 0.95f,
            "stop listening" to 0.85f, "pause automations" to 0.95f, "emergency stop" to 1.0f
        )
    )

    fun classify(utterance: String, minConfidence: Float = 0.6f): LocalSemanticMatch {
        val normalized = normalize(utterance)
        if (normalized.isBlank()) return LocalSemanticMatch(LocalIntentDomain.UNKNOWN, 0f, emptyList())

        var bestDomain = LocalIntentDomain.UNKNOWN
        var bestScore = 0f
        var bestTerms = emptyList<String>()

        for ((domain, phrases) in domainLexicons) {
            var score = 0f
            val hits = mutableListOf<String>()
            for ((phrase, weight) in phrases) {
                if (normalized.contains(phrase)) {
                    score = maxOf(score, weight) + (if (hits.isNotEmpty()) 0.05f else 0f)
                    hits += phrase
                }
            }
            if (score > bestScore) {
                bestScore = score.coerceAtMost(1.0f)
                bestDomain = domain
                bestTerms = hits
            }
        }

        if (bestScore < minConfidence) {
            return LocalSemanticMatch(LocalIntentDomain.UNKNOWN, bestScore, bestTerms)
        }
        val entity = extractEntity(bestDomain, utterance)
        return LocalSemanticMatch(bestDomain, bestScore, bestTerms, entity)
    }

    private fun extractEntity(domain: LocalIntentDomain, raw: String): String? = when (domain) {
        LocalIntentDomain.MEMORY_UPDATE -> Regex("""\b(?:update|change)\s+my\s+([a-zA-Z ]{2,40}?)(?:\s+to\b|$)""", RegexOption.IGNORE_CASE)
            .find(raw)?.groupValues?.get(1)?.trim()
        LocalIntentDomain.MEMORY_RECALL -> Regex("""\b(?:remember|about)\s+([a-zA-Z0-9 ]{2,40})\??$""", RegexOption.IGNORE_CASE)
            .find(raw)?.groupValues?.get(1)?.trim()
        else -> null
    }

    private fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT)
            .replace(Regex("""[^\p{L}\p{M}\p{N}]+"""), " ")
            .trim()
}
