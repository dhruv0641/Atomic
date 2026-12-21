package com.friday.assistant.core.intelligence

import org.junit.Assert.*
import org.junit.Test

class LocalIntelligenceTest {

    private fun sm8650(
        availRamMb: Long = 5_000L,
        thermal: Int = 0,
        battery: Int = 80,
        charging: Boolean = false,
        hasOpenCl: Boolean = true,
        hasQnn: Boolean = true,
        lowMemory: Boolean = false,
        abis: List<String> = listOf("arm64-v8a")
    ) = DeviceHardwareSnapshot(
        socModel = "SM8650",
        manufacturer = "OnePlus",
        deviceModel = "CPH2573",
        androidSdk = 37,
        cpuCores = 8,
        abiList = abis,
        totalRamMb = 11_755L,
        availableRamMb = availRamMb,
        lowMemory = lowMemory,
        freeStorageMb = 64_000L,
        thermalStatus = thermal,
        batteryPercent = battery,
        isCharging = charging,
        hasOpenClLibrary = hasOpenCl,
        hasVulkanCompute = true,
        hasQnnLibrary = hasQnn
    )

    @Test fun governorSelectsBackendsAndProtectsThermalMemoryAndBattery() {
        val gov = ResourceGovernor()
        val router = LocalModelCatalog.findById("qwen3-0.6b-litert")!!
        val planner = LocalModelCatalog.findById("gemma-4-e2b-litert")!!

        val healthy = gov.evaluateLoad(router, sm8650(), LocalBackendType.GPU)
        assertTrue(healthy.allowed)
        assertEquals(LocalBackendType.GPU, healthy.recommendedBackend)
        assertEquals(OperatingMode.FULL, healthy.operatingMode)

        // Missing OpenCL falls back to CPU.
        val noGpu = gov.evaluateLoad(router, sm8650(hasOpenCl = false), LocalBackendType.GPU)
        assertTrue(noGpu.allowed)
        assertEquals(LocalBackendType.CPU, noGpu.recommendedBackend)

        // Severe thermal pressure blocks load.
        val hot = gov.evaluateLoad(router, sm8650(thermal = 3), LocalBackendType.GPU)
        assertFalse(hot.allowed)
        assertEquals(OperatingMode.THERMAL_THROTTLED, hot.operatingMode)

        // Insufficient RAM blocks planner while allowing smaller router.
        assertFalse(gov.evaluateLoad(planner, sm8650(availRamMb = 2_500L), LocalBackendType.CPU).allowed)
        assertTrue(gov.evaluateLoad(router, sm8650(availRamMb = 2_500L), LocalBackendType.CPU).allowed)

        // Low battery blocks unplugged load, but charging permits it.
        assertFalse(gov.evaluateLoad(router, sm8650(battery = 10, charging = false), LocalBackendType.CPU).allowed)
        assertTrue(gov.evaluateLoad(router, sm8650(battery = 10, charging = true), LocalBackendType.CPU).allowed)

        // Non-ARM64 rejected.
        assertFalse(gov.evaluateLoad(router, sm8650(abis = listOf("x86_64")), LocalBackendType.CPU).allowed)

        // Idle unload triggers at 5 min.
        assertTrue(gov.shouldUnload(sm8650(), idleMs = 5 * 60_000L))
        assertFalse(gov.shouldUnload(sm8650(), idleMs = 60_000L))
    }

    @Test fun modelCatalogValidatesAbsoluteLitertlmPathsOnly() {
        assertNull(LocalModelCatalog.validateLocalModelPath("/data/user/0/com.friday.assistant/files/Qwen3-0.6B.litertlm"))
        assertNotNull(LocalModelCatalog.validateLocalModelPath(""))
        assertNotNull(LocalModelCatalog.validateLocalModelPath("assets/model.litertlm"))
        assertNotNull(LocalModelCatalog.validateLocalModelPath("/data/user/0/../tmp/model.litertlm"))
        assertNotNull(LocalModelCatalog.validateLocalModelPath("/data/local/tmp/model.bin"))
    }

    @Test fun localSemanticRouterClassifiesMultilingualOfflineIntents() {
        assertEquals(LocalIntentDomain.BRIEFING, LocalSemanticRouter.classify("Give me my morning briefing").domain)
        assertEquals(LocalIntentDomain.BRIEFING, LocalSemanticRouter.classify("subah ka update batao").domain)
        assertEquals(LocalIntentDomain.AUTOMATION, LocalSemanticRouter.classify("When battery is below 20% remind me").domain)
        assertEquals(LocalIntentDomain.MEMORY_UPDATE, LocalSemanticRouter.classify("Update my preferred language to Hindi").domain)
        assertEquals("preferred language", LocalSemanticRouter.classify("Update my preferred language to Hindi").extractedEntity)
        assertEquals(LocalIntentDomain.MEMORY_RECALL, LocalSemanticRouter.classify("what do you remember about coffee").domain)
        assertEquals(LocalIntentDomain.DOCUMENT_QA, LocalSemanticRouter.classify("summarize pdf downloaded yesterday").domain)
        assertEquals(LocalIntentDomain.CALENDAR_CONFLICT, LocalSemanticRouter.classify("Any calendar conflict today?").domain)
        assertEquals(LocalIntentDomain.DEVICE_STATUS, LocalSemanticRouter.classify("battery ketli che?").domain)
        assertEquals(LocalIntentDomain.PRIVACY_CONTROL, LocalSemanticRouter.classify("Enable private mode now").domain)
        assertEquals(LocalIntentDomain.UNKNOWN, LocalSemanticRouter.classify("hello there").domain)
    }
}
