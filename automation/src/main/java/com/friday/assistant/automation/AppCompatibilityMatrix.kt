package com.friday.assistant.automation

enum class CompatibilitySupportLevel {
    VERIFIED_INTENT_AND_SEMANTIC,
    BEST_EFFORT_SEMANTIC,
    INTENT_ONLY,
    HARD_BLOCKED
}

data class AppCompatibilityEntry(
    val packageName: String,
    val displayName: String,
    val supportLevel: CompatibilitySupportLevel,
    val supportedWorkflows: List<String>,
    val knownSelectors: Map<String, List<String>> = emptyMap(),
    val knownLimitations: List<String> = emptyList()
)

/**
 * Tested application compatibility & localized selector alias registry (MASTER_IMPLEMENTATION §13.3).
 * Explicitly documents supported vs best-effort vs blocked workflows rather than claiming universal control.
 */
object AppCompatibilityMatrix {

    private val entries: Map<String, AppCompatibilityEntry> = listOf(
        AppCompatibilityEntry(
            packageName = "com.whatsapp",
            displayName = "WhatsApp",
            supportLevel = CompatibilitySupportLevel.VERIFIED_INTENT_AND_SEMANTIC,
            supportedWorkflows = listOf("open_chat_deeplink", "prepare_message_draft", "semantic_send_if_allowlisted"),
            knownSelectors = mapOf(
                "send" to listOf("Send", "send", "com.whatsapp:id/send", "भेजें", "મોકલો"),
                "input" to listOf("Message", "Type a message", "com.whatsapp:id/entry")
            ),
            knownLimitations = listOf("End-to-end send click requires explicit allowlist + Accessibility enabled.")
        ),
        AppCompatibilityEntry(
            packageName = "com.whatsapp.w4b",
            displayName = "WhatsApp Business",
            supportLevel = CompatibilitySupportLevel.VERIFIED_INTENT_AND_SEMANTIC,
            supportedWorkflows = listOf("open_chat_deeplink", "prepare_message_draft", "semantic_send_if_allowlisted"),
            knownSelectors = mapOf(
                "send" to listOf("Send", "send", "com.whatsapp.w4b:id/send", "भेजें"),
                "input" to listOf("Message", "Type a message", "com.whatsapp.w4b:id/entry")
            )
        ),
        AppCompatibilityEntry(
            packageName = "com.google.android.apps.messaging",
            displayName = "Google Messages",
            supportLevel = CompatibilitySupportLevel.VERIFIED_INTENT_AND_SEMANTIC,
            supportedWorkflows = listOf("sms_draft_intent", "direct_reply_remote_input", "read_visible_thread"),
            knownSelectors = mapOf(
                "send" to listOf("Send SMS", "Send", "send_message_button_icon")
            )
        ),
        AppCompatibilityEntry(
            packageName = "com.google.android.gm",
            displayName = "Gmail",
            supportLevel = CompatibilitySupportLevel.INTENT_ONLY,
            supportedWorkflows = listOf("compose_draft_intent", "attach_file_intent"),
            knownLimitations = listOf("Reading inbox without OAuth uses NotificationListener or explicit user share.")
        ),
        AppCompatibilityEntry(
            packageName = "com.google.android.apps.maps",
            displayName = "Google Maps",
            supportLevel = CompatibilitySupportLevel.INTENT_ONLY,
            supportedWorkflows = listOf("turn_by_turn_navigation", "place_search_geo_intent")
        ),
        AppCompatibilityEntry(
            packageName = "com.spotify.music",
            displayName = "Spotify",
            supportLevel = CompatibilitySupportLevel.INTENT_ONLY,
            supportedWorkflows = listOf("media_session_play_pause_skip")
        )
    ).associateBy { it.packageName.lowercase() }

    fun lookup(packageName: String?): AppCompatibilityEntry? =
        packageName?.trim()?.lowercase()?.let { entries[it] }

    fun allEntries(): List<AppCompatibilityEntry> = entries.values.toList()

    fun expandSelectorAliases(packageName: String?, query: String): List<String> {
        val norm = query.trim().lowercase()
        val base = entries[packageName?.trim()?.lowercase()]
            ?.knownSelectors
            ?.entries
            ?.firstOrNull { (key, aliases) ->
                key == norm || aliases.any { it.equals(query.trim(), ignoreCase = true) }
            }
            ?.value
            .orEmpty()
        return (listOf(query.trim()) + base).distinct().filter { it.isNotBlank() }
    }
}
