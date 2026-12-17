package com.friday.assistant.ui.plugins

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.plugins.BuiltInPluginView
import com.friday.assistant.plugins.McpConnectionStatus
import com.friday.assistant.plugins.McpServerConfig
import com.friday.assistant.plugins.McpServerView
import com.friday.assistant.plugins.McpTransportMode
import com.friday.assistant.plugins.PluginHostManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

data class PluginsUiState(
    val builtInPlugins: List<BuiltInPluginView> = emptyList(),
    val mcpServers: List<McpServerView> = emptyList(),
    val totalActiveTools: Int = 0,
    val statusBanner: String? = null
)

@HiltViewModel
class PluginsViewModel @Inject constructor(
    private val pluginHostManager: PluginHostManager
) : ViewModel() {

    private val statusBannerFlow = MutableStateFlow<String?>(null)

    val uiState: StateFlow<PluginsUiState> = combine(
        pluginHostManager.builtInPluginViews,
        pluginHostManager.mcpServerViews,
        statusBannerFlow
    ) { builtIns, mcpServers, banner ->
        val activeBuiltInTools = builtIns.filter { it.enabled }.sumOf { it.tools.size }
        val activeMcpTools = mcpServers.filter { it.config.enabled && it.runtime.status == McpConnectionStatus.CONNECTED }
            .sumOf { it.runtime.tools.size }
        PluginsUiState(
            builtInPlugins = builtIns,
            mcpServers = mcpServers,
            totalActiveTools = activeBuiltInTools + activeMcpTools,
            statusBanner = banner
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = PluginsUiState()
    )

    init {
        pluginHostManager.start()
    }

    fun toggleBuiltInPlugin(pluginId: String, enabled: Boolean) {
        viewModelScope.launch {
            pluginHostManager.setBuiltInPluginEnabled(pluginId, enabled)
            statusBannerFlow.value = if (enabled) "Plugin enabled." else "Plugin disabled."
        }
    }

    fun saveMcpServer(
        editingId: String?,
        name: String,
        endpointUrl: String,
        authHeaderName: String,
        newAuthToken: String,
        clearAuthToken: Boolean,
        transportMode: McpTransportMode,
        defaultRiskLevel: RiskLevel
    ) {
        if (name.isBlank() || endpointUrl.isBlank()) {
            statusBannerFlow.value = "Server name and endpoint URL are required."
            return
        }
        viewModelScope.launch {
            val config = McpServerConfig(
                id = editingId ?: UUID.randomUUID().toString(),
                name = name.trim(),
                endpointUrl = endpointUrl.trim(),
                authHeaderName = authHeaderName.trim().ifBlank { "Authorization" },
                transportMode = transportMode,
                defaultRiskLevel = defaultRiskLevel,
                enabled = true
            )
            val result = pluginHostManager.saveMcpServer(
                config = config,
                newAuthToken = newAuthToken.takeIf { it.isNotBlank() },
                clearAuthToken = clearAuthToken
            )
            statusBannerFlow.value = when (result.status) {
                McpConnectionStatus.CONNECTED ->
                    "Connected to ${config.name} via ${result.transportUsed} (${result.protocolVersion}) — ${result.tools.size} tool(s)."
                McpConnectionStatus.ERROR ->
                    "Saved ${config.name}, but sync failed: ${result.lastError}"
                else -> "Saved ${config.name}."
            }
        }
    }

    fun toggleMcpServer(serverId: String, enabled: Boolean) {
        viewModelScope.launch {
            val state = pluginHostManager.setMcpServerEnabled(serverId, enabled)
            statusBannerFlow.value = when {
                !enabled -> "MCP server disabled."
                state.status == McpConnectionStatus.CONNECTED ->
                    "Synced ${state.tools.size} tool(s) via ${state.transportUsed}."
                else -> "Sync failed: ${state.lastError ?: "Unknown error"}"
            }
        }
    }

    fun refreshMcpServer(serverId: String) {
        viewModelScope.launch {
            val state = pluginHostManager.refreshMcpServer(serverId)
            statusBannerFlow.value = if (state.status == McpConnectionStatus.CONNECTED) {
                "Synced ${state.tools.size} tool(s) (${state.transportUsed}, ${state.protocolVersion})."
            } else {
                "Sync failed: ${state.lastError ?: "Unknown error"}"
            }
        }
    }

    fun deleteMcpServer(serverId: String) {
        viewModelScope.launch {
            pluginHostManager.deleteMcpServer(serverId)
            statusBannerFlow.value = "MCP server removed and encrypted token deleted."
        }
    }

    fun dismissBanner() {
        statusBannerFlow.value = null
    }
}
