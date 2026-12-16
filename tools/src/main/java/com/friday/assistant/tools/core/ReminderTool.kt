package com.friday.assistant.tools.core

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.ToolVerificationResult
import com.friday.assistant.tools.int
import com.friday.assistant.tools.intProp
import com.friday.assistant.tools.long
import com.friday.assistant.tools.objectSchema
import com.friday.assistant.tools.str
import com.friday.assistant.tools.stringProp
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

class ReminderBroadcastReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val title = intent.getStringExtra(EXTRA_REMINDER_TITLE) ?: "Friday Reminder"
        val id = intent.getIntExtra(EXTRA_REMINDER_ID, (System.currentTimeMillis() % 100_000).toInt())
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Friday Reminders",
            NotificationManager.IMPORTANCE_HIGH
        )
        nm.createNotificationChannel(channel)

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            SafeLog.w(TAG, "POST_NOTIFICATIONS missing; reminder notification skipped")
            return
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Friday Reminder")
            .setContentText(title)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        nm.notify(id, notification)
    }

    companion object {
        private const val TAG = "ReminderReceiver"
        const val CHANNEL_ID = "friday_reminders"
        const val EXTRA_REMINDER_TITLE = "reminder_title"
        const val EXTRA_REMINDER_ID = "reminder_id"
    }
}

@Singleton
class ReminderTool @Inject constructor(
    @ApplicationContext private val context: Context
) : FridayTool {

    override val name: String = "create_reminder"
    override val description: String = "Schedule a local reminder notification after a delay in minutes or at a timestamp."
    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "title" to stringProp("Reminder title or text"),
            "delay_minutes" to intProp("Minutes from now to trigger the reminder"),
            "trigger_epoch_ms" to intProp("Optional epoch milliseconds timestamp")
        ),
        required = listOf("title")
    )
    override val riskLevel: RiskLevel = RiskLevel.LOW
    override val actionCategory: ActionCategory = ActionCategory.DEVICE_CONTROL
    override val requiredPermissions: List<String> = emptyList()
    override val timeoutMs: Long = 3_000L

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val title = args.str("title") ?: "Reminder"
        val delayMin = args.int("delay_minutes")
        val triggerMs = args.long("trigger_epoch_ms")
            ?: (System.currentTimeMillis() + (delayMin ?: 15).coerceAtLeast(1) * 60_000L)

        val alarmManager = context.getSystemService(AlarmManager::class.java)
            ?: return ToolExecutionResult(false, """{"success":false,"error":"AlarmManager unavailable"}""", "Alarm service unavailable.")

        val requestId = ((triggerMs / 1000L) % Int.MAX_VALUE).toInt()
        val intent = Intent(context, ReminderBroadcastReceiver::class.java).apply {
            putExtra(ReminderBroadcastReceiver.EXTRA_REMINDER_TITLE, title)
            putExtra(ReminderBroadcastReceiver.EXTRA_REMINDER_ID, requestId)
        }
        val pi = PendingIntent.getBroadcast(
            context,
            requestId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return try {
            if (alarmManager.canScheduleExactAlarms()) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMs, pi)
            } else {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMs, pi)
            }
            val delayLabel = delayMin?.let { "in $it minute${if (it == 1) "" else "s"}" } ?: "as scheduled"
            ToolExecutionResult(
                success = true,
                outputJson = buildJsonObject {
                    put("success", true)
                    put("title", title)
                    put("triggerEpochMs", triggerMs)
                    put("exactAlarm", alarmManager.canScheduleExactAlarms())
                }.toString(),
                spokenSummary = "Reminder set $delayLabel: $title."
            )
        } catch (t: Throwable) {
            SafeLog.e(TAG, "Reminder scheduling failed", t)
            ToolExecutionResult(
                success = false,
                outputJson = """{"success":false,"error":"${t.message ?: "Reminder error"}"}""",
                spokenSummary = "Could not schedule reminder."
            )
        }
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)

    companion object {
        private const val TAG = "ReminderTool"
    }
}
