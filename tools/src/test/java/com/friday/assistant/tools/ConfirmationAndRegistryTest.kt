package com.friday.assistant.tools

import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.ConfirmationDecision
import com.friday.assistant.core.safety.ConfirmationPolicy
import com.friday.assistant.core.safety.ConfirmationRequest
import com.friday.assistant.core.safety.ConfirmationSource
import com.friday.assistant.core.safety.RiskLevel
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfirmationAndRegistryTest {

    @Test
    fun `high risk actions always require confirmation regardless of settings toggles`() {
        assertTrue(
            ConfirmationPolicy.requiresConfirmation(
                category = ActionCategory.CALL,
                riskLevel = RiskLevel.HIGH,
                confirmCalls = false
            )
        )
        assertTrue(
            ConfirmationPolicy.requiresConfirmation(
                category = ActionCategory.SEND_MESSAGE,
                riskLevel = RiskLevel.HIGH,
                confirmMessages = false
            )
        )
        assertTrue(
            ConfirmationPolicy.requiresConfirmation(
                category = ActionCategory.POST_SOCIAL,
                riskLevel = RiskLevel.HIGH,
                confirmPosts = false
            )
        )
        assertTrue(
            ConfirmationPolicy.requiresConfirmation(
                category = ActionCategory.DELETE,
                riskLevel = RiskLevel.HIGH,
                confirmDeletes = false
            )
        )
        assertFalse(
            ConfirmationPolicy.requiresConfirmation(
                category = ActionCategory.DEVICE_CONTROL,
                riskLevel = RiskLevel.LOW
            )
        )
    }

    @Test
    fun `confirmation rejects non-affirmative phrases and untrusted sources`() {
        val req = ConfirmationRequest(
            actionCategory = ActionCategory.SEND_MESSAGE,
            riskLevel = RiskLevel.HIGH,
            summary = "Send SMS to Mom",
            readBackCompleted = true,
            isAssistantSpeaking = false
        )
        assertTrue(
            ConfirmationPolicy.evaluateConfirmation(
                req,
                ConfirmationSource.USER_VOICE_AFTER_READBACK,
                "maybe later"
            ) is ConfirmationDecision.Rejected
        )
        assertTrue(
            ConfirmationPolicy.evaluateConfirmation(
                req,
                ConfirmationSource.USER_VOICE_AFTER_READBACK,
                "yes confirm"
            ) is ConfirmationDecision.Approved
        )
    }

    @Test
    fun `tool registry supports lookup and dynamic registration`() {
        val dummy = object : FridayTool {
            override val name: String = "dummy_tool"
            override val description: String = "Dummy"
            override val jsonSchema: JsonObject = objectSchema(mapOf("x" to stringProp("arg")))
            override val riskLevel: RiskLevel = RiskLevel.LOW
            override val actionCategory: ActionCategory = ActionCategory.DEVICE_CONTROL
            override val requiredPermissions: List<String> = emptyList()
            override val timeoutMs: Long = 1000L
            override suspend fun execute(args: JsonObject) = ToolExecutionResult(true, "{}", "ok")
            override suspend fun verify(result: ToolExecutionResult) = ToolVerificationResult(true, "ok")
        }
        val registry = ToolRegistry(setOf(dummy))
        assertEquals(1, registry.allTools().size)
        assertNotNull(registry.findTool("dummy_tool"))
        registry.unregisterDynamicTool("dummy_tool")
        assertTrue(registry.allTools().isEmpty())
    }
}
