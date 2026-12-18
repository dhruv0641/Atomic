package com.friday.assistant.tools

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.friday.assistant.core.orchestration.ResourceLock
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.ConfirmationPolicy
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.settings.ConfirmationRules
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject
import javax.inject.Singleton

enum class CapabilityAvailability {
    AVAILABLE,
    MISSING_PERMISSION,
    MISSING_APP,
    UNSUPPORTED_OS
}

data class CapabilityMetadata(
    val capabilityId: String,
    val description: String,
    val domain: String,
    val supportedAndroidVersions: String,
    val availability: CapabilityAvailability,
    val missingPermissions: List<String>,
    val requiredPermissions: List<String>,
    val requiredApplication: List<String>,
    val requiredAccount: Boolean,
    val inputSchema: JsonObject,
    val outputSchema: String,
    val riskClassification: RiskLevel,
    val actionCategory: ActionCategory,
    val offlineAvailable: Boolean,
    val confirmationRequirements: String,
    val executionStrategy: String,
    val verificationStrategy: String,
    val fallbackStrategy: String?,
    val knownLimitations: List<String>,
    val idempotent: Boolean,
    val resourceLocks: Set<ResourceLock>,
    val timeoutMs: Long
)

data class ArgumentValidationResult(
    val valid: Boolean,
    val errors: List<String> = emptyList()
)

/**
 * Unified central capability registry (P3-2, MASTER_IMPLEMENTATION §12).
 * Indexes local tools, built-in plugins, and dynamic MCP tools registered in [ToolRegistry],
 * computing live OS/permission/application availability and validating schemas deterministically.
 */
@Singleton
class CapabilityRegistry private constructor(
    private val context: Context?,
    private val toolRegistry: ToolRegistry,
    @Suppress("UNUSED_PARAMETER") marker: Boolean
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        toolRegistry: ToolRegistry
    ) : this(context = context, toolRegistry = toolRegistry, marker = true)

    constructor(toolRegistry: ToolRegistry) : this(context = null, toolRegistry = toolRegistry, marker = true)

    fun allCapabilities(confirmationRules: ConfirmationRules = ConfirmationRules()): List<CapabilityMetadata> =
        toolRegistry.allTools().map { buildMetadata(it, confirmationRules) }

    fun findCapability(
        capabilityId: String,
        confirmationRules: ConfirmationRules = ConfirmationRules()
    ): CapabilityMetadata? = toolRegistry.findTool(capabilityId)?.let {
        buildMetadata(it, confirmationRules)
    }

    fun findTool(capabilityId: String): FridayTool? = toolRegistry.findTool(capabilityId)

    fun validateArguments(capabilityId: String, args: JsonObject): ArgumentValidationResult {
        val tool = toolRegistry.findTool(capabilityId)
            ?: return ArgumentValidationResult(
                valid = false,
                errors = listOf("Capability '$capabilityId' is not registered")
            )
        val errors = mutableListOf<String>()
        val schema = tool.jsonSchema

        val requiredKeys = (schema["required"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.content }
            .orEmpty()
        for (reqKey in requiredKeys) {
            val value = args[reqKey]
            val missing = value == null ||
                (value is JsonPrimitive && value.isString && value.content.isBlank())
            if (missing) {
                errors += "Missing required argument '$reqKey'"
            }
        }

        val properties = runCatching { schema["properties"]?.jsonObject }.getOrNull()
        if (properties != null) {
            for ((argKey, argVal) in args.entries) {
                val propSpec = runCatching { properties[argKey]?.jsonObject }.getOrNull() ?: continue
                val expectedType = runCatching { propSpec["type"]?.jsonPrimitive?.content }.getOrNull()
                if (expectedType == "integer" && argVal is JsonPrimitive && argVal.content.toLongOrNull() == null) {
                    errors += "Argument '$argKey' must be an integer"
                } else if (expectedType == "number" && argVal is JsonPrimitive && argVal.content.toDoubleOrNull() == null) {
                    errors += "Argument '$argKey' must be a number"
                } else if (expectedType == "boolean" && argVal is JsonPrimitive &&
                    argVal.content.lowercase() !in setOf("true", "false")
                ) {
                    errors += "Argument '$argKey' must be a boolean"
                }
            }
        }
        return ArgumentValidationResult(valid = errors.isEmpty(), errors = errors)
    }

    fun selectCapabilitiesForGoal(
        goalText: String,
        offlineOnly: Boolean = false
    ): List<CapabilityMetadata> {
        val tokens = goalText.lowercase()
            .split(Regex("[^a-z0-9_]+"))
            .filter { it.length >= 3 }
            .toSet()
        return allCapabilities()
            .filter { cap -> !offlineOnly || cap.offlineAvailable }
            .sortedByDescending { cap ->
                val haystack = "${cap.capabilityId} ${cap.description} ${cap.domain}".lowercase()
                tokens.count { token -> haystack.contains(token) }
            }
    }

    private fun buildMetadata(
        tool: FridayTool,
        rules: ConfirmationRules
    ): CapabilityMetadata {
        val sdkOk = Build.VERSION.SDK_INT >= tool.supportedMinSdk
        val missingPerms = if (context != null) {
            tool.requiredPermissions.filter { perm ->
                ContextCompat.checkSelfPermission(context, perm) != PackageManager.PERMISSION_GRANTED
            }
        } else {
            emptyList()
        }
        val missingApps = if (context != null && tool.requiredAppPackages.isNotEmpty()) {
            val anyInstalled = tool.requiredAppPackages.any { pkg -> isPackageInstalled(context, pkg) }
            if (anyInstalled) emptyList() else tool.requiredAppPackages
        } else {
            emptyList()
        }

        val availability = when {
            !sdkOk -> CapabilityAvailability.UNSUPPORTED_OS
            missingPerms.isNotEmpty() -> CapabilityAvailability.MISSING_PERMISSION
            missingApps.isNotEmpty() -> CapabilityAvailability.MISSING_APP
            else -> CapabilityAvailability.AVAILABLE
        }

        val needsConfirm = ConfirmationPolicy.requiresConfirmation(
            category = tool.actionCategory,
            riskLevel = tool.riskLevel,
            confirmCalls = rules.confirmCalls,
            confirmMessages = rules.confirmMessages,
            confirmPosts = rules.confirmPosts,
            confirmDeletes = rules.confirmDeletes
        )
        val confirmationSummary = when {
            !needsConfirm -> "None (auto-authorized)"
            rules.requireBiometricForSensitiveActions && tool.riskLevel == RiskLevel.HIGH ->
                "Explicit confirmation + biometric/credential lock"
            else -> "Explicit user confirmation after read-back"
        }

        return CapabilityMetadata(
            capabilityId = tool.capabilityId,
            description = tool.description,
            domain = tool.domain,
            supportedAndroidVersions = "Android SDK ${tool.supportedMinSdk}+",
            availability = availability,
            missingPermissions = missingPerms,
            requiredPermissions = tool.requiredPermissions,
            requiredApplication = tool.requiredAppPackages,
            requiredAccount = tool.requiresAccount,
            inputSchema = tool.jsonSchema,
            outputSchema = tool.outputSchemaDescription,
            riskClassification = tool.riskLevel,
            actionCategory = tool.actionCategory,
            offlineAvailable = tool.offlineCapable,
            confirmationRequirements = confirmationSummary,
            executionStrategy = tool.executionStrategy,
            verificationStrategy = tool.verificationStrategy,
            fallbackStrategy = tool.fallbackCapabilityId,
            knownLimitations = tool.knownLimitations,
            idempotent = tool.idempotent,
            resourceLocks = tool.resourceLocks,
            timeoutMs = tool.timeoutMs
        )
    }

    private fun isPackageInstalled(ctx: Context, packageName: String): Boolean =
        runCatching {
            ctx.packageManager.getPackageInfo(packageName, 0)
            true
        }.getOrDefault(false)
}
