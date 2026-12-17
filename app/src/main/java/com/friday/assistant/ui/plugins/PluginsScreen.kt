package com.friday.assistant.ui.plugins

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.plugins.BuiltInPluginView
import com.friday.assistant.plugins.McpConnectionStatus
import com.friday.assistant.plugins.McpServerView
import com.friday.assistant.plugins.McpTransportMode
import com.friday.assistant.ui.theme.FridayAmber
import com.friday.assistant.ui.theme.FridayCyan
import com.friday.assistant.ui.theme.FridayGreen
import com.friday.assistant.ui.theme.FridayRed

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PluginsScreen(
    viewModel: PluginsViewModel,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    var showMcpDialog by remember { mutableStateOf(false) }
    var editingServer by remember { mutableStateOf<McpServerView?>(null) }
    var deleteCandidate by remember { mutableStateOf<McpServerView?>(null) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Plugins & MCP",
                    style = MaterialTheme.typography.titleLarge
                )
                Text(
                    text = "${state.totalActiveTools} plugin tool(s) active • Outputs untrusted by default",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedButton(
                onClick = {
                    editingServer = null
                    showMcpDialog = true
                }
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(" Add MCP")
            }
        }

        state.statusBanner?.let { banner ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = banner,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = viewModel::dismissBanner) {
                        Text("OK")
                    }
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Text(
                    text = "Built-in Kotlin Plugins (${state.builtInPlugins.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }

            items(state.builtInPlugins, key = { it.pluginId }) { plugin ->
                BuiltInPluginCard(
                    plugin = plugin,
                    onToggle = { enabled -> viewModel.toggleBuiltInPlugin(plugin.pluginId, enabled) }
                )
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Remote MCP Servers (${state.mcpServers.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Spec 2026-07-28 + SSE",
                        style = MaterialTheme.typography.labelSmall,
                        color = FridayCyan
                    )
                }
            }

            if (state.mcpServers.isEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "No Remote MCP Servers Configured",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Tap Add MCP to connect a Streamable HTTP (2026-07-28) or Legacy HTTP+SSE server. Auth tokens stay in AES-256-GCM Keystore storage, all MCP tools default to HIGH risk confirmation, and all responses are tagged UNTRUSTED_DATA.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(state.mcpServers, key = { it.config.id }) { server ->
                    McpServerCard(
                        server = server,
                        onToggle = { enabled -> viewModel.toggleMcpServer(server.config.id, enabled) },
                        onRefresh = { viewModel.refreshMcpServer(server.config.id) },
                        onEdit = {
                            editingServer = server
                            showMcpDialog = true
                        },
                        onDelete = { deleteCandidate = server }
                    )
                }
            }
        }
    }

    if (showMcpDialog) {
        McpServerEditorDialog(
            initial = editingServer,
            onDismiss = { showMcpDialog = false },
            onSave = { name, url, authHeader, authToken, clearToken, transport, risk ->
                viewModel.saveMcpServer(
                    editingId = editingServer?.config?.id,
                    name = name,
                    endpointUrl = url,
                    authHeaderName = authHeader,
                    newAuthToken = authToken,
                    clearAuthToken = clearToken,
                    transportMode = transport,
                    defaultRiskLevel = risk
                )
                showMcpDialog = false
            }
        )
    }

    deleteCandidate?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text("Remove MCP Server?") },
            text = { Text("Remove '${target.config.name}' and delete its encrypted auth token?") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteMcpServer(target.config.id)
                        deleteCandidate = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = FridayRed)
                ) {
                    Text("Remove")
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BuiltInPluginCard(
    plugin: BuiltInPluginView,
    onToggle: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Extension,
                        contentDescription = null,
                        tint = if (plugin.enabled) FridayCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = "${plugin.displayName} v${plugin.version}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = plugin.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Switch(
                    checked = plugin.enabled,
                    onCheckedChange = onToggle
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                plugin.tools.forEach { tool ->
                    RiskBadgeChip(
                        label = tool.name,
                        riskLevel = tool.riskLevel
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun McpServerCard(
    server: McpServerView,
    onToggle: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val statusColor = when (server.runtime.status) {
        McpConnectionStatus.CONNECTED -> FridayGreen
        McpConnectionStatus.CONNECTING -> FridayAmber
        McpConnectionStatus.ERROR -> FridayRed
        McpConnectionStatus.DISCONNECTED -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Cloud,
                        contentDescription = null,
                        tint = statusColor,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = server.config.name,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = server.config.redactedEndpoint(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Switch(
                    checked = server.config.enabled,
                    onCheckedChange = onToggle
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = statusColor.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = server.runtime.status.name,
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }

                server.runtime.transportUsed?.let { transport ->
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = FridayCyan.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = "$transport • ${server.runtime.protocolVersion ?: ""}",
                            style = MaterialTheme.typography.labelSmall,
                            color = FridayCyan,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }

                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(12.dp))
                        Text(
                            text = "${server.config.authHeaderName}: ${server.maskedAuthToken}",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }

                RiskBadgeChip(
                    label = "Default: ${server.config.defaultRiskLevel.name}",
                    riskLevel = server.config.defaultRiskLevel
                )
            }

            server.runtime.lastError?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = FridayRed
                )
            }

            if (server.runtime.tools.isNotEmpty()) {
                Text(
                    text = "Discovered Tools (${server.runtime.tools.size}):",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    server.runtime.tools.forEach { tool ->
                        RiskBadgeChip(
                            label = tool.remoteToolName,
                            riskLevel = tool.riskLevel
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(
                    onClick = onRefresh,
                    enabled = server.config.enabled
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(" Sync / Test")
                }
                IconButton(onClick = onEdit) {
                    Icon(Icons.Rounded.Edit, contentDescription = "Edit MCP server")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Rounded.Delete, contentDescription = "Delete MCP server", tint = FridayRed)
                }
            }
        }
    }
}

@Composable
private fun RiskBadgeChip(
    label: String,
    riskLevel: RiskLevel
) {
    val badgeColor = when (riskLevel) {
        RiskLevel.HIGH -> FridayAmber
        RiskLevel.LOW -> FridayCyan
        RiskLevel.READ -> FridayGreen
    }
    Surface(
        shape = MaterialTheme.shapes.small,
        color = badgeColor.copy(alpha = 0.14f)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Security,
                contentDescription = null,
                tint = badgeColor,
                modifier = Modifier.size(12.dp)
            )
            Text(
                text = "$label (${riskLevel.name})",
                style = MaterialTheme.typography.labelSmall,
                color = badgeColor
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun McpServerEditorDialog(
    initial: McpServerView?,
    onDismiss: () -> Unit,
    onSave: (
        name: String,
        endpointUrl: String,
        authHeaderName: String,
        authToken: String,
        clearAuthToken: Boolean,
        transportMode: McpTransportMode,
        defaultRiskLevel: RiskLevel
    ) -> Unit
) {
    var name by remember { mutableStateOf(initial?.config?.name ?: "") }
    var endpointUrl by remember { mutableStateOf(initial?.config?.endpointUrl ?: "") }
    var authHeaderName by remember { mutableStateOf(initial?.config?.authHeaderName ?: "Authorization") }
    var authToken by remember { mutableStateOf("") }
    var clearToken by remember { mutableStateOf(false) }
    var transportMode by remember { mutableStateOf(initial?.config?.transportMode ?: McpTransportMode.AUTO) }
    var riskLevel by remember { mutableStateOf(initial?.config?.defaultRiskLevel ?: RiskLevel.HIGH) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Add Remote MCP Server" else "Edit MCP Server") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Server Name") },
                    placeholder = { Text("e.g. Home Lab MCP") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = endpointUrl,
                    onValueChange = { endpointUrl = it },
                    label = { Text("Endpoint URL") },
                    placeholder = { Text("https://example.com/mcp") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = authHeaderName,
                    onValueChange = { authHeaderName = it },
                    label = { Text("Auth Header Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = authToken,
                    onValueChange = {
                        authToken = it
                        if (it.isNotBlank()) clearToken = false
                    },
                    label = {
                        Text(
                            if (initial?.hasAuthToken == true && !clearToken) {
                                "New Auth Token (leave blank to keep ${initial.maskedAuthToken})"
                            } else {
                                "Auth Token (Optional, AES-256-GCM)"
                            }
                        )
                    },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (initial?.hasAuthToken == true && !clearToken) {
                    TextButton(onClick = { clearToken = true; authToken = "" }) {
                        Text("Clear saved auth token", color = FridayRed)
                    }
                }

                Text("Transport", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    McpTransportMode.entries.forEach { mode ->
                        FilterChip(
                            selected = transportMode == mode,
                            onClick = { transportMode = mode },
                            label = { Text(mode.label) }
                        )
                    }
                }

                Text("Default Risk Policy", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = riskLevel == RiskLevel.HIGH,
                        onClick = { riskLevel = RiskLevel.HIGH },
                        label = { Text("HIGH (Confirm All)") }
                    )
                    FilterChip(
                        selected = riskLevel == RiskLevel.READ,
                        onClick = { riskLevel = RiskLevel.READ },
                        label = { Text("READ (Confirm Writes Only)") }
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        name,
                        endpointUrl,
                        authHeaderName,
                        authToken,
                        clearToken,
                        transportMode,
                        riskLevel
                    )
                },
                enabled = name.isNotBlank() && endpointUrl.isNotBlank()
            ) {
                Text("Save & Connect")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
