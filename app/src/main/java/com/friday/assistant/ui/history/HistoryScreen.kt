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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.ui.theme.FridayAmber
import com.friday.assistant.ui.theme.FridayGreen
import com.friday.assistant.ui.theme.FridayRed
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HistoryScreen(
    viewModel: HistoryViewModel,
    modifier: Modifier = Modifier
) {
    val events by viewModel.auditEvents.collectAsStateWithLifecycle()

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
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
                    text = "Encrypted SQLCipher local audit log (secrets & WS URLs redacted)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (events.isNotEmpty()) {
                TextButton(onClick = viewModel::clearAuditLog) {
                    Text("Clear")
                }
            }
        }

        if (events.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "No audit events recorded yet",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "Adding or editing AI providers, updating allowlists, or exporting settings will appear here. Conversation history is added in Phase 2.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(events, key = { it.id }) { event ->
                    AuditEventCard(event)
                }
            }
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
    val timeText = SimpleDateFormat("dd MMM HH:mm:ss", Locale.getDefault())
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
