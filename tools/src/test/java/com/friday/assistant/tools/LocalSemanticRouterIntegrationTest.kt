package com.friday.assistant.tools

import com.friday.assistant.tools.router.IntentLayer
import com.friday.assistant.tools.router.IntentRouteDecision
import com.friday.assistant.tools.router.IntentRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalSemanticRouterIntegrationTest {

    private val router = IntentRouter()

    @Test
    fun `routes multilingual device status cues through layer 3 locally`() {
        val gujarati = router.route("battery ketli che?")
        assertTrue(gujarati is IntentRouteDecision.LocalActionPlan)
        assertEquals(IntentLayer.LAYER_3_LOCAL_SEMANTIC, gujarati.layer)
        assertEquals("plugin_device_status", (gujarati as IntentRouteDecision.LocalActionPlan).steps.single().capabilityId)

        val hinglish = router.route("battery kitni hai")
        assertTrue(hinglish is IntentRouteDecision.LocalActionPlan)
        assertEquals(IntentLayer.LAYER_3_LOCAL_SEMANTIC, hinglish.layer)
        assertEquals("plugin_device_status", (hinglish as IntentRouteDecision.LocalActionPlan).steps.single().capabilityId)
    }

    @Test
    fun `routes multilingual memory recall cues through layer 3 locally`() {
        val decision = router.route("yaad hai mera project?")
        assertTrue(decision is IntentRouteDecision.LocalActionPlan)
        assertEquals(IntentLayer.LAYER_3_LOCAL_SEMANTIC, decision.layer)
        assertEquals("recall_memory", (decision as IntentRouteDecision.LocalActionPlan).steps.single().capabilityId)
    }
}
