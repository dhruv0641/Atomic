package com.friday.assistant.tools.core

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.provider.Settings
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.ToolVerificationResult
import com.friday.assistant.tools.int
import com.friday.assistant.tools.intProp
import com.friday.assistant.tools.objectSchema
import com.friday.assistant.tools.str
import com.friday.assistant.tools.stringProp
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

@Singleton
class DisplayControlTool @Inject constructor(
    @param:ApplicationContext private val context: Context
) : FridayTool {

    override val name: String = "control_display"
    override val description: String = "Read display brightness/timeout/dark-mode state, adjust screen brightness if permitted, or open Display settings."
    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "action" to stringProp(
                "Operation: status, set_brightness, or open_display_settings",
                listOf("status", "set_brightness", "open_display_settings")
            ),
            "brightness_percent" to intProp("Target brightness percentage (0..100) for set_brightness")
        ),
        required = listOf("action")
    )
    override val riskLevel: RiskLevel = RiskLevel.LOW
    override val actionCategory: ActionCategory = ActionCategory.DEVICE_CONTROL
    override val requiredPermissions: List<String> = emptyList()
    override val executionStrategy: String = "settings_system_or_display_intent"
    override val verificationStrategy: String = "settings_system_readback"
    override val knownLimitations: List<String> = listOf(
        "Direct brightness writes require WRITE_SETTINGS authorization; otherwise Display settings opens for manual adjustment."
    )
    override val timeoutMs: Long = 5_000L

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val action = (args.str("action") ?: "status").lowercase()
        return when (action) {
            "status" -> readDisplayStatus()
            "open_display_settings" -> openDisplaySettings()
            "set_brightness" -> setBrightness(args.int("brightness_percent"))
            else -> ToolExecutionResult(false, """{"success":false,"error":"Unsupported display action"}""", "Unsupported display action.")
        }
    }

    private fun readDisplayStatus(): ToolExecutionResult {
        val rawBrightness = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        }.getOrDefault(-1)
        val pct = if (rawBrightness >= 0) ((rawBrightness.coerceIn(0, 255) / 255.0) * 100.0).roundToInt() else -1
        val mode = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE)
        }.getOrDefault(-1)
        val autoBrightness = mode == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
        val timeoutMs = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT)
        }.getOrDefault(-1)
        val nightMask = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val darkMode = nightMask == Configuration.UI_MODE_NIGHT_YES

        val spoken = buildString {
            if (pct >= 0) append("Screen brightness is $pct% (${if (autoBrightness) "auto" else "manual"}). ")
            if (timeoutMs > 0) append("Screen timeout is ${timeoutMs / 1000} seconds. ")
            append("System theme is ${if (darkMode) "Dark" else "Light"} mode.")
        }

        return ToolExecutionResult(
            success = true,
            outputJson = buildJsonObject {
                put("success", true)
                put("brightnessPercent", pct)
                put("autoBrightness", autoBrightness)
                put("screenTimeoutSeconds", if (timeoutMs > 0) timeoutMs / 1000 else -1)
                put("darkMode", darkMode)
                put("canWriteSystemSettings", Settings.System.canWrite(context))
            }.toString(),
            spokenSummary = spoken
        )
    }

    private fun setBrightness(percent: Int?): ToolExecutionResult {
        val targetPct = (percent ?: return ToolExecutionResult(
            false,
            """{"success":false,"error":"Missing brightness_percent"}""",
            "Specify a brightness percentage between 0 and 100."
        )).coerceIn(0, 100)

        if (!Settings.System.canWrite(context)) {
            openDisplaySettings()
            return ToolExecutionResult(
                success = true,
                outputJson = buildJsonObject {
                    put("success", true)
                    put("appliedDirectly", false)
                    put("openedDisplaySettings", true)
                    put("requestedPercent", targetPct)
                    put("note", "WRITE_SETTINGS not granted")
                }.toString(),
                spokenSummary = "Modify System Settings permission is not granted, so I opened Display settings for $targetPct% brightness."
            )
        }

        return try {
            val rawValue = ((targetPct / 100.0) * 255.0).roundToInt().coerceIn(1, 255)
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                rawValue
            )
            val observedRaw = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, rawValue)
            val observedPct = ((observedRaw.coerceIn(0, 255) / 255.0) * 100.0).roundToInt()
            ToolExecutionResult(
                success = true,
                outputJson = buildJsonObject {
                    put("success", true)
                    put("appliedDirectly", true)
                    put("requestedPercent", targetPct)
                    put("observedPercent", observedPct)
                }.toString(),
                spokenSummary = "Set screen brightness to $observedPct%."
            )
        } catch (t: Throwable) {
            SafeLog.w(TAG, "Brightness write failed: ${t.message}")
            openDisplaySettings()
        }
    }

    private fun openDisplaySettings(): ToolExecutionResult {
        return try {
            val intent = Intent(Settings.ACTION_DISPLAY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            ToolExecutionResult(
                success = true,
                outputJson = """{"success":true,"openedDisplaySettings":true}""",
                spokenSummary = "Opened Display settings."
            )
        } catch (t: Throwable) {
            ToolExecutionResult(
                success = false,
                outputJson = """{"success":false,"error":"${t.message ?: "Display settings failed"}"}""",
                spokenSummary = "Could not open Display settings."
            )
        }
    }

    fun buildWriteSettingsPermissionIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}"))

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)

    companion object {
        private const val TAG = "DisplayControlTool"
    }
}
