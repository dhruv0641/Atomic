package com.friday.assistant.system

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.voice.VoiceConversationController
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

@Singleton
class FloatingStopOverlayManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val voiceController: VoiceConversationController,
    private val auditLogger: AuditLogger
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    fun setVisible(visible: Boolean) {
        mainHandler.post {
            if (visible) {
                showInternal()
            } else {
                hideInternal()
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showInternal() {
        if (overlayView != null) return
        if (!Settings.canDrawOverlays(context)) return

        val wm = windowManager ?: context.getSystemService(WindowManager::class.java).also {
            windowManager = it
        } ?: return

        val density = context.resources.displayMetrics.density
        val padH = (16 * density).toInt()
        val padV = (10 * density).toInt()

        val pill = TextView(context).apply {
            text = "■ STOP Friday"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(padH, padV, padH, padV)
            elevation = 10f * density
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 24f * density
                setColor(Color.parseColor("#FFD32F2F"))
                setStroke((1 * density).toInt(), Color.parseColor("#FFFFCDD2"))
            }
            contentDescription = "Stop Friday"
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = (16 * density).toInt()
            y = (140 * density).toInt()
        }

        var startRawX = 0f
        var startRawY = 0f
        var startParamX = 0
        var startParamY = 0
        var moved = false

        pill.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startRawX = event.rawX
                    startRawY = event.rawY
                    startParamX = params.x
                    startParamY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (startRawX - event.rawX).toInt()
                    val dy = (event.rawY - startRawY).toInt()
                    if (abs(dx) > 8 || abs(dy) > 8) {
                        moved = true
                    }
                    params.x = (startParamX + dx).coerceAtLeast(0)
                    params.y = (startParamY + dy).coerceAtLeast(0)
                    runCatching { wm.updateViewLayout(pill, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        onStopPressed()
                    }
                    true
                }
                else -> false
            }
        }

        runCatching {
            wm.addView(pill, params)
            overlayView = pill
            layoutParams = params
        }.onFailure {
            SafeLog.w(TAG, "Unable to attach floating stop overlay: ${it.message}")
        }
    }

    private fun hideInternal() {
        val view = overlayView ?: return
        overlayView = null
        layoutParams = null
        runCatching { windowManager?.removeViewImmediate(view) }
    }

    private fun onStopPressed() {
        hideInternal()
        scope.launch {
            voiceController.interrupt()
            auditLogger.log(
                AuditEvent(
                    category = "VOICE",
                    action = "FLOATING_STOP",
                    summary = "Active task stopped from floating Stop overlay",
                    riskLevel = RiskLevel.LOW,
                    outcome = "SUCCESS"
                )
            )
        }
    }

    companion object {
        private const val TAG = "FloatingStopOverlay"
    }
}
