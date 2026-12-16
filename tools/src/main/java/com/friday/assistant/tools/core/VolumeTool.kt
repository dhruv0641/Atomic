package com.friday.assistant.tools.core

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.ToolVerificationResult
import com.friday.assistant.tools.int
import com.friday.assistant.tools.intProp
import com.friday.assistant.tools.objectSchema
import com.friday.assistant.tools.str
import com.friday.assistant.tools.stringProp
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

@Singleton
class VolumeTool @Inject constructor(
    @ApplicationContext private val context: Context
) : FridayTool {

    override val name: String = "control_volume"
    override val description: String = "Adjust, mute, unmute, set, or read device volume for media, ring, alarm, notification, or call streams."
    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "action" to stringProp("Volume action", listOf("up", "down", "mute", "unmute", "set", "get")),
            "stream" to stringProp("Audio stream", listOf("media", "ring", "alarm", "notification", "call")),
            "percent" to intProp("Target volume percentage 0..100 when action is set")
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
        if (audioManager.isVolumeFixed) {
            return ToolExecutionResult(false, """{"success":false,"error":"Volume is fixed on this device"}""", "Device volume is fixed.")
        }

        val action = (args.str("action") ?: "get").lowercase()
        val streamLabel = (args.str("stream") ?: "media").lowercase()
        val streamType = when (streamLabel) {
            "ring", "ringer", "ringtone" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            "notification" -> AudioManager.STREAM_NOTIFICATION
            "call", "voice_call" -> AudioManager.STREAM_VOICE_CALL
            else -> AudioManager.STREAM_MUSIC
        }

        val min = audioManager.getStreamMinVolume(streamType)
        val max = audioManager.getStreamMaxVolume(streamType).coerceAtLeast(min + 1)

        if ((streamType == AudioManager.STREAM_RING || streamType == AudioManager.STREAM_NOTIFICATION) &&
            (action == "mute" || (action == "set" && (args.int("percent") ?: 50) == 0))
        ) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm != null && !nm.isNotificationPolicyAccessGranted) {
                return ToolExecutionResult(
                    success = false,
                    outputJson = """{"success":false,"error":"Do Not Disturb policy access required to mute ringer"}""",
                    spokenSummary = "Muting the ringer requires Do Not Disturb access in Android Settings."
                )
            }
        }

        return try {
            when (action) {
                "up" -> audioManager.adjustStreamVolume(streamType, AudioManager.ADJUST_RAISE, 0)
                "down" -> audioManager.adjustStreamVolume(streamType, AudioManager.ADJUST_LOWER, 0)
                "mute" -> audioManager.adjustStreamVolume(streamType, AudioManager.ADJUST_MUTE, 0)
                "unmute" -> audioManager.adjustStreamVolume(streamType, AudioManager.ADJUST_UNMUTE, 0)
                "set" -> {
                    val pct = (args.int("percent") ?: 50).coerceIn(0, 100)
                    val target = min + ((max - min) * (pct / 100.0)).roundToInt()
                    audioManager.setStreamVolume(streamType, target, 0)
                }
                "get" -> Unit
                else -> return ToolExecutionResult(false, """{"success":false,"error":"Unknown action $action"}""", "Unknown volume action.")
            }

            val current = audioManager.getStreamVolume(streamType)
            val pctNow = (((current - min).toFloat() / (max - min).toFloat()) * 100f).roundToInt().coerceIn(0, 100)
            val summary = when (action) {
                "mute" -> "$streamLabel volume muted."
                "unmute" -> "$streamLabel volume unmuted ($pctNow%)."
                "get" -> "$streamLabel volume is at $pctNow percent."
                else -> "$streamLabel volume set to $pctNow percent."
            }
            ToolExecutionResult(
                success = true,
                outputJson = buildJsonObject {
                    put("success", true)
                    put("stream", streamLabel)
                    put("volume", current)
                    put("maxVolume", max)
                    put("percent", pctNow)
                }.toString(),
                spokenSummary = summary
            )
        } catch (t: Throwable) {
            ToolExecutionResult(
                success = false,
                outputJson = buildJsonObject {
                    put("success", false)
                    put("error", t.message ?: "Volume error")
                }.toString(),
                spokenSummary = "Could not adjust $streamLabel volume: ${t.message ?: "permission required"}."
            )
        }
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)
}
