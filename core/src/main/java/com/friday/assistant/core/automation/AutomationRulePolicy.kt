package com.friday.assistant.core.automation

import com.friday.assistant.core.memory.MemorySanitizer
import kotlinx.serialization.json.*
import java.net.URI
import java.time.ZoneId

/** Structural and credential validation; runtime permission/authorization checks remain mandatory. */
object AutomationRulePolicy {
    private val id = Regex("[A-Za-z0-9_-]{1,80}")
    private val capability = Regex("[a-z][a-z0-9_]{0,63}")
    private val permission = Regex("""android\.permission\.[A-Z0-9_]{1,100}""")
    private val address = Regex("(?i)[0-9a-f]{2}(?::[0-9a-f]{2}){5}")
    private val credentialKeys = setOf("password", "passcode", "passphrase", "pin", "otp", "cvv", "cvc",
        "token", "accesstoken", "refreshtoken", "apikey", "secret", "secretkey", "privatekey", "authorization")

    fun validate(rule: AutomationRule, nowMs: Long = System.currentTimeMillis()): List<String> = buildList {
        if (!id.matches(rule.id)) add("Invalid rule ID.")
        if (rule.schemaVersion != 1) add("Unsupported rule version.")
        val cursor = rule.eventCursor
        if (cursor.sequence < 0 || cursor.observedAtMs < 0 ||
            cursor.token?.matches(Regex("[A-Za-z0-9_.:-]{1,128}")) == false ||
            (cursor.pendingAtMs == null) != (cursor.pendingKey == null) ||
            (cursor.pendingAtMs != null && (cursor.pendingAtMs <= 0 || cursor.pendingAtMs > cursor.observedAtMs ||
                cursor.pendingKey?.matches(Regex("event:[1-9][0-9]{0,18}:[1-9][0-9]{0,18}")) != true)))
            add("Invalid event checkpoint.")
        if (rule.title.isBlank() || rule.title.length > 120 || MemorySanitizer.sanitize(rule.title).redacted)
            add("Use a short title without credentials.")
        if (rule.cooldownMs !in 60_000L..30 * 86_400_000L) add("Cooldown must be between one minute and 30 days.")
        if (rule.maxExecutions !in 1..10_000) add("Execution limit must be between 1 and 10000.")
        if (rule.expiresAtMs != null && rule.expiresAtMs <= nowMs) add("Expiration must be in the future.")
        if (rule.conditions.batteryAtLeast != null && rule.conditions.batteryAtLeast !in 1..100)
            add("Invalid battery condition.")
        if (rule.permissions.size > 32 || rule.permissions.any { !permission.matches(it) })
            add("Invalid permission requirements.")
        if (rule.actions.size !in 1..8 || rule.actions.any {
                !capability.matches(it.capability) || containsCredentials(it.arguments, 0) ||
                    it.arguments.toString().length > 8192
            }) add("Use one to eight bounded actions without stored credentials.")
        rule.quietHours?.let {
            if (it.startMinute !in 0..1439 || it.endMinute !in 0..1439 ||
                it.startMinute == it.endMinute || !validZone(it.zoneId)) add("Invalid quiet hours.")
        }
        when (val trigger = rule.trigger) {
            is AutomationTrigger.Schedule -> if (trigger.minuteOfDay !in 0..1439 ||
                trigger.daysOfWeek.size !in 1..7 || trigger.daysOfWeek.any { it !in 1..7 } ||
                !validZone(trigger.zoneId)) add("Invalid schedule.")
            is AutomationTrigger.AtTime -> if (trigger.epochMs <= maxOf(0L, nowMs)) add("Choose a future reminder time.")
            is AutomationTrigger.BatteryBelow -> if (trigger.percent !in 1..100 ||
                (rule.conditions.batteryAtLeast ?: 0) >= trigger.percent) add("Invalid or contradictory battery trigger.")
            is AutomationTrigger.WifiConnected -> trigger.networkName?.let {
                if (it.length !in 1..32 || it.isBlank() || it.toByteArray(Charsets.UTF_8).size > 32) add("Invalid Wi-Fi network name.")
            }
            is AutomationTrigger.BluetoothConnected -> if (!address.matches(trigger.deviceAddress)) add("Invalid Bluetooth device.")
            is AutomationTrigger.CalendarBefore -> if (trigger.leadMinutes !in 0..1440) add("Invalid calendar lead time.")
            is AutomationTrigger.DownloadedPdf -> trigger.treeUri?.let {
                val uri = if (it.length <= 2048) runCatching { URI(it) }.getOrNull() else null
                if (it.length > 2048 || uri?.scheme != "content" ||
                    uri.authority !in setOf("com.android.externalstorage.documents", "com.android.providers.downloads.documents") ||
                    uri.userInfo != null || uri.path?.startsWith("/tree/") != true)
                    add("Choose a local document tree.")
            }
            is AutomationTrigger.VoicePhrase -> if (trigger.phrase.length !in 1..80 || trigger.phrase.isBlank() ||
                !trigger.phrase.any(Char::isLetter) || MemorySanitizer.sanitize(trigger.phrase).redacted)
                add("Invalid voice phrase.")
            AutomationTrigger.Manual -> Unit
        }
    }

    private fun validZone(zone: String): Boolean =
        zone.length <= 100 && runCatching { ZoneId.of(zone) }.isSuccess

    private fun containsCredentials(value: JsonElement, depth: Int, budget: IntArray = intArrayOf(0, 0)): Boolean {
        budget[0] += 1
        if (depth > 8 || budget[0] > 1024) return true
        return when (value) {
            is JsonObject -> value.size > 128 || value.any { (key, nested) ->
                budget[1] += key.length
                key.length > 128 || budget[1] > 8192 ||
                    key.lowercase().filter(Char::isLetterOrDigit) in credentialKeys ||
                    containsCredentials(nested, depth + 1, budget)
            }
            is JsonArray -> value.size > 128 || value.any { containsCredentials(it, depth + 1, budget) }
            is JsonPrimitive -> {
                budget[1] += value.content.length
                budget[1] > 8192 || (value.isString && MemorySanitizer.sanitize(value.content).redacted)
            }
        }
    }
}
