package com.friday.assistant.tools.core

import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.ToolVerificationResult
import com.friday.assistant.tools.int
import com.friday.assistant.tools.intProp
import com.friday.assistant.tools.objectSchema
import com.friday.assistant.tools.str
import com.friday.assistant.tools.stringProp
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AlarmTimerTool @Inject constructor(
    @ApplicationContext private val context: Context
) : FridayTool {

    override val name: String = "manage_alarm_timer"
    override val description: String = "Set an alarm, set a countdown timer, or show alarms/timers using Android's Clock app."
    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "kind" to stringProp("Operation kind", listOf("alarm", "timer", "show_alarms", "show_timers")),
            "hour" to intProp("Alarm hour 0..23"),
            "minute" to intProp("Alarm minute 0..59"),
            "duration_seconds" to intProp("Timer duration in seconds"),
            "label" to stringProp("Optional label for alarm or timer")
        ),
        required = listOf("kind")
    )
    override val riskLevel: RiskLevel = RiskLevel.LOW
    override val actionCategory: ActionCategory = ActionCategory.DEVICE_CONTROL
    override val requiredPermissions: List<String> = listOf("com.android.alarm.permission.SET_ALARM")
    override val timeoutMs: Long = 4_000L

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val kind = (args.str("kind") ?: "timer").lowercase()
        val label = args.str("label")

        val intent = when (kind) {
            "alarm" -> {
                val hour = (args.int("hour") ?: return missingField("hour")).coerceIn(0, 23)
                val minute = (args.int("minute") ?: 0).coerceIn(0, 59)
                Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, hour)
                    putExtra(AlarmClock.EXTRA_MINUTES, minute)
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    if (!label.isNullOrBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
                }
            }
            "timer" -> {
                val seconds = (args.int("duration_seconds") ?: return missingField("duration_seconds")).coerceAtLeast(1)
                Intent(AlarmClock.ACTION_SET_TIMER).apply {
                    putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    if (!label.isNullOrBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
                }
            }
            "show_alarms" -> Intent(AlarmClock.ACTION_SHOW_ALARMS)
            "show_timers" -> Intent(AlarmClock.ACTION_SHOW_TIMERS)
            else -> return ToolExecutionResult(false, """{"success":false,"error":"Unknown kind $kind"}""", "Unknown alarm/timer action.")
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val resolved = intent.resolveActivity(context.packageManager)
            ?: return ToolExecutionResult(
                success = false,
                outputJson = """{"success":false,"error":"No Clock app handles $kind"}""",
                spokenSummary = "No Clock app was found to handle that request."
            )

        return try {
            context.startActivity(intent)
            val summary = when (kind) {
                "alarm" -> {
                    val h = args.int("hour") ?: 0
                    val m = args.int("minute") ?: 0
                    "Alarm set for %02d:%02d.".format(h, m)
                }
                "timer" -> {
                    val secs = args.int("duration_seconds") ?: 0
                    "Timer set for ${formatDuration(secs)}."
                }
                "show_alarms" -> "Opened alarms."
                else -> "Opened timers."
            }
            ToolExecutionResult(
                success = true,
                outputJson = buildJsonObject {
                    put("success", true)
                    put("kind", kind)
                    put("handlerPackage", resolved.packageName)
                }.toString(),
                spokenSummary = summary
            )
        } catch (t: Throwable) {
            SafeLog.e(TAG, "Failed to launch AlarmClock intent", t)
            ToolExecutionResult(
                success = false,
                outputJson = buildJsonObject {
                    put("success", false)
                    put("error", t.message ?: "Clock launch error")
                }.toString(),
                spokenSummary = "Could not set $kind: ${t.message ?: "error"}."
            )
        }
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)

    private fun missingField(field: String) = ToolExecutionResult(
        success = false,
        outputJson = """{"success":false,"error":"Missing $field"}""",
        spokenSummary = "I need the $field to set that."
    )

    private fun formatDuration(totalSec: Int): String {
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return buildList {
            if (h > 0) add("$h hour${if (h > 1) "s" else ""}")
            if (m > 0) add("$m minute${if (m > 1) "s" else ""}")
            if (s > 0 || isEmpty()) add("$s second${if (s != 1) "s" else ""}")
        }.joinToString(" ")
    }

    companion object {
        private const val TAG = "AlarmTimerTool"
    }
}
