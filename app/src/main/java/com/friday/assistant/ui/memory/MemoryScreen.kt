package com.friday.assistant.ui.memory

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VisibilityOff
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.friday.assistant.core.memory.MemoryCategory
import com.friday.assistant.core.memory.MemoryItem
import com.friday.assistant.ui.theme.FridayAmber
import com.friday.assistant.ui.theme.FridayCyan
import com.friday.assistant.ui.theme.FridayGreen
import com.friday.assistant.ui.theme.FridayRed
import java.text.SimpleDateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MemoryScreen(
    viewModel: MemoryViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    var showEditor by remember { mutableStateOf(false) }
    var editingItem by remember { mutableStateOf<MemoryItem?>(null) }
    var deleteCandidate by remember { mutableStateOf<MemoryItem?>(null) }
    var showWipeDialog by remember { mutableStateOf(false) }

    LaunchedEffect(state.privateMode) {
        if (state.privateMode) {
            showEditor = false
            editingItem = null
            deleteCandidate = null
            showWipeDialog = false
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Header row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "Memory",
                    style = MaterialTheme.typography.titleLarge
                )
                Text(
                    text = "${state.totalCount} encrypted item(s) • SQLCipher AES-256",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = {
                        editingItem = null
                        showEditor = true
                    },
                    enabled = !state.privateMode
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(" Add")
                }
            }
        }

        // Private Mode Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = if (state.privateMode) {
                    FridayAmber.copy(alpha = 0.16f)
                } else {
                    MaterialTheme.colorScheme.surface
                }
            )
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = if (state.privateMode) Icons.Rounded.VisibilityOff else Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = if (state.privateMode) FridayAmber else FridayGreen
                        )
                        Column {
                            Text(
                                text = if (state.privateMode) "Private Mode ON" else "Private Mode OFF",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (state.privateMode) FridayAmber else MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (state.privateMode) {
                                    "Zero writes to memory or conversation history. Stored facts paused from AI context."
                                } else {
                                    "Memories & history encrypted locally with hardware Keystore passphrase."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Switch(
                        checked = state.privateMode,
                        onCheckedChange = { viewModel.togglePrivateMode() }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Long-term memory recall & voice saving",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = state.memoryEnabled,
                        onCheckedChange = viewModel::setMemoryEnabled
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Allow suggested memories", modifier = Modifier.weight(1f))
                    Switch(checked = state.memoryLearningEnabled,
                        onCheckedChange = viewModel::setMemoryLearningEnabled,
                        enabled = !state.privateMode)
                }
                Text("Keep new memories for", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "Until deleted", 30 to "30 days", 90 to "90 days").forEach { (days, label) ->
                        FilterChip(selected = state.memoryRetentionDays == days,
                            onClick = { viewModel.setMemoryRetentionDays(days) },
                            enabled = !state.privateMode, label = { Text(label) })
                    }
                }
                Text("Existing expiry dates stay unchanged. Suggested memories expire after 7 days.",
                    style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = viewModel::exportMemories, enabled = !state.privateMode) {
                        Text("Export JSON")
                    }
                    if (state.totalCount > 0) {
                        TextButton(onClick = { showWipeDialog = true }) {
                            Text("Wipe All", color = FridayRed)
                        }
                    }
                }
            }
        }

        state.statusBanner?.let { msg ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = viewModel::dismissBanner) {
                        Text("OK")
                    }
                }
            }
        }

        // Search & Category filter
        OutlinedTextField(
            value = state.searchQuery,
            onValueChange = viewModel::setSearchQuery,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            placeholder = { Text("Search facts, preferences, aliases, routines...") }
        )

        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                FilterChip(
                    selected = state.selectedCategory == null,
                    onClick = { viewModel.selectCategory(null) },
                    label = { Text("All") }
                )
            }
            items(MemoryCategory.entries) { cat ->
                FilterChip(
                    selected = state.selectedCategory == cat,
                    onClick = {
                        viewModel.selectCategory(if (state.selectedCategory == cat) null else cat)
                    },
                    label = { Text(cat.label) }
                )
            }
        }

        if (state.items.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = if (state.totalCount == 0) "No saved memories yet" else "No matching memories",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "Tap '+ Add' or say \"Hey Friday, remember that my coffee order is oat latte\" to store encrypted facts locally. Passwords, OTPs, card numbers, and API keys are automatically redacted.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(state.items, key = { it.id }) { item ->
                    MemoryItemCard(
                        item = item,
                        privateMode = state.privateMode,
                        onTogglePin = { viewModel.togglePin(item) },
                        onEdit = {
                            editingItem = item
                            showEditor = true
                        },
                        onDelete = { deleteCandidate = item }
                    )
                }
            }
        }
    }

    if (showEditor && !state.privateMode) {
        MemoryEditorDialog(
            initial = editingItem,
            onDismiss = { showEditor = false },
            onSave = { category, key, content, pinned ->
                viewModel.saveMemory(
                    editingId = editingItem?.id,
                    category = category,
                    key = key,
                    content = content,
                    pinned = pinned
                )
                showEditor = false
            }
        )
    }

    deleteCandidate?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text("Delete Memory?") },
            text = { Text("Delete '${target.key}': ${target.content}?") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteMemory(target.id)
                        deleteCandidate = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = FridayRed)
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showWipeDialog) {
        AlertDialog(
            onDismissRequest = { showWipeDialog = false },
            title = { Text("Wipe All Memories?") },
            text = { Text("This permanently deletes all ${state.totalCount} saved memory items from Friday's encrypted SQLCipher database.") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.wipeAllMemories()
                        showWipeDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = FridayRed)
                ) {
                    Text("Wipe All")
                }
            },
            dismissButton = {
                TextButton(onClick = { showWipeDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    state.exportedJson?.let { jsonText ->
        AlertDialog(
            onDismissRequest = viewModel::dismissExport,
            title = { Text("Exported Memories (Secrets Scrubbed)") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        text = jsonText,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("Friday Memories", jsonText))
                        viewModel.dismissExport()
                    }
                ) {
                    Text("Copy & Close")
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissExport) {
                    Text("Close")
                }
            }
        )
    }
}

@Composable
private fun MemoryItemCard(
    item: MemoryItem,
    privateMode: Boolean,
    onTogglePin: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val dateLabel = SimpleDateFormat("dd MMM HH:mm", LocalLocale.current.platformLocale)
        .format(Date(item.updatedAtMs))

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        color = FridayCyan.copy(alpha = 0.16f),
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            text = item.category.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = FridayCyan,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                    Text(
                        text = item.key,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row {
                    IconButton(onClick = onTogglePin, enabled = !privateMode) {
                        Icon(
                            imageVector = Icons.Rounded.PushPin,
                            contentDescription = if (item.pinned) "Unpin" else "Pin",
                            tint = if (item.pinned) FridayAmber else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onEdit, enabled = !privateMode) {
                        Icon(Icons.Rounded.Edit, contentDescription = "Edit")
                    }
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Rounded.Delete, contentDescription = "Delete", tint = FridayRed)
                    }
                }
            }
            Text(
                text = item.content,
                style = MaterialTheme.typography.bodyLarge
            )
            Text(
                text = "${item.source.label} • Updated $dateLabel" +
                    (item.sourceReference?.let { " • Source: $it" } ?: "") +
                    (item.expiresAtMs?.let { " • Expires ${java.text.DateFormat.getDateInstance().format(Date(it))}" } ?: "") +
                    (if (item.verificationStatus == "UNVERIFIED") " • Unverified" else "") +
                    (if (item.pinned) " • Pinned" else ""),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemoryEditorDialog(
    initial: MemoryItem?,
    onDismiss: () -> Unit,
    onSave: (MemoryCategory, String, String, Boolean) -> Unit
) {
    var category by remember { mutableStateOf(initial?.category ?: MemoryCategory.FACT) }
    var key by remember { mutableStateOf(initial?.key.orEmpty()) }
    var content by remember { mutableStateOf(initial?.content.orEmpty()) }
    var pinned by remember { mutableStateOf(initial?.pinned ?: false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Add Memory" else "Edit Memory") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MemoryCategory.entries.forEach { cat ->
                        FilterChip(
                            selected = category == cat,
                            onClick = { category = cat },
                            label = { Text(cat.label) }
                        )
                    }
                }
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text("Short key (optional)") },
                    placeholder = { Text("e.g. coffee_order, nickname_mom") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("Fact / preference / routine") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Pin to top of AI context", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = pinned, onCheckedChange = { pinned = it })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(category, key, content, pinned) },
                enabled = content.isNotBlank()
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
