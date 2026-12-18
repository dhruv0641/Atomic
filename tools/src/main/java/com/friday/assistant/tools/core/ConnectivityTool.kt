package com.friday.assistant.tools.core

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.ToolVerificationResult
import com.friday.assistant.tools.objectSchema
import com.friday.assistant.tools.str
import com.friday.assistant.tools.stringProp
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ConnectivityTool @Inject constructor(
    @param:ApplicationContext private val context: Context
) : FridayTool {

    override val name: String = "manage_connectivity"
    override val description: String = "Inspect Wi-Fi, Bluetooth, mobile data, and airplane mode status, or open supported Android connectivity settings/panels."
    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "action" to stringProp(
                "Operation to perform",
                listOf(
                    "status",
                    "open_wifi_settings",
                    "open_bluetooth_settings",
                    "open_mobile_data_settings",
                    "open_airplane_settings",
                    "open_internet_panel"
                )
            )
        ),
        required = listOf("action")
    )
    override val riskLevel: RiskLevel = RiskLevel.READ
    override val actionCategory: ActionCategory = ActionCategory.DEVICE_CONTROL
    override val requiredPermissions: List<String> = emptyList()
    override val executionStrategy: String = "android_connectivity_and_settings_intent"
    override val verificationStrategy: String = "connectivity_manager_or_intent_handoff"
    override val knownLimitations: List<String> = listOf(
        "Android restricts apps from silently toggling Wi-Fi, Bluetooth, or Airplane Mode; supported Settings panels are opened for user completion."
    )
    override val timeoutMs: Long = 5_000L

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val action = (args.str("action") ?: "status").lowercase()
        return when (action) {
            "status" -> inspectStatus()
            "open_wifi_settings" -> launchSettings(Settings.ACTION_WIFI_SETTINGS, "Wi-Fi settings")
            "open_bluetooth_settings" -> launchSettings(Settings.ACTION_BLUETOOTH_SETTINGS, "Bluetooth settings")
            "open_mobile_data_settings" -> launchSettings(Settings.ACTION_DATA_ROAMING_SETTINGS, "Mobile data settings", Settings.ACTION_WIRELESS_SETTINGS)
            "open_airplane_settings" -> launchSettings(Settings.ACTION_AIRPLANE_MODE_SETTINGS, "Airplane mode settings")
            "open_internet_panel" -> launchSettings(Settings.Panel.ACTION_INTERNET_CONNECTIVITY, "Internet panel", Settings.ACTION_WIFI_SETTINGS)
            else -> ToolExecutionResult(false, """{"success":false,"error":"Unsupported connectivity action"}""", "Unsupported connectivity action.")
        }
    }

    private fun inspectStatus(): ToolExecutionResult {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val activeNetwork = cm?.activeNetwork
        val caps = activeNetwork?.let { runCatching { cm.getNetworkCapabilities(it) }.getOrNull() }

        val hasInternet = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        val wifiTransport = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val cellularTransport = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        val vpnTransport = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true

        val wifiManager = context.applicationContext.getSystemService(WifiManager::class.java)
        val wifiEnabled = runCatching { wifiManager?.isWifiEnabled }.getOrNull()

        val hasBtConnect = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.BLUETOOTH_CONNECT
        ) == PackageManager.PERMISSION_GRANTED
        val btEnabled = if (hasBtConnect) {
            val btManager = context.getSystemService(BluetoothManager::class.java)
            runCatching { btManager?.adapter?.isEnabled }.getOrNull()
        } else {
            runCatching { Settings.Global.getInt(context.contentResolver, "bluetooth_on", 0) != 0 }.getOrNull()
        }

        val airplaneOn = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
        }.getOrDefault(false)

        val transportLabel = when {
            caps == null -> "Offline"
            wifiTransport -> "Wi-Fi"
            cellularTransport -> "Mobile Data"
            else -> "Connected"
        }

        val spoken = buildString {
            append("Network is $transportLabel")
            if (hasInternet) append(" with validated internet")
            append(". ")
            if (wifiEnabled != null) append("Wi-Fi is ${if (wifiEnabled) "on" else "off"}. ")
            if (btEnabled != null) append("Bluetooth is ${if (btEnabled) "on" else "off"}. ")
            if (airplaneOn) append("Airplane mode is enabled. ")
            if (vpnTransport) append("VPN is active.")
        }.trim()

        return ToolExecutionResult(
            success = true,
            outputJson = buildJsonObject {
                put("success", true)
                put("transport", transportLabel)
                put("validatedInternet", hasInternet)
                put("wifiEnabled", wifiEnabled ?: false)
                if (btEnabled != null) put("bluetoothEnabled", btEnabled)
                put("airplaneMode", airplaneOn)
                put("vpnActive", vpnTransport)
            }.toString(),
            spokenSummary = spoken
        )
    }

    private fun launchSettings(primaryAction: String, label: String, fallbackAction: String? = null): ToolExecutionResult {
        val pm = context.packageManager
        val primary = Intent(primaryAction).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        val chosen = when {
            primary.resolveActivity(pm) != null -> primary
            fallbackAction != null -> Intent(fallbackAction).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                .takeIf { it.resolveActivity(pm) != null }
            else -> null
        } ?: return ToolExecutionResult(
            success = false,
            outputJson = """{"success":false,"error":"Settings screen unavailable for $label"}""",
            spokenSummary = "$label is not available on this device."
        )

        return try {
            context.startActivity(chosen)
            ToolExecutionResult(
                success = true,
                outputJson = buildJsonObject {
                    put("success", true)
                    put("openedSettings", label)
                    put("action", chosen.action ?: primaryAction)
                }.toString(),
                spokenSummary = "Opened $label. Adjust the toggle there to finish."
            )
        } catch (t: Throwable) {
            SafeLog.w(TAG, "Failed opening $label: ${t.message}")
            ToolExecutionResult(
                success = false,
                outputJson = buildJsonObject {
                    put("success", false)
                    put("error", t.message ?: "Unable to open settings")
                }.toString(),
                spokenSummary = "Could not open $label."
            )
        }
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)

    companion object {
        private const val TAG = "ConnectivityTool"
    }
}
