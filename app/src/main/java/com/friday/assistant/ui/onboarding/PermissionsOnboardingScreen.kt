package com.friday.assistant.ui.onboarding

import android.Manifest
import android.content.Intent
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.friday.assistant.system.OxygenOsGuideHelper
import com.friday.assistant.ui.theme.FridayAmber
import com.friday.assistant.ui.theme.FridayGreen

private enum class SpecialActionType {
    NONE,
    OVERLAY,
    DEFAULT_ASSISTANT,
    BATTERY_OPTIMIZATION,
    NOTIFICATION_LISTENER,
    ACCESSIBILITY
}

private data class PermissionExplanation(
    val title: String,
    val phase: String,
    val reason: String,
    val runtimePermissions: List<String> = emptyList(),
    val specialAction: SpecialActionType = SpecialActionType.NONE,
    val buttonLabel: String = "Grant Permission"
)

private val permissionCatalog = listOf(
    PermissionExplanation(
        title = "Microphone",
        phase = "Required for voice",
        reason = "Lets Friday hear your voice commands and 'Hey Friday' wake word. Audio stays on your phone until you trigger Friday.",
        runtimePermissions = listOf(Manifest.permission.RECORD_AUDIO),
        buttonLabel = "Allow Microphone"
    ),
    PermissionExplanation(
        title = "Notifications",
        phase = "Recommended",
        reason = "Shows reminder alerts and keeps background voice listening active.",
        runtimePermissions = listOf(Manifest.permission.POST_NOTIFICATIONS),
        buttonLabel = "Allow Notifications"
    ),
    PermissionExplanation(
        title = "Contacts & Phone Calls",
        phase = "Optional",
        reason = "Lets Friday find contacts you ask for and place calls only after you confirm.",
        runtimePermissions = listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE),
        buttonLabel = "Allow Contacts & Calls"
    ),
    PermissionExplanation(
        title = "SMS & Calendar",
        phase = "Optional",
        reason = "Lets Friday check your upcoming schedule and send text messages only after you confirm.",
        runtimePermissions = listOf(
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR
        ),
        buttonLabel = "Allow SMS & Calendar"
    ),
    PermissionExplanation(
        title = "Floating Stop Button",
        phase = "Optional",
        reason = "Shows a small draggable Stop button on screen while Friday is listening or speaking so you can stop anytime.",
        specialAction = SpecialActionType.OVERLAY,
        buttonLabel = "Allow Display Over Apps"
    ),
    PermissionExplanation(
        title = "Default Digital Assistant",
        phase = "Optional",
        reason = "Lets your power button or assistant gesture launch Friday.",
        specialAction = SpecialActionType.DEFAULT_ASSISTANT,
        buttonLabel = "Set Default Assistant"
    ),
    PermissionExplanation(
        title = "Unrestricted Battery",
        phase = "Recommended",
        reason = "Stops OnePlus / OxygenOS from closing Friday while it waits for 'Hey Friday' in the background.",
        specialAction = SpecialActionType.BATTERY_OPTIMIZATION,
        buttonLabel = "Allow Unrestricted Battery"
    ),
    PermissionExplanation(
        title = "Notification Access",
        phase = "Optional",
        reason = "Lets Friday read incoming notifications aloud and reply when you confirm.",
        specialAction = SpecialActionType.NOTIFICATION_LISTENER,
        buttonLabel = "Open Notification Access"
    ),
    PermissionExplanation(
        title = "Screen Control (Accessibility)",
        phase = "Optional",
        reason = "Lets Friday tap or type inside apps you explicitly allow in Settings. Banking, UPI, and password apps stay permanently blocked.",
        specialAction = SpecialActionType.ACCESSIBILITY,
        buttonLabel = "Open Accessibility Settings"
    )
)

@Composable
fun PermissionsOnboardingScreen(
    onContinue: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var permissionRefreshTick by remember { mutableIntStateOf(0) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permissionRefreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val multiLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permissionRefreshTick++
    }

    val settingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        permissionRefreshTick++
    }

    @Suppress("UNUSED_EXPRESSION")
    permissionRefreshTick
    val sysSnapshot = OxygenOsGuideHelper.inspect(context)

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
            text = "Friday works even if you refuse any permission. Features tied to a refused permission stay disabled or fall back safely to drafts/dialer until you enable them.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        permissionCatalog.forEach { item ->
            val hasRuntime = item.runtimePermissions.isNotEmpty()
            val runtimeGranted = hasRuntime && item.runtimePermissions.all { perm ->
                ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
            }
            val specialGranted = when (item.specialAction) {
                SpecialActionType.OVERLAY -> sysSnapshot.canDrawOverlays
                SpecialActionType.DEFAULT_ASSISTANT -> sysSnapshot.isDefaultAssistant
                SpecialActionType.BATTERY_OPTIMIZATION -> sysSnapshot.isIgnoringBatteryOptimizations
                SpecialActionType.NOTIFICATION_LISTENER -> sysSnapshot.isNotificationListenerEnabled
                SpecialActionType.ACCESSIBILITY -> sysSnapshot.isAccessibilityEnabled
                SpecialActionType.NONE -> false
            }
            val isGranted = runtimeGranted || specialGranted
            val hasAction = hasRuntime || item.specialAction != SpecialActionType.NONE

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
                                isGranted -> "Granted"
                                hasAction -> "Optional (${item.phase})"
                                else -> item.phase
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isGranted) FridayGreen else FridayAmber
                        )
                    }
                    Text(
                        text = item.reason,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (hasRuntime && !isGranted) {
                        OutlinedButton(
                            onClick = {
                                multiLauncher.launch(item.runtimePermissions.toTypedArray())
                            }
                        ) {
                            Text(item.buttonLabel)
                        }
                    } else if (item.specialAction != SpecialActionType.NONE && !isGranted) {
                        OutlinedButton(
                            onClick = {
                                val intent: Intent = when (item.specialAction) {
                                    SpecialActionType.OVERLAY ->
                                        OxygenOsGuideHelper.buildOverlayPermissionIntent(context)
                                    SpecialActionType.DEFAULT_ASSISTANT ->
                                        OxygenOsGuideHelper.buildAssistantRoleIntent(context)
                                    SpecialActionType.BATTERY_OPTIMIZATION ->
                                        OxygenOsGuideHelper.buildBatteryOptimizationIntent(context)
                                    SpecialActionType.NOTIFICATION_LISTENER ->
                                        OxygenOsGuideHelper.buildNotificationListenerSettingsIntent()
                                    SpecialActionType.ACCESSIBILITY ->
                                        OxygenOsGuideHelper.buildAccessibilitySettingsIntent()
                                    SpecialActionType.NONE -> return@OutlinedButton
                                }
                                runCatching { settingsLauncher.launch(intent) }
                            }
                        ) {
                            Text(item.buttonLabel)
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
