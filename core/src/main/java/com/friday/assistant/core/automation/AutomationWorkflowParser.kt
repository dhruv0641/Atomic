package com.friday.assistant.core.automation

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

data class AutomationParsedPreview(
    val draft: AutomationRule,
    val summaryLines: List<String>,
    val warnings: List<String>,
    val validationErrors: List<String>,
    val requiresFolderPicker: Boolean = false,
    val confirmationDigest: String
) {
    val canSave: Boolean get() = validationErrors.isEmpty()
}

sealed interface AutomationParseResult {
    data class Preview(val preview: AutomationParsedPreview) : AutomationParseResult
    data class Unparsed(val reason: String) : AutomationParseResult
}

/**
 * Deterministic, zero-network natural-language parser for automation rules.
 * Always produces a disabled draft preview bound by a SHA-256 digest; never auto-activates.
 */
object AutomationWorkflowParser {
    private val json = Json { encodeDefaults = true }

    private val timeRegex = Regex("""\b(\d{1,2})(?::(\d{2}))?\s*(a\.?m\.?|p\.?m\.?)?\b""", RegexOption.IGNORE_CASE)
    private val batteryRegex = Regex("""\bbattery\s*(?:(?:is|drops?|falls?|goes?)\s+)?(?:below|under|less than|<)\s*(\d{1,3})\s*%?""", RegexOption.IGNORE_CASE)
    private val bluetoothRegex = Regex("""\b([0-9a-f]{2}(?::[0-9a-f]{2}){5})\b""", RegexOption.IGNORE_CASE)
    private val wifiNamedRegex = Regex("""\bwi-?fi\s+(?:network\s+)?["']?([A-Za-z0-9_.\- ]{1,32}?)["']?(?:\s+(?:connects?|connected|is\s+connected|remind|notify|give|send)\b|$)""", RegexOption.IGNORE_CASE)
    private val calendarRegex = Regex("""\b(\d{1,3})\s*(?:min|mins|minute|minutes?)\s+before\s+(?:a\s+|any\s+)?(calendar\s+conflict|meeting\s+conflict|conflict|meeting|event)""", RegexOption.IGNORE_CASE)
    private val voiceWhenRegex = Regex("""\bwhen\s+i\s+say\s+["']?([^"']+?)["']?\s+(?:remind|notify|give|trigger|run)\b""", RegexOption.IGNORE_CASE)
    private val quietRegex = Regex("""\bquiet\s+hours?\s+(\d{1,2}(?::\d{2})?\s*(?:am|pm)?)\s*(?:to|-)\s*(\d{1,2}(?::\d{2})?\s*(?:am|pm)?)\b""", RegexOption.IGNORE_CASE)
    private val cooldownRegex = Regex("""\bcooldown\s+(\d{1,4})\s*(m|min|mins|minute|minutes|h|hr|hrs|hour|hours|d|day|days)\b""", RegexOption.IGNORE_CASE)
    private val maxRunsRegex = Regex("""\b(?:max|maximum|at most)\s+(\d{1,5})\s*(?:times?|runs?|executions?)\b""", RegexOption.IGNORE_CASE)
    private val remindMessageRegex = Regex("""\b(?:remind\s+me|notify\s+me)(?:\s+to)?\s+(.+)$""", RegexOption.IGNORE_CASE)

    fun parse(
        input: String,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: String = ZoneId.systemDefault().id,
        selectedPdfTreeUri: String? = null
    ): AutomationParseResult {
        val raw = input.trim()
        if (raw.isBlank()) return AutomationParseResult.Unparsed("Describe when the automation should run and what it should do.")
        if (raw.length > 400) return AutomationParseResult.Unparsed("Keep the description under 400 characters.")
        val lower = raw.lowercase(Locale.ROOT)
        val zone = runCatching { ZoneId.of(zoneId) }.getOrDefault(ZoneId.systemDefault())
        val warnings = mutableListOf<String>()

        val exact = Regex("""\b(exact|precisely|on the dot)\b""").containsMatchIn(lower)
        val (trigger, triggerSummary, requiresFolder, permissions) = parseTrigger(
            raw, lower, nowMs, zone, exact, selectedPdfTreeUri, warnings
        ) ?: return AutomationParseResult.Unparsed(
            "Could not identify a trigger. Try e.g. \"Every morning at 7:30 give me a morning briefing\", " +
                "\"When battery is below 20% remind me to charge\", or \"When I say Good night, Friday remind me to plug in\"."
        )

        val action = parseAction(raw, lower, warnings)
        val quietHours = parseQuietHours(lower, zone.id)
        val cooldownMs = parseCooldownMs(lower)
        val maxExecutions = maxRunsRegex.find(lower)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 10_000) ?: 1000
        val conditions = AutomationConditions(
            charging = if (lower.contains("when charging") || lower.contains("while charging")) true
            else if (lower.contains("not charging") || lower.contains("on battery")) false else null,
            unmeteredNetwork = lower.contains("unmetered")
        )

        val title = buildTitle(trigger, action)
        val draft = AutomationRule(
            title = title.take(120),
            trigger = trigger,
            actions = listOf(action),
            conditions = conditions,
            permissions = permissions,
            quietHours = quietHours,
            cooldownMs = cooldownMs,
            maxExecutions = maxExecutions,
            enabled = false,
            revision = 0,
            instanceId = ""
        )

        val validationErrors = AutomationRulePolicy.validate(draft, nowMs = nowMs).toMutableList()
        if (requiresFolder && selectedPdfTreeUri.isNullOrBlank()) {
            warnings += "Select a local folder before enabling PDF detection."
        }
        if (exact && (trigger is AutomationTrigger.Schedule || trigger is AutomationTrigger.AtTime)) {
            warnings += "Exact timing requires Android Alarms & reminders access; otherwise Friday uses approximate WorkManager delivery."
        }

        val summary = buildList {
            add("Trigger: $triggerSummary")
            add("Action: ${describeAction(action)}")
            if (conditions.charging != null) add("Condition: ${if (conditions.charging) "Charging" else "Not charging"}")
            if (conditions.unmeteredNetwork) add("Condition: Unmetered network")
            quietHours?.let {
                add("Quiet hours: ${formatMinute(it.startMinute)}–${formatMinute(it.endMinute)} (${it.zoneId})")
            }
            add("Cooldown: ${formatDuration(cooldownMs)} · Max runs: $maxExecutions")
            if (permissions.isNotEmpty()) add("Permissions checked at runtime: ${permissions.joinToString { it.substringAfterLast('.') }}")
            add("Starts disabled until you explicitly enable it.")
        }

        val digest = sha256(json.encodeToString(AutomationRule.serializer(), draft))
        return AutomationParseResult.Preview(
            AutomationParsedPreview(
                draft = draft,
                summaryLines = summary,
                warnings = warnings.distinct(),
                validationErrors = validationErrors.distinct(),
                requiresFolderPicker = requiresFolder,
                confirmationDigest = digest
            )
        )
    }

    private data class TriggerParse(
        val trigger: AutomationTrigger,
        val summary: String,
        val requiresFolder: Boolean = false,
        val permissions: Set<String> = emptySet()
    )

    private fun parseTrigger(
        raw: String,
        lower: String,
        nowMs: Long,
        zone: ZoneId,
        exact: Boolean,
        selectedPdfTreeUri: String?,
        warnings: MutableList<String>
    ): TriggerParse? {
        // 1. Voice routine phrase
        voiceWhenRegex.find(raw)?.let { match ->
            val phrase = match.groupValues[1].trim().trimEnd(',', '.')
            return TriggerParse(AutomationTrigger.VoicePhrase(phrase), "Voice phrase \"$phrase\"")
        }
        if (lower.contains("good night") && lower.contains("routine")) {
            return TriggerParse(AutomationTrigger.VoicePhrase("Good night, Friday"), "Voice phrase \"Good night, Friday\"")
        }

        // 2. Battery below
        batteryRegex.find(lower)?.let { match ->
            val pct = match.groupValues[1].toIntOrNull()?.coerceIn(1, 100) ?: 20
            return TriggerParse(AutomationTrigger.BatteryBelow(pct), "Battery drops below $pct%")
        }

        // 3. Bluetooth connected
        if (lower.contains("bluetooth")) {
            val addr = bluetoothRegex.find(lower)?.groupValues?.get(1)?.uppercase(Locale.ROOT)
                ?: run {
                    warnings += "Bluetooth triggers require a device MAC address (e.g. AA:BB:CC:DD:EE:FF)."
                    return null
                }
            return TriggerParse(
                AutomationTrigger.BluetoothConnected(addr),
                "Bluetooth device $addr connects",
                permissions = setOf("android.permission.BLUETOOTH_CONNECT")
            )
        }

        // 4. Wi-Fi connected
        if (lower.contains("wi-fi") || lower.contains("wifi")) {
            val named = wifiNamedRegex.find(raw)?.groupValues?.get(1)?.trim()
                ?.takeIf { it.isNotBlank() && it.lowercase(Locale.ROOT) !in setOf("is", "a", "any", "the", "to") }
            if (named != null) {
                warnings += "Named Wi-Fi SSID detection only works while Friday is in the foreground with Fine Location enabled."
            }
            return TriggerParse(
                AutomationTrigger.WifiConnected(named),
                if (named != null) "Connected to Wi-Fi \"$named\"" else "Connected to any Wi-Fi network"
            )
        }

        // 5. Calendar before / conflict
        calendarRegex.find(lower)?.let { match ->
            val lead = match.groupValues[1].toIntOrNull()?.coerceIn(0, 1440) ?: 15
            val conflictsOnly = match.groupValues[2].contains("conflict")
            return TriggerParse(
                AutomationTrigger.CalendarBefore(leadMinutes = lead, conflictsOnly = conflictsOnly),
                if (conflictsOnly) "$lead min before a calendar conflict" else "$lead min before a calendar event",
                permissions = setOf("android.permission.READ_CALENDAR")
            )
        }

        // 6. Downloaded PDF
        if (lower.contains("pdf") && (lower.contains("download") || lower.contains("new ") || lower.contains("added"))) {
            return TriggerParse(
                AutomationTrigger.DownloadedPdf(selectedPdfTreeUri),
                "New PDF appears in selected local folder",
                requiresFolder = selectedPdfTreeUri.isNullOrBlank()
            )
        }

        // 7. Schedule / reminder time
        val days = parseDays(lower)
        val recurring = days != null || Regex("""\b(every|daily|each\s+day|weekdays?|weekends?|mornings?|evenings?)\b""").containsMatchIn(lower)
        val time = parseFirstTime(raw) ?: when {
            lower.contains("morning") -> LocalTime.of(8, 0)
            lower.contains("evening") || lower.contains("night") -> LocalTime.of(20, 0)
            else -> null
        }
        if (time != null) {
            val minuteOfDay = time.hour * 60 + time.minute
            if (recurring) {
                val activeDays = days ?: (1..7).toSet()
                return TriggerParse(
                    AutomationTrigger.Schedule(minuteOfDay, activeDays, zone.id, exact),
                    "${formatDays(activeDays)} at ${formatMinute(minuteOfDay)} (${zone.id})" + if (exact) " [exact]" else ""
                )
            } else {
                val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
                val candidate = today.atTime(time).atZone(zone).withEarlierOffsetAtOverlap().toInstant().toEpochMilli()
                val epochMs = if (candidate > nowMs) candidate
                else today.plusDays(1).atTime(time).atZone(zone).withEarlierOffsetAtOverlap().toInstant().toEpochMilli()
                return TriggerParse(
                    AutomationTrigger.AtTime(epochMs, exact),
                    "Once on ${Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()} at ${formatMinute(minuteOfDay)} (${zone.id})"
                )
            }
        }
        return null
    }

    private fun parseAction(raw: String, lower: String, warnings: MutableList<String>): AutomationAction {
        if (lower.contains("morning briefing") || (lower.contains("briefing") && lower.contains("morning"))) {
            return AutomationAction("deliver_briefing", buildJsonObject { put("kind", "morning") })
        }
        if (lower.contains("evening briefing") || lower.contains("end of day") || lower.contains("end-of-day") || lower.contains("eod briefing")) {
            return AutomationAction("deliver_briefing", buildJsonObject { put("kind", "evening") })
        }
        if (lower.contains("send sms") || lower.contains("send email") || lower.contains("whatsapp") || lower.contains("call ")) {
            warnings += "Background automations only deliver local notifications and briefings right now; external messages/calls require user review."
        }
        val cleaned = remindMessageRegex.find(raw)?.groupValues?.get(1)
            ?.replace(Regex("""\b(quiet\s+hours?|cooldown|max|maximum|at\s+most|only\s+when|only\s+on)\b.*$""", RegexOption.IGNORE_CASE), "")
            ?.trim()?.trimEnd('.', ',')
            ?.takeIf { it.isNotBlank() }
            ?: "Check your Friday automation"
        return AutomationAction("notify_reminder", buildJsonObject { put("message", cleaned.take(1000)) })
    }

    private fun parseDays(lower: String): Set<Int>? {
        if (lower.contains("weekday")) return (1..5).toSet()
        if (lower.contains("weekend")) return setOf(6, 7)
        if (lower.contains("every day") || lower.contains("daily")) return (1..7).toSet()
        val found = mutableSetOf<Int>()
        val map = listOf(
            "monday" to 1, "mon" to 1,
            "tuesday" to 2, "tue" to 2,
            "wednesday" to 3, "wed" to 3,
            "thursday" to 4, "thu" to 4,
            "friday" to 5, "fri" to 5,
            "saturday" to 6, "sat" to 6,
            "sunday" to 7, "sun" to 7
        )
        for ((token, day) in map) {
            if (Regex("""\b$token\b""").containsMatchIn(lower)) found += day
        }
        // Avoid matching "Friday" when the user is addressing the assistant ("Good night, Friday").
        if (found == setOf(5) && !Regex("""\b(every|on)\s+friday\b""").containsMatchIn(lower)) return null
        return found.takeIf { it.isNotEmpty() }
    }

    private fun parseFirstTime(text: String): LocalTime? {
        // Skip numbers belonging to battery %, minutes before, cooldown, max runs, or quiet hours.
        val scrubbed = text
            .replace(batteryRegex, " ")
            .replace(calendarRegex, " ")
            .replace(quietRegex, " ")
            .replace(cooldownRegex, " ")
            .replace(maxRunsRegex, " ")
        for (match in timeRegex.findAll(scrubbed)) {
            val rawHour = match.groupValues[1].toIntOrNull() ?: continue
            val minute = match.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
            val ampm = match.groupValues[3].replace(".", "").lowercase(Locale.ROOT)
            if (minute !in 0..59) continue
            // Require either colon or am/pm marker so stray integers aren't misread as times.
            if (match.groupValues[2].isEmpty() && ampm.isEmpty()) continue
            val hour = when {
                ampm == "am" && rawHour in 1..12 -> if (rawHour == 12) 0 else rawHour
                ampm == "pm" && rawHour in 1..12 -> if (rawHour == 12) 12 else rawHour + 12
                ampm.isEmpty() && rawHour in 0..23 -> rawHour
                else -> continue
            }
            return LocalTime.of(hour, minute)
        }
        return null
    }

    private fun parseQuietHours(lower: String, zoneId: String): AutomationQuietHours? {
        val match = quietRegex.find(lower) ?: return null
        val start = parseFirstTime(match.groupValues[1]) ?: return null
        val end = parseFirstTime(match.groupValues[2]) ?: return null
        val startMin = start.hour * 60 + start.minute
        val endMin = end.hour * 60 + end.minute
        if (startMin == endMin) return null
        return AutomationQuietHours(startMin, endMin, zoneId)
    }

    private fun parseCooldownMs(lower: String): Long {
        val match = cooldownRegex.find(lower) ?: return 15 * 60_000L
        val amount = match.groupValues[1].toLongOrNull() ?: return 15 * 60_000L
        val unit = match.groupValues[2].lowercase(Locale.ROOT)
        val factor = when {
            unit.startsWith("d") -> 86_400_000L
            unit.startsWith("h") -> 3_600_000L
            else -> 60_000L
        }
        return (amount * factor).coerceIn(60_000L, 30 * 86_400_000L)
    }

    private fun buildTitle(trigger: AutomationTrigger, action: AutomationAction): String = when {
        action.capability == "deliver_briefing" -> {
            val kind = action.arguments["kind"]?.toString()?.trim('"') ?: "morning"
            if (kind == "morning") "Morning briefing" else "End-of-day briefing"
        }
        trigger is AutomationTrigger.BatteryBelow -> "Battery below ${trigger.percent}%"
        trigger is AutomationTrigger.WifiConnected -> trigger.networkName?.let { "Wi-Fi: $it" } ?: "Wi-Fi connected"
        trigger is AutomationTrigger.BluetoothConnected -> "Bluetooth ${trigger.deviceAddress}"
        trigger is AutomationTrigger.CalendarBefore -> if (trigger.conflictsOnly) "Calendar conflict alert" else "Meeting reminder"
        trigger is AutomationTrigger.DownloadedPdf -> "Downloaded PDF alert"
        trigger is AutomationTrigger.VoicePhrase -> "Routine: ${trigger.phrase}"
        trigger is AutomationTrigger.Schedule -> "Scheduled reminder"
        trigger is AutomationTrigger.AtTime -> "One-time reminder"
        else -> "Manual automation"
    }

    private fun describeAction(action: AutomationAction): String = when (action.capability) {
        "deliver_briefing" -> {
            val kind = action.arguments["kind"]?.toString()?.trim('"') ?: "morning"
            if (kind == "morning") "Deliver local morning briefing" else "Deliver local end-of-day briefing"
        }
        "notify_reminder" -> "Show local notification: \"${action.arguments["message"]?.toString()?.trim('"').orEmpty()}\""
        else -> action.capability
    }

    private fun formatDays(days: Set<Int>): String = when (days) {
        (1..7).toSet() -> "Every day"
        (1..5).toSet() -> "Weekdays"
        setOf(6, 7) -> "Weekends"
        else -> days.sorted().joinToString(", ") {
            listOf("", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")[it]
        }
    }

    private fun formatMinute(minuteOfDay: Int): String =
        String.format(Locale.ROOT, "%02d:%02d", minuteOfDay / 60, minuteOfDay % 60)

    private fun formatDuration(ms: Long): String = when {
        ms >= 86_400_000L && ms % 86_400_000L == 0L -> "${ms / 86_400_000L}d"
        ms >= 3_600_000L && ms % 3_600_000L == 0L -> "${ms / 3_600_000L}h"
        else -> "${ms / 60_000L}m"
    }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
