package com.friday.assistant.core.memory

import com.friday.assistant.core.logging.SecretRedactor

data class MemorySanitizeResult(
    val sanitizedText: String,
    val redacted: Boolean,
    val blockedCredentialOnly: Boolean
)

/**
 * Scrubs API keys, bearer tokens, WebSocket URLs, passwords, OTPs, PINs,
 * and payment card numbers before anything is persisted into long-term memory
 * or conversation history.
 */
object MemorySanitizer {

    private val passwordAssignmentRegex = Regex(
        """(?i)\b(password|passcode|passphrase|pin|otp|cvv|cvc|secret\s*key|private\s*key)\s*(?:is|=|:)\s*([^\s,;."']+)"""
    )

    private val cardNumberRegex = Regex(
        """\b(?:\d[ -]*?){13,19}\b"""
    )

    private val aadhaarLikeRegex = Regex(
        """\b\d{4}[\s-]?\d{4}[\s-]?\d{4}\b"""
    )

    private val panRegex = Regex(
        """\b[A-Z]{5}\d{4}[A-Z]\b"""
    )

    fun sanitize(raw: String, knownSecrets: Collection<String> = emptyList()): MemorySanitizeResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return MemorySanitizeResult("", redacted = false, blockedCredentialOnly = false)
        }

        var next = SecretRedactor.redact(trimmed, knownSecrets)
        var redacted = next != trimmed

        val afterPwd = passwordAssignmentRegex.replace(next) { match ->
            redacted = true
            "${match.groupValues[1]} is [REDACTED_CREDENTIAL]"
        }
        next = afterPwd

        val afterCard = cardNumberRegex.replace(next) { match ->
            val digits = match.value.filter { it.isDigit() }
            if (digits.length in 13..19 && passesLuhnOrCardShape(digits)) {
                redacted = true
                "[REDACTED_CARD]"
            } else {
                match.value
            }
        }
        next = afterCard

        val afterAadhaar = aadhaarLikeRegex.replace(next) {
            redacted = true
            "[REDACTED_ID]"
        }
        next = afterAadhaar

        val afterPan = panRegex.replace(next) {
            redacted = true
            "[REDACTED_TAX_ID]"
        }
        next = afterPan

        val strippedPlaceholders = next
            .replace("[REDACTED_CREDENTIAL]", "")
            .replace("[REDACTED_CARD]", "")
            .replace("[REDACTED_ID]", "")
            .replace("[REDACTED_TAX_ID]", "")
            .replace("[REDACTED_WS_PATH]", "")
            .replace("[REDACTED_WS_URL]", "")
            .replace("[REDACTED]", "")
            .replace(Regex("(?i)\\b(password|passcode|passphrase|pin|otp|cvv|cvc)\\b\\s*(is|=|:)?"), "")
            .replace(Regex("[\\s.,;:-]+"), "")
        val blockedCredentialOnly = redacted && strippedPlaceholders.length < 4

        return MemorySanitizeResult(
            sanitizedText = next,
            redacted = redacted,
            blockedCredentialOnly = blockedCredentialOnly
        )
    }

    fun normalizeKey(rawKey: String, fallbackContent: String): String {
        val base = rawKey.trim().ifBlank { fallbackContent.trim().take(48) }
        return base.lowercase()
            .replace(Regex("[^a-z0-9:_\\s-]"), "")
            .trim()
            .replace(Regex("\\s+"), "_")
            .take(64)
            .ifBlank { "fact_${System.currentTimeMillis()}" }
    }

    private fun passesLuhnOrCardShape(digits: String): Boolean {
        var sum = 0
        var alternate = false
        for (i in digits.length - 1 downTo 0) {
            var n = digits[i] - '0'
            if (alternate) {
                n *= 2
                if (n > 9) n -= 9
            }
            sum += n
            alternate = !alternate
        }
        return sum % 10 == 0
    }
}
