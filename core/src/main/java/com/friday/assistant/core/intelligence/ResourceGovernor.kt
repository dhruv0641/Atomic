package com.friday.assistant.core.intelligence

/**
 * Deterministic thermal, memory, battery, and idle governor for on-device LLM runtimes (P8-3).
 * Android PowerManager thermal constants:
 * 0=NONE, 1=LIGHT, 2=MODERATE, 3=SEVERE, 4=CRITICAL, 5=EMERGENCY, 6=SHUTDOWN.
 */
data class GovernorPolicy(
    val idleUnloadMs: Long = 5 * 60_000L,
    val lowBatteryPercent: Int = 15,
    val thermalThrottleStatus: Int = 3, // SEVERE
    val thermalUnloadStatus: Int = 4,   // CRITICAL
    val minFreeRamReserveMb: Long = 1_200L
)

data class LoadDecision(
    val allowed: Boolean,
    val recommendedBackend: LocalBackendType,
    val operatingMode: OperatingMode,
    val reason: String
)

class ResourceGovernor(private val policy: GovernorPolicy = GovernorPolicy()) {

    fun computeOperatingMode(
        snapshot: DeviceHardwareSnapshot,
        idleMs: Long = 0L,
        modelLoaded: Boolean = false
    ): OperatingMode {
        if (snapshot.thermalStatus >= policy.thermalThrottleStatus) return OperatingMode.THERMAL_THROTTLED
        if (snapshot.lowMemory || snapshot.availableRamMb < policy.minFreeRamReserveMb) return OperatingMode.LOW_MEMORY
        if (!snapshot.isCharging && (snapshot.batteryPercent ?: 100) <= policy.lowBatteryPercent) {
            return OperatingMode.BATTERY_SAVER
        }
        if (modelLoaded && idleMs >= policy.idleUnloadMs) return OperatingMode.IDLE_UNLOADED
        return if (snapshot.isCharging || (snapshot.batteryPercent ?: 100) >= 50) {
            OperatingMode.FULL
        } else {
            OperatingMode.BALANCED
        }
    }

    fun evaluateLoad(
        spec: LocalModelSpec,
        snapshot: DeviceHardwareSnapshot,
        preferredBackend: LocalBackendType = LocalBackendType.GPU
    ): LoadDecision {
        val mode = computeOperatingMode(snapshot)
        if (!snapshot.isArm64) {
            return LoadDecision(false, LocalBackendType.CPU, mode, "Device ABI is not arm64-v8a.")
        }
        if (snapshot.thermalStatus >= policy.thermalThrottleStatus) {
            return LoadDecision(
                false, LocalBackendType.CPU, OperatingMode.THERMAL_THROTTLED,
                "Device thermal status is high (${snapshot.thermalStatus}); deferring local model load."
            )
        }
        if (snapshot.lowMemory || snapshot.availableRamMb < spec.minAvailableRamMb) {
            return LoadDecision(
                false, LocalBackendType.CPU, OperatingMode.LOW_MEMORY,
                "Available RAM (${snapshot.availableRamMb} MB) is below ${spec.minAvailableRamMb} MB required for ${spec.displayName}."
            )
        }
        if (!snapshot.isCharging && (snapshot.batteryPercent ?: 100) <= policy.lowBatteryPercent) {
            return LoadDecision(
                false, LocalBackendType.CPU, OperatingMode.BATTERY_SAVER,
                "Battery is low (${snapshot.batteryPercent}%); keeping local LLM unloaded."
            )
        }
        val backend = selectBackend(spec, snapshot, preferredBackend)
        return LoadDecision(true, backend, mode, "Allowed on ${backend.label} in ${mode.label} mode.")
    }

    fun selectBackend(
        spec: LocalModelSpec,
        snapshot: DeviceHardwareSnapshot,
        preferred: LocalBackendType
    ): LocalBackendType {
        if (preferred == LocalBackendType.NPU_EXPERIMENTAL &&
            snapshot.hasQnnLibrary &&
            LocalBackendType.NPU_EXPERIMENTAL in spec.supportedBackends
        ) {
            return LocalBackendType.NPU_EXPERIMENTAL
        }
        if (preferred == LocalBackendType.GPU &&
            snapshot.hasOpenClLibrary &&
            LocalBackendType.GPU in spec.supportedBackends
        ) {
            return LocalBackendType.GPU
        }
        return LocalBackendType.CPU
    }

    fun shouldUnload(snapshot: DeviceHardwareSnapshot, idleMs: Long): Boolean =
        snapshot.thermalStatus >= policy.thermalUnloadStatus ||
            snapshot.lowMemory ||
            snapshot.availableRamMb < policy.minFreeRamReserveMb ||
            (!snapshot.isCharging && (snapshot.batteryPercent ?: 100) <= policy.lowBatteryPercent) ||
            idleMs >= policy.idleUnloadMs

    fun maxContextTokens(mode: OperatingMode): Int = when (mode) {
        OperatingMode.FULL -> 2048
        OperatingMode.BALANCED -> 1024
        OperatingMode.BATTERY_SAVER,
        OperatingMode.LOW_MEMORY,
        OperatingMode.THERMAL_THROTTLED,
        OperatingMode.IDLE_UNLOADED -> 512
    }
}
