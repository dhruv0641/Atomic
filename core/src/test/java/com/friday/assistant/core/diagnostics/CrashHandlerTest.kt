package com.friday.assistant.core.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class CrashHandlerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `crash handler scrubs API keys bearer tokens and wss urls and chains previous handler`() {
        val crashFile = File(tempFolder.newFolder("crash"), "last_crash.json")
        val store = CrashReportStore.forFile(crashFile)
        val delegated = AtomicBoolean(false)

        val handler = FridayCrashHandler(store)
        handler.install(
            appVersion = "1.0.0",
            delegateOverride = { _, _ -> delegated.set(true) }
        )

        val cause = IllegalStateException(
            "Handshake failed at wss://generativelanguage.googleapis.com/ws/Bidi?key=AIzaSyRedTeamLeak987654321 with Authorization: Bearer sk-proj-redteamsecret999"
        )
        val top = RuntimeException("Provider sk-live-secret1234567890 crash", cause)

        handler.uncaughtException(Thread.currentThread(), top)

        assertTrue(delegated.get())
        assertTrue(crashFile.exists())

        val loaded = store.load()
        assertNotNull(loaded)
        loaded!!
        assertEquals("1.0.0", loaded.appVersion)
        assertEquals(RuntimeException::class.java.name, loaded.exceptionType)

        val diskJson = crashFile.readText()
        assertFalse(diskJson.contains("AIzaSyRedTeamLeak987654321"))
        assertFalse(diskJson.contains("sk-proj-redteamsecret999"))
        assertFalse(diskJson.contains("sk-live-secret1234567890"))
        assertFalse(diskJson.contains("Bidi?key="))
        assertTrue(diskJson.contains("[REDACTED]"))
        assertTrue(diskJson.contains("[REDACTED_WS_PATH]"))

        store.clear()
        assertFalse(crashFile.exists())
        assertNull(store.load())
    }
}
