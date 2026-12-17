package com.friday.assistant.system

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import androidx.core.content.ContextCompat
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.settings.BatteryMode
import com.friday.assistant.settings.SettingsRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class FridayVoiceInteractionService : VoiceInteractionService() {

    @Inject
    lateinit var settingsRepository: SettingsRepository

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onReady() {
        super.onReady()
        SafeLog.i(TAG, "FridayVoiceInteractionService ready")
        scope.launch {
            val settings = settingsRepository.settings.first()
            val hasMic = ContextCompat.checkSelfPermission(
                this@FridayVoiceInteractionService,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (settings.wakeWordEnabled && hasMic && settings.batteryMode != BatteryMode.BATTERY_SAVER) {
                // Active VoiceInteractionService is explicitly exempt for WIU microphone FGS launch
                runCatching {
                    startForegroundService(
                        FridayAssistantService.buildIntent(
                            this@FridayVoiceInteractionService,
                            FridayAssistantService.ACTION_START_WAKE
                        )
                    )
                }.onFailure {
                    SafeLog.w(TAG, "Could not start wake FGS from VIS onReady: ${it.message}")
                }
            }
        }
    }

    override fun onLaunchVoiceAssistFromKeyguard() {
        super.onLaunchVoiceAssistFromKeyguard()
        SafeLog.i(TAG, "Voice assist launched from keyguard")
        showSession(Bundle(), VoiceInteractionSession.SHOW_WITH_ASSIST)
    }

    override fun onShutdown() {
        scope.cancel()
        super.onShutdown()
    }

    companion object {
        private const val TAG = "FridayVIS"
    }
}
