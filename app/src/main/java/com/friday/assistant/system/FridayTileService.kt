package com.friday.assistant.system

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.friday.assistant.MainActivity
import com.friday.assistant.R
import com.friday.assistant.voice.VoiceConversationController
import com.friday.assistant.voice.VoiceState
import com.friday.assistant.wake.WakeRuntimeRegistry
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class FridayTileService : TileService() {

    @Inject
    lateinit var wakeRuntimeRegistry: WakeRuntimeRegistry

    @Inject
    lateinit var voiceController: VoiceConversationController

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val voiceState = voiceController.uiState.value.voiceState
        if (voiceState != VoiceState.IDLE) {
            scope.launch {
                voiceController.interrupt()
                refreshTile()
            }
            return
        }

        val launchListen = {
            val intent = Intent(this, MainActivity::class.java).apply {
                action = MainActivity.ACTION_TRIGGER_LISTEN
                putExtra(MainActivity.EXTRA_TRIGGER_SOURCE, "QS_TILE")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val pending = PendingIntent.getActivity(
                this,
                201,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pending)
        }

        if (isLocked && isSecure) {
            unlockAndRun(launchListen)
        } else {
            launchListen()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val wake = wakeRuntimeRegistry.state.value
        val voiceState = voiceController.uiState.value.voiceState
        val isActive = wake.isWakeListening || voiceState != VoiceState.IDLE
        tile.label = getString(R.string.tile_label_friday)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_friday_tile)
        tile.state = if (isActive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = when {
            voiceState == VoiceState.LISTENING -> "Listening"
            voiceState == VoiceState.SPEAKING -> "Tap to Stop"
            voiceState == VoiceState.THINKING -> "Thinking"
            wake.isWakeListening -> "Wake On"
            else -> "Tap to Talk"
        }
        tile.contentDescription = "${tile.label}: ${tile.subtitle}"
        tile.updateTile()
    }

    companion object {
        fun requestTileSync(context: Context) {
            runCatching {
                requestListeningState(context, ComponentName(context, FridayTileService::class.java))
            }
        }
    }
}
