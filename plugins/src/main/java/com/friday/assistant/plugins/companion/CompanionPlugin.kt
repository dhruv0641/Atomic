package com.friday.assistant.plugins.companion

import com.friday.assistant.core.companion.CompanionCapability
import com.friday.assistant.core.companion.CompanionSecurity
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.plugins.FridayPlugin
import com.friday.assistant.settings.SettingsRepository
import com.friday.assistant.tools.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Integrates allowlisted Dell G15 companion actions into Friday's CapabilityRegistry
 * and AuthorizationEngine (P9-5). No arbitrary shell capability is ever exposed.
 */
@Singleton
class CompanionPlugin @Inject constructor(
    private val client: CompanionClient,
    private val pairingStore: CompanionPairingStore,
    private val settingsRepository: SettingsRepository
) : FridayPlugin {

    override val pluginId: String = "builtin.companion_pc"
    override val displayName: String = "Companion PC (Dell G15)"
    override val description: String = "Secure paired LAN controls (status, allowlisted apps/tasks, sandboxed files, WOL, lock, confirmed shutdown)."
    override val version: String = "1.0.0"
    override val defaultEnabled: Boolean = true
    override val requiredPermissions: List<String> = listOf("android.permission.ACCESS_LOCAL_NETWORK")

    private val cachedTools: List<FridayTool> by lazy {
        listOf(
            CompanionTool(
                name = "companion_status",
                description = "Check paired Dell G15 companion PC status (CPU, RAM, battery, online state).",
                capability = CompanionCapability.STATUS,
                riskLevel = RiskLevel.READ,
                schema = objectSchema(emptyMap(), emptyList()),
                client = client,
                pairingStore = pairingStore,
                settingsRepository = settingsRepository
            ),
            CompanionTool(
                name = "companion_file_list",
                description = "List files inside a relative path in the companion PC sandbox directory.",
                capability = CompanionCapability.FILE_LIST,
                riskLevel = RiskLevel.READ,
                schema = objectSchema(
                    mapOf("path" to stringProp("Optional relative folder path (no '..' or absolute paths)")),
                    emptyList()
                ),
                client = client,
                pairingStore = pairingStore,
                settingsRepository = settingsRepository
            ),
            CompanionTool(
                name = "companion_open_app",
                description = "Launch a pre-allowlisted desktop app on the paired companion PC.",
                capability = CompanionCapability.OPEN_APP,
                riskLevel = RiskLevel.HIGH,
                schema = objectSchema(
                    mapOf("appId" to stringProp("Allowlisted app identifier configured on Dell G15")),
                    listOf("appId")
                ),
                client = client,
                pairingStore = pairingStore,
                settingsRepository = settingsRepository
            ),
            CompanionTool(
                name = "companion_run_task",
                description = "Run a pre-registered named project task on the paired companion PC (requires confirmation).",
                capability = CompanionCapability.RUN_PROJECT_TASK,
                riskLevel = RiskLevel.HIGH,
                schema = objectSchema(
                    mapOf("taskId" to stringProp("Registered project task ID on Dell G15")),
                    listOf("taskId")
                ),
                client = client,
                pairingStore = pairingStore,
                settingsRepository = settingsRepository
            ),
            CompanionTool(
                name = "companion_wake",
                description = "Send a Wake-on-LAN magic packet to the paired companion PC.",
                capability = CompanionCapability.WAKE_ON_LAN,
                riskLevel = RiskLevel.LOW,
                schema = objectSchema(emptyMap(), emptyList()),
                client = client,
                pairingStore = pairingStore,
                settingsRepository = settingsRepository
            ),
            CompanionTool(
                name = "companion_lock",
                description = "Lock the paired companion PC desktop session.",
                capability = CompanionCapability.LOCK_SCREEN,
                riskLevel = RiskLevel.HIGH,
                schema = objectSchema(emptyMap(), emptyList()),
                client = client,
                pairingStore = pairingStore,
                settingsRepository = settingsRepository
            ),
            CompanionTool(
                name = "companion_shutdown",
                description = "Shut down the paired companion PC after explicit confirmation.",
                capability = CompanionCapability.SHUTDOWN,
                riskLevel = RiskLevel.HIGH,
                schema = objectSchema(emptyMap(), emptyList()),
                client = client,
                pairingStore = pairingStore,
                settingsRepository = settingsRepository
            )
        )
    }

    override fun tools(): List<FridayTool> = cachedTools
}

private class CompanionTool(
    override val name: String,
    override val description: String,
    private val capability: CompanionCapability,
    override val riskLevel: RiskLevel,
    schema: JsonObject,
    private val client: CompanionClient,
    private val pairingStore: CompanionPairingStore,
    private val settingsRepository: SettingsRepository
) : FridayTool {

    override val jsonSchema: JsonObject = schema
    override val actionCategory: ActionCategory = ActionCategory.PLUGIN_TOOL
    override val requiredPermissions: List<String> = emptyList()
    override val timeoutMs: Long = 20_000L

    override suspend fun prepare(args: JsonObject): ToolPreparationResult {
        val deviceName = pairingStore.load()?.deviceName ?: "unpaired PC"
        val target = args.str("appId") ?: args.str("taskId") ?: args.str("path") ?: deviceName
        return ToolPreparationResult(
            readyToConfirmOrExecute = true,
            resolvedArgs = args,
            confirmationSummary = "${capability.name} on $deviceName ($target)",
            forceConfirmation = capability.requiresConfirmation
        )
    }

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val privateMode = settingsRepository.settings.first().privateMode
        if (privateMode) {
            return errorResult("Private Mode blocks companion PC actions.")
        }
        val bundle = pairingStore.load()
            ?: return errorResult("No companion PC is paired. Pair Dell G15 in Settings → Companion PC.")

        if (capability == CompanionCapability.FILE_LIST) {
            val relPath = args.str("path").orEmpty().trim()
            if (relPath.isNotEmpty()) {
                val pathErr = CompanionSecurity.validateRelativePath(relPath)
                if (pathErr != null) return errorResult(pathErr)
            }
        }

        return when (val res = client.sendCommand(bundle, capability, args.toString(), privateMode = false)) {
            is CompanionResult.Success -> ToolExecutionResult(
                success = res.response.ok,
                outputJson = buildJsonObject {
                    put("ok", res.response.ok)
                    put("device", bundle.deviceName)
                    put("capability", capability.name)
                    put("message", res.response.message)
                    put("payload", res.response.payloadJson)
                }.toString(),
                spokenSummary = res.response.message
            )
            is CompanionResult.Offline -> ToolExecutionResult(
                success = false,
                outputJson = buildJsonObject {
                    put("ok", false)
                    put("offline", true)
                    put("error", res.reason)
                }.toString(),
                spokenSummary = res.reason
            )
            is CompanionResult.Rejected -> errorResult(res.reason)
        }
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)

    private fun errorResult(message: String): ToolExecutionResult = ToolExecutionResult(
        success = false,
        outputJson = buildJsonObject {
            put("ok", false)
            put("error", message)
        }.toString(),
        spokenSummary = message
    )
}
