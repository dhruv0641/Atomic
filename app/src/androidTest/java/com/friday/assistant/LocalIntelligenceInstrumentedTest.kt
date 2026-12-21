package com.friday.assistant

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.friday.assistant.core.intelligence.LocalBackendType
import com.friday.assistant.core.intelligence.LocalIntentDomain
import com.friday.assistant.core.intelligence.LocalSemanticRouter
import com.friday.assistant.core.intelligence.ResourceGovernor
import com.friday.assistant.providers.DeviceCapabilityProbe
import com.friday.assistant.providers.LiteRtLmBackend
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalIntelligenceInstrumentedTest {

    @Test
    fun hardwareProbeReadsValidDeviceSnapshot() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val probe = DeviceCapabilityProbe(context)
        val snapshot = probe.snapshot()

        assertTrue("cpuCores must be > 0", snapshot.cpuCores > 0)
        assertTrue("totalRamMb must be > 0", snapshot.totalRamMb > 0L)
        assertTrue("freeStorageMb must be >= 0", snapshot.freeStorageMb >= 0L)
        assertTrue("abiList must not be empty", snapshot.abiList.isNotEmpty())
        assertTrue("androidSdk must be >= 35", snapshot.androidSdk >= 35)
    }

    @Test
    fun liteRtBackendRejectsInvalidPathAndStaysUnloaded() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val backend = LiteRtLmBackend(DeviceCapabilityProbe(context))

        val relativeAttempt = backend.load("models/missing.litertlm", LocalBackendType.CPU, context.cacheDir.absolutePath)
        assertTrue(relativeAttempt.isFailure)
        assertFalse(backend.isLoaded)

        val missingAttempt = backend.load(
            "${context.filesDir.absolutePath}/does-not-exist.litertlm",
            LocalBackendType.CPU,
            context.cacheDir.absolutePath
        )
        assertTrue(missingAttempt.isFailure)
        assertFalse(backend.isLoaded)

        val genResult = backend.generate("ping", "test")
        assertTrue(genResult is com.friday.assistant.core.intelligence.LocalInferenceResult.Unavailable)
        backend.close()
    }

    @Test
    fun governorAndSemanticRouterRunOffline() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val snapshot = DeviceCapabilityProbe(context).snapshot()
        val governor = ResourceGovernor()

        val mode = governor.computeOperatingMode(snapshot, modelLoaded = false)
        assertTrue("Operating mode must be reported: $mode", mode.label.isNotBlank())

        val thermalUnload = governor.shouldUnload(snapshot.copy(thermalStatus = 4), idleMs = 0L)
        assertTrue("Severe thermal status must trigger unload", thermalUnload)

        assertEquals(LocalIntentDomain.DEVICE_STATUS, LocalSemanticRouter.classify("battery ketli che?").domain)
        assertEquals(LocalIntentDomain.BRIEFING, LocalSemanticRouter.classify("subah ka update batao").domain)
    }
}
