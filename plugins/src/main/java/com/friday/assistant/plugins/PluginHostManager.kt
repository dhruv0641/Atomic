package com.friday.assistant.plugins

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.logging.SecretRedactor
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.settings.EncryptedKeyVault
import com.friday.assistant.tools.ToolRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

@Singleton
class PluginHostManager @Inject constructor(
    @param:Named("plugins_datastore") private val dataStore: DataStore<Preferences>,
    @param:Named("mcp_vault") private val mcpKeyVault: EncryptedKeyVault,
    builtInPluginsSet: Set<@JvmSuppressWildcards FridayPlugin>,
    private val toolRegistry: ToolRegistry,
    private val mcpClient: McpClient,
    private val auditLogger: AuditLogger
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val started = AtomicBoolean(false)
    private val syncMutex = Mutex()
    private val registeredMcpToolsByServer = ConcurrentHashMap<String, List<String>>()

    private val builtInPlugins: List<FridayPlugin> = builtInPluginsSet
        .sortedBy { it.displayName.lowercase() }

    private val runtimeStates = MutableStateFlow<Map<String, McpServerRuntimeState>>(emptyMap())
    private val tokenRefreshTick = MutableStateFlow(0L)

    private val pluginOverridesFlow = dataStore.data.map { prefs ->
        val raw = prefs[PLUGIN_OVERRIDES_KEY] ?: return@map emptyMap()
        runCatching { json.decodeFromString<Map<String, Boolean>>(raw) }.getOrDefault(emptyMap())
    }

    private val mcpServersFlow = dataStore.data.map { prefs ->
        val raw = prefs[MCP_SERVERS_KEY] ?: return@map emptyList()
        runCatching {
            json.decodeFromString<List<McpServerConfig>>(raw)
                .sortedBy { it.name.lowercase() }
        }.getOrDefault(emptyList())
    }

    val builtInPluginViews: StateFlow<List<BuiltInPluginView>> = pluginOverridesFlow
        .map { overrides ->
            builtInPlugins.map { plugin ->
                val enabled = overrides[plugin.pluginId] ?: plugin.defaultEnabled
                BuiltInPluginView(
                    pluginId = plugin.pluginId,
                    displayName = plugin.displayName,
                    description = plugin.description,
                    version = plugin.version,
                    enabled = enabled,
                    tools = plugin.tools()
                )
            }
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = builtInPlugins.map { plugin ->
                BuiltInPluginView(
                    pluginId = plugin.pluginId,
                    displayName = plugin.displayName,
                    description = plugin.description,
                    version = plugin.version,
                    enabled = plugin.defaultEnabled,
                    tools = plugin.tools()
                )
            }
        )

    val mcpServerViews: StateFlow<List<McpServerView>> = combine(
        mcpServersFlow,
        runtimeStates,
        tokenRefreshTick
    ) { configs, states, _ ->
        val tokens = mcpKeyVault.getAllKeysSnapshot()
        configs.map { cfg ->
            val tok = tokens[cfg.id].orEmpty()
            McpServerView(
                config = cfg,
                hasAuthToken = tok.isNotBlank(),
                maskedAuthToken = SecretRedactor.maskForDisplay(tok),
                runtime = states[cfg.id] ?: McpServerRuntimeState(serverId = cfg.id)
            )
        }
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            syncBuiltInPluginsWithRegistry()
            val configs = mcpServersFlow.first()
            configs.filter { it.enabled }.forEach { cfg ->
                refreshMcpServer(cfg.id)
            }
        }
    }

    suspend fun syncBuiltInPluginsWithRegistry() {
        val overrides = pluginOverridesFlow.first()
        builtInPlugins.forEach { plugin ->
            val enabled = overrides[plugin.pluginId] ?: plugin.defaultEnabled
            if (enabled) {
                plugin.tools().forEach { toolRegistry.registerDynamicTool(it) }
            } else {
                plugin.tools().forEach { toolRegistry.unregisterDynamicTool(it.name) }
            }
        }
    }

    suspend fun setBuiltInPluginEnabled(pluginId: String, enabled: Boolean) {
        val plugin = builtInPlugins.firstOrNull { it.pluginId == pluginId } ?: return
        val current = pluginOverridesFlow.first().toMutableMap()
        current[pluginId] = enabled
        dataStore.edit { prefs ->
            prefs[PLUGIN_OVERRIDES_KEY] = json.encodeToString(current)
        }
        if (enabled) {
            plugin.tools().forEach { toolRegistry.registerDynamicTool(it) }
        } else {
            plugin.tools().forEach { toolRegistry.unregisterDynamicTool(it.name) }
        }
        auditLogger.log(
            AuditEvent(
                category = "PLUGIN",
                action = if (enabled) "BUILTIN_ENABLED" else "BUILTIN_DISABLED",
                summary = "${plugin.displayName} (${plugin.tools().size} tool(s))",
                riskLevel = RiskLevel.LOW,
                outcome = "SUCCESS"
            )
        )
    }

    suspend fun saveMcpServer(
        config: McpServerConfig,
        newAuthToken: String?,
        clearAuthToken: Boolean = false
    ): McpServerRuntimeState {
        val sanitized = config.copy(
            name = config.name.trim(),
            endpointUrl = stripSensitiveQueryParams(config.endpointUrl.trim()),
            authHeaderName = config.authHeaderName.trim().ifBlank { "Authorization" }
        )
        val existing = mcpServersFlow.first()
        val isUpdate = existing.any { it.id == sanitized.id }
        val updated = existing.filterNot { it.id == sanitized.id } + sanitized
        dataStore.edit { prefs ->
            prefs[MCP_SERVERS_KEY] = json.encodeToString(updated)
        }
        if (clearAuthToken) {
            mcpKeyVault.removeKey(sanitized.id)
            tokenRefreshTick.value += 1
        } else if (!newAuthToken.isNullOrBlank()) {
            mcpKeyVault.putKey(sanitized.id, newAuthToken.trim())
            tokenRefreshTick.value += 1
        }

        auditLogger.log(
            AuditEvent(
                category = "MCP",
                action = if (isUpdate) "SERVER_UPDATED" else "SERVER_ADDED",
                summary = "${sanitized.name} (${sanitized.redactedEndpoint()}) risk=${sanitized.defaultRiskLevel}",
                riskLevel = RiskLevel.LOW,
                outcome = "SUCCESS"
            )
        )

        return if (sanitized.enabled) {
            refreshMcpServer(sanitized.id)
        } else {
            unregisterServerTools(sanitized.id)
            mcpClient.disconnect(sanitized.id)
            val state = McpServerRuntimeState(
                serverId = sanitized.id,
                status = McpConnectionStatus.DISCONNECTED
            )
            updateRuntimeState(sanitized.id, state)
            state
        }
    }

    suspend fun setMcpServerEnabled(serverId: String, enabled: Boolean): McpServerRuntimeState {
        val existing = mcpServersFlow.first()
        val updated = existing.map {
            if (it.id == serverId) it.copy(enabled = enabled) else it
        }
        dataStore.edit { prefs ->
            prefs[MCP_SERVERS_KEY] = json.encodeToString(updated)
        }
        auditLogger.log(
            AuditEvent(
                category = "MCP",
                action = if (enabled) "SERVER_ENABLED" else "SERVER_DISABLED",
                summary = "MCP server $serverId enabled=$enabled",
                riskLevel = RiskLevel.LOW,
                outcome = "SUCCESS"
            )
        )
        return if (enabled) {
            refreshMcpServer(serverId)
        } else {
            unregisterServerTools(serverId)
            mcpClient.disconnect(serverId)
            val state = McpServerRuntimeState(serverId = serverId, status = McpConnectionStatus.DISCONNECTED)
            updateRuntimeState(serverId, state)
            state
        }
    }

    suspend fun refreshMcpServer(serverId: String): McpServerRuntimeState = syncMutex.withLock {
        val config = mcpServersFlow.first().firstOrNull { it.id == serverId }
            ?: return@withLock McpServerRuntimeState(
                serverId = serverId,
                status = McpConnectionStatus.ERROR,
                lastError = "Server config not found"
            )

        if (!config.enabled) {
            unregisterServerTools(serverId)
            mcpClient.disconnect(serverId)
            val disabledState = McpServerRuntimeState(
                serverId = serverId,
                status = McpConnectionStatus.DISCONNECTED
            )
            updateRuntimeState(serverId, disabledState)
            return@withLock disabledState
        }

        updateRuntimeState(
            serverId,
            (runtimeStates.value[serverId] ?: McpServerRuntimeState(serverId = serverId))
                .copy(status = McpConnectionStatus.CONNECTING, lastError = null)
        )

        val token = mcpKeyVault.getKey(serverId)
        return try {
            val snapshot = mcpClient.connectAndDiscoverTools(config, token)
            unregisterServerTools(serverId)
            val adapters = snapshot.tools.map { discovered ->
                McpRemoteToolAdapter(
                    serverConfig = config,
                    discovered = discovered,
                    mcpClient = mcpClient,
                    authTokenProvider = { mcpKeyVault.getKey(config.id) },
                    auditLogger = auditLogger
                )
            }
            adapters.forEach { toolRegistry.registerDynamicTool(it) }
            registeredMcpToolsByServer[serverId] = adapters.map { it.name }

            val connectedState = McpServerRuntimeState(
                serverId = serverId,
                status = McpConnectionStatus.CONNECTED,
                transportUsed = snapshot.transportUsed,
                protocolVersion = snapshot.protocolVersion,
                serverInfoName = snapshot.serverInfoName,
                tools = snapshot.tools,
                lastError = null,
                lastSyncedAtMs = System.currentTimeMillis()
            )
            updateRuntimeState(serverId, connectedState)
            SafeLog.i(
                TAG,
                "MCP connected: ${config.name} via ${snapshot.transportUsed} (${snapshot.protocolVersion}), ${snapshot.tools.size} tool(s)"
            )
            auditLogger.log(
                AuditEvent(
                    category = "MCP",
                    action = "SERVER_SYNCED",
                    summary = "${config.name}: ${snapshot.transportUsed} (${snapshot.protocolVersion}), ${snapshot.tools.size} tool(s)",
                    riskLevel = RiskLevel.READ,
                    outcome = "SUCCESS"
                )
            )
            connectedState
        } catch (e: Exception) {
            unregisterServerTools(serverId)
            val safeError = SecretRedactor.redact(
                e.message ?: "Connection failed",
                listOfNotNull(token)
            )
            val errorState = McpServerRuntimeState(
                serverId = serverId,
                status = McpConnectionStatus.ERROR,
                lastError = safeError
            )
            updateRuntimeState(serverId, errorState)
            SafeLog.w(TAG, "MCP sync failed for ${config.name}: $safeError")
            auditLogger.log(
                AuditEvent(
                    category = "MCP",
                    action = "SERVER_SYNC_FAILED",
                    summary = "${config.name}: $safeError",
                    riskLevel = RiskLevel.LOW,
                    outcome = "FAILED"
                )
            )
            errorState
        }
    }

    suspend fun deleteMcpServer(serverId: String) {
        val existing = mcpServersFlow.first()
        val target = existing.firstOrNull { it.id == serverId }
        val updated = existing.filterNot { it.id == serverId }
        dataStore.edit { prefs ->
            prefs[MCP_SERVERS_KEY] = json.encodeToString(updated)
        }
        mcpKeyVault.removeKey(serverId)
        tokenRefreshTick.value += 1
        unregisterServerTools(serverId)
        mcpClient.disconnect(serverId)
        runtimeStates.value = runtimeStates.value - serverId
        auditLogger.log(
            AuditEvent(
                category = "MCP",
                action = "SERVER_DELETED",
                summary = target?.name ?: serverId,
                riskLevel = RiskLevel.HIGH,
                outcome = "SUCCESS"
            )
        )
    }

    private fun unregisterServerTools(serverId: String) {
        registeredMcpToolsByServer.remove(serverId)?.forEach { toolName ->
            toolRegistry.unregisterDynamicTool(toolName)
        }
    }

    private fun updateRuntimeState(serverId: String, state: McpServerRuntimeState) {
        runtimeStates.value = runtimeStates.value + (serverId to state)
    }

    private fun stripSensitiveQueryParams(url: String): String {
        val qIdx = url.indexOf('?')
        if (qIdx == -1) return url
        val query = url.substring(qIdx + 1)
        return if (query.contains("key=", ignoreCase = true) ||
            query.contains("token=", ignoreCase = true) ||
            query.contains("secret=", ignoreCase = true)
        ) {
            url.substring(0, qIdx)
        } else {
            url
        }
    }

    companion object {
        private const val TAG = "PluginHostManager"
        private val PLUGIN_OVERRIDES_KEY = stringPreferencesKey("builtin_plugin_overrides_json")
        private val MCP_SERVERS_KEY = stringPreferencesKey("mcp_servers_json")
    }
}
