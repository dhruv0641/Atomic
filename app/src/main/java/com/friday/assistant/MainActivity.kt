package com.friday.assistant

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.fragment.app.FragmentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.friday.assistant.ui.history.HistoryScreen
import com.friday.assistant.ui.history.HistoryViewModel
import com.friday.assistant.ui.home.HomeScreen
import com.friday.assistant.ui.home.HomeViewModel
import com.friday.assistant.ui.memory.MemoryScreen
import com.friday.assistant.ui.memory.MemoryViewModel
import com.friday.assistant.ui.onboarding.PermissionsOnboardingScreen
import com.friday.assistant.ui.plugins.PluginsScreen
import com.friday.assistant.ui.plugins.PluginsViewModel
import com.friday.assistant.ui.settings.SettingsScreen
import com.friday.assistant.ui.settings.SettingsViewModel
import com.friday.assistant.ui.theme.FridayRed
import com.friday.assistant.ui.theme.FridayTheme
import com.friday.assistant.voice.VoiceState
import dagger.hilt.android.AndroidEntryPoint

private enum class FridayTab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.AutoAwesome),
    HISTORY("History", Icons.Rounded.History),
    MEMORY("Memory", Icons.Rounded.Memory),
    PLUGINS("Plugins", Icons.Rounded.Extension),
    SETTINGS("Settings", Icons.Rounded.Settings)
}

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    private val homeViewModel: HomeViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleTriggerIntent(intent)
        setContent {
            FridayRoot(homeViewModel = homeViewModel)
        }
    }

    override fun onStart() {
        super.onStart()
        homeViewModel.syncWakeServiceIfEnabled()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleTriggerIntent(intent)
    }

    private fun handleTriggerIntent(intent: Intent?) {
        if (intent?.action == ACTION_TRIGGER_LISTEN) {
            val source = intent.getStringExtra(EXTRA_TRIGGER_SOURCE) ?: "SHORTCUT"
            intent.action = null
            homeViewModel.onWakeOrTriggerListen(source)
        }
    }

    companion object {
        const val ACTION_TRIGGER_LISTEN = "com.friday.assistant.action.MAIN_TRIGGER_LISTEN"
        const val EXTRA_TRIGGER_SOURCE = "trigger_source"
    }
}

@Composable
private fun FridayRoot(
    homeViewModel: HomeViewModel,
    settingsViewModel: SettingsViewModel = hiltViewModel(),
    historyViewModel: HistoryViewModel = hiltViewModel(),
    memoryViewModel: MemoryViewModel = hiltViewModel(),
    pluginsViewModel: PluginsViewModel = hiltViewModel()
) {
    val uiState by settingsViewModel.uiState.collectAsStateWithLifecycle()
    val conversationState by homeViewModel.conversationState.collectAsStateWithLifecycle()
    val engineSnapshot by homeViewModel.engineSnapshot.collectAsStateWithLifecycle()
    val wakeState by homeViewModel.wakeState.collectAsStateWithLifecycle()
    val wakeDiagnostics by homeViewModel.wakeDiagnostics.collectAsStateWithLifecycle()
    val accessibilityState by homeViewModel.accessibilityState.collectAsStateWithLifecycle()
    var currentTab by rememberSaveable { mutableStateOf(FridayTab.HOME) }
    var showOnboarding by rememberSaveable { mutableStateOf(false) }

    val showInAppStopFab = conversationState.voiceState != VoiceState.IDLE ||
        conversationState.pendingConfirmation != null

    FridayTheme(themeMode = uiState.settings.themeMode) {
        if (showOnboarding) {
            Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                PermissionsOnboardingScreen(
                    onContinue = {
                        settingsViewModel.markOnboardingCompleted()
                        showOnboarding = false
                    },
                    modifier = Modifier.padding(innerPadding)
                )
            }
        } else {
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                floatingActionButton = {
                    if (showInAppStopFab) {
                        ExtendedFloatingActionButton(
                            onClick = homeViewModel::onInterrupt,
                            containerColor = FridayRed,
                            contentColor = Color.White,
                            icon = { Icon(Icons.Rounded.Stop, contentDescription = "Stop Friday") },
                            text = { Text("Stop") }
                        )
                    }
                },
                bottomBar = {
                    NavigationBar {
                        FridayTab.entries.forEach { tab ->
                            NavigationBarItem(
                                selected = currentTab == tab,
                                onClick = { currentTab = tab },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) }
                            )
                        }
                    }
                }
            ) { innerPadding ->
                val contentModifier = Modifier.padding(innerPadding)
                when (currentTab) {
                    FridayTab.HOME -> HomeScreen(
                        uiState = uiState,
                        conversationState = conversationState,
                        wakeState = wakeState,
                        wakeDiagnostics = wakeDiagnostics,
                        accessibilityState = accessibilityState,
                        engineSnapshot = engineSnapshot,
                        onToggleWakeWord = homeViewModel::onToggleWakeWord,
                        onTogglePrivateMode = homeViewModel::onTogglePrivateMode,
                        onPushToTalkStart = homeViewModel::onPushToTalkStart,
                        onPushToTalkStop = homeViewModel::onPushToTalkStop,
                        onToggleTapToTalk = homeViewModel::onToggleTapToTalk,
                        onSendTextPrompt = homeViewModel::onSendTextPrompt,
                        onInterrupt = homeViewModel::onInterrupt,
                        onEndSession = homeViewModel::onEndSession,
                        onClearTranscript = homeViewModel::onClearTranscript,
                        onDismissError = homeViewModel::onDismissError,
                        onDismissFailover = homeViewModel::onDismissFailover,
                        onSelectConfirmationCandidate = homeViewModel::onSelectConfirmationCandidate,
                        onConfirmPendingAction = homeViewModel::onConfirmPendingAction,
                        onCancelPendingAction = homeViewModel::onCancelPendingAction,
                        onResumeWake = homeViewModel::onResumeWake,
                        onOpenAccessibilitySettings = homeViewModel::onOpenAccessibilitySettings,
                        onOpenSettings = { currentTab = FridayTab.SETTINGS },
                        onOpenPermissions = { showOnboarding = true },
                        onOpenVision = { homeViewModel.openVision() },
                        onOpenAutomations = { homeViewModel.openAutomations() },
                        modifier = contentModifier
                    )
                    FridayTab.HISTORY -> HistoryScreen(
                        viewModel = historyViewModel,
                        modifier = contentModifier
                    )
                    FridayTab.MEMORY -> MemoryScreen(
                        viewModel = memoryViewModel,
                        modifier = contentModifier
                    )
                    FridayTab.PLUGINS -> PluginsScreen(
                        viewModel = pluginsViewModel,
                        modifier = contentModifier
                    )
                    FridayTab.SETTINGS -> SettingsScreen(
                        uiState = uiState,
                        viewModel = settingsViewModel,
                        onOpenPermissions = { showOnboarding = true },
                        modifier = contentModifier
                    )
                }
            }
        }
    }
}
