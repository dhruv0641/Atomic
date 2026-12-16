package com.friday.assistant.ui.onboarding

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.friday.assistant.ui.theme.FridayAmber
import com.friday.assistant.ui.theme.FridayGreen

private data class PermissionExplanation(
    val title: String,
    val phase: String,
    val reason: String,
    val runtimePermission: String? = null
)

private val permissionCatalog = listOf(
    PermissionExplanation(
        title = "Microphone (RECORD_AUDIO)",
        phase = "Phase 2 & 4",
        reason = "Captures your voice for push-to-talk, on-device speech recognition, and on-device 'Hey Friday' wake detection. No audio leaves the phone before wake.",
        runtimePermission = Manifest.permission.RECORD_AUDIO
    ),
    PermissionExplanation(
        title = "Contacts & Phone Calls",
        phase = "Phase 3",
        reason = "Matches spoken contact names and places calls only after disambiguation and explicit confirmation."
    ),
    PermissionExplanation(
        title = "SMS & Calendar",
        phase = "Phase 3",
        reason = "Reads upcoming events and prepares SMS drafts only after your explicit confirmation."
    ),
    PermissionExplanation(
        title = "Notification Access",
        phase = "Phase 6",
        reason = "Reads incoming notifications (treated as untrusted data) and sends Direct Reply via RemoteInput after your confirmation."
    ),
    PermissionExplanation(
        title = "Accessibility Service (Allowlisted Apps Only)",
        phase = "Phase 6",
        reason = "Reads the UI tree and performs step-by-step actions strictly on apps you allowlist. Financial, UPI, authenticator, and password apps are permanently blocked."
    ),
    PermissionExplanation(
        title = "OxygenOS Battery & Auto-Launch",
        phase = "Phase 4",
        reason = "Prevents OxygenOS 17 background process killer from stopping the active microphone service during wake-word listening."
    )
)

@Composable
fun PermissionsOnboardingScreen(
    onContinue: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var micGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val micLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        micGranted = granted
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Permissions & Safety Overview",
            style = MaterialTheme.typography.headlineMedium
        )
        Text(
            text = "Friday works even if you refuse any permission. Features tied to a refused permission stay disabled until you enable them.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        permissionCatalog.forEach { item ->
            val isMic = item.runtimePermission == Manifest.permission.RECORD_AUDIO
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
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = when {
                                isMic && micGranted -> "Granted"
                                isMic -> "Optional now"
                                else -> item.phase
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isMic && micGranted) FridayGreen else FridayAmber
                        )
                    }
                    Text(
                        text = item.reason,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (isMic && !micGranted) {
                        OutlinedButton(
                            onClick = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }
                        ) {
                            Text("Grant Microphone Now")
                        }
                    }
                }
            }
        }

        Button(
            onClick = onContinue,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Continue to Friday")
        }
    }
}
