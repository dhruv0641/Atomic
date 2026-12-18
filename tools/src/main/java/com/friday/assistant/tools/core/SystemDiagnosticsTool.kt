package com.friday.assistant.tools.core

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.ToolVerificationResult
import com.friday.assistant.tools.objectSchema
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SystemDiagnosticsTool @Inject constructor(
    @param:ApplicationContext private val context: Context
) : FridayTool {

    override val name: String = "device_diagnostics"
    override val description: String = "Inspect detailed device diagnostics: battery charge/temperature/health, RAM, storage free/total, thermal state, and network connectivity."
    override val jsonSchema: JsonObject = objectSchema(emptyMap())
    override val riskLevel: RiskLevel = RiskLevel.READ
    override val actionCategory: ActionCategory = ActionCategory.READ_INFO
    override val requiredPermissions: List<String> = emptyList()
    override val timeoutMs: Long = 5_000L

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val plugged = batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val tempTenthsC = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        val tempC = if (tempTenthsC > 0) tempTenthsC / 10.0 else null
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val powerSource = when (plugged) {
            BatteryManager.BATTERY_PLUGGED_AC -> "AC"
            BatteryManager.BATTERY_PLUGGED_USB -> "USB"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Wireless"
            else -> "Battery"
        }

        val pm = context.getSystemService(PowerManager::class.java)
        val thermalStatus = runCatching { pm?.currentThermalStatus ?: 0 }.getOrDefault(0)
        val thermalLabel = when (thermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "Normal"
            PowerManager.THERMAL_STATUS_LIGHT -> "Light"
            PowerManager.THERMAL_STATUS_MODERATE -> "Moderate"
            PowerManager.THERMAL_STATUS_SEVERE -> "Severe"
            PowerManager.THERMAL_STATUS_CRITICAL -> "Critical"
            PowerManager.THERMAL_STATUS_EMERGENCY, PowerManager.THERMAL_STATUS_SHUTDOWN -> "Emergency"
            else -> "Unknown"
        }

        val am = context.getSystemService(ActivityManager::class.java)
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val totalRamGb = memInfo.totalMem / (1024.0 * 1024.0 * 1024.0)
        val availRamGb = memInfo.availMem / (1024.0 * 1024.0 * 1024.0)

        val statFs = StatFs(Environment.getDataDirectory().path)
        val totalStorageGb = statFs.totalBytes / (1024.0 * 1024.0 * 1024.0)
        val freeStorageGb = statFs.availableBytes / (1024.0 * 1024.0 * 1024.0)

        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = runCatching { cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) } }.getOrNull()
        val network = when {
            caps == null -> "Offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
            else -> "Connected"
        }

        val spoken = buildString {
            if (pct >= 0) {
                append("Battery is $pct% ($powerSource")
                if (tempC != null) append(String.format(Locale.US, ", %.1f°C", tempC))
                append("). ")
            }
            append(String.format(Locale.US, "RAM: %.1f GB free of %.1f GB. ", availRamGb, totalRamGb))
            append(String.format(Locale.US, "Storage: %.1f GB free of %.1f GB. ", freeStorageGb, totalStorageGb))
            append("Thermal: $thermalLabel. Network: $network.")
        }

        return ToolExecutionResult(
            success = true,
            outputJson = buildJsonObject {
                put("success", true)
                put("model", Build.MODEL)
                put("sdkInt", Build.VERSION.SDK_INT)
                put("batteryPercent", pct)
                put("charging", charging)
                put("powerSource", powerSource)
                if (tempC != null) put("batteryTempCelsius", tempC)
                put("thermalStatus", thermalLabel)
                put("availableRamGb", String.format(Locale.US, "%.2f", availRamGb).toDouble())
                put("totalRamGb", String.format(Locale.US, "%.2f", totalRamGb).toDouble())
                put("freeStorageGb", String.format(Locale.US, "%.1f", freeStorageGb).toDouble())
                put("totalStorageGb", String.format(Locale.US, "%.1f", totalStorageGb).toDouble())
                put("network", network)
            }.toString(),
            spokenSummary = spoken
        )
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)
}
