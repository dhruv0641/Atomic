package com.friday.assistant.core.automation

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.time.ZoneId
import java.util.UUID

@Serializable
sealed class AutomationTrigger {
    @Serializable @SerialName("schedule")
    data class Schedule(val minuteOfDay: Int, val daysOfWeek: Set<Int> = (1..7).toSet(),
        val zoneId: String = ZoneId.systemDefault().id, val exact: Boolean = false) : AutomationTrigger()
    @Serializable @SerialName("at_time")
    data class AtTime(val epochMs: Long, val exact: Boolean = false) : AutomationTrigger()
    @Serializable @SerialName("battery_below")
    data class BatteryBelow(val percent: Int = 20) : AutomationTrigger()
    @Serializable @SerialName("wifi_connected")
    data class WifiConnected(val networkName: String? = null) : AutomationTrigger()
    @Serializable @SerialName("bluetooth_connected")
    data class BluetoothConnected(val deviceAddress: String) : AutomationTrigger()
    @Serializable @SerialName("calendar_before")
    data class CalendarBefore(val leadMinutes: Int = 15, val conflictsOnly: Boolean = false) : AutomationTrigger()
    @Serializable @SerialName("downloaded_pdf")
    data class DownloadedPdf(val treeUri: String? = null) : AutomationTrigger()
    @Serializable @SerialName("voice_phrase")
    data class VoicePhrase(val phrase: String) : AutomationTrigger()
    @Serializable @SerialName("manual")
    data object Manual : AutomationTrigger()
}

@Serializable
data class AutomationConditions(
    val charging: Boolean? = null,
    val unmeteredNetwork: Boolean = false,
    val batteryAtLeast: Int? = null
)

@Serializable
data class AutomationQuietHours(val startMinute: Int, val endMinute: Int,
    val zoneId: String = ZoneId.systemDefault().id)

@Serializable
data class AutomationAction(val capability: String, val arguments: JsonObject = JsonObject(emptyMap()))

/** Engine-owned checkpoint in the encrypted payload; never copied from a submitted draft. */
@Serializable
data class AutomationEventCursor(
    val token: String? = null,
    val observedAtMs: Long = 0,
    val sequence: Long = 0,
    val pendingAtMs: Long? = null,
    val pendingKey: String? = null
)

/** Stored definitions are never authorization for a future sensitive action. */
@Serializable
data class AutomationRule(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val trigger: AutomationTrigger,
    val actions: List<AutomationAction>,
    val conditions: AutomationConditions = AutomationConditions(),
    val permissions: Set<String> = emptySet(),
    val quietHours: AutomationQuietHours? = null,
    val cooldownMs: Long = 15 * 60_000L,
    val maxExecutions: Int = 1000,
    val expiresAtMs: Long? = null,
    val schemaVersion: Int = 1,
    val enabled: Boolean = false,
    val instanceId: String = "",
    val revision: Long = 0,
    val createdAtMs: Long = 0,
    val updatedAtMs: Long = 0,
    val executionCount: Int = 0,
    val lastExecutionAtMs: Long? = null,
    val eventCursor: AutomationEventCursor = AutomationEventCursor()
)

@Serializable
enum class AutomationRunStatus { RUNNING, SUCCEEDED, FAILED, NEEDS_USER, CANCELLED, AMBIGUOUS }

@Serializable
data class AutomationRun(
    val id: Long,
    val ruleId: String,
    val ruleRevision: Long,
    val occurrenceKey: String,
    val startedAtMs: Long,
    val completedAtMs: Long? = null,
    val status: AutomationRunStatus,
    val reasonCode: String? = null
)
