package com.friday.assistant.tools.router

import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class FastPathMatch(
    val toolName: String,
    val args: JsonObject,
    val actionCategory: ActionCategory,
    val riskLevel: RiskLevel,
    val displaySummary: String
)

/**
 * Deterministic local fast-path intent router.
 * Handles common local actions with zero cloud call and zero audio upload.
 * Unmatched or conversational utterances return null and fall through to the Cloud path.
 */
object FastPathRouter {

    private val WAKE_PREFIX_REGEX = Regex(
        "^(?:(?:hey|ok|okay|hi)\\s+(?:friday|atomic)|friday|atomic)[,:\\s-]+",
        RegexOption.IGNORE_CASE
    )

    fun stripLeadingWakePrefix(rawUtterance: String): String =
        rawUtterance.trim()
            .replace(WAKE_PREFIX_REGEX, "")
            .trim()
            .trimEnd('.', '!', '?')

    fun route(rawUtterance: String): FastPathMatch? {
        val cleaned = stripLeadingWakePrefix(rawUtterance)
        if (cleaned.isEmpty()) return null
        val lower = cleaned.lowercase()

        matchTorch(lower)?.let { return it }
        matchMedia(lower)?.let { return it }
        matchVolume(lower)?.let { return it }
        matchConnectivity(lower)?.let { return it }
        matchDisplay(lower)?.let { return it }
        matchDiagnostics(lower)?.let { return it }
        matchFiles(cleaned, lower)?.let { return it }
        matchContacts(cleaned)?.let { return it }
        matchEmail(cleaned)?.let { return it }
        matchTimer(cleaned, lower)?.let { return it }
        matchAlarm(cleaned, lower)?.let { return it }
        matchReminder(cleaned, lower)?.let { return it }
        matchMemory(cleaned, lower)?.let { return it }
        matchCalendar(cleaned, lower)?.let { return it }
        matchReadNotifications(lower)?.let { return it }
        matchDismissNotifications(cleaned, lower)?.let { return it }
        matchNotificationReply(cleaned)?.let { return it }
        matchScreenControl(cleaned, lower)?.let { return it }
        matchSocialMessage(cleaned)?.let { return it }
        matchCall(cleaned, lower)?.let { return it }
        matchSms(cleaned)?.let { return it }
        matchNavigation(cleaned)?.let { return it }
        matchOpenApp(cleaned)?.let { return it }
        matchPluginUtility(cleaned, lower)?.let { return it }

        return null
    }

    private fun matchTorch(lower: String): FastPathMatch? {
        val mentionsTorch = lower.contains("flashlight") || lower.contains("torch") || lower.contains("flash light")
        if (!mentionsTorch) return null
        val action = when {
            Regex("\\b(turn\\s+off|switch\\s+off|off|disable|band)\\b").containsMatchIn(lower) -> "off"
            Regex("\\b(turn\\s+on|switch\\s+on|on|enable|jala)\\b").containsMatchIn(lower) -> "on"
            lower.contains("toggle") || lower == "flashlight" || lower == "torch" -> "toggle"
            else -> return null
        }
        return FastPathMatch(
            toolName = "set_torch",
            args = buildJsonObject { put("action", action) },
            actionCategory = ActionCategory.DEVICE_CONTROL,
            riskLevel = RiskLevel.LOW,
            displaySummary = "Flashlight $action"
        )
    }

    private fun matchMedia(lower: String): FastPathMatch? {
        val action = when {
            lower == "pause" || lower == "pause music" || lower == "pause playback" ||
                lower == "pause media" || lower == "pause song" -> "pause"
            lower == "play" || lower == "play music" || lower == "resume" ||
                lower == "resume music" || lower == "resume playback" -> "play"
            lower == "next" || lower == "next song" || lower == "next track" ||
                lower == "skip" || lower == "skip song" || lower == "skip track" -> "next"
            lower == "previous" || lower == "previous song" || lower == "previous track" ||
                lower == "prev track" -> "previous"
            lower == "stop music" || lower == "stop playback" || lower == "stop media" -> "stop"
            else -> null
        } ?: return null

        return FastPathMatch(
            toolName = "control_media",
            args = buildJsonObject { put("action", action) },
            actionCategory = ActionCategory.DEVICE_CONTROL,
            riskLevel = RiskLevel.LOW,
            displaySummary = "Media: $action"
        )
    }

    private fun matchVolume(lower: String): FastPathMatch? {
        val stream = when {
            lower.contains("ringtone") || lower.contains("ringer") || lower.contains("ring") -> "ring"
            lower.contains("alarm") && lower.contains("volume") -> "alarm"
            lower.contains("notification") -> "notification"
            lower.contains("call") && lower.contains("volume") -> "call"
            else -> "media"
        }

        val setPercentMatch = Regex(
            "(?:set\\s+)?(?:the\\s+)?(?:(?:media|ring|ringer|ringtone|alarm|notification|call)\\s+)?volume\\s+(?:to\\s+)?(\\d{1,3})\\s*%?(?:\\s*percent)?"
        ).find(lower)
        if (setPercentMatch != null) {
            val pct = setPercentMatch.groupValues[1].toIntOrNull()?.coerceIn(0, 100) ?: return null
            return FastPathMatch(
                toolName = "control_volume",
                args = buildJsonObject {
                    put("action", "set")
                    put("stream", stream)
                    put("percent", pct)
                },
                actionCategory = ActionCategory.DEVICE_CONTROL,
                riskLevel = RiskLevel.LOW,
                displaySummary = "Set $stream volume to $pct%"
            )
        }

        val mentionsVolumeOrMute = lower.contains("volume") || lower == "mute" || lower == "unmute" ||
            lower == "mute audio" || lower == "unmute audio"
        if (!mentionsVolumeOrMute) return null

        val action = when {
            lower.contains("unmute") -> "unmute"
            lower.contains("mute") -> "mute"
            Regex("\\b(up|increase|raise|louder|higher)\\b").containsMatchIn(lower) -> "up"
            Regex("\\b(down|decrease|lower|quieter|softer)\\b").containsMatchIn(lower) -> "down"
            else -> return null
        }
        return FastPathMatch(
            toolName = "control_volume",
            args = buildJsonObject {
                put("action", action)
                put("stream", stream)
            },
            actionCategory = ActionCategory.DEVICE_CONTROL,
            riskLevel = RiskLevel.LOW,
            displaySummary = "Volume $action ($stream)"
        )
    }

    private fun matchTimer(cleaned: String, lower: String): FastPathMatch? {
        if (lower == "show timers" || lower == "open timers" || lower == "check timers") {
            return FastPathMatch(
                toolName = "manage_alarm_timer",
                args = buildJsonObject { put("kind", "show_timers") },
                actionCategory = ActionCategory.DEVICE_CONTROL,
                riskLevel = RiskLevel.LOW,
                displaySummary = "Show timers"
            )
        }
        if (!lower.contains("timer")) return null

        val durPattern = Regex(
            "(?:(\\d+)\\s*(?:hours?|hrs?|h))?\\s*(?:(\\d+)\\s*(?:minutes?|mins?|m))?\\s*(?:(\\d+)\\s*(?:seconds?|secs?|s))?",
            RegexOption.IGNORE_CASE
        )
        var totalSeconds = 0
        for (m in durPattern.findAll(cleaned)) {
            val h = m.groupValues[1].toIntOrNull() ?: 0
            val min = m.groupValues[2].toIntOrNull() ?: 0
            val s = m.groupValues[3].toIntOrNull() ?: 0
            val chunk = h * 3600 + min * 60 + s
            if (chunk > 0) totalSeconds += chunk
        }
        if (totalSeconds <= 0) return null

        val label = Regex("\\b(?:for|named|called)\\s+([a-zA-Z][a-zA-Z0-9 ]{1,39})$", RegexOption.IGNORE_CASE)
            .findAll(cleaned)
            .lastOrNull()
            ?.groupValues?.get(1)
            ?.trim()

        return FastPathMatch(
            toolName = "manage_alarm_timer",
            args = buildJsonObject {
                put("kind", "timer")
                put("duration_seconds", totalSeconds)
                if (!label.isNullOrBlank()) put("label", label)
            },
            actionCategory = ActionCategory.DEVICE_CONTROL,
            riskLevel = RiskLevel.LOW,
            displaySummary = "Set ${totalSeconds}s timer" + (label?.let { " ($it)" } ?: "")
        )
    }

    private fun matchAlarm(cleaned: String, lower: String): FastPathMatch? {
        if (lower == "show alarms" || lower == "check alarms" || lower == "open alarms") {
            return FastPathMatch(
                toolName = "manage_alarm_timer",
                args = buildJsonObject { put("kind", "show_alarms") },
                actionCategory = ActionCategory.DEVICE_CONTROL,
                riskLevel = RiskLevel.LOW,
                displaySummary = "Show alarms"
            )
        }
        if (!lower.contains("alarm") && !lower.contains("wake me up")) return null

        val timeMatch = Regex("\\b(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm|a\\.m\\.|p\\.m\\.)?\\b", RegexOption.IGNORE_CASE)
            .find(cleaned) ?: return null
        var hour = timeMatch.groupValues[1].toIntOrNull() ?: return null
        val minute = timeMatch.groupValues[2].toIntOrNull() ?: 0
        val meridiem = timeMatch.groupValues[3].lowercase().replace(".", "")
        if (hour !in 0..23 || minute !in 0..59) return null

        if (meridiem == "pm" && hour in 1..11) hour += 12
        if (meridiem == "am" && hour == 12) hour = 0

        return FastPathMatch(
            toolName = "manage_alarm_timer",
            args = buildJsonObject {
                put("kind", "alarm")
                put("hour", hour)
                put("minute", minute)
            },
            actionCategory = ActionCategory.DEVICE_CONTROL,
            riskLevel = RiskLevel.LOW,
            displaySummary = "Set alarm for %02d:%02d".format(hour, minute)
        )
    }

    private fun matchReminder(cleaned: String, lower: String): FastPathMatch? {
        if (!lower.startsWith("remind me")) return null
        val inMatch = Regex(
            "(?:in\\s+(\\d+)\\s*(minutes?|mins?|hours?|hrs?))",
            RegexOption.IGNORE_CASE
        ).find(cleaned) ?: return null

        val amount = inMatch.groupValues[1].toIntOrNull()?.coerceAtLeast(1) ?: return null
        val unit = inMatch.groupValues[2].lowercase()
        val delayMinutes = if (unit.startsWith("h")) amount * 60 else amount

        val title = cleaned
            .replace(Regex("^remind\\s+me\\s*", RegexOption.IGNORE_CASE), "")
            .replace(inMatch.value, "")
            .replace(Regex("^\\s*(to|about)\\s+", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+(to|about)\\s*$", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifBlank { "Reminder" }

        return FastPathMatch(
            toolName = "create_reminder",
            args = buildJsonObject {
                put("title", title)
                put("delay_minutes", delayMinutes)
            },
            actionCategory = ActionCategory.DEVICE_CONTROL,
            riskLevel = RiskLevel.LOW,
            displaySummary = "Remind in ${delayMinutes}m: $title"
        )
    }

    private fun matchCalendar(cleaned: String, lower: String): FastPathMatch? {
        if (Regex("\\b(check\\s+(?:for\\s+)?(?:calendar\\s+)?conflicts?|any\\s+(?:calendar\\s+|schedule\\s+)?conflicts?|am\\s+i\\s+free|check\\s+(?:my\\s+)?availability)\\b")
                .containsMatchIn(lower)
        ) {
            return FastPathMatch(
                toolName = "manage_calendar",
                args = buildJsonObject { put("action", "check_conflicts") },
                actionCategory = ActionCategory.READ_INFO,
                riskLevel = RiskLevel.READ,
                displaySummary = "Check calendar conflicts"
            )
        }
        if (Regex("\\b(what(?:'s| is)\\s+on\\s+my\\s+calendar|upcoming\\s+events?|my\\s+schedule|check\\s+calendar|read\\s+calendar)\\b")
                .containsMatchIn(lower)
        ) {
            return FastPathMatch(
                toolName = "manage_calendar",
                args = buildJsonObject {
                    put("action", "list_upcoming")
                    put("hours_ahead", if (lower.contains("week")) 168 else 24)
                },
                actionCategory = ActionCategory.READ_INFO,
                riskLevel = RiskLevel.READ,
                displaySummary = "Check upcoming calendar events"
            )
        }
        return null
    }

    private fun matchCall(cleaned: String, lower: String): FastPathMatch? {
        val m = Regex("^(?:please\\s+)?(?:call|phone|dial)\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(cleaned) ?: return null
        val target = m.groupValues[1].trim()
        if (target.isBlank() || lower.contains("volume")) return null
        val digitsOnly = target.replace(Regex("[\\s\\-()]"), "")
        val isPhoneNumber = Regex("^\\+?\\d{4,15}$").matches(digitsOnly)
        return FastPathMatch(
            toolName = "place_call",
            args = buildJsonObject {
                if (isPhoneNumber) put("phone_number", digitsOnly) else put("contact_query", target)
            },
            actionCategory = ActionCategory.CALL,
            riskLevel = RiskLevel.HIGH,
            displaySummary = "Call $target"
        )
    }

    private fun matchSms(cleaned: String): FastPathMatch? {
        val m = Regex(
            "^(?:please\\s+)?(?:send\\s+(?:an?\\s+)?(?:sms|text|message)\\s+(?:to\\s+)?|text\\s+|sms\\s+)([a-zA-Z0-9+\\-() ]+?)\\s+(?:saying|that|:)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        ).find(cleaned) ?: return null
        val recipient = m.groupValues[1].trim()
        val body = m.groupValues[2].trim()
        if (recipient.isBlank() || body.isBlank()) return null

        val digitsOnly = recipient.replace(Regex("[\\s\\-()]"), "")
        val isPhoneNumber = Regex("^\\+?\\d{4,15}$").matches(digitsOnly)
        return FastPathMatch(
            toolName = "send_sms",
            args = buildJsonObject {
                if (isPhoneNumber) put("phone_number", digitsOnly) else put("recipient_query", recipient)
                put("message", body)
            },
            actionCategory = ActionCategory.SEND_MESSAGE,
            riskLevel = RiskLevel.HIGH,
            displaySummary = "SMS to $recipient: $body"
        )
    }

    private fun matchNavigation(cleaned: String): FastPathMatch? {
        val m = Regex(
            "^(?:please\\s+)?(?:navigate\\s+to|directions\\s+to|route\\s+to|take\\s+me\\s+to|drive\\s+to)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        ).find(cleaned) ?: return null
        val dest = m.groupValues[1].trim()
        if (dest.isBlank()) return null
        return FastPathMatch(
            toolName = "navigate_to",
            args = buildJsonObject { put("destination", dest) },
            actionCategory = ActionCategory.DEVICE_CONTROL,
            riskLevel = RiskLevel.LOW,
            displaySummary = "Navigate to $dest"
        )
    }

    private fun matchOpenApp(cleaned: String): FastPathMatch? {
        val chat = Regex(
            "^(?:please\\s+)?open\\s+(.+?)(?:'s)?\\s+chat\\s+(?:in|on)\\s+whatsapp$",
            RegexOption.IGNORE_CASE
        ).matchEntire(cleaned)
        if (chat != null) {
            return FastPathMatch(
                toolName = "open_whatsapp_chat",
                args = buildJsonObject { put("contact_query", chat.groupValues[1].trim()) },
                actionCategory = ActionCategory.DEVICE_CONTROL,
                riskLevel = RiskLevel.LOW,
                displaySummary = "Open WhatsApp chat with ${chat.groupValues[1].trim()}"
            )
        }
        val browserSearch = matchBrowserSearch(cleaned)
        if (browserSearch != null) return browserSearch
        // A screen workflow or compound request is not an installed app name.
        if (Regex("\\s+(?:and|then|in|on)\\s+", RegexOption.IGNORE_CASE).containsMatchIn(cleaned) ||
            Regex("\\bchat\\b", RegexOption.IGNORE_CASE).containsMatchIn(cleaned)) return null
        // Hinglish app open: "WhatsApp kholo", "Chrome khol"
        val hinglishOpen = Regex(
            "^(?:please\\s+)?(.+?)\\s+(?:kholo|khol\\s+do|open\\s+karo)$",
            RegexOption.IGNORE_CASE
        ).matchEntire(cleaned)
        if (hinglishOpen != null) {
            val appName = hinglishOpen.groupValues[1].trim()
            if (appName.isNotBlank() && !Regex("\\b(?:aur|and|search|chat)\\b", RegexOption.IGNORE_CASE).containsMatchIn(appName)) {
                return FastPathMatch(
                    toolName = "open_app",
                    args = buildJsonObject { put("app_name", appName) },
                    actionCategory = ActionCategory.DEVICE_CONTROL,
                    riskLevel = RiskLevel.LOW,
                    displaySummary = "Open $appName"
                )
            }
        }
        val m = Regex(
            "^(?:please\\s+)?(?:open|launch|start)\\s+(?:the\\s+)?(.+?)(?:\\s+app)?$",
            RegexOption.IGNORE_CASE
        ).find(cleaned) ?: return null
        val appName = m.groupValues[1].trim()
        if (appName.isBlank()) return null
        return FastPathMatch(
            toolName = "open_app",
            args = buildJsonObject { put("app_name", appName) },
            actionCategory = ActionCategory.DEVICE_CONTROL,
            riskLevel = RiskLevel.LOW,
            displaySummary = "Open $appName"
        )
    }

    private fun matchBrowserSearch(cleaned: String): FastPathMatch? {
        val patterns = listOf(
            // "open chrome and search for Python tutorials", "open chrome, search Python tutorials"
            Regex(
                "^(?:please\\s+)?(?:open|launch|start)\\s+(?:the\\s+)?(?:google\\s+)?(?:chrome|browser)(?:\\s+app)?(?:[,;]|\\s+(?:and(?:\\s+then)?|then))\\s+search(?:\\s+for)?\\s+(.+)$",
                RegexOption.IGNORE_CASE
            ),
            // Hinglish: "chrome kholo aur python tutorials search karo"
            Regex(
                "^(?:please\\s+)?(?:google\\s+)?chrome\\s+(?:kholo|khol|open\\s+karo)(?:[,;]|\\s+(?:aur|and))\\s+(.+?)\\s+search(?:\\s+karo)?$",
                RegexOption.IGNORE_CASE
            ),
            // Hinglish: "chrome me/par python tutorials search karo"
            Regex(
                "^(?:please\\s+)?(?:google\\s+)?chrome\\s+(?:me|mein|par|pe)\\s+(.+?)\\s+search(?:\\s+karo)?$",
                RegexOption.IGNORE_CASE
            ),
            // "search Python tutorials in/on chrome", "search for weather on google"
            Regex(
                "^(?:please\\s+)?search(?:\\s+for)?\\s+(.+?)\\s+(?:in|on)\\s+(?:the\\s+)?(?:google\\s+)?(?:chrome|browser|google)(?:\\s+app)?$",
                RegexOption.IGNORE_CASE
            ),
            // "search in/on chrome for Python tutorials"
            Regex(
                "^(?:please\\s+)?search\\s+(?:in|on)\\s+(?:the\\s+)?(?:google\\s+)?(?:chrome|browser|google)(?:\\s+app)?\\s+(?:for\\s+)?(.+)$",
                RegexOption.IGNORE_CASE
            ),
            // "chrome search Python tutorials"
            Regex(
                "^(?:please\\s+)?(?:google\\s+)?chrome\\s+search(?:\\s+for)?\\s+(.+)$",
                RegexOption.IGNORE_CASE
            ),
            // "google Python tutorials", "google today's weather"
            Regex(
                "^(?:please\\s+)?google(?:\\s+search)?(?:\\s+for)?\\s+(.+)$",
                RegexOption.IGNORE_CASE
            ),
            // "search for Australian universities" (only when not a local file/contact/memory search)
            Regex(
                "^(?:please\\s+)?search\\s+for\\s+(.+)$",
                RegexOption.IGNORE_CASE
            )
        )
        for (regex in patterns) {
            val match = regex.matchEntire(cleaned) ?: continue
            val query = match.groupValues[1].trim().trimEnd('.', '!', '?')
            if (query.isBlank()) continue
            // Reject compound UI actions like "open Chrome and click the first result" (not matched above anyway)
            if (Regex("^(?:my\\s+)?(?:files?|contacts?|emails?|mails?|messages?|notes?|photos?|pdfs?|documents?|folders?)$", RegexOption.IGNORE_CASE)
                    .containsMatchIn(query)
            ) {
                continue
            }
            return FastPathMatch(
                toolName = "open_app",
                args = buildJsonObject {
                    put("package_name", "com.android.chrome")
                    put("search_query", query)
                },
                actionCategory = ActionCategory.DEVICE_CONTROL,
                riskLevel = RiskLevel.LOW,
                displaySummary = "Search Chrome for $query"
            )
        }
        return null
    }

    private fun matchMemory(cleaned: String, lower: String): FastPathMatch? {
        val correction = Regex(
            "^(?:please\\s+)?(?:update|change|correct)\\s+my\\s+preferred\\s+(.+?)\\s+to\\s+(.+)$",
            RegexOption.IGNORE_CASE
        ).find(cleaned)
        if (correction != null) {
            val field = correction.groupValues[1].trim()
            val value = correction.groupValues[2].trim()
            return FastPathMatch(
                toolName = "remember_fact",
                args = buildJsonObject {
                    put("key", "preferred_" + field.lowercase(java.util.Locale.ROOT).replace(' ', '_'))
                    put("content", "preferred $field is $value")
                    put("category", "preference")
                    put("source", "voice")
                },
                actionCategory = ActionCategory.DEVICE_CONTROL,
                riskLevel = RiskLevel.LOW,
                displaySummary = "Update preferred $field"
            )
        }
        val rememberMatch = Regex(
            "^(?:please\\s+)?remember\\s+(?:that\\s+)?(.+)$",
            RegexOption.IGNORE_CASE
        ).find(cleaned)
        if (rememberMatch != null) {
            val fact = rememberMatch.groupValues[1].trim()
            if (fact.isNotBlank()) {
                val category = when {
                    lower.contains("prefer") || lower.contains("favorite") || lower.contains("favourite") ||
                        lower.contains("like") -> "preference"
                    lower.contains("nickname") || lower.contains("alias") || lower.contains("call ") -> "contact_alias"
                    lower.contains("routine") || lower.contains("every morning") || lower.contains("every night") -> "routine"
                    else -> "fact"
                }
                return FastPathMatch(
                    toolName = "remember_fact",
                    args = buildJsonObject {
                        put("content", fact)
                        put("category", category)
                        put("source", "voice")
                    },
                    actionCategory = ActionCategory.DEVICE_CONTROL,
                    riskLevel = RiskLevel.LOW,
                    displaySummary = "Remember: ${fact.take(40)}"
                )
            }
        }

        val recallMatch = Regex(
            "^(?:what\\s+do\\s+you\\s+remember(?:\\s+about)?\\s*(.*)|recall\\s+(.+)|show\\s+(?:my\\s+)?memories)$",
            RegexOption.IGNORE_CASE
        ).find(cleaned)
        if (recallMatch != null) {
            val query = recallMatch.groupValues[1].ifBlank { recallMatch.groupValues[2] }.trim()
            return FastPathMatch(
                toolName = "recall_memory",
                args = buildJsonObject {
                    if (query.isNotBlank()) put("query", query)
                },
                actionCategory = ActionCategory.READ_INFO,
                riskLevel = RiskLevel.READ,
                displaySummary = if (query.isBlank()) "Recall saved memories" else "Recall: $query"
            )
        }

        val forgetMatch = Regex(
            "^(?:please\\s+)?forget\\s+(?:everything\\s+about\\s+|about\\s+|my\\s+)?(.+)$",
            RegexOption.IGNORE_CASE
        ).find(cleaned)
        if (forgetMatch != null) {
            val target = forgetMatch.groupValues[1].trim()
            if (target.isNotBlank()) {
                val query = if (target.equals("all memories", ignoreCase = true) ||
                    target.equals("everything", ignoreCase = true)
                ) "all" else target
                return FastPathMatch(
                    toolName = "forget_memory",
                    args = buildJsonObject { put("query", query) },
                    actionCategory = ActionCategory.DELETE,
                    riskLevel = RiskLevel.HIGH,
                    displaySummary = "Forget memory: $query"
                )
            }
        }
        return null
    }

    private fun matchConnectivity(lower: String): FastPathMatch? {
        return when {
            lower in setOf("network status", "wifi status", "bluetooth status", "connectivity status", "check wifi", "check bluetooth", "check network", "is wifi on", "is bluetooth on") ->
                FastPathMatch(
                    toolName = "manage_connectivity",
                    args = buildJsonObject { put("action", "status") },
                    actionCategory = ActionCategory.DEVICE_CONTROL,
                    riskLevel = RiskLevel.READ,
                    displaySummary = "Connectivity status"
                )
            Regex("^(?:open|show)\\s+(?:wi-?fi|wifi)\\s+settings$").matches(lower) ->
                FastPathMatch(
                    toolName = "manage_connectivity",
                    args = buildJsonObject { put("action", "open_wifi_settings") },
                    actionCategory = ActionCategory.DEVICE_CONTROL,
                    riskLevel = RiskLevel.LOW,
                    displaySummary = "Open Wi-Fi settings"
                )
            Regex("^(?:open|show)\\s+bluetooth\\s+settings$").matches(lower) ->
                FastPathMatch(
                    toolName = "manage_connectivity",
                    args = buildJsonObject { put("action", "open_bluetooth_settings") },
                    actionCategory = ActionCategory.DEVICE_CONTROL,
                    riskLevel = RiskLevel.LOW,
                    displaySummary = "Open Bluetooth settings"
                )
            Regex("^(?:open|show)\\s+(?:internet\\s+panel|connectivity\\s+panel)$").matches(lower) ->
                FastPathMatch(
                    toolName = "manage_connectivity",
                    args = buildJsonObject { put("action", "open_internet_panel") },
                    actionCategory = ActionCategory.DEVICE_CONTROL,
                    riskLevel = RiskLevel.LOW,
                    displaySummary = "Open Internet panel"
                )
            Regex("^(?:open|show)\\s+airplane\\s+mode\\s+settings$").matches(lower) ->
                FastPathMatch(
                    toolName = "manage_connectivity",
                    args = buildJsonObject { put("action", "open_airplane_settings") },
                    actionCategory = ActionCategory.DEVICE_CONTROL,
                    riskLevel = RiskLevel.LOW,
                    displaySummary = "Open Airplane mode settings"
                )
            Regex("^(?:open|show)\\s+(?:mobile\\s+data|cellular)\\s+settings$").matches(lower) ->
                FastPathMatch(
                    toolName = "manage_connectivity",
                    args = buildJsonObject { put("action", "open_mobile_data_settings") },
                    actionCategory = ActionCategory.DEVICE_CONTROL,
                    riskLevel = RiskLevel.LOW,
                    displaySummary = "Open mobile data settings"
                )
            else -> null
        }
    }

    private fun matchDisplay(lower: String): FastPathMatch? {
        if (lower in setOf("display status", "brightness status", "check brightness", "what is my brightness", "what's my brightness")) {
            return FastPathMatch(
                toolName = "control_display",
                args = buildJsonObject { put("action", "status") },
                actionCategory = ActionCategory.DEVICE_CONTROL,
                riskLevel = RiskLevel.READ,
                displaySummary = "Display status"
            )
        }
        if (Regex("^(?:open|show)\\s+display\\s+settings$").matches(lower)) {
            return FastPathMatch(
                toolName = "control_display",
                args = buildJsonObject { put("action", "open_display_settings") },
                actionCategory = ActionCategory.DEVICE_CONTROL,
                riskLevel = RiskLevel.LOW,
                displaySummary = "Open Display settings"
            )
        }
        val setBrightness = Regex("(?:set|change)\\s+(?:screen\\s+)?brightness\\s+(?:to\\s+)?(\\d{1,3})\\s*%?").find(lower)
        if (setBrightness != null) {
            val pct = setBrightness.groupValues[1].toIntOrNull()?.coerceIn(0, 100) ?: return null
            return FastPathMatch(
                toolName = "control_display",
                args = buildJsonObject {
                    put("action", "set_brightness")
                    put("brightness_percent", pct)
                },
                actionCategory = ActionCategory.DEVICE_CONTROL,
                riskLevel = RiskLevel.LOW,
                displaySummary = "Set brightness to $pct%"
            )
        }
        return null
    }

    private fun matchDiagnostics(lower: String): FastPathMatch? {
        if (lower in setOf("device diagnostics", "system diagnostics", "check storage", "check ram", "check thermal", "phone health", "device health")) {
            return FastPathMatch(
                toolName = "device_diagnostics",
                args = buildJsonObject {},
                actionCategory = ActionCategory.READ_INFO,
                riskLevel = RiskLevel.READ,
                displaySummary = "Device diagnostics"
            )
        }
        return null
    }

    private fun matchFiles(cleaned: String, lower: String): FastPathMatch? {
        if (Regex("\\b(find|search|show|list)\\b.*\\bpdfs?\\b").containsMatchIn(lower) &&
            (lower.contains("yesterday") || lower.contains("today") || lower.contains("recent") || lower.contains("download"))
        ) {
            val dateFilter = when {
                lower.contains("yesterday") -> "yesterday"
                lower.contains("today") -> "today"
                else -> "last_7_days"
            }
            return FastPathMatch(
                toolName = "manage_files",
                args = buildJsonObject {
                    put("action", "recent_pdfs")
                    put("date_filter", dateFilter)
                },
                actionCategory = ActionCategory.READ_INFO,
                riskLevel = RiskLevel.READ,
                displaySummary = "Find PDFs ($dateFilter)"
            )
        }
        if (Regex("\\b(find|show|list)\\s+(?:my\\s+)?large\\s+files\\b").containsMatchIn(lower)) {
            return FastPathMatch(
                toolName = "manage_files",
                args = buildJsonObject {
                    put("action", "large_files")
                    put("min_size_mb", 50)
                },
                actionCategory = ActionCategory.READ_INFO,
                riskLevel = RiskLevel.READ,
                displaySummary = "Find large files"
            )
        }
        val searchMatch = Regex(
            "^(?:please\\s+)?(?:find|search)\\s+(?:for\\s+)?files?\\s+(?:named|matching|for|about)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        ).find(cleaned)
        if (searchMatch != null) {
            val q = searchMatch.groupValues[1].trim()
            if (q.isNotBlank()) {
                return FastPathMatch(
                    toolName = "manage_files",
                    args = buildJsonObject {
                        put("action", "search")
                        put("query", q)
                    },
                    actionCategory = ActionCategory.READ_INFO,
                    riskLevel = RiskLevel.READ,
                    displaySummary = "Search files: $q"
                )
            }
        }
        val openFileMatch = Regex(
            "^(?:please\\s+)?open\\s+(?:the\\s+)?file\\s+(.+)$",
            RegexOption.IGNORE_CASE
        ).find(cleaned)
        if (openFileMatch != null) {
            val q = openFileMatch.groupValues[1].trim()
            if (q.isNotBlank()) {
                return FastPathMatch(
                    toolName = "manage_files",
                    args = buildJsonObject {
                        put("action", "open")
                        put("query", q)
                    },
                    actionCategory = ActionCategory.DEVICE_CONTROL,
                    riskLevel = RiskLevel.LOW,
                    displaySummary = "Open file: $q"
                )
            }
        }
        return null
    }

    private fun matchContacts(cleaned: String): FastPathMatch? {
        val searchMatch = Regex(
            "^(?:please\\s+)?(?:find|search|look\\s+up|lookup)\\s+contact\\s+(.+)$",
            RegexOption.IGNORE_CASE
        ).find(cleaned)
        if (searchMatch != null) {
            val q = searchMatch.groupValues[1].trim()
            if (q.isNotBlank()) {
                return FastPathMatch(
                    toolName = "manage_contacts",
                    args = buildJsonObject {
                        put("action", "search")
                        put("query", q)
                    },
                    actionCategory = ActionCategory.READ_INFO,
                    riskLevel = RiskLevel.READ,
                    displaySummary = "Search contact: $q"
                )
            }
        }
        return null
    }

    private fun matchEmail(cleaned: String): FastPathMatch? {
        val m = Regex(
            "^(?:please\\s+)?(?:(draft|send)\\s+(?:an?\\s+)?email|email)\\s+(?:to\\s+)?([a-zA-Z0-9._%+\\-@ ]+?)\\s+(?:saying|with\\s+body|about|:)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        ).find(cleaned) ?: return null
        val verb = m.groupValues[1].lowercase().ifBlank { "draft" }
        val recipient = m.groupValues[2].trim()
        val body = m.groupValues[3].trim()
        if (recipient.isBlank() || body.isBlank()) return null

        val isEmail = recipient.contains("@") && recipient.contains(".")
        return FastPathMatch(
            toolName = "manage_email",
            args = buildJsonObject {
                put("action", if (verb == "send") "send" else "draft")
                if (isEmail) put("to_email", recipient) else put("recipient_query", recipient)
                put("subject", body.take(60))
                put("body", body)
            },
            actionCategory = ActionCategory.SEND_MESSAGE,
            riskLevel = RiskLevel.HIGH,
            displaySummary = "Email $recipient: ${body.take(40)}"
        )
    }

    private fun matchReadNotifications(lower: String): FastPathMatch? {
        if (Regex("\\b(read|check|show|summarize|any|what(?:'s| are))\\s+(?:(?:my|the|any|recent|latest|unread|important|priority|grouped)\\s+)*notifications?\\b")
                .containsMatchIn(lower) ||
            lower == "notifications" || lower == "my notifications"
        ) {
            val mode = when {
                lower.contains("group") || lower.contains("summarize") -> "grouped"
                lower.contains("important") || lower.contains("priority") -> "prioritized"
                else -> "prioritized"
            }
            val priorityOnly = lower.contains("important") || lower.contains("priority only")
            return FastPathMatch(
                toolName = "read_notifications",
                args = buildJsonObject {
                    put("mode", mode)
                    if (priorityOnly) put("priority_only", true)
                    put("limit", 5)
                },
                actionCategory = ActionCategory.READ_INFO,
                riskLevel = RiskLevel.READ,
                displaySummary = "Read notifications ($mode)"
            )
        }
        return null
    }

    private fun matchDismissNotifications(cleaned: String, lower: String): FastPathMatch? {
        if (lower in setOf("clear all notifications", "dismiss all notifications", "clear notifications", "dismiss notifications")) {
            return FastPathMatch(
                toolName = "dismiss_notification",
                args = buildJsonObject { put("query", "all") },
                actionCategory = ActionCategory.DEVICE_CONTROL,
                riskLevel = RiskLevel.LOW,
                displaySummary = "Dismiss all notifications"
            )
        }
        val m = Regex(
            "^(?:please\\s+)?(?:dismiss|clear)\\s+notifications?\\s+(?:from|for|matching)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        ).find(cleaned) ?: return null
        val q = m.groupValues[1].trim()
        if (q.isBlank()) return null
        return FastPathMatch(
            toolName = "dismiss_notification",
            args = buildJsonObject { put("query", q) },
            actionCategory = ActionCategory.DEVICE_CONTROL,
            riskLevel = RiskLevel.LOW,
            displaySummary = "Dismiss notifications from $q"
        )
    }

    private fun matchNotificationReply(cleaned: String): FastPathMatch? {
        val m = Regex(
            "^(?:please\\s+)?reply\\s+(?:to\\s+)?(.+?)\\s+(?:saying|that|:)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        ).find(cleaned) ?: return null
        val target = m.groupValues[1].trim()
        val body = m.groupValues[2].trim()
        if (body.isBlank()) return null
        val cleanTarget = target
            .replace(Regex("^(?:the\\s+)?notification(?:\\s+from)?\\s*", RegexOption.IGNORE_CASE), "")
            .trim()
        return FastPathMatch(
            toolName = "reply_notification",
            args = buildJsonObject {
                if (cleanTarget.isNotBlank()) put("query", cleanTarget)
                put("message", body)
            },
            actionCategory = ActionCategory.SEND_MESSAGE,
            riskLevel = RiskLevel.HIGH,
            displaySummary = "Reply to ${cleanTarget.ifBlank { "notification" }}: $body"
        )
    }

    private fun matchScreenControl(cleaned: String, lower: String): FastPathMatch? {
        if (Regex("^(?:read\\s+(?:the\\s+)?screen|what(?:'s| is)\\s+on\\s+(?:my|the)\\s+screen)$")
                .matches(lower)
        ) {
            return FastPathMatch(
                toolName = "screen_control",
                args = buildJsonObject { put("action", "read_screen") },
                actionCategory = ActionCategory.SCREEN_STEP,
                riskLevel = RiskLevel.READ,
                displaySummary = "Read current screen"
            )
        }
        if (Regex("^(?:please\\s+)?(?:look\\s+at\\s+(?:my|the)\\s+screen|describe\\s+(?:my|the)\\s+screen|capture\\s+(?:my|the)\\s+screen|take\\s+a?\\s*screenshot|what\\s+is\\s+in\\s+this\\s+image|what\\s+does\\s+this\\s+chart\\s+show|screen\\s+capture|screenshot)$")
                .matches(lower)
        ) {
            return FastPathMatch(
                toolName = "screen_control",
                args = buildJsonObject {
                    put("action", "look_at_screen")
                    put("question", cleaned)
                },
                actionCategory = ActionCategory.SCREEN_STEP,
                riskLevel = RiskLevel.READ,
                displaySummary = "Capture & inspect screen"
            )
        }
        if (Regex("^(?:please\\s+)?(?:scroll\\s+down|scroll\\s+forward|next\\s+page|swipe\\s+up)$").matches(lower)) {
            return FastPathMatch(
                toolName = "screen_control",
                args = buildJsonObject { put("action", "scroll_forward") },
                actionCategory = ActionCategory.SCREEN_STEP,
                riskLevel = RiskLevel.LOW,
                displaySummary = "Scroll down"
            )
        }
        if (Regex("^(?:please\\s+)?(?:scroll\\s+up|scroll\\s+backward|previous\\s+page|swipe\\s+down)$").matches(lower)) {
            return FastPathMatch(
                toolName = "screen_control",
                args = buildJsonObject { put("action", "scroll_backward") },
                actionCategory = ActionCategory.SCREEN_STEP,
                riskLevel = RiskLevel.LOW,
                displaySummary = "Scroll up"
            )
        }
        if (Regex("^(?:please\\s+)?(?:go\\s+back|press\\s+back|navigate\\s+back|back)$").matches(lower)) {
            return FastPathMatch(
                toolName = "screen_control",
                args = buildJsonObject { put("action", "back") },
                actionCategory = ActionCategory.SCREEN_STEP,
                riskLevel = RiskLevel.LOW,
                displaySummary = "Go back"
            )
        }
        if (Regex("^(?:please\\s+)?(?:go\\s+home|go\\s+to\\s+home|home\\s+screen|press\\s+home)$").matches(lower)) {
            return FastPathMatch(
                toolName = "screen_control",
                args = buildJsonObject { put("action", "home") },
                actionCategory = ActionCategory.SCREEN_STEP,
                riskLevel = RiskLevel.LOW,
                displaySummary = "Go home"
            )
        }
        val tapMatch = Regex(
            "^(?:please\\s+)?(?:tap|click|press)(?:\\s+on)?\\s+(?:the\\s+)?(.+?)(?:\\s+button)?$",
            RegexOption.IGNORE_CASE
        ).matchEntire(cleaned)
        if (tapMatch != null) {
            val target = tapMatch.groupValues[1].trim()
            if (target.isNotBlank() && !Regex("\\s+(?:and|then)\\s+", RegexOption.IGNORE_CASE).containsMatchIn(target)) {
                return FastPathMatch(
                    toolName = "screen_control",
                    args = buildJsonObject {
                        put("action", "click_node")
                        put("target", target)
                    },
                    actionCategory = ActionCategory.SCREEN_STEP,
                    riskLevel = RiskLevel.LOW,
                    displaySummary = "Tap '$target'"
                )
            }
        }
        val typeMatch = Regex(
            "^(?:please\\s+)?(?:type|enter)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        ).matchEntire(cleaned)
        if (typeMatch != null) {
            val text = typeMatch.groupValues[1].trim()
            if (text.isNotBlank() && !Regex("\\b(?:password|pin|otp|cvv)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
                return FastPathMatch(
                    toolName = "screen_control",
                    args = buildJsonObject {
                        put("action", "input_text")
                        put("text", text)
                    },
                    actionCategory = ActionCategory.SCREEN_STEP,
                    riskLevel = RiskLevel.LOW,
                    displaySummary = "Type '${text.take(30)}'"
                )
            }
        }
        return null
    }

    private fun matchSocialMessage(cleaned: String): FastPathMatch? {
        // WhatsApp message: "send whatsapp to Alice saying Hello" / "whatsapp Alice saying Hello"
        val waMatch = Regex(
            "^(?:please\\s+)?(?:send\\s+(?:a\\s+)?)?whatsapp\\s+(?:message\\s+)?(?:to\\s+)?([a-zA-Z0-9+\\-() ]+?)\\s+(?:saying|that|:)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        ).find(cleaned)
        if (waMatch != null) {
            val recipient = waMatch.groupValues[1].trim()
            val body = waMatch.groupValues[2].trim()
            if (recipient.isNotBlank() && body.isNotBlank()) {
                val digitsOnly = recipient.replace(Regex("[\\s\\-()]"), "")
                val isPhone = Regex("^\\+?\\d{4,15}$").matches(digitsOnly)
                return FastPathMatch(
                    toolName = "social_message",
                    args = buildJsonObject {
                        put("platform", "whatsapp")
                        put("action", "send_message")
                        if (isPhone) put("phone_number", digitsOnly) else put("recipient_query", recipient)
                        put("message", body)
                    },
                    actionCategory = ActionCategory.SEND_MESSAGE,
                    riskLevel = RiskLevel.HIGH,
                    displaySummary = "WhatsApp to $recipient: $body"
                )
            }
        }

        // Instagram / Facebook post or draft: "draft instagram post saying ..." / "facebook post saying ..."
        val socialPostMatch = Regex(
            "^(?:please\\s+)?(?:draft|create|write|open)\\s+(?:an?\\s+)?(instagram|facebook)\\s+(post|message|draft)(?:\\s+(?:saying|that|:)\\s+|\\s+)(.+)$",
            RegexOption.IGNORE_CASE
        ).find(cleaned)
        if (socialPostMatch != null) {
            val platform = socialPostMatch.groupValues[1].lowercase()
            val kind = socialPostMatch.groupValues[2].lowercase()
            val body = socialPostMatch.groupValues[3].trim()
            if (body.isNotBlank()) {
                val action = if (kind == "post") "create_post" else "draft"
                return FastPathMatch(
                    toolName = "social_message",
                    args = buildJsonObject {
                        put("platform", platform)
                        put("action", action)
                        put("message", body)
                    },
                    actionCategory = ActionCategory.SEND_MESSAGE,
                    riskLevel = RiskLevel.HIGH,
                    displaySummary = "${platform.replaceFirstChar { it.uppercase() }} $kind: $body"
                )
            }
        }
        return null
    }

    private fun matchPluginUtility(cleaned: String, lower: String): FastPathMatch? {
        val calcMatch = Regex(
            "^(?:please\\s+)?(?:calculate|compute|convert|evaluate)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        ).find(cleaned)
        if (calcMatch != null) {
            val expr = calcMatch.groupValues[1].trim()
            if (expr.isNotBlank()) {
                return FastPathMatch(
                    toolName = "plugin_calculate",
                    args = buildJsonObject { put("expression", expr) },
                    actionCategory = ActionCategory.PLUGIN_TOOL,
                    riskLevel = RiskLevel.READ,
                    displaySummary = "Calculate $expr"
                )
            }
        }
        if (Regex("^(?:(?:check|get|show)\\s+)?(?:my\\s+)?(?:battery|device)\\s+status$|^check\\s+(?:my\\s+)?battery$|^how\\s+much\\s+battery$|\\bbattery\\s+(?:ketli|kitni|percentage|level)\\b").containsMatchIn(lower)) {
            return FastPathMatch(
                toolName = "plugin_device_status",
                args = buildJsonObject {},
                actionCategory = ActionCategory.PLUGIN_TOOL,
                riskLevel = RiskLevel.READ,
                displaySummary = "Device & battery status"
            )
        }
        if (lower in setOf("read clipboard", "check clipboard", "what is on my clipboard", "what's on my clipboard")) {
            return FastPathMatch(
                toolName = "plugin_read_clipboard",
                args = buildJsonObject {},
                actionCategory = ActionCategory.PLUGIN_TOOL,
                riskLevel = RiskLevel.READ,
                displaySummary = "Read clipboard"
            )
        }
        return null
    }
}
