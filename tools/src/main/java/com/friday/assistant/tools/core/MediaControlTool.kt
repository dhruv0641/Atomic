package com.friday.assistant.tools.core

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.ToolVerificationResult
import com.friday.assistant.tools.objectSchema
import com.friday.assistant.tools.str
import com.friday.assistant.tools.stringProp
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MediaControlTool @Inject constructor(
    @ApplicationContext private val context: Context
) : FridayTool {

    override val name: String = "control_media"
    override val description: String = "Control active media playback: play, pause, toggle, next track, previous track, or stop."
    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "action" to stringProp("Playback action", listOf("play", "pause", "toggle", "next", "previous", "stop"))
        ),
        required = listOf("action")
    )
    override val riskLevel: RiskLevel = RiskLevel.LOW
    override val actionCategory: ActionCategory = ActionCategory.DEVICE_CONTROL
    override val requiredPermissions: List<String> = emptyList()
    override val timeoutMs: Long = 3_000L

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val audioManager = context.getSystemService(AudioManager::class.java)
            ?: return ToolExecutionResult(false, """{"success":false,"error":"AudioManager unavailable"}""", "Audio service unavailable.")

        val action = (args.str("action") ?: "toggle").lowercase()
        val keyCode = when (action) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "toggle" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> return ToolExecutionResult(false, """{"success":false,"error":"Unknown media action $action"}""", "Unknown media action.")
        }

        val now = SystemClock.uptimeMillis()
        audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))

        val spoken = when (action) {
            "play" -> "Resumed media playback."
            "pause" -> "Paused media playback."
            "next" -> "Skipped to next track."
            "previous" -> "Went back to previous track."
            "stop" -> "Stopped media playback."
            else -> "Toggled media playback."
        }
        return ToolExecutionResult(
            success = true,
            outputJson = buildJsonObject {
                put("success", true)
                put("action", action)
                put("musicActiveNow", audioManager.isMusicActive)
            }.toString(),
            spokenSummary = spoken
        )
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)
}
