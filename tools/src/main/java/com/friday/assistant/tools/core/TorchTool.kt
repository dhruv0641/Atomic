package com.friday.assistant.tools.core

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.ToolVerificationResult
import com.friday.assistant.tools.bool
import com.friday.assistant.tools.boolProp
import com.friday.assistant.tools.objectSchema
import com.friday.assistant.tools.str
import com.friday.assistant.tools.stringProp
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TorchTool @Inject constructor(
    @ApplicationContext private val context: Context
) : FridayTool {

    override val name: String = "set_torch"
    override val description: String = "Turn the phone flashlight/torch on, off, or toggle it."
    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "action" to stringProp("Action: on, off, or toggle", listOf("on", "off", "toggle")),
            "enabled" to boolProp("Optional boolean override: true for on, false for off")
        )
    )
    override val riskLevel: RiskLevel = RiskLevel.LOW
    override val actionCategory: ActionCategory = ActionCategory.DEVICE_CONTROL
    override val requiredPermissions: List<String> = emptyList()
    override val timeoutMs: Long = 3_000L

    private val cameraManager: CameraManager? by lazy {
        context.getSystemService(CameraManager::class.java)
    }
    private val currentTorchOn = AtomicBoolean(false)
    @Volatile
    private var lastRequestedState: Boolean? = null
    private var callbackRegistered = false

    private fun ensureTorchCallback(targetCameraId: String) {
        if (callbackRegistered) return
        val cm = cameraManager ?: return
        runCatching {
            cm.registerTorchCallback(
                object : CameraManager.TorchCallback() {
                    override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                        if (cameraId == targetCameraId) {
                            currentTorchOn.set(enabled)
                        }
                    }
                },
                Handler(Looper.getMainLooper())
            )
            callbackRegistered = true
        }
    }

    private fun findFlashCameraId(): String? {
        val cm = cameraManager ?: return null
        val ids = cm.cameraIdList
        return ids.firstOrNull { id ->
            val chars = cm.getCameraCharacteristics(id)
            val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            val facing = chars.get(CameraCharacteristics.LENS_FACING)
            hasFlash && facing == CameraCharacteristics.LENS_FACING_BACK
        } ?: ids.firstOrNull { id ->
            cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
    }

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val cm = cameraManager ?: return ToolExecutionResult(
            success = false,
            outputJson = """{"success":false,"error":"CameraManager unavailable"}""",
            spokenSummary = "Camera flashlight service is unavailable."
        )
        val cameraId = runCatching { findFlashCameraId() }.getOrNull()
            ?: return ToolExecutionResult(
                success = false,
                outputJson = """{"success":false,"error":"No flashlight hardware found"}""",
                spokenSummary = "No flashlight hardware was found on this device."
            )

        ensureTorchCallback(cameraId)

        val explicitEnabled = args.bool("enabled")
        val action = args.str("action")?.lowercase()
        val targetOn = explicitEnabled ?: when (action) {
            "on" -> true
            "off" -> false
            else -> !currentTorchOn.get()
        }

        return try {
            cm.setTorchMode(cameraId, targetOn)
            currentTorchOn.set(targetOn)
            lastRequestedState = targetOn
            val stateLabel = if (targetOn) "on" else "off"
            ToolExecutionResult(
                success = true,
                outputJson = buildJsonObject {
                    put("success", true)
                    put("torchEnabled", targetOn)
                    put("cameraId", cameraId)
                }.toString(),
                spokenSummary = "Flashlight turned $stateLabel."
            )
        } catch (t: Throwable) {
            SafeLog.e(TAG, "Failed to set torch mode", t)
            ToolExecutionResult(
                success = false,
                outputJson = buildJsonObject {
                    put("success", false)
                    put("error", t.message ?: "Torch error")
                }.toString(),
                spokenSummary = "Could not toggle flashlight: ${t.message ?: "error"}."
            )
        }
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult {
        if (!result.success) return ToolVerificationResult(false, "Torch execution failed")
        val expected = lastRequestedState
        val verified = expected == null || currentTorchOn.get() == expected
        return ToolVerificationResult(
            verified = verified,
            detail = "torchEnabled=${currentTorchOn.get()}"
        )
    }

    companion object {
        private const val TAG = "TorchTool"
    }
}
