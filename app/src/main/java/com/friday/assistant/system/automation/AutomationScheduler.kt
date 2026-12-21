package com.friday.assistant.system.automation

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.*
import android.net.Uri
import androidx.work.*
import com.friday.assistant.core.automation.*
import com.friday.assistant.settings.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AutomationScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: AutomationStore,
    private val settings: SettingsRepository,
    private val runtime: AndroidAutomationRuntime
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val started = AtomicBoolean()
    private val work get() = WorkManager.getInstance(context)
    private val alarms get() = context.getSystemService(AlarmManager::class.java)
    private var previous = emptyList<AutomationRule>()

    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            combine(store.observeRules().map { rules -> rules.map { listOf(it.id, it.instanceId, it.revision, it.enabled) } }
                .distinctUntilChanged(), settings.settings.map {
                    Triple(it.privateMode, it.automationsSuspended, it.automationResumeAfterMs)
                }.distinctUntilChanged()) { _, _ -> Unit }
                .collect { runCatching { reconcile() } }
        }
    }

    fun canUseExactAlarms(): Boolean = alarms?.canScheduleExactAlarms() == true

    suspend fun reconcile() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val rules = store.observeRules().first()
            val mode = settings.settings.first()
            val now = System.currentTimeMillis()
            val paused = mode.privateMode || mode.automationsSuspended
            val currentRules = rules.filter { !paused && it.enabled &&
                (it.expiresAtMs?.let { expiry -> expiry > now } != false) }
            val eligible = currentRules.filter { it.executionCount < it.maxExecutions }
            if (eligible.isEmpty()) work.cancelUniqueWork(MAINTENANCE_WORK).result.get(6, TimeUnit.SECONDS)
            else work.enqueueUniquePeriodicWork(MAINTENANCE_WORK, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<AutomationReconcileWorker>(15, TimeUnit.MINUTES).build())
            // A claim increments the count before delivery. Preserve that running worker even at its final quota.
            val activeKeys = currentRules.associateBy { identity(it) }
            // WorkManager contains reference metadata only; changed/deleted/private definitions cancel pending delivery.
            work.getWorkInfosByTag(ACTION_TAG).get(6, TimeUnit.SECONDS).filter { !it.state.isFinished }.forEach { info ->
                val refTag = info.tags.firstOrNull { it.startsWith(REF_PREFIX) }
                if (refTag == null || refTag.removePrefix(REF_PREFIX) !in activeKeys)
                    work.cancelWorkById(info.id).result.get(6, TimeUnit.SECONDS)
            }
            previous.filter { old -> eligible.none { it.id == old.id && it.instanceId == old.instanceId } }
                .forEach { cancelAlarm(it) }
            rules.forEach { cancelAlarm(it) }
            if (paused) {
                runtime.cancelNotifications()
            } else {
                eligible.forEach { rule ->
                    val lowerBound = maxOf(now - AutomationSchedulePolicy.deliveryWindowMs(rule.trigger),
                        mode.automationResumeAfterMs, rule.createdAtMs, rule.lastExecutionAtMs ?: 0)
                    val plan = AutomationSchedulePolicy.plan(rule.trigger, lowerBound, canUseExactAlarms())
                        ?: return@forEach
                    if (rule.expiresAtMs?.let { plan.atMs >= it } == true) return@forEach
                    val ref = AutomationWorkReference(rule.id, rule.instanceId, rule.revision, plan.atMs)
                    if (!ref.isValid()) return@forEach
                    var exact = false
                    if (plan.mode == AutomationTimingMode.EXACT_WITH_BACKUP && plan.atMs > now) {
                        exact = try {
                            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, plan.atMs, pending(rule, ref))
                            true
                        } catch (_: SecurityException) { false }
                    }
                    enqueue(context, ref, if (exact) 5 * 60_000L else 0)
                }
            }
            previous = rules
        }
    }

    private fun pending(rule: AutomationRule, ref: AutomationWorkReference? = null): PendingIntent {
        val intent = Intent(context, AutomationAlarmReceiver::class.java).setAction(ALARM_ACTION)
            .setData(Uri.Builder().scheme("friday-automation").authority("alarm")
                .appendPath(rule.id).appendPath(rule.instanceId).build())
        if (ref != null) intent.putExtra("rule", ref.ruleId).putExtra("instance", ref.instanceId)
            .putExtra("revision", ref.revision).putExtra("at", ref.plannedAtMs)
        return PendingIntent.getBroadcast(context, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun cancelAlarm(rule: AutomationRule) {
        val operation = pending(rule)
        alarms?.cancel(operation)
        operation.cancel()
    }

    companion object {
        const val MAINTENANCE_WORK = "automation-maintenance"
        const val ACTION_TAG = "friday-automation-action"
        const val REF_PREFIX = "automation-ref:"
        const val ALARM_ACTION = "com.friday.assistant.AUTOMATION_ALARM"
        fun identity(rule: AutomationRule) = "${rule.id}:${rule.instanceId}:${rule.revision}"
        fun enqueue(context: Context, ref: AutomationWorkReference, backupDelayMs: Long = 0) {
            if (!ref.isValid()) return
            val delay = (ref.plannedAtMs - System.currentTimeMillis() + backupDelayMs).coerceAtLeast(0)
            val suffix = "${ref.ruleId}:${ref.instanceId}:${ref.revision}:${ref.plannedAtMs}:${ref.eventKey ?: "time"}"
            val request = OneTimeWorkRequestBuilder<AutomationWorker>()
                .setInputData(AutomationWorkData.encode(ref)).setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag(ACTION_TAG).addTag(REF_PREFIX + "${ref.ruleId}:${ref.instanceId}:${ref.revision}").build()
            // Alarm delivery must bypass the delayed backup; occurrence claims deduplicate both paths.
            val name = "automation:$suffix" + if (backupDelayMs == 0L) ":delivery" else ":backup"
            WorkManager.getInstance(context).enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, request).result.get(6, TimeUnit.SECONDS)
        }
        fun enqueueReconciliation(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork("automation-reconcile", ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<AutomationReconcileWorker>().build())
        }
    }
}

/** Private explicit alarm delivery. No nested intents, action payloads or caller-provided capabilities. */
class AutomationAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AutomationScheduler.ALARM_ACTION) return
        val ref = runCatching {
            AutomationWorkReference(intent.getStringExtra("rule") ?: return,
                intent.getStringExtra("instance") ?: return, intent.getLongExtra("revision", -1),
                intent.getLongExtra("at", -1)).takeIf { it.isValid() }
        }.getOrNull() ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { withTimeout(8000) { AutomationScheduler.enqueue(context, ref) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Durable backup/reconciliation remains available. */ }
            finally { pending.finish() }
        }
    }
}

/** System broadcasts are wake-up hints; definitions and actual exact-alarm access are re-read. */
class AutomationRescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action in ACTIONS) AutomationScheduler.enqueueReconciliation(context)
    }
    companion object {
        private val ACTIONS = setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED)
    }
}
