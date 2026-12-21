package com.friday.assistant.system.automation

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.BatteryManager
import android.provider.CalendarContract
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.friday.assistant.MainActivity
import com.friday.assistant.R
import com.friday.assistant.core.automation.*
import com.friday.assistant.settings.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AndroidAutomationRuntime @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: AutomationStore,
    private val settings: SettingsRepository,
    private val contextSource: AutomationContextSource
) : AutomationJobRunner, AutomationEnvironmentProvider, AutomationActionPerformer, AutomationEventVerifier {
    private val notifications get() = context.getSystemService(NotificationManager::class.java)
    private val coordinator by lazy { AutomationExecutionCoordinator(store, this, this, this) }

    override suspend fun run(reference: AutomationWorkReference): AutomationJobOutcome =
        withContext(Dispatchers.IO) { coordinator.run(reference) }

    override suspend fun verify(rule: AutomationRule, reference: AutomationWorkReference): Boolean {
        if (!AutomationEventPolicy.pendingMatches(rule, reference)) return false
        if (rule.trigger is AutomationTrigger.VoicePhrase)
            return rule.eventCursor.token?.startsWith("voice:") == true &&
                System.currentTimeMillis() - reference.plannedAtMs in 0..5 * 60_000L
        return contextSource.sample(rule)?.token?.let { it == rule.eventCursor.token } == true
    }

    override suspend fun snapshot(rule: AutomationRule): AutomationEnvironment {
        val mode = settings.settings.first()
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val percent = if (level >= 0 && scale > 0) (100L * level / scale).toInt().coerceIn(0, 100) else null
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val network = context.getSystemService(ConnectivityManager::class.java)
        return AutomationEnvironment(System.currentTimeMillis(), mode.privateMode, mode.automationsSuspended,
            mode.automationResumeAfterMs,
            charging = when (status) {
                BatteryManager.BATTERY_STATUS_CHARGING, BatteryManager.BATTERY_STATUS_FULL -> true
                BatteryManager.BATTERY_STATUS_DISCHARGING, BatteryManager.BATTERY_STATUS_NOT_CHARGING -> false
                else -> null
            },
            unmeteredNetwork = network?.activeNetwork != null && !network.isActiveNetworkMetered,
            batteryPercent = percent, permissionsGranted = rule.permissions.all(::granted) &&
                granted(Manifest.permission.POST_NOTIFICATIONS) && notifications.areNotificationsEnabled())
    }

    override fun supports(action: AutomationAction): Boolean = when (action.capability) {
        "notify_reminder" -> action.arguments.keys == setOf("message") &&
            string(action, "message")?.let { it.isNotBlank() && it.length <= 1000 } == true
        "deliver_briefing" -> action.arguments.keys == setOf("kind") &&
            string(action, "kind") in setOf("morning", "evening")
        else -> false
    }

    override suspend fun perform(rule: AutomationRule, action: AutomationAction): AutomationActionOutcome {
        if (!supports(action)) return AutomationActionOutcome(AutomationRunStatus.NEEDS_USER, "UNSUPPORTED_ACTION")
        val text = if (action.capability == "notify_reminder") string(action, "message")!!
            else briefing(string(action, "kind")!!)
        return post(rule, text)
    }

    override suspend fun requestUserReview(rule: AutomationRule) {
        // Generic notice only; the background executor never forwards stored actions into the conversation executor.
        post(rule, "Open Friday to review this automation. No background action was performed.")
    }

    private suspend fun post(rule: AutomationRule, text: String): AutomationActionOutcome =
        settings.withPrivacyWrite { mode ->
            if (mode.privateMode || mode.automationsSuspended)
                return@withPrivacyWrite AutomationActionOutcome(AutomationRunStatus.CANCELLED, "AUTOMATIONS_PAUSED")
            val current = store.getRule(rule.id)
            if (current?.instanceId != rule.instanceId || current.revision != rule.revision || !current.enabled)
                return@withPrivacyWrite AutomationActionOutcome(AutomationRunStatus.CANCELLED, "STALE_RULE")
            if (!granted(Manifest.permission.POST_NOTIFICATIONS) || !notifications.areNotificationsEnabled())
                return@withPrivacyWrite AutomationActionOutcome(AutomationRunStatus.NEEDS_USER, "NOTIFICATIONS_DISABLED")
            notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Reminders and briefings", NotificationManager.IMPORTANCE_DEFAULT))
            if (notifications.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE)
                return@withPrivacyWrite AutomationActionOutcome(AutomationRunStatus.NEEDS_USER, "CHANNEL_DISABLED")
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val publicVersion = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_friday_tile)
                .setContentTitle("Friday").setContentText("An automation is ready.").build()
            val deliveryId = java.util.UUID.randomUUID().toString()
            val deliveryExtras = android.os.Bundle().apply { putString("automation_delivery", deliveryId) }
            val notification = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_friday_tile)
                .setContentTitle(rule.title.take(120)).setContentText(text.take(1000))
                .setStyle(NotificationCompat.BigTextStyle().bigText(text.take(4000)))
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(publicVersion)
                .addExtras(deliveryExtras).setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true).build()
            val tag = notificationTag(rule)
            notifications.notify(tag, NOTIFICATION_ID, notification)
            val observed = withTimeoutOrNull(5000) {
                while (notifications.activeNotifications.none { it.tag == tag && it.id == NOTIFICATION_ID &&
                    it.notification.extras.getString("automation_delivery") == deliveryId }) delay(50)
                true
            } == true
            AutomationActionOutcome(if (observed) AutomationRunStatus.SUCCEEDED else AutomationRunStatus.AMBIGUOUS,
                if (observed) "NOTIFICATION_OBSERVED" else "NOTIFICATION_UNCONFIRMED")
        }

    private suspend fun briefing(kind: String): String {
        val battery = context.getSystemService(BatteryManager::class.java)
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val heading = if (kind == "morning") "Good morning." else "Your end-of-day briefing."
        val calendar = if (granted(Manifest.permission.READ_CALENDAR)) withContext(Dispatchers.IO) {
            runCatching {
                val start = System.currentTimeMillis()
                val end = start + if (kind == "morning") 24 * 3_600_000L else 12 * 3_600_000L
                val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
                    ContentUris.appendId(it, start); ContentUris.appendId(it, end)
                }.build()
                val entries = mutableListOf<String>()
                context.contentResolver.query(uri, arrayOf(CalendarContract.Instances.TITLE,
                    CalendarContract.Instances.BEGIN), null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { cursor ->
                    while (entries.size < 3 && cursor.moveToNext()) {
                        val time = java.time.Instant.ofEpochMilli(cursor.getLong(1)).atZone(java.time.ZoneId.systemDefault())
                            .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
                        entries += "$time ${cursor.getString(0).orEmpty().take(120)}"
                    }
                }
                if (entries.isEmpty()) "No upcoming calendar events in this window." else entries.joinToString("\n")
            }.getOrDefault("Calendar unavailable.")
        } else "Allow calendar access in Friday to include upcoming events."
        return "$heading\nBattery: ${battery.takeIf { it in 0..100 }?.toString() ?: "unknown"}%.\n$calendar"
    }

    fun cancelNotifications() {
        notifications.activeNotifications.filter { it.tag?.startsWith(NOTIFICATION_PREFIX) == true }
            .forEach { notifications.cancel(it.tag, it.id) }
    }

    private fun granted(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    private fun string(action: AutomationAction, key: String): String? =
        (action.arguments[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    companion object {
        const val CHANNEL = "friday_automations"
        const val NOTIFICATION_PREFIX = "automation:"
        const val NOTIFICATION_ID = 2701
        fun notificationTag(rule: AutomationRule) = NOTIFICATION_PREFIX + rule.id + ":" + rule.instanceId
    }
}
