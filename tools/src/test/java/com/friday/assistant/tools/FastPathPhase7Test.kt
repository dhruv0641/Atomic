package com.friday.assistant.tools

import com.friday.assistant.tools.router.FastPathRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class FastPathPhase7Test {

    @Test
    fun `calculator device status and clipboard phrases route cleanly`() {
        val calc = FastPathRouter.route("Hey Friday, calculate 18 * 4 + 2")
        assertNotNull(calc)
        assertEquals("plugin_calculate", calc!!.toolName)
        assertEquals("18 * 4 + 2", calc.args.str("expression"))

        val battery = FastPathRouter.route("check battery status")
        assertNotNull(battery)
        assertEquals("plugin_device_status", battery!!.toolName)

        val clipboard = FastPathRouter.route("read clipboard")
        assertNotNull(clipboard)
        assertEquals("plugin_read_clipboard", clipboard!!.toolName)
    }
}
