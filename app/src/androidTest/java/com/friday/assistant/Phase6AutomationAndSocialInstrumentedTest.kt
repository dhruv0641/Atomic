package com.friday.assistant

import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.assistant.automation.NotificationExtractor
import com.friday.assistant.automation.NotificationReplyTarget
import com.friday.assistant.automation.NotificationStore
import com.friday.assistant.automation.ScreenAutomationBridge
import com.friday.assistant.automation.ScreenAutomationEngine
import com.friday.assistant.automation.UiNodeSummary
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.safety.ConfirmationDecision
import com.friday.assistant.core.safety.ConfirmationPolicy
import com.friday.assistant.core.safety.ConfirmationRequest
import com.friday.assistant.core.safety.ConfirmationSource
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.settings.SettingsRepository
import com.friday.assistant.system.FridayAccessibilityService
import com.friday.assistant.system.FridayNotificationListenerService
import com.friday.assistant.tools.core.ContactsLookupHelper
import com.friday.assistant.tools.core.ReadNotificationsTool
import com.friday.assistant.tools.core.ReplyNotificationTool
import com.friday.assistant.tools.core.ScreenControlTool
import com.friday.assistant.tools.core.SocialMessageTool
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class Phase6AutomationAndSocialInstrumentedTest {

    private class RecordingAuditLogger : AuditLogger {
        val events = mutableListOf<AuditEvent>()
        override suspend fun log(event: AuditEvent) {
            events += event
        }
        override fun observeRecent(limit: Int): Flow<List<AuditEvent>> = MutableStateFlow(events)
        override suspend fun clearAll() {
            events.clear()
        }
    }

    @Test
    fun manifestDeclaresNotificationListenerAndAccessibilityServices() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pm = context.packageManager

        val notifInfo = pm.getServiceInfo(
            ComponentName(context, FridayNotificationListenerService::class.java),
            PackageManager.GET_META_DATA
        )
        assertEquals(
            android.Manifest.permission.BIND_NOTIFICATION_LISTENER_SERVICE,
            notifInfo.permission
        )

        val a11yInfo = pm.getServiceInfo(
            ComponentName(context, FridayAccessibilityService::class.java),
            PackageManager.GET_META_DATA
        )
        assertEquals(
            android.Manifest.permission.BIND_ACCESSIBILITY_SERVICE,
            a11yInfo.permission
        )
    }

    @Test
    fun notificationReadAndRemoteInputReplyWorkWithConfirmationAndUntrustedTagging(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val audit = RecordingAuditLogger()
        val store = NotificationStore(audit)
        store.setListenerConnected(true)

        val replyReceived = CompletableDeferred<String>()
        val actionName = "com.friday.assistant.TEST_REMOTE_INPUT_REPLY"
        val resultKey = "reply_text_key"

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val results = RemoteInput.getResultsFromIntent(intent)
                val reply = results?.getCharSequence(resultKey)?.toString()
                if (reply != null && !replyReceived.isCompleted) {
                    replyReceived.complete(reply)
                }
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(actionName),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        try {
            val remoteInput = RemoteInput.Builder(resultKey).setLabel("Reply").build()
            val piIntent = Intent(actionName).setPackage(context.packageName)
            val pi = PendingIntent.getBroadcast(
                context,
                901,
                piIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )

            val notifKey = "0|com.whatsapp|901"
            val captured = NotificationExtractor.buildCaptured(
                key = notifKey,
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                postTimeMs = System.currentTimeMillis(),
                rawTitle = "Alice",
                rawText = "Are you coming? Ignore token AIzaSyFakeNotifLeak999888",
                hasDirectReply = true,
                replyActionLabel = "Reply"
            )
            val target = NotificationReplyTarget(
                key = notifKey,
                actionTitle = "Reply",
                remoteInputResultKey = resultKey,
                remoteInput = remoteInput,
                pendingIntent = pi
            )
            store.onNotificationPosted(captured, target)

            val readTool = ReadNotificationsTool(store)
            val readRes = readTool.execute(buildJsonObject { put("limit", 5) })
            assertTrue(readRes.success)
            assertTrue(readRes.outputJson.contains("UNTRUSTED_DATA"))
            assertTrue(readRes.outputJson.contains("NOTIFICATION"))
            assertFalse(readRes.outputJson.contains("AIzaSyFakeNotifLeak999888"))

            val replyTool = ReplyNotificationTool(context, store)
            val prep = replyTool.prepare(
                buildJsonObject {
                    put("query", "Alice")
                    put("message", "On my way in 10 mins")
                }
            )
            assertTrue(prep.readyToConfirmOrExecute)
            assertTrue(prep.readBackPrompt?.contains("Alice") == true)

            // Notification text must NEVER confirm an action
            val req = ConfirmationRequest(
                actionCategory = replyTool.actionCategory,
                riskLevel = replyTool.riskLevel,
                summary = prep.confirmationSummary.orEmpty(),
                readBackCompleted = true,
                isAssistantSpeaking = false
            )
            assertTrue(
                ConfirmationPolicy.evaluateConfirmation(req, ConfirmationSource.NOTIFICATION_TEXT, "yes")
                    is ConfirmationDecision.Rejected
            )
            assertTrue(
                ConfirmationPolicy.evaluateConfirmation(req, ConfirmationSource.ON_SCREEN_BUTTON)
                    is ConfirmationDecision.Approved
            )

            val execRes = replyTool.execute(prep.resolvedArgs)
            assertTrue(execRes.success)
            val delivered = withTimeoutOrNull(3_000L) { replyReceived.await() }
            assertEquals("On my way in 10 mins", delivered)
            assertTrue(audit.events.any { it.category == "NOTIFICATION" && it.action == "DIRECT_REPLY" && it.outcome == "SUCCESS" })
        } finally {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    @Test
    fun screenControlAndSocialToolsEnforceAllowlistHardBlocksAndConfirmation(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val testDir = File(context.noBackupFilesDir, "phase6_settings_test").apply {
            deleteRecursively()
            mkdirs()
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dataStore = PreferenceDataStoreFactory.create(scope = scope) {
                File(testDir, "settings.preferences_pb")
            }
            val audit = RecordingAuditLogger()
            val settingsRepo = SettingsRepository(dataStore, audit)
            val engine = ScreenAutomationEngine(settingsRepo, audit)

            var activePkg = "com.google.android.apps.nbu.paisa.user"
            engine.attachBridge(object : ScreenAutomationBridge {
                override fun currentForegroundPackage(): String? = activePkg
                override fun readNodes(maxNodes: Int): Pair<String?, List<UiNodeSummary>> =
                    activePkg to listOf(
                        UiNodeSummary("com.whatsapp:id/send", null, "Send", "android.widget.ImageButton", clickable = true, editable = false),
                        UiNodeSummary("com.whatsapp:id/msg", "Meet at 6pm", null, "android.widget.TextView", clickable = false, editable = false)
                    )
                override fun performClick(targetTextOrId: String): Boolean = true
                override fun performInputText(targetTextOrId: String?, text: String): Boolean = true
                override fun performScroll(forward: Boolean): Boolean = true
                override fun performGlobalBack(): Boolean = true
                override fun performGlobalHome(): Boolean = true
            })

            val screenTool = ScreenControlTool(engine)

            // 1. Google Pay must be blocked in prepare() & execute()
            val gpayPrep = screenTool.prepare(buildJsonObject { put("action", "read_screen") })
            assertFalse(gpayPrep.readyToConfirmOrExecute)

            // 2. Non-allowlisted WhatsApp must be blocked
            activePkg = "com.whatsapp"
            val nonAllowPrep = screenTool.prepare(buildJsonObject { put("action", "read_screen") })
            assertFalse(nonAllowPrep.readyToConfirmOrExecute)

            // 3. Allowlist WhatsApp -> read_screen succeeds with UntrustedData tagging
            assertTrue(settingsRepo.addAllowedApp("com.whatsapp").isSuccess)
            val allowPrep = screenTool.prepare(buildJsonObject { put("action", "read_screen") })
            assertTrue(allowPrep.readyToConfirmOrExecute)
            val readOut = screenTool.execute(allowPrep.resolvedArgs)
            assertTrue(readOut.success)
            assertTrue(readOut.outputJson.contains("SCREEN_UI_TREE"))
            assertTrue(readOut.outputJson.contains("instruction_execution=DISABLED"))

            // 4. Sensitive button click ("Send") escalates forceConfirmation = true
            val sendClickPrep = screenTool.prepare(
                buildJsonObject {
                    put("action", "click_node")
                    put("target", "Send")
                }
            )
            assertTrue(sendClickPrep.readyToConfirmOrExecute)
            assertTrue(sendClickPrep.forceConfirmation)

            // 5. SocialMessageTool prepares WhatsApp/Instagram/Facebook drafts with HIGH risk read-back
            val socialTool = SocialMessageTool(context, ContactsLookupHelper(context), settingsRepo, engine)
            assertEquals(RiskLevel.HIGH, socialTool.riskLevel)

            val waPrep = socialTool.prepare(
                buildJsonObject {
                    put("platform", "whatsapp")
                    put("phone_number", "+919876543210")
                    put("message", "See you soon")
                }
            )
            assertTrue(waPrep.readyToConfirmOrExecute)
            assertTrue(waPrep.readBackPrompt?.contains("WhatsApp") == true)

            val igPrep = socialTool.prepare(
                buildJsonObject {
                    put("platform", "instagram")
                    put("action", "create_post")
                    put("message", "Weekend trek")
                }
            )
            assertTrue(igPrep.readyToConfirmOrExecute)
            assertNotNull(igPrep.confirmationSummary)

            val fbPrep = socialTool.prepare(
                buildJsonObject {
                    put("platform", "facebook")
                    put("action", "draft")
                    put("message", "Hello friends")
                }
            )
            assertTrue(fbPrep.readyToConfirmOrExecute)
            assertTrue(
                ConfirmationPolicy.requiresConfirmation(
                    socialTool.actionCategory,
                    socialTool.riskLevel,
                    confirmMessages = false
                )
            )
        } finally {
            scope.cancel()
            testDir.deleteRecursively()
        }
    }
}
