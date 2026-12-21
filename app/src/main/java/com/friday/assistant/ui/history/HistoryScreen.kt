package com.friday.assistant.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.memory.ConversationHistoryEntry
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.ui.theme.FridayAmber
import com.friday.assistant.ui.theme.FridayCyan
import com.friday.assistant.ui.theme.FridayGreen
import com.friday.assistant.ui.theme.FridayRed
import java.text.SimpleDateFormat
import java.util.Date

private enum class HistoryTab {
    CONVERSATIONS,
    AUDIT_LOG
}

@Composable
fun HistoryScreen(
    viewModel: HistoryViewModel,
    modifier: Modifier = Modifier
) {
    val privateMode by viewModel.privateMode.collectAsStateWithLifecycle()
    val conversations by viewModel.conversationHistory.collectAsStateWithLifecycle()
    val events by viewModel.auditEvents.collectAsStateWithLifecycle()
    var activeTab by rememberSaveable { mutableStateOf(HistoryTab.CONVERSATIONS) }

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
            Column {
                Text(
                    text = "History & Audit Log",
                    style = MaterialTheme.typography.titleLarge
                )
                Text(
                    text = "Encrypted SQLCipher local storage (secrets redacted)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            when (activeTab) {
                HistoryTab.CONVERSATIONS -> if (conversations.isNotEmpty()) {
                    TextButton(onClick = viewModel::clearConversations) { Text("Clear") }
                }
                HistoryTab.AUDIT_LOG -> if (events.isNotEmpty()) {
                    TextButton(onClick = viewModel::clearAuditLog) { Text("Clear") }
                }
            }
        }

        if (privateMode) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = FridayAmber.copy(alpha = 0.16f))
            ) {
                Text(
                    text = "Private Mode is ON — new conversations are kept in RAM only and never written to encrypted history.",
                    style = MaterialTheme.typography.bodySmall,
                    color = FridayAmber,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = activeTab == HistoryTab.CONVERSATIONS,
                onClick = { activeTab = HistoryTab.CONVERSATIONS },
                label = { Text("Conversations (${conversations.size})") }
            )
            FilterChip(
                selected = activeTab == HistoryTab.AUDIT_LOG,
                onClick = { activeTab = HistoryTab.AUDIT_LOG },
                label = { Text("Audit Log (${events.size})") }
            )
        }

        when (activeTab) {
            HistoryTab.CONVERSATIONS -> {
                if (conversations.isEmpty()) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "No saved conversation turns yet",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "Turns from Fast Path and Cloud voice/text sessions appear here automatically whenever Private Mode is OFF.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(conversations, key = { it.id }) { entry ->
                            ConversationHistoryCard(entry)
                        }
                    }
                }
            }
            HistoryTab.AUDIT_LOG -> {
                if (events.isEmpty()) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "No audit events recorded yet",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "Provider edits, confirmations, memory writes, and safety events appear here.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(events, key = { it.id }) { event ->
                            AuditEventCard(event)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationHistoryCard(entry: ConversationHistoryEntry) {
    val timeText = SimpleDateFormat("dd MMM HH:mm:ss", LocalLocale.current.platformLocale)
        .format(Date(entry.createdAtMs))

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (entry.isUser) "You" else "Friday",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (entry.isUser) FridayCyan else FridayGreen
                )
                Text(
                    text = listOfNotNull(
                        entry.pathLabel.takeIf { it.isNotBlank() },
                        timeText
                    ).joinToString(" • "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = entry.text,
                style = MaterialTheme.typography.bodyLarge
            )
        }
    }
}

@Composable
private fun AuditEventCard(event: AuditEvent) {
    val riskColor = when (event.riskLevel) {
        RiskLevel.READ -> FridayGreen
        RiskLevel.LOW -> FridayAmber
        RiskLevel.HIGH -> FridayRed
    }
    val timeText = SimpleDateFormat("dd MMM HH:mm:ss", LocalLocale.current.platformLocale)
        .format(Date(event.timestampMs))

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${event.category} • ${event.action}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "${event.riskLevel.name} • $timeText",
                    style = MaterialTheme.typography.labelMedium,
                    color = riskColor
                )
            }
            Text(
                text = event.summary,
                style = MaterialTheme.typography.bodyLarge
            )
            Text(
                text = "Outcome: ${event.outcome}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
