package com.friday.assistant.tools

import com.friday.assistant.automation.NotificationStore
import com.friday.assistant.core.orchestration.OutcomeStage
import com.friday.assistant.core.orchestration.TaskStep
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.core.FileManagerTool
import com.friday.assistant.tools.router.FastPathRouter
import com.friday.assistant.tools.router.IntentRouteDecision
import com.friday.assistant.tools.router.IntentRouter
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase4ToolsAndRouterTest {

    private fun stubTool(
        name: String,
        category: ActionCategory = ActionCategory.SEND_MESSAGE,
        risk: RiskLevel = RiskLevel.HIGH
    ): FridayTool = object : FridayTool {
        override val name: String = name
        override val description: String = "Stub $name"
        override val jsonSchema: JsonObject = buildJsonObject { put("type", "object") }
        override val riskLevel: RiskLevel = risk
        override val actionCategory: ActionCategory = category
        override val requiredPermissions: List<String> = emptyList()
        override val timeoutMs: Long = 5_000L
        override suspend fun execute(args: JsonObject): ToolExecutionResult =
            ToolExecutionResult(true, """{"success":true}""", "Executed $name")
        override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
            ToolVerificationResult(true, "Verified $name")
    }

    @Test
    fun `FileManagerTool date windows and size formatting behave accurately`() {
        // Fixed noon reference: 1_700_000_000_000 ms
        val nowMs = 1_700_000_000_000L
        val (todayStart, todayEnd) = FileManagerTool.resolveDateRange("today", nowMs)
        assertNotNull(todayStart)
        assertEquals(nowMs, todayEnd)
        assertTrue(todayStart!! <= nowMs)

        val (yestStart, yestEnd) = FileManagerTool.resolveDateRange("yesterday", nowMs)
        assertNotNull(yestStart)
        assertNotNull(yestEnd)
        assertEquals(todayStart - 86_400_000L, yestStart)
        assertEquals(todayStart - 1L, yestEnd)

        val (weekStart, weekEnd) = FileManagerTool.resolveDateRange("last_7_days", nowMs)
        assertEquals(nowMs - 7L * 86_400_000L, weekStart)
        assertEquals(nowMs, weekEnd)

        assertEquals("512 B", FileManagerTool.formatBytes(512L))
        assertEquals("2 KB", FileManagerTool.formatBytes(2048L))
        assertEquals("1.5 MB", FileManagerTool.formatBytes((1.5 * 1024 * 1024).toLong()))
    }

    @Test
    fun `Phase 4 FastPathRouter covers connectivity display diagnostics files contacts email calendar and notifications`() {
        val net = FastPathRouter.route("check wifi")
        assertNotNull(net)
        assertEquals("manage_connectivity", net!!.toolName)
        assertEquals("status", net.args["action"]?.jsonPrimitive?.content)

        val wifiSettings = FastPathRouter.route("open wifi settings")
        assertEquals("manage_connectivity", wifiSettings?.toolName)
        assertEquals("open_wifi_settings", wifiSettings?.args?.get("action")?.jsonPrimitive?.content)

        val display = FastPathRouter.route("set brightness to 75%")
        assertEquals("control_display", display?.toolName)
        assertEquals("set_brightness", display?.args?.get("action")?.jsonPrimitive?.content)
        assertEquals("75", display?.args?.get("brightness_percent")?.jsonPrimitive?.content)

        val diag = FastPathRouter.route("device diagnostics")
        assertEquals("device_diagnostics", diag?.toolName)

        val pdfYesterday = FastPathRouter.route("find the PDF I downloaded yesterday")
        assertNotNull(pdfYesterday)
        assertEquals("manage_files", pdfYesterday!!.toolName)
        assertEquals("recent_pdfs", pdfYesterday.args["action"]?.jsonPrimitive?.content)
        assertEquals("yesterday", pdfYesterday.args["date_filter"]?.jsonPrimitive?.content)

        val largeFiles = FastPathRouter.route("find my large files")
        assertEquals("manage_files", largeFiles?.toolName)
        assertEquals("large_files", largeFiles?.args?.get("action")?.jsonPrimitive?.content)

        val contact = FastPathRouter.route("find contact Alice")
        assertEquals("manage_contacts", contact?.toolName)
        assertEquals("Alice", contact?.args?.get("query")?.jsonPrimitive?.content)

        val email = FastPathRouter.route("draft email to alice@example.com saying Sprint demo at 4 PM")
        assertNotNull(email)
        assertEquals("manage_email", email!!.toolName)
        assertEquals(RiskLevel.HIGH, email.riskLevel)
        assertEquals("alice@example.com", email.args["to_email"]?.jsonPrimitive?.content)

        val calConflict = FastPathRouter.route("check calendar conflicts")
        assertEquals("manage_calendar", calConflict?.toolName)
        assertEquals("check_conflicts", calConflict?.args?.get("action")?.jsonPrimitive?.content)

        val groupedNotifs = FastPathRouter.route("summarize my notifications")
        assertEquals("read_notifications", groupedNotifs?.toolName)
        assertEquals("grouped", groupedNotifs?.args?.get("mode")?.jsonPrimitive?.content)

        val prioNotifs = FastPathRouter.route("read important notifications")
        assertEquals("read_notifications", prioNotifs?.toolName)
        assertEquals("true", prioNotifs?.args?.get("priority_only")?.jsonPrimitive?.content)

        val dismissWa = FastPathRouter.route("dismiss notifications from WhatsApp")
        assertEquals("dismiss_notification", dismissWa?.toolName)
        assertEquals("WhatsApp", dismissWa?.args?.get("query")?.jsonPrimitive?.content)

        val clearAll = FastPathRouter.route("clear all notifications")
        assertEquals("dismiss_notification", clearAll?.toolName)
        assertEquals("all", clearAll?.args?.get("query")?.jsonPrimitive?.content)

        // Complex multimodal prompt MUST still fall through to Layer 4
        assertNull(FastPathRouter.route("Summarize this PDF screenshot and compare options"))
        val router = IntentRouter(null)
        val complex = router.route("Summarize this PDF screenshot and compare options")
        assertTrue(complex is IntentRouteDecision.ComplexReasoning)
    }

    @Test
    fun `ResultVerifier distinguishes SMS carrier dispatch from draft handoff and verifies notification reply receipts`() = runTest {
        val store = NotificationStore()
        val verifier = ResultVerifier(store)

        val smsTool = stubTool("send_sms", category = ActionCategory.SEND_MESSAGE, risk = RiskLevel.HIGH)
        val smsStep = TaskStep(
            id = "s1",
            capability = "send_sms",
            arguments = buildJsonObject {},
            risk = RiskLevel.HIGH,
            actionCategory = ActionCategory.SEND_MESSAGE
        )

        val carrierEvidence = verifier.verifyStep(
            step = smsStep,
            tool = smsTool,
            preObservation = PrePostObservation(),
            executionResult = ToolExecutionResult(true, """{"success":true,"dispatchedToCarrier":true}""", "SMS sent"),
            postObservation = PrePostObservation()
        )
        assertEquals(OutcomeStage.SUBMITTED, carrierEvidence.stage)
        assertTrue(carrierEvidence.verified)

        val draftEvidence = verifier.verifyStep(
            step = smsStep,
            tool = smsTool,
            preObservation = PrePostObservation(),
            executionResult = ToolExecutionResult(true, """{"success":true,"dispatchedToCarrier":false,"openedDraft":true}""", "Draft opened"),
            postObservation = PrePostObservation()
        )
        assertEquals(OutcomeStage.HANDOFF, draftEvidence.stage)

        val emailTool = stubTool("manage_email", category = ActionCategory.SEND_MESSAGE, risk = RiskLevel.HIGH)
        val emailEvidence = verifier.verifyStep(
            step = smsStep.copy(capability = "manage_email"),
            tool = emailTool,
            preObservation = PrePostObservation(),
            executionResult = ToolExecutionResult(true, """{"success":true,"openedDraft":true,"acceptedByProvider":false}""", "Opened email"),
            postObservation = PrePostObservation()
        )
        assertEquals(OutcomeStage.HANDOFF, emailEvidence.stage)

        // When reply_notification reports a notificationKey without a matching receipt in NotificationStore, mark AMBIGUOUS
        val replyTool = stubTool("reply_notification", category = ActionCategory.SEND_MESSAGE, risk = RiskLevel.HIGH)
        val missingReceiptEvidence = verifier.verifyStep(
            step = smsStep.copy(capability = "reply_notification"),
            tool = replyTool,
            preObservation = PrePostObservation(),
            executionResult = ToolExecutionResult(
                true,
                """{"success":true,"notificationKey":"0|com.whatsapp|999","remoteInputSent":true}""",
                "Replied"
            ),
            postObservation = PrePostObservation()
        )
        assertFalse(missingReceiptEvidence.verified)
        assertEquals(OutcomeStage.AMBIGUOUS, missingReceiptEvidence.stage)
        assertTrue(missingReceiptEvidence.needsReconciliation)
    }
}
