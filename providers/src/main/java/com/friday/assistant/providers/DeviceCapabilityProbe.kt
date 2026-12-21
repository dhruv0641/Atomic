package com.friday.assistant.providers

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import com.friday.assistant.core.intelligence.DeviceHardwareSnapshot
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Probes real device SoC, RAM, storage, thermal, battery, and compute-library capabilities (P8-1).
 */
@Singleton
class DeviceCapabilityProbe @Inject constructor(
    @ApplicationContext private val context: Context
) {
    fun snapshot(): DeviceHardwareSnapshot {
        val activityManager = context.getSystemService(ActivityManager::class.java)
        val memInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memInfo)

        val statFs = runCatching { StatFs(context.filesDir.absolutePath) }.getOrNull()
        val freeStorageMb = statFs?.let { it.availableBytes / (1024L * 1024L) } ?: 0L

        val powerManager = context.getSystemService(PowerManager::class.java)
        val thermalStatus = powerManager?.currentThermalStatus ?: 0

        val batteryIntent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPercent = if (level >= 0 && scale > 0) (100L * level / scale).toInt().coerceIn(0, 100) else null
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL

        val hasOpenCl = listOf(
            "/vendor/lib64/libOpenCL.so",
            "/system/vendor/lib64/libOpenCL.so",
            "/system/lib64/libOpenCL.so"
        ).any { File(it).exists() }

        val hasQnn = listOf(
            "/vendor/lib64/libQnnHtp.so",
            "/vendor/lib64/libcdsprpc.so"
        ).any { File(it).exists() }

        val hasVulkanCompute = context.packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_COMPUTE)

        return DeviceHardwareSnapshot(
            socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else "",
            manufacturer = Build.MANUFACTURER.orEmpty(),
            deviceModel = Build.MODEL.orEmpty(),
            androidSdk = Build.VERSION.SDK_INT,
            cpuCores = Runtime.getRuntime().availableProcessors(),
            abiList = Build.SUPPORTED_ABIS.toList(),
            totalRamMb = memInfo.totalMem / (1024L * 1024L),
            availableRamMb = memInfo.availMem / (1024L * 1024L),
            lowMemory = memInfo.lowMemory,
            freeStorageMb = freeStorageMb,
            thermalStatus = thermalStatus,
            batteryPercent = batteryPercent,
            isCharging = isCharging,
            hasOpenClLibrary = hasOpenCl,
            hasVulkanCompute = hasVulkanCompute,
            hasQnnLibrary = hasQnn
        )
    }
}
