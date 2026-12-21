package com.friday.assistant.core.intelligence

import kotlinx.serialization.Serializable

@Serializable
enum class LocalBackendType(val label: String) {
    CPU("CPU"),
    GPU("GPU (OpenCL/Vulkan)"),
    NPU_EXPERIMENTAL("NPU / HTP (Experimental)")
}

@Serializable
enum class LocalModelRole(val label: String) {
    ROUTER("Fast Router (0.5B–1.5B)"),
    PLANNER("Local Planner (2B–4B)"),
    EMBEDDING("Local Embeddings")
}

@Serializable
enum class OperatingMode(val label: String) {
    FULL("Full Performance"),
    BALANCED("Balanced"),
    BATTERY_SAVER("Battery Saver"),
    THERMAL_THROTTLED("Thermal Throttled"),
    LOW_MEMORY("Low Memory"),
    IDLE_UNLOADED("Idle (Unloaded)")
}

@Serializable
data class DeviceHardwareSnapshot(
    val socModel: String,
    val manufacturer: String,
    val deviceModel: String,
    val androidSdk: Int,
    val cpuCores: Int,
    val abiList: List<String>,
    val totalRamMb: Long,
    val availableRamMb: Long,
    val lowMemory: Boolean,
    val freeStorageMb: Long,
    val thermalStatus: Int,
    val batteryPercent: Int?,
    val isCharging: Boolean,
    val hasOpenClLibrary: Boolean,
    val hasVulkanCompute: Boolean,
    val hasQnnLibrary: Boolean
) {
    val isArm64: Boolean get() = abiList.any { it == "arm64-v8a" }
    val isSnapdragon8Gen3: Boolean get() = socModel.contains("SM8650", ignoreCase = true)
}

@Serializable
data class LocalModelSpec(
    val id: String,
    val displayName: String,
    val repository: String,
    val fileName: String,
    val role: LocalModelRole,
    val format: String,
    val approxSizeMb: Long,
    val minAvailableRamMb: Long,
    val recommendedRamMb: Long,
    val supportedBackends: List<LocalBackendType>,
    val expectedSha256: String? = null
)

@Serializable
data class LocalModelBenchmarkResult(
    val modelId: String,
    val backend: LocalBackendType,
    val ttftMs: Long,
    val tokensPerSecond: Double,
    val peakPssMb: Double,
    val thermalBefore: Int,
    val thermalAfter: Int,
    val audioUnderrunDetected: Boolean,
    val completedAtMs: Long,
    val notes: String = ""
)

object LocalModelCatalog {
    val entries: List<LocalModelSpec> = listOf(
        LocalModelSpec(
            id = "qwen3-0.6b-litert",
            displayName = "Qwen3 0.6B (.litertlm)",
            repository = "litert-community/Qwen3-0.6B",
            fileName = "Qwen3-0.6B.litertlm",
            role = LocalModelRole.ROUTER,
            format = "litertlm",
            approxSizeMb = 620L,
            minAvailableRamMb = 1_500L,
            recommendedRamMb = 2_500L,
            supportedBackends = listOf(LocalBackendType.CPU, LocalBackendType.GPU)
        ),
        LocalModelSpec(
            id = "gemma-4-e2b-litert",
            displayName = "Gemma 4 E2B IT (.litertlm)",
            repository = "litert-community/gemma-4-E2B-it-litert-lm",
            fileName = "gemma-4-E2B-it.litertlm",
            role = LocalModelRole.PLANNER,
            format = "litertlm",
            approxSizeMb = 2_600L,
            minAvailableRamMb = 4_000L,
            recommendedRamMb = 6_000L,
            supportedBackends = listOf(LocalBackendType.CPU, LocalBackendType.GPU)
        )
    )

    fun findById(id: String): LocalModelSpec? = entries.firstOrNull { it.id == id }

    /**
     * Validates an externally imported model path before passing it to an on-device runtime.
     * Models are never bundled in APK assets or loaded from relative/remote paths.
     */
    fun validateLocalModelPath(path: String): String? {
        if (path.isBlank()) return "Model path is empty."
        if (!path.startsWith("/")) return "Model path must be an absolute filesystem path."
        if (path.contains("..") || path.contains('\u0000')) return "Model path contains invalid traversal characters."
        val lower = path.lowercase()
        if (!lower.endsWith(".litertlm")) return "Expected a .litertlm model file."
        return null
    }
}
