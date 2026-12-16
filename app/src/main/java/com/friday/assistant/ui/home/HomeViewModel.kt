package com.friday.assistant.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.friday.assistant.voice.ConversationUiState
import com.friday.assistant.voice.VoiceConversationController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val voiceController: VoiceConversationController
) : ViewModel() {

    val conversationState: StateFlow<ConversationUiState> = voiceController.uiState

    fun onPushToTalkStart() {
        viewModelScope.launch {
            voiceController.startPushToTalk()
        }
    }

    fun onPushToTalkStop() {
        viewModelScope.launch {
            voiceController.stopPushToTalk()
        }
    }

    fun onToggleTapToTalk() {
        viewModelScope.launch {
            if (conversationState.value.isPushToTalkActive) {
                voiceController.stopPushToTalk()
            } else {
                voiceController.startPushToTalk()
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
