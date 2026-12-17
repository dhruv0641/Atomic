package com.friday.assistant.plugins

import com.friday.assistant.core.logging.SecretRedactor
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.FridayTool
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.net.URI

interface FridayPlugin {
    val pluginId: String
    val displayName: String
    val description: String get() = ""
    val version: String get() = "1.0.0"
    val defaultEnabled: Boolean get() = true
    val requiredPermissions: List<String> get() = emptyList()
    fun tools(): List<FridayTool>
}

@Serializable
enum class McpTransportMode(val label: String) {
    AUTO("Auto (Streamable HTTP -> SSE)"),
    STREAMABLE_HTTP("Streamable HTTP (2026-07-28)"),
    LEGACY_SSE("Legacy HTTP+SSE")
}

@Serializable
data class McpServerConfig(
    val id: String,
    val name: String,
    val endpointUrl: String,
    val authHeaderName: String = "Authorization",
    val transportMode: McpTransportMode = McpTransportMode.AUTO,
    val defaultRiskLevel: RiskLevel = RiskLevel.HIGH,
    val enabled: Boolean = true
) {
    fun redactedEndpoint(): String {
        val redacted = SecretRedactor.redact(endpointUrl)
        return try {
            val uri = URI(redacted)
            val scheme = uri.scheme ?: "https"
            val host = uri.host ?: return "[REDACTED_URL]"
            val port = if (uri.port != -1) ":${uri.port}" else ""
            val path = uri.path.orEmpty()
            "$scheme://$host$port$path"
        } catch (_: Exception) {
            "[REDACTED_URL]"
        }
    }
}

@Serializable
data class McpDiscoveredTool(
    val serverId: String,
    val registeredToolName: String,
    val remoteToolName: String,
    val description: String,
    val inputSchema: JsonObject,
    val riskLevel: RiskLevel,
    val readOnlyHint: Boolean = false,
    val destructiveHint: Boolean = false
)

enum class McpConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR
}

data class McpServerRuntimeState(
    val serverId: String,
    val status: McpConnectionStatus = McpConnectionStatus.DISCONNECTED,
    val transportUsed: String? = null,
    val protocolVersion: String? = null,
    val serverInfoName: String? = null,
    val tools: List<McpDiscoveredTool> = emptyList(),
    val lastError: String? = null,
    val lastSyncedAtMs: Long? = null
)

data class BuiltInPluginView(
    val pluginId: String,
    val displayName: String,
    val description: String,
    val version: String,
    val enabled: Boolean,
    val tools: List<FridayTool>
)

data class McpServerView(
    val config: McpServerConfig,
    val hasAuthToken: Boolean,
    val maskedAuthToken: String,
    val runtime: McpServerRuntimeState
)
