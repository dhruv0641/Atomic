package com.friday.assistant.tools

import com.friday.assistant.core.orchestration.FailureCategory
import com.friday.assistant.core.orchestration.OutcomeStage
import com.friday.assistant.core.orchestration.TaskStep
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.router.ImmediateControlAction
import com.friday.assistant.tools.router.IntentLayer
import com.friday.assistant.tools.router.IntentRouteDecision
import com.friday.assistant.tools.router.IntentRouter
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase3ToolsOrchestrationTest {

    private fun stubTool(
        name: String,
        category: ActionCategory = ActionCategory.DEVICE_CONTROL,
        risk: RiskLevel = RiskLevel.LOW,
        requiredKeys: List<String> = emptyList(),
        intProp: String? = null
    ): FridayTool = object : FridayTool {
        override val name: String = name
        override val description: String = "Stub $name"
        override val jsonSchema: JsonObject = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                requiredKeys.forEach { k -> put(k, buildJsonObject { put("type", "string") }) }
                if (intProp != null) put(intProp, buildJsonObject { put("type", "integer") })
            })
            put("required", buildJsonArray { requiredKeys.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
        }
        override val riskLevel: RiskLevel = risk
        override val actionCategory: ActionCategory = category
        override val requiredPermissions: List<String> = emptyList()
        override val timeoutMs: Long = 5_000L

        override suspend fun prepare(args: JsonObject): ToolPreparationResult =
            ToolPreparationResult(true, args)

        override suspend fun execute(args: JsonObject): ToolExecutionResult =
            ToolExecutionResult(true, """{"success":true}""", "Executed $name")

        override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
            ToolVerificationResult(true, "Verified $name")
    }

    @Test
    fun `CapabilityRegistry validates required and typed arguments`() {
        val registry = ToolRegistry(
            setOf(
                stubTool("set_torch", requiredKeys = listOf("action")),
                stubTool("control_volume", requiredKeys = listOf("action"), intProp = "percent")
            )
        )
        val capRegistry = CapabilityRegistry(registry)

        assertNotNull(capRegistry.findCapability("set_torch"))
        assertTrue(capRegistry.validateArguments("set_torch", buildJsonObject { put("action", "on") }).valid)
        assertFalse(capRegistry.validateArguments("set_torch", buildJsonObject {}).valid)
        assertFalse(
            capRegistry.validateArguments(
                "control_volume",
                buildJsonObject {
                    put("action", "set")
                    put("percent", "not_an_int")
                }
            ).valid
        )
        assertTrue(
            capRegistry.validateArguments(
                "control_volume",
                buildJsonObject {
                    put("action", "set")
                    put("percent", 50)
                }
            ).valid
        )
    }

    @Test
    fun `IntentRouter classifies Layer 1 through Layer 4 accurately`() {
        val registry = ToolRegistry(
            setOf(
                stubTool("set_torch", requiredKeys = listOf("action")),
                stubTool("control_volume", requiredKeys = listOf("action"), intProp = "percent"),
                stubTool("send_sms", category = ActionCategory.SEND_MESSAGE, risk = RiskLevel.HIGH, requiredKeys = listOf("message")),
                stubTool("recall_memory", category = ActionCategory.READ_INFO, risk = RiskLevel.READ),
                stubTool("remember_fact", requiredKeys = listOf("content")),
                stubTool("plugin_device_status", category = ActionCategory.PLUGIN_TOOL, risk = RiskLevel.READ)
            )
        )
        val router = IntentRouter(CapabilityRegistry(registry))

        val l1Emergency = router.route("Hey Friday, emergency stop!")
        assertTrue(l1Emergency is IntentRouteDecision.ImmediateControl)
        assertEquals(ImmediateControlAction.EMERGENCY_STOP, (l1Emergency as IntentRouteDecision.ImmediateControl).action)

        val l1Stop = router.route("stop friday")
        assertTrue(l1Stop is IntentRouteDecision.ImmediateControl)
        assertEquals(ImmediateControlAction.STOP_ALL, (l1Stop as IntentRouteDecision.ImmediateControl).action)

        // Chained Layer 2 deterministic commands
        val l2Chain = router.route("turn on flashlight and set media volume to 40%")
        assertTrue(l2Chain is IntentRouteDecision.LocalActionPlan)
        val chainPlan = l2Chain as IntentRouteDecision.LocalActionPlan
        assertEquals(IntentLayer.LAYER_2_LOCAL_DETERMINISTIC, chainPlan.layer)
        assertEquals(2, chainPlan.steps.size)
        assertEquals("set_torch", chainPlan.steps[0].capabilityId)
        assertEquals("control_volume", chainPlan.steps[1].capabilityId)

        // SMS containing "and" inside message body stays a single SMS step
        val smsDecision = router.route("send sms to Alice saying bring tea and coffee")
        assertTrue(smsDecision is IntentRouteDecision.LocalActionPlan)
        assertEquals(1, (smsDecision as IntentRouteDecision.LocalActionPlan).steps.size)
        assertEquals("send_sms", smsDecision.steps.first().capabilityId)

        // Layer 3 semantic polite phrasing & memory lookup
        val l3Polite = router.route("Could you please turn on the flashlight for me?")
        assertTrue(l3Polite is IntentRouteDecision.LocalActionPlan)
        assertEquals(IntentLayer.LAYER_3_LOCAL_SEMANTIC, (l3Polite as IntentRouteDecision.LocalActionPlan).layer)

        val l3Memory = router.route("what did I tell you about my coffee?")
        assertTrue(l3Memory is IntentRouteDecision.LocalActionPlan)
        assertEquals("recall_memory", (l3Memory as IntentRouteDecision.LocalActionPlan).steps.first().capabilityId)

        val l3Battery = router.route("how much battery do I have left")
        assertTrue(l3Battery is IntentRouteDecision.LocalActionPlan)
        assertEquals("plugin_device_status", (l3Battery as IntentRouteDecision.LocalActionPlan).steps.first().capabilityId)

        // Layer 4 complex reasoning
        val l4 = router.route("Summarize this PDF screenshot and compare options")
        assertTrue(l4 is IntentRouteDecision.ComplexReasoning)
        val complex = l4 as IntentRouteDecision.ComplexReasoning
        assertTrue(complex.requiresMultimodal)
        assertTrue(complex.requiresMultiStepPlanning)
    }

    @Test
    fun `ResultVerifier never over-claims DELIVERED for handoffs and classifies failure taxonomy`() = runTest {
        val verifier = ResultVerifier()
        val smsTool = stubTool("send_sms", category = ActionCategory.SEND_MESSAGE, risk = RiskLevel.HIGH)
        val smsStep = TaskStep(
            id = "s1",
            capability = "send_sms",
            arguments = buildJsonObject { put("message", "hi") },
            actionCategory = ActionCategory.SEND_MESSAGE,
            risk = RiskLevel.HIGH
        )
        val evidence = verifier.verifyStep(
            step = smsStep,
            tool = smsTool,
            preObservation = PrePostObservation(),
            executionResult = ToolExecutionResult(true, """{"success":true,"dispatchedToCarrier":true}""", "Dispatched"),
            postObservation = PrePostObservation()
        )
        assertEquals(OutcomeStage.SUBMITTED, evidence.stage)
        assertNotNull(evidence.detail)
        assertTrue(evidence.verified)

        val handoffTool = stubTool("social_message", category = ActionCategory.SEND_MESSAGE, risk = RiskLevel.HIGH)
        val handoffEvidence = verifier.verifyStep(
            step = smsStep.copy(capability = "social_message"),
            tool = handoffTool,
            preObservation = PrePostObservation(),
            executionResult = ToolExecutionResult(true, """{"success":true}""", "Opened WhatsApp"),
            postObservation = PrePostObservation()
        )
        assertEquals(OutcomeStage.HANDOFF, handoffEvidence.stage)

        assertEquals(FailureCategory.PERMISSION_DENIED, verifier.inferFailureCategory("SecurityException: missing permission"))
        assertEquals(FailureCategory.RATE_LIMIT, verifier.inferFailureCategory("HTTP 429 rate limit exceeded"))
        assertEquals(FailureCategory.MISSING_APPLICATION, verifier.inferFailureCategory("WhatsApp not installed"))
        assertEquals(FailureCategory.NETWORK_UNAVAILABLE, verifier.inferFailureCategory("Device is offline"))
    }
}
