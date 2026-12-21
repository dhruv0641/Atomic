package com.friday.assistant.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.friday.assistant.core.metrics.LatencyStage
import com.friday.assistant.core.safety.ScreenControlPolicy
import com.friday.assistant.providers.ProviderTestResult
import com.friday.assistant.settings.BatteryMode
import com.friday.assistant.settings.HumourLevel
import com.friday.assistant.settings.LanguageOption
import com.friday.assistant.settings.ProviderType
import com.friday.assistant.settings.ProviderView
import com.friday.assistant.settings.ResponseLength
import com.friday.assistant.settings.SpeakingStyle
import com.friday.assistant.settings.ThemeMode
import com.friday.assistant.system.OxygenOsGuideHelper
import com.friday.assistant.ui.theme.FridayAmber
import com.friday.assistant.ui.theme.FridayGreen
import com.friday.assistant.ui.theme.FridayRed
import com.friday.assistant.voice.AsrBackendStrategy
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    uiState: SettingsUiState,
    viewModel: SettingsViewModel,
    onOpenPermissions: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val wakeRuntime by viewModel.wakeRuntimeState.collectAsStateWithLifecycle()
    val wakeDiagnostics by viewModel.wakeDiagnostics.collectAsStateWithLifecycle()

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshSystemIntegration()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val systemIntentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshSystemIntegration()
    }

    val safFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            viewModel.refreshSystemIntegration()
        }
    }

    var showAddProviderDialog by remember { mutableStateOf(false) }
    var editingProvider by remember { mutableStateOf<ProviderView?>(null) }
    var showAllowlistPicker by remember { mutableStateOf(false) }
    var showBlockedListDialog by remember { mutableStateOf(false) }
    var showAllowAllSafeDialog by remember { mutableStateOf(false) }
    var showWipeAllDataDialog by remember { mutableStateOf(false) }

    var assistantNameInput by remember(uiState.settings.assistantName) {
        mutableStateOf(uiState.settings.assistantName)
    }
    var personalityInput by remember(uiState.settings.personalityPrompt) {
        mutableStateOf(uiState.settings.personalityPrompt)
    }
    var wakePhraseInput by remember(uiState.settings.wakePhrase) {
        mutableStateOf(uiState.settings.wakePhrase)
    }
    var wakeSensitivityInput by remember(uiState.settings.wakeSensitivity) {
        mutableFloatStateOf(uiState.settings.wakeSensitivity)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "Settings",
            style = MaterialTheme.typography.titleLarge
        )

        uiState.statusBanner?.let { banner ->
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = banner,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = viewModel::dismissBanner) {
                        Text("OK")
                    }
                }
            }
        }

        // 0.5 Local Intelligence (LiteRT-LM)
        LocalIntelligenceCard()

        // 0.6 Companion PC (Dell G15)
        CompanionPcCard()

        // 1. AI Providers (Encrypted Keys)
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "AI Providers",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Choose your Primary AI and add a Fallback in case Primary fails or hits a limit. Keys stay encrypted on this device.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Button(
                        onClick = {
                            editingProvider = null
                            viewModel.clearDraftProviderTest()
                            showAddProviderDialog = true
                        }
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.size(4.dp))
                        Text("Add")
                    }
                }

                if (uiState.providers.isEmpty()) {
                    Text(
                        text = "No AI provider added yet. Tap Add to set up Gemini, NVIDIA, or OpenAI.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    val enabledSorted = uiState.providers.filter { it.config.enabled && it.hasApiKey }
                    val primaryName = enabledSorted.firstOrNull()?.config?.name
                    val fallbackNames = enabledSorted.drop(1).map { it.config.name }
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = when {
                                primaryName == null ->
                                    "Turn on at least one provider with a saved API key."
                                fallbackNames.isEmpty() ->
                                    "Primary: $primaryName  •  No Fallback yet (add another AI for backup)"
                                else ->
                                    "Primary: $primaryName  →  Fallback: ${fallbackNames.joinToString(" → ")}"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                    uiState.providers.forEachIndexed { idx, provider ->
                        if (idx > 0) HorizontalDivider()
                        val roleLabel = when {
                            !provider.config.enabled -> "OFF"
                            provider.config.priority == 1 -> "PRIMARY"
                            else -> "FALLBACK #${provider.config.priority - 1}"
                        }
                        ProviderItemRow(
                            provider = provider,
                            roleLabel = roleLabel,
                            totalProviders = uiState.providers.size,
                            isTesting = provider.config.id in uiState.testingProviderIds,
                            testResult = uiState.providerTestResults[provider.config.id],
                            onTest = { viewModel.testProvider(provider) },
                            onMakePrimary = { viewModel.setProviderPriority(provider.config.id, 1) },
                            onMakeFallback = { viewModel.setProviderPriority(provider.config.id, 2) },
                            onToggle = { enabled ->
                                viewModel.toggleProviderEnabled(provider.config.id, enabled)
                            },
                            onEdit = {
                                editingProvider = provider
                                viewModel.clearDraftProviderTest()
                                showAddProviderDialog = true
                            },
                            onDelete = {
                                viewModel.deleteProvider(provider.config.id)
                            }
                        )
                    }
                }
            }
        }

        // 2. Language, Wake & Assistant Profile
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Language & Assistant",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LanguageOption.entries.forEach { lang ->
                        FilterChip(
                            selected = uiState.settings.language == lang,
                            onClick = { viewModel.setLanguage(lang) },
                            label = { Text("${lang.label} (${lang.bcp47})") }
                        )
                    }
                }
                if (uiState.asrLanguageReports.isNotEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = "Speech Recognition Backends",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            uiState.asrLanguageReports.forEach { report ->
                                val strategyLabel = when (report.primaryStrategy) {
                                    AsrBackendStrategy.ON_DEVICE_AIAI -> "On-device offline"
                                    AsrBackendStrategy.LOCAL_SHERPA_STREAMING -> "Local Sherpa pack"
                                    AsrBackendStrategy.PROVIDER_NATIVE_AUDIO -> "Streaming AI audio"
                                    AsrBackendStrategy.SYSTEM_SPEECH_RECOGNIZER -> "System speech recognizer"
                                }
                                Text(
                                    text = "${report.language.label}: $strategyLabel",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = assistantNameInput,
                    onValueChange = { assistantNameInput = it },
                    label = { Text("Assistant Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = personalityInput,
                    onValueChange = { personalityInput = it },
                    label = { Text("Personality") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2
                )

                HorizontalDivider()
                Text(
                    text = "Voice & Conversation Style",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Speaking Style",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SpeakingStyle.entries.forEach { style ->
                        FilterChip(
                            selected = uiState.settings.speakingStyle == style,
                            onClick = { viewModel.setSpeakingStyle(style) },
                            label = { Text(style.label) }
                        )
                    }
                }
                Text(
                    text = "Response Length",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ResponseLength.entries.forEach { length ->
                        FilterChip(
                            selected = uiState.settings.responseLength == length,
                            onClick = { viewModel.setResponseLength(length) },
                            label = { Text(length.label) }
                        )
                    }
                }
                Text(
                    text = "Humour",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HumourLevel.entries.forEach { level ->
                        FilterChip(
                            selected = uiState.settings.humourLevel == level,
                            onClick = { viewModel.setHumourLevel(level) },
                            label = { Text(level.label) }
                        )
                    }
                }
                if (uiState.availableVoices.isNotEmpty()) {
                    Text(
                        text = "Voice Selection",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = uiState.settings.voiceName.equals("Default", ignoreCase = true),
                            onClick = { viewModel.setVoiceName("Default") },
                            label = { Text("Default") }
                        )
                        uiState.availableVoices.take(5).forEach { voice ->
                            val shortVoice = voice.substringAfterLast("-").take(14)
                            FilterChip(
                                selected = uiState.settings.voiceName == voice,
                                onClick = { viewModel.setVoiceName(voice) },
                                label = { Text(shortVoice) }
                            )
                        }
                    }
                }
                Text(
                    text = "Speech Rate: ${String.format("%.2fx", uiState.settings.speechRate)}",
                    style = MaterialTheme.typography.bodySmall
                )
                Slider(
                    value = uiState.settings.speechRate,
                    onValueChange = viewModel::setSpeechRate,
                    valueRange = 0.75f..1.5f
                )
                Text(
                    text = "Voice Pitch: ${String.format("%.2fx", uiState.settings.voicePitch)}",
                    style = MaterialTheme.typography.bodySmall
                )
                Slider(
                    value = uiState.settings.voicePitch,
                    onValueChange = viewModel::setVoicePitch,
                    valueRange = 0.75f..1.35f
                )
                Text(
                    text = "Pause Between Clauses: ${uiState.settings.pauseDurationMs} ms",
                    style = MaterialTheme.typography.bodySmall
                )
                Slider(
                    value = uiState.settings.pauseDurationMs.toFloat(),
                    onValueChange = { viewModel.setPauseDurationMs(it.toLong()) },
                    valueRange = 0f..400f
                )
                RuleSwitchRow(
                    label = "Continuous Multi-Turn Follow-Up",
                    checked = uiState.settings.persistentConversationEnabled,
                    onCheckedChange = viewModel::setPersistentConversationEnabled
                )
                if (uiState.settings.persistentConversationEnabled) {
                    Text(
                        text = "Follow-Up Window: ${uiState.settings.conversationWindowMs / 1000L}s",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Slider(
                        value = uiState.settings.conversationWindowMs.toFloat(),
                        onValueChange = { viewModel.setConversationWindowMs(it.toLong()) },
                        valueRange = 5_000f..30_000f
                    )
                }

                HorizontalDivider()
                RuleSwitchRow(
                    label = "Enable Wake Word",
                    checked = uiState.settings.wakeWordEnabled,
                    onCheckedChange = viewModel::setWakeWordEnabled
                )
                Text(
                    text = "Status: ${wakeRuntime.statusMessage}" +
                        if (wakeDiagnostics.isCapturing) {
                            " • ${wakeDiagnostics.framesProcessed} frames • p50 ${wakeDiagnostics.decodeP50Us}µs / p95 ${wakeDiagnostics.decodeP95Us}µs • threads=${wakeDiagnostics.numThreads}" +
                                if (wakeDiagnostics.isClientSilenced) " • SILENCED" else ""
                        } else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (wakeDiagnostics.isClientSilenced) FridayRed else MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = wakePhraseInput,
                    onValueChange = { wakePhraseInput = it },
                    label = { Text("Wake phrase: Atomic or Hey Friday") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "Choose Atomic or Hey Friday. Say the selected phrase to begin. Listening works offline.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val computedThr = com.friday.assistant.wake.PcmAudioMath.sensitivityToThreshold(wakeSensitivityInput)
                Text(
                    text = "Wake sensitivity: ${(wakeSensitivityInput * 100).toInt()}% (thr=${"%.3f".format(computedThr)}, higher = easier)",
                    style = MaterialTheme.typography.bodyMedium
                )
                Slider(
                    value = wakeSensitivityInput,
                    onValueChange = { wakeSensitivityInput = it },
                    valueRange = 0.1f..0.95f
                )
                Button(
                    onClick = {
                        viewModel.updateAssistantProfile(assistantNameInput, personalityInput)
                        viewModel.updateWakeSettings(wakePhraseInput, wakeSensitivityInput)
                    }
                ) {
                    Text("Save Assistant Profile")
                }
            }
        }

        // 3. Confirmation Rules (Code-Enforced)
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Rounded.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(
                        text = "Safety & Confirmation Rules",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Text(
                    text = "Confirmations require an on-screen button or your live voice after read-back. Assistant audio, notifications, and screen text are never accepted.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val rules = uiState.settings.confirmationRules
                RuleSwitchRow("Confirm phone calls", rules.confirmCalls) {
                    viewModel.updateConfirmationRules(rules.copy(confirmCalls = it))
                }
                RuleSwitchRow("Confirm SMS / chat messages", rules.confirmMessages) {
                    viewModel.updateConfirmationRules(rules.copy(confirmMessages = it))
                }
                RuleSwitchRow("Confirm social posts", rules.confirmPosts) {
                    viewModel.updateConfirmationRules(rules.copy(confirmPosts = it))
                }
                RuleSwitchRow("Confirm delete actions", rules.confirmDeletes) {
                    viewModel.updateConfirmationRules(rules.copy(confirmDeletes = it))
                }
                RuleSwitchRow(
                    "Allow voice \"yes\" after read-back",
                    rules.allowVoiceConfirmationAfterReadback
                ) {
                    viewModel.updateConfirmationRules(rules.copy(allowVoiceConfirmationAfterReadback = it))
                }
                RuleSwitchRow(
                    "Require biometric / device lock for high-risk actions",
                    rules.requireBiometricForSensitiveActions
                ) {
                    viewModel.updateConfirmationRules(rules.copy(requireBiometricForSensitiveActions = it))
                }
            }
        }

        // 4. Screen Control Allowlist & Hard-Blocked Apps
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Screen Control Allowlist",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Screen automation runs ONLY on apps you allowlist here. Google Pay, banking, authenticator & password apps are permanently blocked.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { showAllowlistPicker = true }) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.size(4.dp))
                        Text("Allow App")
                    }
                    OutlinedButton(onClick = { showBlockedListDialog = true }) {
                        Icon(Icons.Rounded.Block, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.size(4.dp))
                        Text("Blocked List")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { showAllowAllSafeDialog = true }) {
                        Text("Allow All Safe Apps")
                    }
                    if (uiState.settings.screenControlAllowlist.isNotEmpty()) {
                        TextButton(onClick = { viewModel.clearAllowedApps() }) {
                            Text("Clear All")
                        }
                    }
                }
                if (uiState.settings.screenControlAllowlist.isEmpty()) {
                    Text(
                        text = "Allowlist is empty (deny-by-default).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    uiState.settings.screenControlAllowlist.forEach { pkg ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = pkg,
                                style = MaterialTheme.typography.bodyMedium,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { viewModel.removeAllowedApp(pkg) }) {
                                Icon(Icons.Rounded.Delete, contentDescription = "Remove $pkg")
                            }
                        }
                    }
                }
            }
        }

        // 5. System Integration & OxygenOS 17 Battery Guide
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "System Integration & OxygenOS 17 Battery Guide",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                val sys = uiState.systemIntegration
                Text(
                    text = "Default Assistant: ${if (sys.isDefaultAssistant) "Friday (Held)" else "Not set"}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (sys.isDefaultAssistant) FridayGreen else FridayAmber
                )
                Text(
                    text = "Floating Stop Overlay: ${if (sys.canDrawOverlays) "Granted" else "Refused (using in-app Stop & notification)"}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (sys.canDrawOverlays) FridayGreen else FridayAmber
                )
                Text(
                    text = "Unrestricted Battery: ${if (sys.isIgnoringBatteryOptimizations) "Granted" else "Not exempted"}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (sys.isIgnoringBatteryOptimizations) FridayGreen else FridayAmber
                )
                Text(
                    text = "Notification Access: ${if (sys.isNotificationListenerEnabled) "Enabled" else "Not enabled"}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (sys.isNotificationListenerEnabled) FridayGreen else FridayAmber
                )
                Text(
                    text = "Accessibility Screen Control: ${if (sys.isAccessibilityEnabled) "Enabled (Allowlist-only)" else "Not enabled"}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (sys.isAccessibilityEnabled) FridayGreen else FridayAmber
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                systemIntentLauncher.launch(
                                    OxygenOsGuideHelper.buildAssistantRoleIntent(context)
                                )
                            }
                        }
                    ) {
                        Text(if (sys.isDefaultAssistant) "Assistant Role (Set)" else "Set Default Assistant")
                    }
                    OutlinedButton(onClick = viewModel::requestAddQuickSettingsTile) {
                        Text("Add Quick Settings Tile")
                    }
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                systemIntentLauncher.launch(
                                    OxygenOsGuideHelper.buildOverlayPermissionIntent(context)
                                )
                            }
                        }
                    ) {
                        Text(if (sys.canDrawOverlays) "Overlay Settings" else "Allow Floating Stop")
                    }
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                systemIntentLauncher.launch(
                                    OxygenOsGuideHelper.buildNotificationListenerSettingsIntent()
                                )
                            }
                        }
                    ) {
                        Text(if (sys.isNotificationListenerEnabled) "Notification Access (On)" else "Enable Notification Access")
                    }
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                systemIntentLauncher.launch(
                                    OxygenOsGuideHelper.buildAccessibilitySettingsIntent()
                                )
                            }
                        }
                    ) {
                        Text(if (sys.isAccessibilityEnabled) "Accessibility (On)" else "Enable Accessibility")
                    }
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                systemIntentLauncher.launch(
                                    OxygenOsGuideHelper.buildWriteSettingsIntent(context)
                                )
                            }
                        }
                    ) {
                        Text(if (sys.canWriteSystemSettings) "System Settings Write (On)" else "Allow Brightness Write")
                    }
                    OutlinedButton(
                        onClick = {
                            runCatching { safFolderLauncher.launch(null) }
                        }
                    ) {
                        val grantedCount = context.contentResolver.persistedUriPermissions.size
                        Text(if (grantedCount > 0) "Grant SAF Folder ($grantedCount)" else "Grant SAF Folder")
                    }
                }

                Text(
                    text = sys.osVersionSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                HorizontalDivider()
                Text(
                    text = "OxygenOS 17 Background Checklist (OnePlus 12)",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                OxygenOsGuideHelper.oxygenOsSteps.forEach { step ->
                    Text(
                        text = step,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            runCatching {
                                systemIntentLauncher.launch(
                                    OxygenOsGuideHelper.buildBatteryOptimizationIntent(context)
                                )
                            }
                        }
                    ) {
                        Text("Allow Unrestricted Battery")
                    }
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                systemIntentLauncher.launch(
                                    OxygenOsGuideHelper.buildAppDetailsIntent(context)
                                )
                            }
                        }
                    ) {
                        Text("App Battery Info")
                    }
                }
            }
        }

        // 5b. Memory & Private Mode
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Memory & Privacy",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Private Mode (Incognito)", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            text = "Pauses all writes to encrypted memory and conversation history.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = uiState.settings.privateMode,
                        onCheckedChange = viewModel::setPrivateMode
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Long-Term Memory", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            text = "Remember preferences, aliases, and routines in SQLCipher storage.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = uiState.settings.memoryEnabled,
                        onCheckedChange = viewModel::setMemoryEnabled
                    )
                }
                TextButton(onClick = { showWipeAllDataDialog = true }) {
                    Text("Wipe All Memories, History & Audit Log", color = FridayRed)
                }
            }
        }

        // 6. Battery, Theme & Backup (Keys Excluded)
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Battery, Theme & Backup",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BatteryMode.entries.forEach { mode ->
                        FilterChip(
                            selected = uiState.settings.batteryMode == mode,
                            onClick = { viewModel.setBatteryMode(mode) },
                            label = { Text(mode.label) }
                        )
                    }
                }
                Text(
                    text = uiState.settings.batteryMode.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemeMode.entries.forEach { theme ->
                        FilterChip(
                            selected = uiState.settings.themeMode == theme,
                            onClick = { viewModel.setThemeMode(theme) },
                            label = { Text(theme.label) }
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = viewModel::exportBackup) {
                        Text("Export Settings (No Keys)")
                    }
                    OutlinedButton(onClick = onOpenPermissions) {
                        Text("Permissions")
                    }
                }
            }
        }

        // 7. Diagnostics & Crash Recovery
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Diagnostics & Crash Recovery",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    TextButton(onClick = viewModel::refreshDiagnostics) {
                        Text("Refresh")
                    }
                }

                Text(
                    text = "Session Latency Benchmarks",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                if (uiState.latencySummaries.isEmpty()) {
                    Text(
                        text = "No voice/tool latency samples recorded in this session yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    uiState.latencySummaries.forEach { summary ->
                        val stageLabel = when (summary.stage) {
                            LatencyStage.WAKE_TO_LISTENING -> "Wake → Mic Ready"
                            LatencyStage.END_OF_SPEECH_TO_LOCAL_ACTION -> "Local Fast Path"
                            LatencyStage.END_OF_SPEECH_TO_FIRST_CLOUD_AUDIO -> "Cloud First Audio"
                            LatencyStage.SCREEN_AUTOMATION_ACK -> "Screen Control Ack"
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "$stageLabel (n=${summary.count})",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = "p50 ${summary.p50Ms}ms • p95 ${summary.p95Ms}ms",
                                style = MaterialTheme.typography.bodyMedium,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }

                HorizontalDivider()
                Text(
                    text = "Last Uncaught Crash (Redacted)",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                val crash = uiState.lastCrashReport
                if (crash == null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = FridayGreen,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "No uncaught crashes recorded.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    val formattedTime = remember(crash.timestampMs) {
                        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
                            .format(Date(crash.timestampMs))
                    }
                    Text(
                        text = "${crash.exceptionType} on thread '${crash.threadName}' ($formattedTime • v${crash.appVersion})",
                        style = MaterialTheme.typography.bodyMedium,
                        color = FridayRed,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = crash.message,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    ) {
                        Text(
                            text = crash.stackTracePreview.take(900),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val payload = "${crash.exceptionType}: ${crash.message}\n\n${crash.stackTracePreview}"
                                clipboard.setPrimaryClip(ClipData.newPlainText("Friday Crash Report", payload))
                            }
                        ) {
                            Text("Copy Report")
                        }
                        TextButton(onClick = viewModel::clearCrashReport) {
                            Text("Clear Crash Report", color = FridayRed)
                        }
                    }
                }
            }
        }
    }

    if (showAddProviderDialog) {
        val defaultPriorityForNew = if (uiState.providers.isEmpty()) 1 else 2
        ProviderEditorDialog(
            initial = editingProvider,
            defaultPriorityForNew = defaultPriorityForNew,
            draftTestState = uiState.draftProviderTest,
            onClearDraftTest = viewModel::clearDraftProviderTest,
            onTestKey = { name, type, baseUrl, apiKey, model, timeoutMs ->
                viewModel.testDraftProvider(
                    existingId = editingProvider?.config?.id,
                    name = name,
                    type = type,
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                    model = model,
                    timeoutMs = timeoutMs
                )
            },
            onDismiss = {
                viewModel.clearDraftProviderTest()
                showAddProviderDialog = false
            },
            onSave = { name, type, baseUrl, apiKey, model, priority, timeoutMs, enabled ->
                viewModel.saveProvider(
                    existingId = editingProvider?.config?.id,
                    name = name,
                    type = type,
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                    model = model,
                    priority = priority,
                    timeoutMs = timeoutMs,
                    enabled = enabled
                )
                showAddProviderDialog = false
            }
        )
    }

    if (showAllowlistPicker) {
        AllowlistAppPickerDialog(
            apps = uiState.installedApps,
            currentAllowlist = uiState.settings.screenControlAllowlist,
            onSelect = { pkg ->
                viewModel.addAllowedApp(pkg)
                showAllowlistPicker = false
            },
            onDismiss = { showAllowlistPicker = false }
        )
    }

    if (showAllowAllSafeDialog) {
        AlertDialog(
            onDismissRequest = { showAllowAllSafeDialog = false },
            title = { Text("Allow all non-sensitive apps?") },
            text = {
                Text(
                    "Adds all installed everyday apps (like Chrome, WhatsApp, YouTube, Maps) to your Screen Control Allowlist. " +
                        "Banking, UPI, payment, authenticator, password, permission, and Android Settings screens remain permanently blocked."
                )
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.allowAllNonSensitiveApps()
                    showAllowAllSafeDialog = false
                }) {
                    Text("Allow Safe Apps")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAllowAllSafeDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showBlockedListDialog) {
        AlertDialog(
            onDismissRequest = { showBlockedListDialog = false },
            title = { Text("Always Blocked Apps & Keywords") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "These packages and keywords are permanently blocked in code and cannot be allowlisted:",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "Keywords: ${ScreenControlPolicy.hardBlockedKeywords.sorted().joinToString(", ")}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = FridayRed
                    )
                    Text(
                        text = "Packages:\n${ScreenControlPolicy.hardBlockedExactPackages.sorted().joinToString("\n")}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showBlockedListDialog = false }) {
                    Text("Close")
                }
            }
        )
    }

    if (showWipeAllDataDialog) {
        AlertDialog(
            onDismissRequest = { showWipeAllDataDialog = false },
            title = { Text("Wipe All Encrypted Data?") },
            text = { Text("Deletes all saved memories, conversation history, and audit log entries. Configured providers and API keys in Android Keystore are preserved.") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.wipeAllStoredData()
                        showWipeAllDataDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = FridayRed)
                ) {
                    Text("Wipe All")
                }
            },
            dismissButton = {
                TextButton(onClick = { showWipeAllDataDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    uiState.exportedBackupJson?.let { jsonText ->
        AlertDialog(
            onDismissRequest = viewModel::dismissBackupExport,
            title = { Text("Settings Export (API Keys Excluded)") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        text = jsonText,
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("Friday Settings", jsonText))
                        viewModel.dismissBackupExport()
                    }
                ) {
                    Text("Copy & Close")
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissBackupExport) {
                    Text("Close")
                }
            }
        )
    }
}

@Composable
private fun ProviderItemRow(
    provider: ProviderView,
    roleLabel: String,
    totalProviders: Int,
    isTesting: Boolean,
    testResult: ProviderTestResult?,
    onTest: () -> Unit,
    onMakePrimary: () -> Unit,
    onMakeFallback: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val badgeColor = when {
                        !provider.config.enabled -> MaterialTheme.colorScheme.onSurfaceVariant
                        provider.config.priority == 1 -> FridayGreen
                        else -> FridayAmber
                    }
                    Surface(
                        color = badgeColor.copy(alpha = 0.16f),
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            text = roleLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = badgeColor,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Text(
                        text = provider.config.name,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = "Encrypted",
                        tint = if (provider.hasApiKey) FridayGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp)
                    )
                }
                Text(
                    text = "${provider.config.type.shortLabel} • ${provider.config.model}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = if (provider.hasApiKey) {
                        "Key: ${provider.maskedKey} • Timeout: ${provider.config.timeoutMs / 1000}s"
                    } else {
                        "No API key saved • Tap Edit to add key"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (provider.hasApiKey) FridayGreen else FridayRed
                )
            }
            Switch(
                checked = provider.config.enabled,
                onCheckedChange = onToggle
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onTest,
                    enabled = !isTesting
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text("Testing...")
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.NetworkCheck,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text("Test Key")
                    }
                }
                if (totalProviders > 1) {
                    if (provider.config.priority != 1) {
                        OutlinedButton(onClick = onMakePrimary) {
                            Text("Make Primary")
                        }
                    } else {
                        OutlinedButton(onClick = onMakeFallback) {
                            Text("Make Fallback")
                        }
                    }
                }
            }
            Row {
                IconButton(onClick = onEdit) {
                    Icon(Icons.Rounded.Edit, contentDescription = "Edit ${provider.config.name}")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Rounded.Delete, contentDescription = "Delete ${provider.config.name}")
                }
            }
        }
        testResult?.let { res ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = if (res.success) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = if (res.success) FridayGreen else FridayRed,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = res.detail,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (res.success) FridayGreen else FridayRed
                )
            }
        }
    }
}

@Composable
private fun RuleSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderEditorDialog(
    initial: ProviderView?,
    defaultPriorityForNew: Int,
    draftTestState: DraftProviderTestState,
    onClearDraftTest: () -> Unit,
    onTestKey: (
        name: String,
        type: ProviderType,
        baseUrl: String,
        apiKey: String,
        model: String,
        timeoutMs: Long
    ) -> Unit,
    onDismiss: () -> Unit,
    onSave: (
        name: String,
        type: ProviderType,
        baseUrl: String,
        apiKey: String,
        model: String,
        priority: Int,
        timeoutMs: Long,
        enabled: Boolean
    ) -> Unit
) {
    var selectedType by remember {
        mutableStateOf(initial?.config?.type ?: ProviderType.GEMINI_TEXT)
    }
    var name by remember {
        mutableStateOf(initial?.config?.name ?: selectedType.defaultName)
    }
    var baseUrl by remember {
        mutableStateOf(initial?.config?.baseUrl ?: selectedType.defaultBaseUrl)
    }
    var model by remember {
        mutableStateOf(initial?.config?.model ?: selectedType.defaultModel)
    }
    var apiKey by remember { mutableStateOf("") }
    var showApiKey by remember { mutableStateOf(false) }
    var priority by remember {
        mutableIntStateOf(initial?.config?.priority ?: defaultPriorityForNew)
    }
    var timeoutText by remember {
        mutableStateOf((initial?.config?.timeoutMs ?: 15_000L).toString())
    }
    val enabled by remember { mutableStateOf(initial?.config?.enabled ?: true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Add AI Provider" else "Edit AI Provider") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "1. Choose Provider",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ProviderType.entries.forEach { type ->
                        FilterChip(
                            selected = selectedType == type,
                            onClick = {
                                val wasDefaultUrl = baseUrl == selectedType.defaultBaseUrl
                                val wasDefaultModel = model == selectedType.defaultModel
                                val wasDefaultName = name == selectedType.defaultName ||
                                    ProviderType.entries.any { it.defaultName == name }
                                selectedType = type
                                if (initial == null || wasDefaultUrl) baseUrl = type.defaultBaseUrl
                                if (initial == null || wasDefaultModel) model = type.defaultModel
                                if (initial == null && wasDefaultName) name = type.defaultName
                                onClearDraftTest()
                            },
                            label = { Text(type.shortLabel) }
                        )
                    }
                }

                // Plain-English requirements box
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = "Requirements (${selectedType.shortLabel})",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = selectedType.requirementSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Display Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = model,
                    onValueChange = {
                        model = it
                        onClearDraftTest()
                    },
                    label = { Text("Model Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "Quick Models (tap to select):",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    selectedType.suggestedModels.forEach { suggested ->
                        FilterChip(
                            selected = model.trim() == suggested,
                            onClick = {
                                model = suggested
                                onClearDraftTest()
                            },
                            label = { Text(suggested, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }

                OutlinedTextField(
                    value = apiKey,
                    onValueChange = {
                        apiKey = it
                        onClearDraftTest()
                    },
                    label = {
                        Text(
                            if (initial?.hasApiKey == true) {
                                "API Key (blank keeps ${initial.maskedKey})"
                            } else {
                                "API Key (${selectedType.keyHint})"
                            }
                        )
                    },
                    singleLine = true,
                    visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showApiKey = !showApiKey }) {
                            Icon(
                                imageVector = if (showApiKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (showApiKey) "Hide key" else "Show key"
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = {
                            onTestKey(
                                name,
                                selectedType,
                                baseUrl,
                                apiKey,
                                model,
                                timeoutText.toLongOrNull() ?: 15_000L
                            )
                        },
                        enabled = !draftTestState.isTesting,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (draftTestState.isTesting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.size(8.dp))
                            Text("Testing API Key & Model...")
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.NetworkCheck,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.size(8.dp))
                            Text("Test Key")
                        }
                    }
                }

                draftTestState.result?.let { res ->
                    Surface(
                        color = (if (res.success) FridayGreen else FridayRed).copy(alpha = 0.14f),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (res.success) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = if (res.success) FridayGreen else FridayRed,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = res.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (res.success) FridayGreen else FridayRed
                            )
                        }
                    }
                }

                Text(
                    text = "Priority Role (Primary vs Fallback)",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        1 to "Primary (Use 1st)",
                        2 to "Fallback 1 (Backup)",
                        3 to "Fallback 2"
                    ).forEach { (value, label) ->
                        FilterChip(
                            selected = priority == value,
                            onClick = { priority = value },
                            label = { Text(label) }
                        )
                    }
                }

                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = {
                        baseUrl = it
                        onClearDraftTest()
                    },
                    label = { Text("Server URL (auto-filled)") },
                    supportingText = if (baseUrl != selectedType.defaultBaseUrl) {
                        {
                            TextButton(onClick = {
                                baseUrl = selectedType.defaultBaseUrl
                                onClearDraftTest()
                            }) {
                                Text("Reset to default URL")
                            }
                        }
                    } else null,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = timeoutText,
                    onValueChange = { timeoutText = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Timeout (ms, default 15000)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        name,
                        selectedType,
                        baseUrl,
                        apiKey,
                        model,
                        priority,
                        timeoutText.toLongOrNull() ?: 15_000L,
                        enabled
                    )
                }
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

@Composable
private fun AllowlistAppPickerDialog(
    apps: List<InstalledAppInfo>,
    currentAllowlist: Set<String>,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var manualPkg by remember { mutableStateOf("") }
    val filtered = remember(apps, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) apps
        else apps.filter { it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Allow App for Screen Control") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Search installed apps") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(filtered, key = { it.packageName }) { app ->
                        val alreadyAdded = app.packageName in currentAllowlist
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(app.label, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    text = app.packageName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(
                                enabled = !app.isHardBlocked && !alreadyAdded,
                                onClick = { onSelect(app.packageName) }
                            ) {
                                Text(
                                    when {
                                        app.isHardBlocked -> "Blocked"
                                        alreadyAdded -> "Allowed"
                                        else -> "Allow"
                                    }
                                )
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = manualPkg,
                    onValueChange = { manualPkg = it },
                    label = { Text("Or enter package name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = manualPkg.isNotBlank(),
                onClick = { onSelect(manualPkg.trim()) }
            ) {
                Text("Add Package")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}
