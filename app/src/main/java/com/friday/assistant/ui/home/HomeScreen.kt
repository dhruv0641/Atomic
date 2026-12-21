package com.friday.assistant.ui.home

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicNone
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.friday.assistant.system.AccessibilityBridgeSnapshot
import com.friday.assistant.system.FridayAssistantService
import com.friday.assistant.ui.settings.SettingsUiState
import com.friday.assistant.ui.theme.FridayAmber
import com.friday.assistant.ui.theme.FridayCyan
import com.friday.assistant.ui.theme.FridayGreen
import com.friday.assistant.ui.theme.FridayRed
import com.friday.assistant.ui.theme.FridayTeal
import com.friday.assistant.voice.ConversationMessage
import com.friday.assistant.voice.ConversationUiState
import com.friday.assistant.voice.VoiceEngineSnapshot
import com.friday.assistant.voice.VoiceStage
import com.friday.assistant.voice.VoiceState
import com.friday.assistant.wake.WakeCaptureDiagnostics
import com.friday.assistant.wake.WakeRuntimeSnapshot

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    uiState: SettingsUiState,
    conversationState: ConversationUiState,
    wakeState: WakeRuntimeSnapshot,
    wakeDiagnostics: WakeCaptureDiagnostics,
    accessibilityState: AccessibilityBridgeSnapshot = AccessibilityBridgeSnapshot(),
    engineSnapshot: VoiceEngineSnapshot = VoiceEngineSnapshot(),
    onToggleWakeWord: () -> Unit,
    onTogglePrivateMode: () -> Unit,
    onPushToTalkStart: () -> Unit,
    onPushToTalkStop: () -> Unit,
    onToggleTapToTalk: () -> Unit,
    onSendTextPrompt: (String) -> Unit,
    onInterrupt: () -> Unit,
    onEndSession: () -> Unit,
    onClearTranscript: () -> Unit,
    onDismissError: () -> Unit,
    onDismissFailover: () -> Unit,
    onSelectConfirmationCandidate: (String) -> Unit,
    onConfirmPendingAction: () -> Unit,
    onCancelPendingAction: () -> Unit,
    onResumeWake: () -> Unit = {},
    onOpenAccessibilitySettings: () -> Unit = {},
    onOpenSettings: () -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenVision: () -> Unit = {},
    onOpenAutomations: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val activeProviders = uiState.providers.filter { it.config.enabled }
    var promptInput by remember { mutableStateOf("") }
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
        if (granted && uiState.settings.wakeWordEnabled) {
            FridayAssistantService.startOrSync(context)
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(conversationState.messages.size) {
        if (conversationState.messages.isNotEmpty()) {
            listState.animateScrollToItem(conversationState.messages.lastIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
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
                    text = uiState.settings.assistantName,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = when {
                        conversationState.activeProviderName != null ->
                            "${conversationState.activeProviderName} • ${conversationState.activeProviderModel.orEmpty()}"
                        activeProviders.isNotEmpty() ->
                            "Standby • Primary: ${activeProviders.first().config.name}"
                        else -> "No enabled AI provider"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onOpenAutomations) {
                    Icon(Icons.Rounded.Schedule, contentDescription = "Automations")
                }
                IconButton(onClick = onOpenVision) {
                    Icon(Icons.Rounded.DocumentScanner, contentDescription = "Read image or PDF")
                }
                if (conversationState.messages.isNotEmpty()) {
                    IconButton(onClick = onClearTranscript) {
                        Icon(Icons.Rounded.DeleteSweep, contentDescription = "Clear transcript")
                    }
                }
                IconButton(onClick = onOpenSettings) {
                    Icon(Icons.Rounded.Settings, contentDescription = "Settings")
                }
            }
        }

        // Failover alert banner
        conversationState.failoverBanner?.let { banner ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = FridayAmber.copy(alpha = 0.16f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = FridayAmber)
                    Text(
                        text = banner,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onDismissFailover) {
                        Text("OK")
                    }
                }
            }
        }

        // Error banner
        conversationState.errorBanner?.let { err ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = FridayRed.copy(alpha = 0.16f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = FridayRed,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onDismissError) {
                        Text("Dismiss")
                    }
                }
            }
        }

        // Microphone silenced warning banner
        if (conversationState.isClientSilenced || wakeDiagnostics.isClientSilenced) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = FridayRed.copy(alpha = 0.14f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = FridayRed)
                    Text(
                        text = "Microphone input is currently silenced by Android (another app, call, or privacy switch is blocking audio).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Wake service user resume guidance banner (e.g., after reboot or Android FGS restriction)
        if (wakeState.requiresUserResume) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = FridayAmber.copy(alpha = 0.16f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = FridayAmber)
                    Text(
                        text = wakeState.resumeGuidance ?: "Wake listening needs a quick tap to resume.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onResumeWake) {
                        Text("Resume Wake")
                    }
                }
            }
        }

        // Accessibility bridge recovery banner
        if (accessibilityState.needsRebindOrReauth) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = FridayAmber.copy(alpha = 0.14f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = FridayAmber)
                    Text(
                        text = "Screen automation service disconnected after system/app update. Re-enable Friday in Accessibility Settings if needed.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onOpenAccessibilitySettings) {
                        Text("Settings")
                    }
                }
            }
        }

        // Orb + state pill
        FridayOrb(
            voiceState = conversationState.voiceState,
            inputLevelDbfs = conversationState.inputLevelDbfs,
            isConfigured = activeProviders.isNotEmpty(),
            modifier = Modifier.size(132.dp)
        )

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                shape = MaterialTheme.shapes.large
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = FridayGreen,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = conversationState.statusNote ?: stateLabel(conversationState.voiceState),
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }

            val wakeChipColor = when {
                wakeState.isWakeListening -> FridayGreen
                uiState.settings.wakeWordEnabled -> FridayAmber
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            val wakeChipLabel = when {
                conversationState.isConversationActive -> "Conversation: Active"
                wakeState.isWakeListening -> "Wake: ${uiState.settings.wakePhrase}"
                uiState.settings.wakeWordEnabled && wakeState.isServiceRunning -> "Wake: Paused"
                uiState.settings.wakeWordEnabled -> "Wake: Starting"
                else -> "Wake: Off"
            }
            Surface(
                onClick = {
                    if (conversationState.isConversationActive) onInterrupt()
                    else if (!uiState.settings.wakeWordEnabled) onToggleWakeWord()
                    else onToggleTapToTalk()
                },
                color = wakeChipColor.copy(alpha = 0.14f),
                shape = MaterialTheme.shapes.large
            ) {
                Text(
                    text = wakeChipLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = wakeChipColor,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }

            val privateActive = uiState.settings.privateMode
            val privateChipColor = if (privateActive) FridayAmber else MaterialTheme.colorScheme.onSurfaceVariant
            Surface(
                onClick = onTogglePrivateMode,
                color = privateChipColor.copy(alpha = if (privateActive) 0.18f else 0.10f),
                shape = MaterialTheme.shapes.large
            ) {
                Text(
                    text = if (privateActive) "Private Mode: ON" else "Private: Off",
                    style = MaterialTheme.typography.labelMedium,
                    color = privateChipColor,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }

            conversationState.lastWakeToListeningMs?.let { handoverMs ->
                Surface(
                    color = FridayCyan.copy(alpha = 0.15f),
                    shape = MaterialTheme.shapes.large
                ) {
                    Text(
                        text = "Wake→Mic ${handoverMs} ms",
                        style = MaterialTheme.typography.labelSmall,
                        color = FridayCyan,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            conversationState.lastFirstAudioLatencyMs?.let { latencyMs ->
                Surface(
                    color = FridayCyan.copy(alpha = 0.15f),
                    shape = MaterialTheme.shapes.large
                ) {
                    Text(
                        text = "${latencyMs} ms",
                        style = MaterialTheme.typography.labelMedium,
                        color = FridayCyan,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
            conversationState.lastPathLabel?.let { pathLabel ->
                val isFast = pathLabel.startsWith("Fast")
                Surface(
                    color = (if (isFast) FridayGreen else FridayTeal).copy(alpha = 0.15f),
                    shape = MaterialTheme.shapes.large
                ) {
                    Text(
                        text = pathLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isFast) FridayGreen else FridayTeal,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            if (engineSnapshot.activeBackgroundTasks.isNotEmpty()) {
                Surface(
                    color = FridayAmber.copy(alpha = 0.16f),
                    shape = MaterialTheme.shapes.large
                ) {
                    Text(
                        text = "Tasks (${engineSnapshot.activeBackgroundTasks.size}): ${
                            engineSnapshot.activeBackgroundTasks.joinToString(", ") { it.label }
                        }",
                        style = MaterialTheme.typography.labelSmall,
                        color = FridayAmber,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            } else if (engineSnapshot.stage == VoiceStage.RECOVERING || engineSnapshot.stage == VoiceStage.INTERRUPTING) {
                Surface(
                    color = FridayAmber.copy(alpha = 0.16f),
                    shape = MaterialTheme.shapes.large
                ) {
                    Text(
                        text = if (engineSnapshot.stage == VoiceStage.RECOVERING) "Recovering audio" else "Interrupting",
                        style = MaterialTheme.typography.labelSmall,
                        color = FridayAmber,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }

        if (wakeDiagnostics.isCapturing) {
            Text(
                text = "KWS ${wakeDiagnostics.framesProcessed} frames • " +
                    "p50 ${wakeDiagnostics.decodeP50Us} µs • " +
                    "threads=${wakeDiagnostics.numThreads}" +
                    if (wakeDiagnostics.isClientSilenced) " • SILENCED" else "",
                style = MaterialTheme.typography.labelSmall,
                color = if (wakeDiagnostics.isClientSilenced) FridayRed else MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else if (conversationState.voiceState == VoiceState.LISTENING) {
            val deviceSuffix = conversationState.activeAudioDevice?.let { " • $it" }.orEmpty()
            Text(
                text = "Mic level ${conversationState.inputLevelDbfs.toInt()} dBFS • " +
                    "floor ${conversationState.noiseFloorDbfs.toInt()} dBFS • " +
                    "SNR ${conversationState.snrDb.toInt()} dB$deviceSuffix",
                style = MaterialTheme.typography.labelSmall,
                color = if (conversationState.isClientSilenced) FridayRed else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Code-enforced Confirmation & Contact Disambiguation Card
        conversationState.pendingConfirmation?.let { pending ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = FridayAmber.copy(alpha = 0.14f))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (pending.candidates.isNotEmpty()) {
                                "Choose Contact"
                            } else {
                                "Confirm Action (${pending.actionCategory.name})"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = FridayAmber
                        )
                        Surface(
                            color = FridayRed.copy(alpha = 0.2f),
                            shape = MaterialTheme.shapes.small
                        ) {
                            Text(
                                text = pending.riskLevel.name,
                                style = MaterialTheme.typography.labelSmall,
                                color = FridayRed,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    Text(
                        text = pending.summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    if (pending.candidates.isNotEmpty()) {
                        pending.candidates.forEach { candidate ->
                            OutlinedButton(
                                onClick = { onSelectConfirmationCandidate(candidate.id) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        text = candidate.displayTitle,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = candidate.subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        OutlinedButton(
                            onClick = onCancelPendingAction,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Cancel")
                        }
                    } else {
                        Text(
                            text = when {
                                !pending.readBackCompleted -> "Reading back details... (tap Confirm or wait to speak \"yes\")"
                                pending.awaitingVoice -> "Read-back complete. Say \"yes\" or tap Confirm."
                                else -> "Tap Confirm to execute or Cancel to abort."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onCancelPendingAction,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Cancel")
                            }
                            Button(
                                onClick = onConfirmPendingAction,
                                colors = ButtonDefaults.buttonColors(containerColor = FridayGreen),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Confirm", color = Color.Black, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }

        // Live transcript panel
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            if (conversationState.messages.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = if (activeProviders.isEmpty()) {
                            "Add Gemini, NVIDIA, or OpenAI in Settings to start talking."
                        } else {
                            "Hold Push to Talk, tap Mic, or type below. Barge-in is active while Friday speaks."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (activeProviders.isEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onOpenSettings) {
                                Text("Add Provider")
                            }
                            OutlinedButton(onClick = onOpenPermissions) {
                                Text("Permissions")
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(conversationState.messages, key = { it.id }) { msg ->
                        TranscriptBubble(msg)
                    }
                }
            }
        }

        // Voice controls
        if (!micGranted) {
            OutlinedButton(
                onClick = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.MicNone, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.size(6.dp))
                Text("Grant Microphone for Push-to-Talk")
            }
        } else {
            val isPttActive by androidx.compose.runtime.rememberUpdatedState(conversationState.isPushToTalkActive)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = if (conversationState.isPushToTalkActive) FridayRed else MaterialTheme.colorScheme.primary,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .pointerInput(activeProviders.isNotEmpty()) {
                            detectTapGestures(
                                onPress = {
                                    if (isPttActive) {
                                        tryAwaitRelease()
                                        onToggleTapToTalk()
                                    } else {
                                        onPushToTalkStart()
                                        tryAwaitRelease()
                                        onPushToTalkStop()
                                    }
                                }
                            )
                        }
                ) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Mic,
                            contentDescription = "Hold or Tap to Talk",
                            tint = Color.Black
                        )
                        Spacer(modifier = Modifier.size(8.dp))
                        Text(
                            text = if (conversationState.isPushToTalkActive) {
                                "Listening • Tap/Release"
                            } else {
                                "Hold or Tap to Talk"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.Black
                        )
                    }
                }

                OutlinedButton(
                    onClick = onToggleTapToTalk,
                    modifier = Modifier.height(48.dp)
                ) {
                    Text(if (conversationState.isPushToTalkActive) "Done" else "Tap Mic")
                }

                if (conversationState.isConversationActive || conversationState.voiceState == VoiceState.SPEAKING) {
                    Button(
                        onClick = onInterrupt,
                        colors = ButtonDefaults.buttonColors(containerColor = FridayAmber),
                        modifier = Modifier.height(48.dp)
                    ) {
                        Icon(Icons.Rounded.Stop, contentDescription = if (conversationState.isConversationActive) "End conversation" else "Interrupt", tint = Color.Black)
                    }
                } else if (conversationState.isSessionActive) {
                    OutlinedButton(
                        onClick = onEndSession,
                        modifier = Modifier.height(48.dp)
                    ) {
                        Icon(Icons.Rounded.CallEnd, contentDescription = "End Session")
                    }
                }
            }
        }

        // Text prompt bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = promptInput,
                onValueChange = { promptInput = it },
                placeholder = { Text("Type a message to ${uiState.settings.assistantName}...") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = {
                        if (promptInput.isNotBlank()) {
                            onSendTextPrompt(promptInput)
                            promptInput = ""
                        }
                    }
                ),
                modifier = Modifier.weight(1f)
            )
            IconButton(
                enabled = promptInput.isNotBlank(),
                onClick = {
                    val toSend = promptInput
                    promptInput = ""
                    onSendTextPrompt(toSend)
                }
            ) {
                Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send prompt")
            }
        }
    }
}

@Composable
private fun TranscriptBubble(message: ConversationMessage) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (message.isUser) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            color = if (message.isUser) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
            shape = RoundedCornerShape(14.dp)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = if (message.isUser) "You" else "Friday",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (message.isUser) FridayCyan else FridayGreen
                )
                Text(
                    text = if (message.isStreaming) "${message.text} ..." else message.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

private fun stateLabel(state: VoiceState): String = when (state) {
    VoiceState.IDLE -> "Ready"
    VoiceState.WAKE_LISTENING -> "Wake Listening"
    VoiceState.LISTENING -> "Listening"
    VoiceState.THINKING -> "Thinking"
    VoiceState.SPEAKING -> "Speaking"
    VoiceState.AWAITING_CONFIRMATION -> "Awaiting Confirmation"
}

@Composable
fun FridayOrb(
    voiceState: VoiceState,
    inputLevelDbfs: Float,
    isConfigured: Boolean,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "friday_orb")
    val spinDuration = when (voiceState) {
        VoiceState.THINKING -> 2400
        VoiceState.LISTENING, VoiceState.SPEAKING -> 4200
        else -> 9000
    }
    val rotation by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = spinDuration, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orb_rotation"
    )
    val pulse by transition.animateFloat(
        initialValue = 0.86f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (voiceState == VoiceState.SPEAKING) 900 else 2200),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orb_pulse"
    )

    val audioBoost = ((inputLevelDbfs + 60f) / 60f).coerceIn(0f, 0.25f)

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val radius = size.minDimension / 2f
            val center = Offset(size.width / 2f, size.height / 2f)
            val coreColor = when {
                !isConfigured -> FridayTeal
                voiceState == VoiceState.LISTENING -> FridayRed
                voiceState == VoiceState.THINKING -> FridayAmber
                voiceState == VoiceState.SPEAKING -> FridayGreen
                else -> FridayCyan
            }

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        coreColor.copy(alpha = 0.35f * pulse),
                        coreColor.copy(alpha = 0.08f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = radius
                ),
                radius = radius,
                center = center
            )

            drawArc(
                color = coreColor.copy(alpha = 0.85f),
                startAngle = rotation,
                sweepAngle = 110f,
                useCenter = false,
                style = Stroke(width = 6f, cap = StrokeCap.Round)
            )
            drawArc(
                color = FridayTeal.copy(alpha = 0.65f),
                startAngle = -rotation * 0.7f,
                sweepAngle = 90f,
                useCenter = false,
                style = Stroke(width = 4f, cap = StrokeCap.Round)
            )

            val innerFactor = (0.43f * pulse + audioBoost * 0.35f).coerceAtMost(0.65f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(coreColor.copy(alpha = 0.92f), coreColor.copy(alpha = 0.25f)),
                    center = center,
                    radius = radius * innerFactor
                ),
                radius = radius * innerFactor,
                center = center
            )
        }
    }
}
