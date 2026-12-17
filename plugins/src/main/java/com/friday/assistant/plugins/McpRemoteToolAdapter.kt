package com.friday.assistant.plugins

import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.logging.SecretRedactor
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.core.safety.UntrustedSource
import com.friday.assistant.core.safety.UntrustedText
import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.ToolPreparationResult
import com.friday.assistant.tools.ToolVerificationResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Exposes a discovered Remote MCP tool as a [FridayTool] with:
 * - Default HIGH risk + forced confirmation gate unless explicitly read-only & allowed
 * - All remote outputs redacted via [SecretRedactor] and wrapped in [UntrustedSource.PLUGIN_OUTPUT]
 */
class McpRemoteToolAdapter(
    private val serverConfig: McpServerConfig,
    private val discovered: McpDiscoveredTool,
    private val mcpClient: McpClient,
    private val authTokenProvider: suspend () -> String?,
    private val auditLogger: AuditLogger? = null
) : FridayTool {

    override val name: String = discovered.registeredToolName
    override val description: String =
        "[MCP: ${serverConfig.name}] ${discovered.description} (Output tagged UNTRUSTED_DATA)."
    override val jsonSchema: JsonObject = discovered.inputSchema
    override val riskLevel: RiskLevel = discovered.riskLevel
    override val actionCategory: ActionCategory = if (discovered.destructiveHint) {
        ActionCategory.DELETE
    } else {
        ActionCategory.PLUGIN_TOOL
    }
    override val requiredPermissions: List<String> = emptyList()
    override val timeoutMs: Long = 20_000L

    override suspend fun prepare(args: JsonObject): ToolPreparationResult {
        val requireConfirm = riskLevel == RiskLevel.HIGH || !discovered.readOnlyHint || discovered.destructiveHint
        return if (requireConfirm) {
            ToolPreparationResult(
                readyToConfirmOrExecute = true,
                resolvedArgs = args,
                confirmationSummary = "Run remote MCP tool '${discovered.remoteToolName}' on ${serverConfig.name}",
                readBackPrompt = "Run plugin tool ${discovered.remoteToolName} on ${serverConfig.name}? Say yes or tap Confirm.",
                forceConfirmation = true
            )
        } else {
            ToolPreparationResult(
                readyToConfirmOrExecute = true,
                resolvedArgs = args,
                forceConfirmation = false
            )
        }
    }

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val authToken = authTokenProvider()
        return try {
            val output = mcpClient.callTool(
                config = serverConfig,
                authToken = authToken,
                remoteToolName = discovered.remoteToolName,
                arguments = args
            )
            val redacted = SecretRedactor.redact(output.text, listOfNotNull(authToken))
            val untrusted = UntrustedText.wrap(UntrustedSource.PLUGIN_OUTPUT, redacted)

            auditLogger?.log(
                AuditEvent(
                    category = "MCP",
                    action = discovered.remoteToolName,
                    summary = "Server=${serverConfig.name}, isError=${output.isError}",
                    riskLevel = riskLevel,
                    outcome = if (output.isError) "REMOTE_ERROR" else "SUCCESS"
                )
            )

            val preview = redacted.replace(Regex("\\s+"), " ").take(200)
            val spoken = if (output.isError) {
                "Plugin ${serverConfig.name} returned an error: $preview"
            } else if (preview.isBlank()) {
                "Plugin ${discovered.remoteToolName} finished."
            } else {
                preview
            }

            ToolExecutionResult(
                success = !output.isError,
                outputJson = buildJsonObject {
                    put("success", !output.isError)
                    put("server", serverConfig.name)
                    put("tool", discovered.remoteToolName)
                    put("untrustedContext", untrusted.asQuotedModelContext())
                }.toString(),
                spokenSummary = spoken
            )
        } catch (e: Exception) {
            val safeError = SecretRedactor.redact(e.message ?: "MCP call failed", listOfNotNull(authToken))
            auditLogger?.log(
                AuditEvent(
                    category = "MCP",
                    action = discovered.remoteToolName,
                    summary = "Server=${serverConfig.name}, error=$safeError",
                    riskLevel = riskLevel,
                    outcome = "FAILED"
                )
            )
            ToolExecutionResult(
                success = false,
                outputJson = buildJsonObject {
                    put("success", false)
                    put("error", safeError)
                }.toString(),
                spokenSummary = "Plugin ${discovered.remoteToolName} failed: $safeError"
            )
        }
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)
}
