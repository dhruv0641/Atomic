package com.friday.assistant.tools

import com.friday.assistant.core.orchestration.ResourceLock
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import kotlinx.serialization.json.JsonObject

data class ToolCandidate(
    val id: String,
    val displayTitle: String,
    val subtitle: String,
    val patchedArgs: JsonObject
)

data class ToolPreparationResult(
    val readyToConfirmOrExecute: Boolean,
    val resolvedArgs: JsonObject,
    val confirmationSummary: String? = null,
    val readBackPrompt: String? = null,
    val candidates: List<ToolCandidate> = emptyList(),
    val failureMessage: String? = null,
    val forceConfirmation: Boolean = false
)

data class ToolExecutionResult(
    val success: Boolean,
    val outputJson: String,
    val spokenSummary: String
)

data class ToolVerificationResult(
    val verified: Boolean,
    val detail: String
)

interface FridayTool {
    val name: String
    val description: String
    val jsonSchema: JsonObject
    val riskLevel: RiskLevel
    val actionCategory: ActionCategory
    val requiredPermissions: List<String>
    val timeoutMs: Long

    val capabilityId: String get() = name
    val domain: String
        get() = when (actionCategory) {
            ActionCategory.READ_INFO -> if (name.contains("memory", ignoreCase = true)) "Memory" else "Device"
            ActionCategory.DEVICE_CONTROL -> "Device"
            ActionCategory.CALL, ActionCategory.SEND_MESSAGE -> "Communication"
            ActionCategory.POST_SOCIAL -> "Communication"
            ActionCategory.DELETE -> if (name.contains("memory", ignoreCase = true)) "Memory" else "Device"
            ActionCategory.INSTALL, ActionCategory.CHANGE_ACCOUNT -> "Security"
            ActionCategory.SCREEN_STEP -> "Device"
            ActionCategory.PLUGIN_TOOL -> "Plugin"
        }
    val supportedMinSdk: Int get() = 35
    val requiredAppPackages: List<String> get() = emptyList()
    val allowsDegradedPermissionExecution: Boolean get() = false
    val requiresAccount: Boolean get() = false
    val offlineCapable: Boolean get() = actionCategory != ActionCategory.PLUGIN_TOOL || name.startsWith("plugin_")
    val idempotent: Boolean
        get() = riskLevel == RiskLevel.READ || name in setOf(
            "set_torch",
            "control_volume",
            "open_app",
            "screen_control",
            "navigate_to"
        )
    val resourceLocks: Set<ResourceLock>
        get() = when (actionCategory) {
            ActionCategory.SCREEN_STEP -> setOf(ResourceLock.SCREEN_FOCUS)
            ActionCategory.CALL -> setOf(ResourceLock.MICROPHONE, ResourceLock.AUDIO_PLAYBACK)
            else -> emptySet()
        }
    val executionStrategy: String get() = "android_api"
    val verificationStrategy: String get() = "post_execution_verify"
    val fallbackCapabilityId: String? get() = null
    val knownLimitations: List<String> get() = emptyList()
    val outputSchemaDescription: String
        get() = "JSON object with boolean 'success' and optional result/spokenSummary/error fields"

    /**
     * Resolves entity references (e.g. contacts), checks disambiguation, and prepares exact
     * read-back text before ConfirmationPolicy or [execute] runs.
     */
    suspend fun prepare(args: JsonObject): ToolPreparationResult =
        ToolPreparationResult(
            readyToConfirmOrExecute = true,
            resolvedArgs = args
        )

    suspend fun execute(args: JsonObject): ToolExecutionResult
    suspend fun verify(result: ToolExecutionResult): ToolVerificationResult
}
