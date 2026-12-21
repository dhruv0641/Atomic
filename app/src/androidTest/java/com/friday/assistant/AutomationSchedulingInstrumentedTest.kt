package com.friday.assistant

import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.*
import androidx.work.testing.TestListenableWorkerBuilder
import com.friday.assistant.core.automation.*
import com.friday.assistant.system.automation.*
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AutomationSchedulingInstrumentedTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val reference = AutomationWorkReference("fixture", "instance", 2, 1000)

    private fun worker(input: Data, runner: AutomationJobRunner, attempt: Int = 0): AutomationWorker =
        TestListenableWorkerBuilder<AutomationWorker>(context).setInputData(input).setRunAttemptCount(attempt)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters) =
                    AutomationWorker(appContext, workerParameters, runner)
            }).build()

    @Test fun referenceOnlyWorkerRejectsMalformedPayloadBeforeRunnerAndBoundsRetry(): Unit = runBlocking {
        var calls = 0
        val retry = AutomationJobRunner { calls++; AutomationJobOutcome(AutomationJobDisposition.RETRY, "NOT_DUE") }
        assertEquals(ListenableWorker.Result.failure(), worker(workDataOf("message" to "must not queue text"), retry).doWork())
        assertEquals(ListenableWorker.Result.failure(), worker(workDataOf("rule" to "fixture", "instance" to "instance",
            "revision" to "wrong-type", "at" to 1000L), retry).doWork())
        assertEquals(0, calls)
        val data = AutomationWorkData.encode(reference)
        assertEquals(setOf("rule", "instance", "revision", "at"), data.keyValueMap.keys)
        assertEquals(reference, AutomationWorkData.decode(data))
        assertEquals(ListenableWorker.Result.retry(), worker(data, retry).doWork())
        assertEquals(ListenableWorker.Result.success(workDataOf("reason" to "NOT_DUE")), worker(data, retry, 3).doWork())
        assertEquals(2, calls)
        val cancelled = worker(data, AutomationJobRunner { throw CancellationException("fixture") })
        try { cancelled.doWork(); fail("Cancellation must propagate") } catch (_: CancellationException) {}
    }

    @Test fun alarmComponentsArePrivateAndProtectedReschedulingIgnoresUnknownActions() {
        val manager = context.packageManager
        for (type in listOf(AutomationAlarmReceiver::class.java, AutomationRescheduleReceiver::class.java)) {
            val info = manager.getReceiverInfo(android.content.ComponentName(context, type), PackageManager.ComponentInfoFlags.of(0))
            assertFalse(info.exported)
        }
        AutomationRescheduleReceiver().onReceive(context, android.content.Intent("untrusted.action"))
        AutomationAlarmReceiver().onReceive(context, android.content.Intent(AutomationScheduler.ALARM_ACTION)
            .putExtra("rule", "../invalid"))
        assertNull(AutomationWorkData.decode(workDataOf("rule" to "fixture", "instance" to "instance",
            "revision" to 2L, "at" to 1000L, "intent" to "never forwarded")))
    }

    @Test fun productionSchedulerDeliversReminderOnceAndPrivacySuspensionPreventsReplay(): Unit = runBlocking {
        val privacy = EntryPointAccessors.fromApplication(context, PrivacyBoundaryDependencies::class.java)
        val dependencies = EntryPointAccessors.fromApplication(context, AutomationDependencies::class.java)
        val settings = privacy.settingsRepository()
        val original = settings.settings.first()
        val store = privacy.automationStore()
        val fixtures = mutableListOf<AutomationRule>()
        val manager = context.getSystemService(NotificationManager::class.java)
        try {
            settings.update { it.copy(privateMode = false, automationsSuspended = false) }
            fun definition(exact: Boolean = false) = AutomationRule(
                id = "schedule_fixture_" + UUID.randomUUID(), title = "Friday scheduling test",
                trigger = AutomationTrigger.AtTime(System.currentTimeMillis() + 6000, exact),
                actions = listOf(AutomationAction("notify_reminder", buildJsonObject { put("message", "Local reminder fixture") }),
                    AutomationAction("deliver_briefing", buildJsonObject { put("kind", "morning") }),
                    AutomationAction("deliver_briefing", buildJsonObject { put("kind", "evening") })),
                cooldownMs = 60_000, maxExecutions = 1)
            suspend fun activate(rule: AutomationRule): AutomationRule {
                val draft = (store.saveDraft(rule) as AutomationWriteResult.Saved).rule
                val enabled = (store.setEnabled(draft.id, draft.instanceId, true, draft.revision) as AutomationWriteResult.Saved).rule
                fixtures += enabled
                return enabled
            }
            val active = activate(definition(exact = true))
            dependencies.scheduler().reconcile()
            withTimeout(45_000) {
                while (store.recentRuns(active.id).none { it.status == AutomationRunStatus.SUCCEEDED }) delay(200)
            }
            val tag = AndroidAutomationRuntime.notificationTag(active)
            assertTrue(manager.activeNotifications.any { it.tag == tag })
            val notification = manager.activeNotifications.single { it.tag == tag }.notification
            assertTrue(notification.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString().contains("end-of-day"))
            assertEquals(android.app.Notification.VISIBILITY_PRIVATE, notification.visibility)
            assertEquals("An automation is ready.", notification.publicVersion.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString())
            val ref = AutomationWorkReference(active.id, active.instanceId, active.revision, (active.trigger as AutomationTrigger.AtTime).epochMs)
            assertEquals(AutomationJobDisposition.SKIPPED, dependencies.runner().run(ref).disposition)
            assertEquals(1, store.recentRuns(active.id).size)

            val paused = activate(definition())
            settings.update { it.copy(automationsSuspended = true) }
            dependencies.scheduler().reconcile()
            assertFalse(manager.activeNotifications.any { it.tag == tag })
            delay(6500)
            val pausedRef = AutomationWorkReference(paused.id, paused.instanceId, paused.revision,
                (paused.trigger as AutomationTrigger.AtTime).epochMs)
            assertEquals("AUTOMATIONS_PAUSED", dependencies.runner().run(pausedRef).reasonCode)
            assertTrue(store.recentRuns(paused.id).isEmpty())
            settings.update { it.copy(automationsSuspended = false) }
            assertEquals("OLD_OCCURRENCE", dependencies.runner().run(pausedRef).reasonCode)
            val privateRule = activate(definition())
            settings.update { it.copy(privateMode = true) }
            dependencies.scheduler().reconcile()
            assertTrue(WorkManager.getInstance(context).getWorkInfosForUniqueWork(AutomationScheduler.MAINTENANCE_WORK)
                .get().all { it.state.isFinished })
            delay(6500)
            val privateRef = AutomationWorkReference(privateRule.id, privateRule.instanceId, privateRule.revision,
                (privateRule.trigger as AutomationTrigger.AtTime).epochMs)
            assertEquals("AUTOMATIONS_PAUSED", dependencies.runner().run(privateRef).reasonCode)
            assertTrue(store.recentRuns(privateRule.id).isEmpty())
            settings.update { it.copy(privateMode = false) }
            assertEquals("OLD_OCCURRENCE", dependencies.runner().run(privateRef).reasonCode)
        } finally {
            settings.update { it.copy(privateMode = false, automationsSuspended = false) }
            fixtures.forEach { rule ->
                store.getRule(rule.id)?.let { store.deleteRule(it.id, it.instanceId, it.revision) }
                manager.cancel(AndroidAutomationRuntime.notificationTag(rule), AndroidAutomationRuntime.NOTIFICATION_ID)
            }
            dependencies.scheduler().reconcile()
            settings.restoreSettings(original)
        }
    }
}
