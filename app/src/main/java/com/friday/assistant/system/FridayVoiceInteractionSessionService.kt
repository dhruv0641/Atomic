package com.friday.assistant.system

import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import com.friday.assistant.voice.VoiceConversationController
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class FridayVoiceInteractionSessionService : VoiceInteractionSessionService() {

    @Inject
    lateinit var voiceController: VoiceConversationController

    override fun onNewSession(args: Bundle?): VoiceInteractionSession =
        FridayVoiceInteractionSession(this, voiceController)
}
