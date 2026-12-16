package com.friday.assistant.plugins

import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.FridayTool
import kotlinx.serialization.Serializable

interface FridayPlugin {
    val pluginId: String
    val displayName: String
    fun tools(): List<FridayTool>
}

@Serializable
data class McpServerConfig(
    val id: String,
    val name: String,
    val endpointUrl: String,
    val defaultRiskLevel: RiskLevel = RiskLevel.HIGH,
    val enabled: Boolean = true
)
