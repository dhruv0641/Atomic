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

    fun route(rawUtterance: String): FastPathMatch? {
        val cleaned = rawUtterance.trim()
            .replace(Regex("^(hey\\s+friday[,:\\s]*|friday[,:\\s]*)", RegexOption.IGNORE_CASE), "")
            .trim()
            .trimEnd('.', '!', '?')
        if (cleaned.isEmpty()) return null
        val lower = cleaned.lowercase()

        matchTorch(lower)?.let { return it }
        matchMedia(lower)?.let { return it }
        matchVolume(lower)?.let { return it }
        matchTimer(cleaned, lower)?.let { return it }
        matchAlarm(cleaned, lower)?.let { return it }
        matchReminder(cleaned, lower)?.let { return it }
        matchMemory(cleaned, lower)?.let { return it }
        matchCalendar(cleaned, lower)?.let { return it }
        matchReadNotifications(lower)?.let { return it }
        matchNotificationReply(cleaned)?.let { return it }
        matchScreenControl(lower)?.let { return it }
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

    private fun matchMemory(cleaned: String, lower: String): FastPathMatch? {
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

    private fun matchReadNotifications(lower: String): FastPathMatch? {
        if (Regex("\\b(read|check|show|any|what(?:'s| are))\\s+(?:(?:my|the|any|recent|latest|unread)\\s+)*notifications?\\b")
                .containsMatchIn(lower) ||
            lower == "notifications" || lower == "my notifications"
        ) {
            return FastPathMatch(
                toolName = "read_notifications",
                args = buildJsonObject { put("limit", 5) },
                actionCategory = ActionCategory.READ_INFO,
                riskLevel = RiskLevel.READ,
                displaySummary = "Read notifications"
            )
        }
        return null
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

    private fun matchScreenControl(lower: String): FastPathMatch? {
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
        if (Regex("^(?:(?:check|get|show)\\s+)?(?:my\\s+)?(?:battery|device)\\s+status$|^check\\s+(?:my\\s+)?battery$|^how\\s+much\\s+battery$").matches(lower)) {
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
