package com.friday.assistant.system

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.friday.assistant.MainActivity
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.voice.VoiceConversationController
import com.friday.assistant.voice.VoiceState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class FridayVoiceInteractionSession(
    context: Context,
    private val voiceController: VoiceConversationController
) : VoiceInteractionSession(context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var uiObserverJob: Job? = null
    private var statusView: TextView? = null
    private var transcriptView: TextView? = null
    private var stopButton: Button? = null

    override fun onCreateContentView(): View {
        val density = context.resources.displayMetrics.density
        val pad = (16 * density).toInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            setPadding(pad, pad, pad, pad)
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 24f * density
                setColor(Color.parseColor("#EE10151C"))
                setStroke((1 * density).toInt(), Color.parseColor("#FF2A394A"))
            }
        }

        val title = TextView(context).apply {
            text = "Friday Assistant"
            setTextColor(Color.parseColor("#FF4DD0E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        val status = TextView(context).apply {
            text = "Ready"
            setTextColor(Color.parseColor("#FF94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, (4 * density).toInt(), 0, (8 * density).toInt())
        }.also { statusView = it }

        val transcript = TextView(context).apply {
            text = "Listening..."
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            maxLines = 5
            setPadding(0, 0, 0, (12 * density).toInt())
        }.also { transcriptView = it }

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }

        val openBtn = Button(context).apply {
            text = "Open App"
            isAllCaps = false
            setOnClickListener {
                val launch = Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startAssistantActivity(launch)
                hide()
            }
        }

        val listenBtn = Button(context).apply {
            text = "Listen"
            isAllCaps = false
            setOnClickListener {
                scope.launch {
                    voiceController.startWakeTriggeredTurn(triggerSource = "ASSISTANT_ROLE")
                }
            }
        }

        val stopBtn = Button(context).apply {
            text = "Stop"
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#FFD32F2F"))
            setOnClickListener {
                scope.launch {
                    voiceController.interrupt()
                }
            }
        }.also { stopButton = it }

        btnRow.addView(openBtn)
        btnRow.addView(listenBtn)
        btnRow.addView(stopBtn)

        card.addView(title)
        card.addView(status)
        card.addView(transcript)
        card.addView(btnRow)
        root.addView(card)
        return root
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val locked = keyguard?.isKeyguardLocked == true
        SafeLog.i(TAG, "Assist session shown (flags=$showFlags, locked=$locked)")

        uiObserverJob?.cancel()
        uiObserverJob = scope.launch {
            voiceController.uiState.collect { ui ->
                statusView?.text = ui.statusNote ?: ui.voiceState.name
                val lastMsg = ui.messages.lastOrNull()
                transcriptView?.text = if (lastMsg != null) {
                    val speaker = if (lastMsg.isUser) "You" else "Friday"
                    "$speaker: ${lastMsg.text}"
                } else if (locked) {
                    "Device locked. Safe voice queries only (Friday never unlocks your phone)."
                } else {
                    "Speak now..."
                }
                stopButton?.visibility = if (ui.voiceState == VoiceState.IDLE) View.GONE else View.VISIBLE
            }
        }

        scope.launch {
            voiceController.startWakeTriggeredTurn(triggerSource = "ASSISTANT_ROLE")
        }
    }

    override fun onHide() {
        uiObserverJob?.cancel()
        uiObserverJob = null
        super.onHide()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "FridayVISession"
    }
}
