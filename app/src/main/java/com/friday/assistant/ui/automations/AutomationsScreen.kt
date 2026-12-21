package com.friday.assistant.ui.automations

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.friday.assistant.core.automation.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutomationsScreen(
    viewModel: AutomationsViewModel,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val folderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        viewModel.onPdfFolderSelected(uri)
    }

    state.pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = viewModel::cancelDelete,
            title = { Text("Delete automation?") },
            text = { Text("Delete \"${target.title}\" and its execution history?") },
            confirmButton = {
                TextButton(onClick = viewModel::confirmDelete) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = viewModel::cancelDelete) { Text("Cancel") }
            }
        )
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("Automations") },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    TextButton(
                        onClick = viewModel::toggleEmergencySuspend,
                        modifier = Modifier.testTag("automations_suspend_toggle")
                    ) {
                        Text(if (state.automationsSuspended) "Resume all" else "Pause all")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 12.dp)
        ) {
            if (state.privateMode) {
                item {
                    BannerCard(
                        title = "Private Mode active",
                        body = "Creating, editing, and running automations are blocked until you exit Private Mode.",
                        isError = true
                    )
                }
            } else if (state.automationsSuspended) {
                item {
                    BannerCard(
                        title = "All automations suspended",
                        body = "Emergency pause is on. Missed events will not replay when resumed.",
                        isError = true
                    )
                }
            }

            state.statusMessage?.let { msg ->
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(msg, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            IconButton(onClick = viewModel::dismissMessage) {
                                Icon(Icons.Rounded.Close, contentDescription = "Dismiss message")
                            }
                        }
                    }
                }
            }

            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Create with plain English", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            AssistChip(
                                onClick = viewModel::refreshExactAlarmAccess,
                                label = { Text(if (state.exactAlarmAccess) "Exact alarms OK" else "Approx. timing") }
                            )
                        }
                        OutlinedTextField(
                            value = state.draftInput,
                            onValueChange = viewModel::onDraftInputChanged,
                            enabled = !state.privateMode,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("automation_nl_input"),
                            label = { Text("Describe an automation") },
                            placeholder = { Text("Every weekday at 7:30 am give me a morning briefing") },
                            minLines = 2,
                            maxLines = 4
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = viewModel::previewDraft,
                                enabled = !state.privateMode && state.draftInput.isNotBlank() && !state.busy,
                                modifier = Modifier.testTag("automation_preview_button")
                            ) {
                                Text("Preview")
                            }
                            if (state.draftInput.contains("pdf", ignoreCase = true) || state.preview?.requiresFolderPicker == true) {
                                OutlinedButton(
                                    onClick = { folderLauncher.launch(null) },
                                    enabled = !state.privateMode
                                ) {
                                    Text(if (state.selectedPdfTreeUri == null) "Pick PDF folder" else "Change folder")
                                }
                            }
                        }
                        state.parseError?.let { error ->
                            Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            state.preview?.let { preview ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("automation_preview_card")
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("Preview: ${preview.draft.title}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            preview.summaryLines.forEach { line ->
                                Text("• $line", style = MaterialTheme.typography.bodyMedium)
                            }
                            preview.warnings.forEach { warn ->
                                Text("⚠ $warn", color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall)
                            }
                            preview.validationErrors.forEach { err ->
                                Text("✕ $err", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            }
                            Text(
                                "Draft digest: ${preview.confirmationDigest.take(12)}…",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { viewModel.confirmAndSaveDraft(preview.confirmationDigest) },
                                    enabled = preview.canSave && !state.privateMode && !state.busy,
                                    modifier = Modifier.testTag("automation_save_draft_button")
                                ) {
                                    Text("Save draft")
                                }
                                OutlinedButton(onClick = viewModel::dismissPreview) {
                                    Text("Cancel")
                                }
                            }
                        }
                    }
                }
            }

            item {
                Text(
                    "Saved automations (${state.rules.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (state.rules.isEmpty()) {
                item {
                    Text(
                        "No automations yet. Describe one above to preview and save a disabled draft.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                items(state.rules, key = { it.id }) { rule ->
                    RuleCard(
                        rule = rule,
                        enabledControls = !state.privateMode,
                        expanded = state.expandedRuleId == rule.id,
                        runs = state.runsByRule[rule.id].orEmpty(),
                        onToggleEnabled = { viewModel.setRuleEnabled(rule, it) },
                        onToggleHistory = { viewModel.toggleHistory(rule.id) },
                        onDelete = { viewModel.requestDelete(rule) }
                    )
                }
            }
        }
    }
}

@Composable
private fun BannerCard(title: String, body: String, isError: Boolean) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(body, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun RuleCard(
    rule: AutomationRule,
    enabledControls: Boolean,
    expanded: Boolean,
    runs: List<AutomationRun>,
    onToggleEnabled: (Boolean) -> Unit,
    onToggleHistory: () -> Unit,
    onDelete: () -> Unit
) {
    val formatter = remember {
        DateTimeFormatter.ofPattern("MMM d, HH:mm:ss", Locale.getDefault()).withZone(ZoneId.systemDefault())
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(rule.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                    Text(triggerLabel(rule.trigger), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(
                    checked = rule.enabled,
                    onCheckedChange = onToggleEnabled,
                    enabled = enabledControls
                )
            }
            Text(
                "Runs: ${rule.executionCount}/${rule.maxExecutions} · Rev ${rule.revision} · Cooldown ${rule.cooldownMs / 60_000}m",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onToggleHistory) {
                    Icon(Icons.Rounded.History, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (expanded) "Hide history" else "History")
                }
                TextButton(onClick = onDelete, enabled = enabledControls) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Delete")
                }
            }
            if (expanded) {
                HorizontalDivider()
                if (runs.isEmpty()) {
                    Text("No executions recorded yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    runs.forEach { run ->
                        Text(
                            "${formatter.format(Instant.ofEpochMilli(run.startedAtMs))} · ${run.status.name}" +
                                (run.reasonCode?.let { " ($it)" } ?: ""),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
    }
}

private fun triggerLabel(trigger: AutomationTrigger): String = when (trigger) {
    is AutomationTrigger.Schedule -> String.format(
        Locale.ROOT, "Daily/recurring at %02d:%02d (%s)",
        trigger.minuteOfDay / 60, trigger.minuteOfDay % 60, trigger.zoneId
    )
    is AutomationTrigger.AtTime -> "One-time reminder (${
        DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.getDefault())
            .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(trigger.epochMs))
    })"
    is AutomationTrigger.BatteryBelow -> "Battery below ${trigger.percent}%"
    is AutomationTrigger.WifiConnected -> trigger.networkName?.let { "Wi-Fi: $it" } ?: "Any Wi-Fi connected"
    is AutomationTrigger.BluetoothConnected -> "Bluetooth ${trigger.deviceAddress}"
    is AutomationTrigger.CalendarBefore -> if (trigger.conflictsOnly) "${trigger.leadMinutes}m before conflict" else "${trigger.leadMinutes}m before event"
    is AutomationTrigger.DownloadedPdf -> if (trigger.treeUri != null) "New PDF in selected folder" else "PDF folder not selected"
    is AutomationTrigger.VoicePhrase -> "Phrase: \"${trigger.phrase}\""
    AutomationTrigger.Manual -> "Manual"
}
