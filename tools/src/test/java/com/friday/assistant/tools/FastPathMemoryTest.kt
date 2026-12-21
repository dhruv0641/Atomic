package com.friday.assistant.tools

import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.router.FastPathRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class FastPathMemoryTest {

    @Test
    fun `fast path routes remember recall and forget without colliding with reminders`() {
        val rem = FastPathRouter.route("Hey Friday, remember that my favorite coffee is oat flat white")
        assertNotNull(rem)
        assertEquals("remember_fact", rem!!.toolName)
        assertEquals(RiskLevel.LOW, rem.riskLevel)

        val correction = FastPathRouter.route("Update my preferred language to Gujarati")
        assertNotNull(correction)
        assertEquals("remember_fact", correction!!.toolName)
        assertEquals("\"preferred_language\"", correction.args["key"].toString())

        val recall = FastPathRouter.route("what do you remember about coffee")
        assertNotNull(recall)
        assertEquals("recall_memory", recall!!.toolName)
        assertEquals(RiskLevel.READ, recall.riskLevel)

        val forget = FastPathRouter.route("forget my coffee")
        assertNotNull(forget)
        assertEquals("forget_memory", forget!!.toolName)
        assertEquals(ActionCategory.DELETE, forget.actionCategory)
        assertEquals(RiskLevel.HIGH, forget.riskLevel)

        val reminder = FastPathRouter.route("remind me in 5 minutes to drink water")
        assertNotNull(reminder)
        assertEquals("create_reminder", reminder!!.toolName)
    }
}
