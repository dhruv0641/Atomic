package com.friday.assistant.tools

import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.router.FastPathRouter
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class FastPathPhase6Test {

    @Test
    fun `routes notification, screen control, and social draft commands without collisions`() {
        val readNotif = FastPathRouter.route("read my notifications")
        assertNotNull(readNotif)
        assertEquals("read_notifications", readNotif!!.toolName)
        assertEquals(RiskLevel.READ, readNotif.riskLevel)

        val replyNotif = FastPathRouter.route("reply to WhatsApp saying on my way")
        assertNotNull(replyNotif)
        assertEquals("reply_notification", replyNotif!!.toolName)
        assertEquals(RiskLevel.HIGH, replyNotif.riskLevel)
        assertEquals(ActionCategory.SEND_MESSAGE, replyNotif.actionCategory)
        assertEquals("WhatsApp", replyNotif.args["query"]?.jsonPrimitive?.content)
        assertEquals("on my way", replyNotif.args["message"]?.jsonPrimitive?.content)

        val readScreen = FastPathRouter.route("what is on my screen")
        assertNotNull(readScreen)
        assertEquals("screen_control", readScreen!!.toolName)
        assertEquals("read_screen", readScreen.args["action"]?.jsonPrimitive?.content)

        val wa = FastPathRouter.route("send whatsapp to +919876543210 saying running five minutes late")
        assertNotNull(wa)
        assertEquals("social_message", wa!!.toolName)
        assertEquals("whatsapp", wa.args["platform"]?.jsonPrimitive?.content)
        assertEquals("+919876543210", wa.args["phone_number"]?.jsonPrimitive?.content)
        assertEquals("running five minutes late", wa.args["message"]?.jsonPrimitive?.content)
        assertEquals(RiskLevel.HIGH, wa.riskLevel)

        val ig = FastPathRouter.route("draft instagram post saying Sunset from the hills")
        assertNotNull(ig)
        assertEquals("social_message", ig!!.toolName)
        assertEquals("instagram", ig.args["platform"]?.jsonPrimitive?.content)
        assertEquals("create_post", ig.args["action"]?.jsonPrimitive?.content)
        assertEquals(RiskLevel.HIGH, ig.riskLevel)

        // Ensure "open whatsapp" still routes to open_app cleanly
        val openWa = FastPathRouter.route("open whatsapp")
        assertNotNull(openWa)
        assertEquals("open_app", openWa!!.toolName)
    }
}
