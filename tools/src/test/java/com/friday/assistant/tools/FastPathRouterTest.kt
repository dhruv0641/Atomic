package com.friday.assistant.tools

import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.router.FastPathRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class FastPathRouterTest {

    @Test
    fun `torch commands route locally without cloud`() {
        val on = FastPathRouter.route("Hey Friday, turn on the flashlight")
        assertNotNull(on)
        assertEquals("set_torch", on!!.toolName)
        assertEquals("on", on.args.str("action"))

        val off = FastPathRouter.route("turn off torch")
        assertNotNull(off)
        assertEquals("off", off!!.args.str("action"))
    }

    @Test
    fun `volume and media commands route deterministically`() {
        val vol = FastPathRouter.route("set media volume to 65%")
        assertNotNull(vol)
        assertEquals("control_volume", vol!!.toolName)
        assertEquals("set", vol.args.str("action"))
        assertEquals(65, vol.args.int("percent"))

        val mute = FastPathRouter.route("mute")
        assertNotNull(mute)
        assertEquals("mute", mute!!.args.str("action"))

        val next = FastPathRouter.route("next song")
        assertNotNull(next)
        assertEquals("control_media", next!!.toolName)
        assertEquals("next", next.args.str("action"))
    }

    @Test
    fun `alarm timer and reminder commands parse durations and times`() {
        val timer = FastPathRouter.route("set a timer for 5 minutes for tea")
        assertNotNull(timer)
        assertEquals("manage_alarm_timer", timer!!.toolName)
        assertEquals("timer", timer.args.str("kind"))
        assertEquals(300, timer.args.int("duration_seconds"))
        assertEquals("tea", timer.args.str("label"))

        val alarm = FastPathRouter.route("set an alarm for 6:30 pm")
        assertNotNull(alarm)
        assertEquals("alarm", alarm!!.args.str("kind"))
        assertEquals(18, alarm.args.int("hour"))
        assertEquals(30, alarm.args.int("minute"))

        val rem = FastPathRouter.route("remind me in 20 minutes to call Alex")
        assertNotNull(rem)
        assertEquals("create_reminder", rem!!.toolName)
        assertEquals(20, rem.args.int("delay_minutes"))
        assertEquals("call Alex", rem.args.str("title"))
    }

    @Test
    fun `call and sms route to high risk tools with confirmation`() {
        val callName = FastPathRouter.route("call Mom")
        assertNotNull(callName)
        assertEquals("place_call", callName!!.toolName)
        assertEquals(ActionCategory.CALL, callName.actionCategory)
        assertEquals(RiskLevel.HIGH, callName.riskLevel)
        assertEquals("Mom", callName.args.str("contact_query"))

        val callNum = FastPathRouter.route("dial +91 98765 43210")
        assertNotNull(callNum)
        assertEquals("+919876543210", callNum!!.args.str("phone_number"))

        val sms = FastPathRouter.route("send sms to Rahul saying I am on my way")
        assertNotNull(sms)
        assertEquals("send_sms", sms!!.toolName)
        assertEquals(ActionCategory.SEND_MESSAGE, sms.actionCategory)
        assertEquals(RiskLevel.HIGH, sms.riskLevel)
        assertEquals("Rahul", sms.args.str("recipient_query"))
        assertEquals("I am on my way", sms.args.str("message"))
    }

    @Test
    fun `open app navigation and calendar route cleanly`() {
        val app = FastPathRouter.route("open WhatsApp")
        assertNotNull(app)
        assertEquals("open_app", app!!.toolName)
        assertEquals("WhatsApp", app.args.str("app_name"))

        val nav = FastPathRouter.route("navigate to MG Road Bengaluru")
        assertNotNull(nav)
        assertEquals("navigate_to", nav!!.toolName)
        assertEquals("MG Road Bengaluru", nav.args.str("destination"))

        val cal = FastPathRouter.route("what's on my calendar")
        assertNotNull(cal)
        assertEquals("manage_calendar", cal!!.toolName)
        assertEquals("list_upcoming", cal.args.str("action"))
    }

    @Test
    fun `chrome search retains the query instead of treating the whole command as an app name`() {
        val match = FastPathRouter.route("open chrome and search car")!!
        assertEquals("open_app", match.toolName)
        assertEquals("com.android.chrome", match.args.str("package_name"))
        assertEquals("car", match.args.str("search_query"))
        assertEquals(
            "red cars and bikes",
            FastPathRouter.route("open Chrome and search for red cars and bikes")!!.args.str("search_query")
        )
        assertEquals(
            "Python tutorials",
            FastPathRouter.route("Search Python tutorials in Chrome")!!.args.str("search_query")
        )
        assertEquals(
            "Python tutorials",
            FastPathRouter.route("Chrome search Python tutorials")!!.args.str("search_query")
        )
        assertEquals(
            "today's weather",
            FastPathRouter.route("Hey Atomic, Google today's weather")!!.args.str("search_query")
        )
        assertEquals(
            "cybersecurity courses",
            FastPathRouter.route("Atomic, search for cybersecurity courses")!!.args.str("search_query")
        )
        assertEquals(
            "Python tutorials",
            FastPathRouter.route("open Chrome, search Python tutorials")!!.args.str("search_query")
        )
        assertEquals(
            "Python tutorials",
            FastPathRouter.route("Atomic, Chrome kholo aur Python tutorials search karo")!!.args.str("search_query")
        )
        val waHinglish = FastPathRouter.route("Atomic, WhatsApp kholo")!!
        assertEquals("open_app", waHinglish.toolName)
        assertEquals("WhatsApp", waHinglish.args.str("app_name"))
        val chat = FastPathRouter.route("open Prit Radadiya chat in WhatsApp")!!
        assertEquals("open_whatsapp_chat", chat.toolName)
        assertEquals("Prit Radadiya", chat.args.str("contact_query"))
        assertEquals(RiskLevel.LOW, chat.riskLevel)
        assertNull(chat.args.str("message"))
        assertNull(FastPathRouter.route("open Chrome and click the first result"))
        assertNull(FastPathRouter.route("search for my files"))
    }

    @Test
    fun `in-app screen control commands route locally`() {
        assertEquals("scroll_forward", FastPathRouter.route("scroll down")!!.args.str("action"))
        assertEquals("scroll_backward", FastPathRouter.route("scroll up")!!.args.str("action"))
        assertEquals("back", FastPathRouter.route("go back")!!.args.str("action"))
        assertEquals("home", FastPathRouter.route("go home")!!.args.str("action"))
        val tap = FastPathRouter.route("tap on the Search button")!!
        assertEquals("screen_control", tap.toolName)
        assertEquals("click_node", tap.args.str("action"))
        assertEquals("Search", tap.args.str("target"))
        val type = FastPathRouter.route("type Python tutorials")!!
        assertEquals("input_text", type.args.str("action"))
        assertEquals("Python tutorials", type.args.str("text"))
        assertNull(FastPathRouter.route("type my password"))

        assertEquals("read_screen", FastPathRouter.route("read the screen")!!.args.str("action"))
        assertEquals("read_screen", FastPathRouter.route("what's on my screen")!!.args.str("action"))
        assertEquals("look_at_screen", FastPathRouter.route("look at my screen")!!.args.str("action"))
        assertEquals("look_at_screen", FastPathRouter.route("what is in this image")!!.args.str("action"))
        assertEquals("look_at_screen", FastPathRouter.route("what does this chart show")!!.args.str("action"))
        assertEquals("look_at_screen", FastPathRouter.route("take a screenshot")!!.args.str("action"))
    }

    @Test
    fun `conversational prompts return null for cloud path`() {
        assertNull(FastPathRouter.route("Explain how transformers work"))
        assertNull(FastPathRouter.route("What is the weather in Ahmedabad?"))
        assertNull(FastPathRouter.route("Summarize my day"))
    }
}
