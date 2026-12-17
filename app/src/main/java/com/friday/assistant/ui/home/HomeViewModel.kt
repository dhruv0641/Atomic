package com.friday.assistant.ui.home

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.friday.assistant.settings.BatteryMode
import com.friday.assistant.settings.SettingsRepository
import com.friday.assistant.system.FridayAssistantService
import com.friday.assistant.voice.ConversationUiState
import com.friday.assistant.voice.VoiceConversationController
import com.friday.assistant.wake.SherpaWakeWordEngine
import com.friday.assistant.wake.WakeCaptureDiagnostics
import com.friday.assistant.wake.WakeRuntimeRegistry
import com.friday.assistant.wake.WakeRuntimeSnapshot
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val voiceController: VoiceConversationController,
    private val settingsRepository: SettingsRepository,
    private val wakeRuntimeRegistry: WakeRuntimeRegistry,
    private val wakeWordEngine: SherpaWakeWordEngine
) : ViewModel() {

    val conversationState: StateFlow<ConversationUiState> = voiceController.uiState
    val wakeState: StateFlow<WakeRuntimeSnapshot> = wakeRuntimeRegistry.state
    val wakeDiagnostics: StateFlow<WakeCaptureDiagnostics> = wakeWordEngine.diagnostics

    fun syncWakeServiceIfEnabled() {
        viewModelScope.launch {
            val settings = settingsRepository.settings.first()
            if (settings.wakeWordEnabled && settings.batteryMode != BatteryMode.BATTERY_SAVER) {
                FridayAssistantService.startOrSync(context)
            }
        }
    }

    fun onToggleWakeWord() {
        viewModelScope.launch {
            val current = settingsRepository.settings.first()
            val nextEnabled = !current.wakeWordEnabled
            settingsRepository.update { it.copy(wakeWordEnabled = nextEnabled) }
            if (nextEnabled) {
                FridayAssistantService.startOrSync(context)
            } else {
                FridayAssistantService.stopService(context)
            }
        }
    }

    fun onTogglePrivateMode() {
        viewModelScope.launch {
            settingsRepository.update { it.copy(privateMode = !it.privateMode) }
        }
    }

    fun onWakeOrTriggerListen(source: String) {
        viewModelScope.launch {
            voiceController.startWakeTriggeredTurn(triggerSource = source)
            FridayAssistantService.startOrSync(context)
        }
    }

    fun onPushToTalkStart() {
        viewModelScope.launch {
            voiceController.startPushToTalk()
            FridayAssistantService.startOrSync(context)
        }
    }

    fun onPushToTalkStop() {
        viewModelScope.launch {
            voiceController.stopPushToTalk(explicitTapDone = false)
        }
    }

    fun onToggleTapToTalk() {
        viewModelScope.launch {
            if (conversationState.value.isPushToTalkActive) {
                voiceController.stopPushToTalk(explicitTapDone = true)
            } else {
                voiceController.startPushToTalk(asTapToTalk = true)
                FridayAssistantService.startOrSync(context)
            }
        }
    }

    fun onSendTextPrompt(text: String) {
        viewModelScope.launch {
            voiceController.sendTextPrompt(text)
        }
    }

    fun onInterrupt() {
        viewModelScope.launch {
            voiceController.interrupt()
        }
    }

    fun onEndSession() {
        viewModelScope.launch {
            voiceController.endSession()
        }
    }

    fun onClearTranscript() {
        voiceController.clearTranscript()
    }

    fun onDismissError() {
        voiceController.dismissErrorBanner()
    }

    fun onDismissFailover() {
        voiceController.dismissFailoverBanner()
    }

    fun onSelectConfirmationCandidate(candidateId: String) {
        voiceController.selectConfirmationCandidate(candidateId)
    }

    fun onConfirmPendingAction() {
        voiceController.confirmPendingAction()
    }

    fun onCancelPendingAction() {
        voiceController.cancelPendingAction()
    }
}
