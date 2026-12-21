package com.friday.assistant

import android.app.NotificationManager
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.assistant.core.automation.*
import com.friday.assistant.system.automation.AndroidAutomationRuntime
import com.friday.assistant.system.automation.AutomationDependencies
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
class AutomationEventTriggersInstrumentedTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun voicePhraseRoutineAndBatteryContextTriggersExecuteOnceAndRespectPrivacy(): Unit = runBlocking {
        val privacy = EntryPointAccessors.fromApplication(context, PrivacyBoundaryDependencies::class.java)
        val dependencies = EntryPointAccessors.fromApplication(context, AutomationDependencies::class.java)
        val settings = privacy.settingsRepository()
        val original = settings.settings.first()
        val store = privacy.automationStore()
        val notifications = context.getSystemService(NotificationManager::class.java)
        val fixtures = mutableListOf<AutomationRule>()

        suspend fun activate(rule: AutomationRule): AutomationRule {
            val draft = (store.saveDraft(rule) as AutomationWriteResult.Saved).rule
            val enabled = (store.setEnabled(draft.id, draft.instanceId, true, draft.revision) as AutomationWriteResult.Saved).rule
            fixtures += enabled
            return enabled
        }

        try {
            settings.update { it.copy(privateMode = false, automationsSuspended = false) }
            val phrase = "Good night, Friday ${UUID.randomUUID().toString().take(6)}"
            val voiceRule = activate(
                AutomationRule(
                    id = "voice_fixture_" + UUID.randomUUID(),
                    title = "Good night fixture",
                    trigger = AutomationTrigger.VoicePhrase(phrase),
                    actions = listOf(
                        AutomationAction("notify_reminder", buildJsonObject { put("message", "Good night routine delivered") })
                    ),
                    cooldownMs = 60_000,
                    maxExecutions = 2
                )
            )
            withTimeout(10_000) {
                while (!privacy.voiceGateway().dispatch(phrase)) delay(100)
            }
            val voiceSucceeded = withTimeoutOrNull(15_000) {
                while (store.recentRuns(voiceRule.id).none { it.status == AutomationRunStatus.SUCCEEDED }) delay(200)
                true
            } ?: false
            assertTrue(
                "voiceRule did not succeed; rule=${store.getRule(voiceRule.id)}, runs=${store.recentRuns(voiceRule.id)}",
                voiceSucceeded
            )
            assertTrue(notifications.activeNotifications.any { it.tag == AndroidAutomationRuntime.notificationTag(voiceRule) })

            // Private Mode blocks voice phrase dispatch and does not swallow an explicit phrase after exiting Private Mode.
            settings.update { it.copy(privateMode = true) }
            delay(300)
            assertFalse(privacy.voiceGateway().dispatch(phrase))

            // Second rule created before Private Mode exit verifies VoicePhrase is not suppressed as a passive baseline.
            val postResumePhrase = "Good night resume ${UUID.randomUUID().toString().take(6)}"
            settings.update { it.copy(privateMode = false) }
            val resumeRule = activate(
                AutomationRule(
                    id = "voice_resume_" + UUID.randomUUID(),
                    title = "Good night resume fixture",
                    trigger = AutomationTrigger.VoicePhrase(postResumePhrase),
                    actions = listOf(
                        AutomationAction("notify_reminder", buildJsonObject { put("message", "Resume routine delivered") })
                    ),
                    cooldownMs = 60_000,
                    maxExecutions = 1
                )
            )
            delay(400)
            settings.update { it.copy(privateMode = true) }
            delay(300)
            settings.update { it.copy(privateMode = false) }
            withTimeout(10_000) {
                while (!privacy.voiceGateway().dispatch(postResumePhrase)) delay(100)
            }
            val resumeSucceeded = withTimeoutOrNull(15_000) {
                while (store.recentRuns(resumeRule.id).none { it.status == AutomationRunStatus.SUCCEEDED }) delay(200)
                true
            } ?: false
            assertTrue(
                "resumeRule did not succeed; rule=${store.getRule(resumeRule.id)}, runs=${store.recentRuns(resumeRule.id)}",
                resumeSucceeded
            )

            // Battery context source + edge deduplication.
            val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            val percent = if (level >= 0 && scale > 0) (100L * level / scale).toInt() else -1
            if (percent in 0..99) {
                val batteryRule = activate(
                    AutomationRule(
                        id = "battery_fixture_" + UUID.randomUUID(),
                        title = "Battery low fixture",
                        trigger = AutomationTrigger.BatteryBelow((percent + 1).coerceIn(1, 100)),
                        actions = listOf(
                            AutomationAction("notify_reminder", buildJsonObject { put("message", "Battery fixture delivered") })
                        ),
                        cooldownMs = 60_000,
                        maxExecutions = 1
                    )
                )
                dependencies.events().sampleAll()
                val batterySucceeded = withTimeoutOrNull(15_000) {
                    while (store.recentRuns(batteryRule.id).none { it.status == AutomationRunStatus.SUCCEEDED }) delay(200)
                    true
                } ?: false
                assertTrue(
                    "batteryRule did not succeed; percent=$percent, rule=${store.getRule(batteryRule.id)}, runs=${store.recentRuns(batteryRule.id)}",
                    batterySucceeded
                )
                // Repeated snapshot must not create a second run.
                dependencies.events().sampleAll()
                delay(500)
                assertEquals(1, store.recentRuns(batteryRule.id).size)
            }

            // Passive context checks fail closed when no persisted URI / permission exists.
            val pdfSample = privacy.contextSource().sample(
                AutomationRule(
                    id = "pdf_probe_" + UUID.randomUUID(),
                    title = "PDF probe",
                    trigger = AutomationTrigger.DownloadedPdf(null),
                    actions = listOf(AutomationAction("notify_reminder", buildJsonObject { put("message", "PDF") }))
                )
            )
            assertNull(pdfSample)

            // Wi-Fi and Calendar sampling must not throw in production runtime.
            privacy.contextSource().sample(
                AutomationRule(
                    id = "wifi_probe_" + UUID.randomUUID(),
                    title = "Wi-Fi probe",
                    trigger = AutomationTrigger.WifiConnected(null),
                    actions = listOf(AutomationAction("notify_reminder", buildJsonObject { put("message", "Wi-Fi") }))
                )
            )
            privacy.contextSource().sample(
                AutomationRule(
                    id = "cal_probe_" + UUID.randomUUID(),
                    title = "Calendar probe",
                    trigger = AutomationTrigger.CalendarBefore(15, conflictsOnly = true),
                    actions = listOf(AutomationAction("notify_reminder", buildJsonObject { put("message", "Calendar") }))
                )
            )
        } finally {
            settings.update { it.copy(privateMode = false, automationsSuspended = false) }
            fixtures.forEach { rule ->
                store.getRule(rule.id)?.let { store.deleteRule(it.id, it.instanceId, it.revision) }
                notifications.cancel(AndroidAutomationRuntime.notificationTag(rule), AndroidAutomationRuntime.NOTIFICATION_ID)
            }
            dependencies.scheduler().reconcile()
            settings.restoreSettings(original)
        }
    }
}
