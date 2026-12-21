package com.friday.assistant.automation

import android.app.Notification
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.safety.ScreenControlPolicy
import com.friday.assistant.core.safety.UntrustedSource
import com.friday.assistant.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class NotificationAndScreenEnhancedTest {

    private class FakeAuditLogger : AuditLogger {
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
    fun `notification priority grouping and host bridge dismissal behave safely`() = runBlocking {
        val audit = FakeAuditLogger()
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

        // Ongoing system notification
        store.onNotificationPosted(
            NotificationExtractor.buildCaptured(
                key = "k_ongoing",
                packageName = "com.android.systemui",
                appLabel = "System",
                postTimeMs = 5_000L,
                rawTitle = "USB debugging",
                rawText = "Connected",
                priority = NotificationPriority.LOW,
                isOngoing = true
            )
        )
        // Promo notification (newer timestamp, lower priority)
        store.onNotificationPosted(
            NotificationExtractor.buildCaptured(
                key = "k_promo",
                packageName = "com.shop.app",
                appLabel = "Shop",
                postTimeMs = 9_000L,
                rawTitle = "Big Sale",
                rawText = "50% off",
                category = Notification.CATEGORY_PROMO,
                priority = NotificationPriority.LOW
            )
        )
        // Two grouped WhatsApp messages from Alice (HIGH)
        store.onNotificationPosted(
            NotificationExtractor.buildCaptured(
                key = "k_wa_1",
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                postTimeMs = 2_000L,
                rawTitle = "Alice",
                rawText = "Hey",
                hasDirectReply = true,
                priority = NotificationPriority.HIGH,
                groupKey = "wa|alice"
            )
        )
        store.onNotificationPosted(
            NotificationExtractor.buildCaptured(
                key = "k_wa_2",
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                postTimeMs = 3_000L,
                rawTitle = "Alice",
                rawText = "Are we meeting at 5?",
                hasDirectReply = true,
                priority = NotificationPriority.HIGH,
                groupKey = "wa|alice"
            )
        )
        // Critical incoming call alert
        store.onNotificationPosted(
            NotificationExtractor.buildCaptured(
                key = "k_call",
                packageName = "com.google.android.dialer",
                appLabel = "Phone",
                postTimeMs = 1_000L,
                rawTitle = "Missed call from Mom",
                rawText = "1 missed call",
                category = Notification.CATEGORY_CALL,
                priority = NotificationPriority.CRITICAL
            )
        )

        // Prioritized sorting ranks CRITICAL > HIGH > LOW regardless of postTimeMs
        val prioritized = store.getPrioritized(limit = 10)
        assertEquals("k_call", prioritized.first().key)
        assertEquals("k_wa_2", prioritized[1].key)

        val highOnly = store.getPrioritized(limit = 10, minPriority = NotificationPriority.HIGH)
        assertEquals(3, highOnly.size)
        assertFalse(highOnly.any { it.key == "k_promo" })

        // Grouped summaries collapse k_wa_1 + k_wa_2 into count=2
        val groups = store.getGroupedSummaries(limit = 10)
        val waGroup = groups.first { it.groupId == "wa|alice" }
        assertEquals(2, waGroup.count)
        assertEquals("Are we meeting at 5?", waGroup.latestText)
        val untrustedGrouped = store.buildUntrustedGroupedSummaryData(groups)
        assertEquals(UntrustedSource.NOTIFICATION, untrustedGrouped.source)
        assertTrue(untrustedGrouped.asQuotedModelContext().contains("(2 items)"))

        // Ongoing notifications cannot be dismissed
        val ongoingDismiss = store.dismissNotification("k_ongoing")
        assertTrue(ongoingDismiss.isFailure)

        // Dismiss matching WhatsApp clears k_wa_1 and k_wa_2 and preserves ongoing
        val batchRes = store.dismissMatching("whatsapp")
        assertEquals(2, batchRes.getOrNull())
        assertTrue(dismissedKeys.containsAll(listOf("k_wa_1", "k_wa_2")))
        assertNotNull(store.getNotificationByKey("k_ongoing"))
    }

    @Test
    fun `sensitive dialog detector permissioncontroller hard block unchanged cap and transition waits work`() = runBlocking {
        assertTrue(ScreenControlPolicy.isHardBlocked("com.google.android.permissioncontroller"))
        assertTrue(ScreenControlPolicy.isHardBlocked("com.android.permissioncontroller"))
        assertTrue(ScreenControlPolicy.isHardBlocked("com.android.managedprovisioning"))

        val tmpDir = createTempDirectory("friday_p4_a11y_test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dataStore = PreferenceDataStoreFactory.create(scope = scope) {
                File(tmpDir, "settings.preferences_pb")
            }
            val audit = FakeAuditLogger()
            val settingsRepo = SettingsRepository(dataStore, audit)
            assertTrue(settingsRepo.addAllowedApp("com.whatsapp").isSuccess)
            val engine = ScreenAutomationEngine(settingsRepo, audit)

            val activePkg = "com.whatsapp"
            var windowId = 42
            var currentNodes = listOf(
                UiNodeSummary("com.whatsapp:id/entry", "Hello", null, "android.widget.EditText", clickable = true, editable = true, role = "EditText"),
                UiNodeSummary("com.whatsapp:id/send", null, "भेजें", "android.widget.ImageButton", clickable = true, editable = false, role = "Button")
            )
            val clickedQueries = mutableListOf<String>()

            engine.attachBridge(object : ScreenAutomationBridge {
                override fun currentForegroundPackage(): String = activePkg
                override fun currentWindowId(): Int = windowId
                override fun currentWindowTitle(): String = "WhatsApp Chat"
                override fun readNodes(maxNodes: Int): Pair<String?, List<UiNodeSummary>> = activePkg to currentNodes
                override fun performClick(targetTextOrId: String): Boolean {
                    clickedQueries += targetTextOrId
                    return true
                }
                override fun performInputText(targetTextOrId: String?, text: String): Boolean = true
                override fun performScroll(forward: Boolean): Boolean = true
                override fun performGlobalBack(): Boolean = true
                override fun performGlobalHome(): Boolean = true
            })

            // 1. AppCompatibilityMatrix localized selector aliases work (Hindi alias matched via "send")
            val sendRes = engine.executeStep(
                action = ScreenActionType.CLICK_NODE,
                target = "send",
                expectedPackage = "com.whatsapp"
            )
            assertTrue(sendRes.success)
            assertNotNull(sendRes.screenFingerprint)
            assertTrue(clickedQueries.contains("send"))

            // 2. Unexpected package change halts immediately
            val wrongPkg = engine.executeStep(
                action = ScreenActionType.READ_SCREEN,
                expectedPackage = "com.google.android.apps.messaging"
            )
            assertFalse(wrongPkg.success)
            assertEquals("unexpected_screen", wrongPkg.errorReason)

            // 3. Sensitive dialog detector halts on password node or OTP prompt
            currentNodes = listOf(
                UiNodeSummary("com.whatsapp:id/pin", null, "Enter OTP", "android.widget.EditText", clickable = true, editable = true, password = true)
            )
            val sensitiveStep = engine.executeStep(ScreenActionType.READ_SCREEN)
            assertFalse(sensitiveStep.success)
            assertEquals("sensitive_screen_detected", sensitiveStep.errorReason)

            // 4. Ambiguous clickable targets without exact match halt cleanly
            currentNodes = listOf(
                UiNodeSummary("com.whatsapp:id/btn_1", "Share location", null, "android.widget.Button", clickable = true, editable = false),
                UiNodeSummary("com.whatsapp:id/btn_2", "Share contact", null, "android.widget.Button", clickable = true, editable = false)
            )
            engine.resetLimits(AutomationLimits(maxSteps = 15, maxFailures = 2, maxUnchangedObservations = 2))
            val ambiguous = engine.executeStep(
                action = ScreenActionType.CLICK_NODE,
                selector = SemanticSelector(query = "Share", clickableOnly = true)
            )
            assertFalse(ambiguous.success)
            assertEquals("ambiguous_target", ambiguous.errorReason)

            // 5. Duplicate action prevention + maxUnchangedObservations = 2 cap
            currentNodes = listOf(
                UiNodeSummary("com.whatsapp:id/ok", "Refresh", null, "android.widget.Button", clickable = true, editable = false)
            )
            engine.resetLimits(AutomationLimits(maxSteps = 15, maxFailures = 2, maxUnchangedObservations = 2))
            val firstClick = engine.executeStep(ScreenActionType.CLICK_NODE, target = "Refresh")
            assertTrue(firstClick.success)
            val dupStopped = engine.executeStep(ScreenActionType.CLICK_NODE, target = "Refresh")
            assertFalse(dupStopped.success)
            assertEquals("limit_exceeded", dupStopped.errorReason)

            engine.resetLimits(AutomationLimits(maxSteps = 15, maxFailures = 2, maxUnchangedObservations = 2))
            assertTrue(engine.executeStep(ScreenActionType.CLICK_NODE, target = "Refresh").success)
            assertTrue(engine.executeStep(ScreenActionType.SCROLL_FORWARD).success)
            val unchangedCap = engine.executeStep(ScreenActionType.SCROLL_BACKWARD)
            assertFalse(unchangedCap.success)
            assertEquals("limit_exceeded", unchangedCap.errorReason)

            // 6. Event-driven awaitWindowTransition detects updated window/nodes without fixed sleeps
            val initialFp = firstClick.screenFingerprint
            val transitionJob = async {
                engine.awaitWindowTransition(expectedPackage = "com.whatsapp", previousFingerprint = initialFp, timeoutMs = 1_200L)
            }
            delay(40L)
            windowId = 99
            currentNodes = listOf(
                UiNodeSummary("com.whatsapp:id/done", "Sent", null, "android.widget.TextView", clickable = false, editable = false)
            )
            engine.onWindowTransition(ScreenTransitionEvent(packageName = "com.whatsapp", windowId = 99, eventType = 32))
            val postSnapshot = transitionJob.await()
            assertNotNull(postSnapshot)
            assertNotEquals(initialFp, postSnapshot!!.fingerprint)
        } finally {
            scope.cancel()
            tmpDir.deleteRecursively()
        }
    }
}
