package com.friday.assistant

import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.assistant.automation.NotificationExtractor
import com.friday.assistant.automation.NotificationHostBridge
import com.friday.assistant.automation.NotificationPriority
import com.friday.assistant.automation.NotificationReplyTarget
import com.friday.assistant.automation.NotificationStore
import com.friday.assistant.automation.ScreenAutomationBridge
import com.friday.assistant.automation.ScreenAutomationEngine
import com.friday.assistant.automation.UiBounds
import com.friday.assistant.automation.UiNodeSummary
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.orchestration.OutcomeStage
import com.friday.assistant.core.orchestration.TaskStep
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.core.safety.ScreenControlPolicy
import com.friday.assistant.settings.SettingsRepository
import com.friday.assistant.system.FridaySystemEntryPoint
import com.friday.assistant.system.OxygenOsGuideHelper
import com.friday.assistant.tools.PrePostObservation
import com.friday.assistant.tools.ResultVerifier
import com.friday.assistant.tools.core.CalendarTool
import com.friday.assistant.tools.core.ConnectivityTool
import com.friday.assistant.tools.core.ContactsLookupHelper
import com.friday.assistant.tools.core.DismissNotificationTool
import com.friday.assistant.tools.core.DisplayControlTool
import com.friday.assistant.tools.core.EmailTool
import com.friday.assistant.tools.core.FileManagerTool
import com.friday.assistant.tools.core.ReadNotificationsTool
import com.friday.assistant.tools.core.ReplyNotificationTool
import com.friday.assistant.tools.core.ScreenControlTool
import com.friday.assistant.tools.core.SystemDiagnosticsTool
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class Phase4ToolsAndSystemInstrumentedTest {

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

    private fun entryPoint(): FridaySystemEntryPoint {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        return EntryPointAccessors.fromApplication(appContext, FridaySystemEntryPoint::class.java)
    }

    @Test
    fun allPhase4ToolsAreBoundInHiltToolRegistryAndCapabilityRegistry() {
        val ep = entryPoint()
        val registry = ep.toolRegistry()
        val capReg = ep.capabilityRegistry()

        val expectedTools = listOf(
            "manage_connectivity",
            "control_display",
            "device_diagnostics",
            "share_content",
            "manage_contacts",
            "manage_files",
            "manage_email",
            "dismiss_notification",
            "read_notifications",
            "reply_notification",
            "screen_control",
            "manage_calendar"
        )
        for (name in expectedTools) {
            assertNotNull("Tool '$name' missing from ToolRegistry", registry.findTool(name))
            assertNotNull("Capability '$name' missing from CapabilityRegistry", capReg.findCapability(name))
        }
    }

    @Test
    fun oxygenOsSnapshotResolvableSettingsIntentsAndFileProviderEmailPrepWorkOnDevice(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext

        val snapshot = OxygenOsGuideHelper.inspect(context)
        assertTrue(snapshot.osVersionSummary.contains("Android"))
        assertTrue(snapshot.osVersionSummary.contains(Build.MODEL))

        assertTrue(
            "Battery optimization intent should resolve",
            OxygenOsGuideHelper.isIntentResolvable(context, OxygenOsGuideHelper.buildBatteryOptimizationIntent(context))
        )
        assertTrue(
            "Write settings intent should resolve",
            OxygenOsGuideHelper.isIntentResolvable(context, OxygenOsGuideHelper.buildWriteSettingsIntent(context))
        )
        assertTrue(
            "Notification listener settings intent should resolve",
            OxygenOsGuideHelper.isIntentResolvable(context, OxygenOsGuideHelper.buildNotificationListenerSettingsIntent())
        )
        assertTrue(
            "Accessibility settings intent should resolve",
            OxygenOsGuideHelper.isIntentResolvable(context, OxygenOsGuideHelper.buildAccessibilitySettingsIntent())
        )
        assertTrue(
            "Assistant role intent should resolve",
            OxygenOsGuideHelper.isIntentResolvable(context, OxygenOsGuideHelper.buildAssistantRoleIntent(context))
        )

        val tmpPdf = File(context.filesDir, "phase4_test_report.pdf").apply {
            writeText("%PDF-1.4\n%Phase4Test\n")
        }
        try {
            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                tmpPdf
            )
            assertEquals("content", contentUri.scheme)
            val bytes = context.contentResolver.openInputStream(contentUri)?.use { it.readBytes() }
            assertNotNull(bytes)
            assertTrue((bytes?.size ?: 0) > 5)

            val emailTool = EmailTool(context, ContactsLookupHelper(context))
            // Reject raw file:// URI attachment
            val badAttach = emailTool.prepare(
                buildJsonObject {
                    put("to_email", "manager@example.com")
                    put("subject", "Report")
                    put("body", "Attached")
                    put("attachment_uri", "file://${tmpPdf.absolutePath}")
                }
            )
            assertFalse(badAttach.readyToConfirmOrExecute)

            // Accept FileProvider content:// attachment with mandatory confirmation
            val goodAttach = emailTool.prepare(
                buildJsonObject {
                    put("action", "send")
                    put("to_email", "manager@example.com")
                    put("subject", "Project Report")
                    put("body", "Please find attached.")
                    put("attachment_uri", contentUri.toString())
                }
            )
            assertTrue(goodAttach.readyToConfirmOrExecute)
            assertTrue(goodAttach.forceConfirmation)
            assertTrue(goodAttach.readBackPrompt?.contains("attachment") == true)
        } finally {
            tmpPdf.delete()
        }
    }

    @Test
    fun systemDiagnosticsConnectivityDisplayFileManagerAndCalendarExecuteOnDevice(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val json = Json { ignoreUnknownKeys = true }

        val diagRes = SystemDiagnosticsTool(context).execute(buildJsonObject {})
        assertTrue(diagRes.success)
        val diagJson = json.parseToJsonElement(diagRes.outputJson).jsonObject
        assertTrue((diagJson["totalRamGb"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0) > 0.0)
        assertTrue((diagJson["totalStorageGb"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0) > 0.0)
        assertEquals(Build.MODEL, diagJson["model"]?.jsonPrimitive?.content)

        val connRes = ConnectivityTool(context).execute(buildJsonObject { put("action", "status") })
        assertTrue(connRes.success)
        val connJson = json.parseToJsonElement(connRes.outputJson).jsonObject
        assertTrue(connJson["success"]?.jsonPrimitive?.booleanOrNull == true)
        assertNotNull(connJson["transport"]?.jsonPrimitive?.content)

        val displayRes = DisplayControlTool(context).execute(buildJsonObject { put("action", "status") })
        assertTrue(displayRes.success)
        val displayJson = json.parseToJsonElement(displayRes.outputJson).jsonObject
        assertTrue((displayJson["brightnessPercent"]?.jsonPrimitive?.intOrNull ?: -1) >= 0)

        val calTool = CalendarTool(context)
        val conflictRes = calTool.execute(buildJsonObject { put("action", "check_conflicts") })
        // Either succeeds (when READ_CALENDAR granted) or cleanly reports permission missing without crashing
        assertTrue(conflictRes.spokenSummary.isNotBlank())

        val filesTool = FileManagerTool(context)
        val pdfRes = filesTool.execute(
            buildJsonObject {
                put("action", "recent_pdfs")
                put("date_filter", "last_7_days")
            }
        )
        assertTrue(pdfRes.success)

        val safRes = filesTool.execute(buildJsonObject { put("action", "list_saf_folders") })
        assertTrue(safRes.success)

        val delPrep = filesTool.prepare(
            buildJsonObject {
                put("action", "delete")
                put("uri", "content://media/external/downloads/999999999")
                put("query", "dummy.pdf")
            }
        )
        assertTrue(delPrep.readyToConfirmOrExecute)
        assertTrue(delPrep.forceConfirmation)
    }

    @Test
    fun notificationGroupingDismissalAndToctouVerifiedReplyWorkOnDevice(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val audit = RecordingAuditLogger()
        val store = NotificationStore(audit)
        store.setListenerConnected(true)

        val dismissedKeys = mutableListOf<String>()
        store.attachHostBridge(object : NotificationHostBridge {
            override fun dismissNotification(key: String): Boolean {
                dismissedKeys += key
                return true
            }
            override fun dismissAllDismissible(): Int = 0
        })

        val actionName = "com.friday.assistant.TEST_P4_REMOTE_INPUT"
        val resultKey = "p4_reply"
        val receivedReply = CompletableDeferred<String>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val reply = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(resultKey)?.toString()
                if (reply != null && !receivedReply.isCompleted) {
                    receivedReply.complete(reply)
                }
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(actionName), ContextCompat.RECEIVER_NOT_EXPORTED)

        try {
            val remoteInput = RemoteInput.Builder(resultKey).setLabel("Reply").build()
            val pi = PendingIntent.getBroadcast(
                context,
                9402,
                Intent(actionName).setPackage(context.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )

            val initialPostTime = 1_700_000_010_000L
            val waKey = "0|com.whatsapp|9402"
            store.onNotificationPosted(
                NotificationExtractor.buildCaptured(
                    key = waKey,
                    packageName = "com.whatsapp",
                    appLabel = "WhatsApp",
                    postTimeMs = initialPostTime,
                    rawTitle = "Alice",
                    rawText = "Send the doc when ready",
                    hasDirectReply = true,
                    replyActionLabel = "Reply",
                    priority = NotificationPriority.HIGH,
                    groupKey = "wa|alice"
                ),
                NotificationReplyTarget(
                    key = waKey,
                    postTimeMs = initialPostTime,
                    packageName = "com.whatsapp",
                    recipientLabel = "Alice",
                    actionTitle = "Reply",
                    remoteInputResultKey = resultKey,
                    remoteInput = remoteInput,
                    pendingIntent = pi
                )
            )
            store.onNotificationPosted(
                NotificationExtractor.buildCaptured(
                    key = "0|com.android.systemui|1",
                    packageName = "com.android.systemui",
                    appLabel = "System UI",
                    postTimeMs = initialPostTime + 100,
                    rawTitle = "Charging",
                    rawText = "Fast charging",
                    priority = NotificationPriority.LOW,
                    isOngoing = true
                )
            )

            // 1. Grouped read
            val readTool = ReadNotificationsTool(store)
            val grouped = readTool.execute(buildJsonObject { put("mode", "grouped") })
            assertTrue(grouped.success)
            assertTrue(grouped.outputJson.contains("groupCount"))

            // 2. Reply prepare binds expected_post_time_ms; TOCTOU drift aborts cleanly
            val replyTool = ReplyNotificationTool(context, store)
            val prep = replyTool.prepare(
                buildJsonObject {
                    put("query", "Alice")
                    put("message", "Sent just now")
                }
            )
            assertTrue(prep.readyToConfirmOrExecute)
            assertEquals(initialPostTime, prep.resolvedArgs["expected_post_time_ms"]?.jsonPrimitive?.content?.toLong())

            // Simulate notification mutating under the same key before execute()
            store.onNotificationPosted(
                NotificationExtractor.buildCaptured(
                    key = waKey,
                    packageName = "com.whatsapp",
                    appLabel = "WhatsApp",
                    postTimeMs = initialPostTime + 5_000L,
                    rawTitle = "Alice",
                    rawText = "Actually wait",
                    hasDirectReply = true,
                    replyActionLabel = "Reply",
                    priority = NotificationPriority.HIGH
                ),
                NotificationReplyTarget(
                    key = waKey,
                    postTimeMs = initialPostTime + 5_000L,
                    packageName = "com.whatsapp",
                    recipientLabel = "Alice",
                    actionTitle = "Reply",
                    remoteInputResultKey = resultKey,
                    remoteInput = remoteInput,
                    pendingIntent = pi
                )
            )
            val driftedAttempt = replyTool.execute(prep.resolvedArgs)
            assertFalse("Stale expected_post_time_ms must abort send", driftedAttempt.success)
            assertFalse(receivedReply.isCompleted)

            // Re-prepare on current postTimeMs succeeds and ResultVerifier confirms SUBMITTED via receipt
            val preObs = PrePostObservation(timestampMs = System.currentTimeMillis())
            val freshPrep = replyTool.prepare(
                buildJsonObject {
                    put("query", "Alice")
                    put("message", "Sent just now")
                }
            )
            assertTrue(freshPrep.readyToConfirmOrExecute)
            val replyExec = replyTool.execute(freshPrep.resolvedArgs)
            assertTrue(replyExec.success)
            assertEquals("Sent just now", withTimeoutOrNull(3_000L) { receivedReply.await() })

            val verifier = ResultVerifier(store)
            val evidence = verifier.verifyStep(
                step = TaskStep(
                    id = "r1",
                    capability = "reply_notification",
                    arguments = freshPrep.resolvedArgs,
                    risk = RiskLevel.HIGH,
                    actionCategory = ActionCategory.SEND_MESSAGE
                ),
                tool = replyTool,
                preObservation = preObs,
                executionResult = replyExec,
                postObservation = PrePostObservation(timestampMs = System.currentTimeMillis())
            )
            assertTrue(evidence.verified)
            assertEquals(OutcomeStage.SUBMITTED, evidence.stage)

            // 3. DismissNotificationTool requires forceConfirmation for 'all' and leaves ongoing untouched
            val dismissTool = DismissNotificationTool(store)
            val batchPrep = dismissTool.prepare(buildJsonObject { put("query", "all") })
            assertTrue(batchPrep.readyToConfirmOrExecute)
            assertTrue(batchPrep.forceConfirmation)
            val batchExec = dismissTool.execute(batchPrep.resolvedArgs)
            assertTrue(batchExec.success)
            assertTrue(dismissedKeys.contains(waKey))
            assertNotNull(store.getNotificationByKey("0|com.android.systemui|1"))
        } finally {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    @Test
    fun semanticScreenAutomationBlocksPermissionControllerAndSensitiveDialogsOnDevice(): Unit = runBlocking {
        assertTrue(ScreenControlPolicy.isHardBlocked("com.google.android.permissioncontroller"))
        assertTrue(ScreenControlPolicy.isHardBlocked("com.android.permissioncontroller"))

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val testDir = File(context.noBackupFilesDir, "p4_screen_${System.nanoTime()}").apply { mkdirs() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dataStore = PreferenceDataStoreFactory.create(scope = scope) {
                File(testDir, "settings.preferences_pb")
            }
            val audit = RecordingAuditLogger()
            val settingsRepo = SettingsRepository(dataStore, audit)
            assertTrue(settingsRepo.addAllowedApp("com.whatsapp").isSuccess)
            val engine = ScreenAutomationEngine(settingsRepo, audit)

            val activePkg = "com.whatsapp"
            var nodes = listOf(
                UiNodeSummary(
                    viewId = "com.whatsapp:id/send",
                    text = null,
                    contentDescription = "Send",
                    className = "android.widget.ImageButton",
                    clickable = true,
                    editable = false,
                    role = "Button",
                    bounds = UiBounds(900, 1800, 1020, 1920)
                )
            )
            engine.attachBridge(object : ScreenAutomationBridge {
                override fun currentForegroundPackage(): String = activePkg
                override fun currentWindowId(): Int = 7
                override fun currentWindowTitle(): String = "Chat"
                override fun readNodes(maxNodes: Int): Pair<String?, List<UiNodeSummary>> = activePkg to nodes
                override fun performClick(targetTextOrId: String): Boolean = true
                override fun performInputText(targetTextOrId: String?, text: String): Boolean = true
                override fun performScroll(forward: Boolean): Boolean = true
                override fun performGlobalBack(): Boolean = true
                override fun performGlobalHome(): Boolean = true
            })

            val screenTool = ScreenControlTool(engine)
            // 1. Expected package mismatch halts cleanly
            val mismatch = screenTool.execute(
                buildJsonObject {
                    put("action", "read_screen")
                    put("expected_package", "com.google.android.apps.messaging")
                }
            )
            assertFalse(mismatch.success)
            assertTrue(mismatch.outputJson.contains("unexpected_screen"))

            // 2. Semantic bounds + role readback works cleanly
            val read = screenTool.execute(buildJsonObject { put("action", "read_screen") })
            assertTrue(read.success)
            assertTrue(read.outputJson.contains("screenFingerprint"))
            assertTrue(read.outputJson.contains("bounds=[900,1800,1020,1920]"))

            // 3. OTP / password prompt halts automation
            nodes = listOf(
                UiNodeSummary("com.whatsapp:id/otp", null, "Enter OTP", "android.widget.EditText", true, true, password = true)
            )
            val halted = screenTool.execute(buildJsonObject { put("action", "read_screen") })
            assertFalse(halted.success)
            assertTrue(halted.outputJson.contains("sensitive_screen_detected"))
        } finally {
            scope.cancel()
            testDir.deleteRecursively()
        }
    }
}
