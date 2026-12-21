package com.friday.assistant.core.logging

import java.net.URI

/**
 * Redacts API keys, bearer tokens, and sensitive WebSocket/HTTP URLs before any logging or audit output.
 * Gemini Live passes the API key in the WebSocket query string (`?key=...` / `?access_token=...`),
 * so full WebSocket URLs and sensitive query parameters must never appear in logs.
 */
object SecretRedactor {

    private val sensitiveQueryParamRegex = Regex(
        """([?&](?:key|api_key|apikey|access_token|token|auth|secret|password|x-goog-api-key)=)([^&\s"']+)""",
        RegexOption.IGNORE_CASE
    )

    private val webSocketUrlRegex = Regex(
        """wss?://[^\s"'<>]+""",
        RegexOption.IGNORE_CASE
    )

    private val bearerRegex = Regex(
        """(Bearer\s+)([A-Za-z0-9._\-+/=]+)""",
        RegexOption.IGNORE_CASE
    )

    private val headerKeyRegex = Regex(
        """((?:x-goog-api-key|x-api-key|authorization)\s*[:=]\s*)(?!(?:Bearer|Basic)\b)([^\s,;]+)""",
        RegexOption.IGNORE_CASE
    )

    private val knownKeyPrefixRegex = Regex(
        """\b(AIza[0-9A-Za-z_\-]{12,}|sk-(?:proj-|live-|svcacct-)?[0-9A-Za-z_\-]{12,}|nvapi-[0-9A-Za-z_\-]{12,}|ghp_[0-9A-Za-z]{16,}|xox[abprs]-[0-9A-Za-z_\-]{12,})\b"""
    )

    fun redact(input: String, knownSecrets: Collection<String> = emptyList()): String {
        var result = input
        for (secret in knownSecrets) {
            if (secret.isNotBlank() && secret.length >= 4) {
                result = result.replace(secret, "[REDACTED]")
            }
        }
        result = webSocketUrlRegex.replace(result) { match ->
            redactWebSocketUrl(match.value)
        }
        result = sensitiveQueryParamRegex.replace(result) { match ->
            "${match.groupValues[1]}[REDACTED]"
        }
        result = bearerRegex.replace(result) { match ->
            "${match.groupValues[1]}[REDACTED]"
        }
        result = headerKeyRegex.replace(result) { match ->
            "${match.groupValues[1]}[REDACTED]"
        }
        result = knownKeyPrefixRegex.replace(result) { "[REDACTED]" }
        return result
    }

    /**
     * Returns only scheme + host (+ optional port) for any WebSocket URL, stripping path and query.
     */
    fun redactWebSocketUrl(url: String): String {
        return try {
            val uri = URI(url)
            val scheme = uri.scheme ?: "wss"
            val host = uri.host
            val port = if (uri.port != -1) ":${uri.port}" else ""
            if (!host.isNullOrBlank()) {
                "$scheme://$host$port/[REDACTED_WS_PATH]"
            } else {
                "$scheme://[REDACTED_WS_URL]"
            }
        } catch (_: Exception) {
            "[REDACTED_WS_URL]"
        }
    }

    /**
     * Returns a masked preview such as `••••1234` for UI display only; never logs the full secret.
     */
    fun maskForDisplay(secret: String): String {
        if (secret.isBlank()) return "Not set"
        return if (secret.length <= 4) {
            "••••"
        } else {
            "••••${secret.takeLast(4)}"
        }
    }
}
