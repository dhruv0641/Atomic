package com.friday.assistant.system

import android.Manifest
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.friday.assistant.MainActivity
import com.friday.assistant.R
import com.friday.assistant.voice.VoiceConversationController
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class FridayWidgetProvider : AppWidgetProvider() {

    @Inject
    lateinit var voiceController: VoiceConversationController

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        for (appWidgetId in appWidgetIds) {
            val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            val views = buildRemoteViews(
                context = context,
                statusText = if (hasMic) "Ready • Tap Talk" else "Grant Mic Permission",
                wakeActive = false
            )
            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_WIDGET_STOP) {
            if (::voiceController.isInitialized) {
                val pendingResult = goAsync()
                scope.launch {
                    try {
                        voiceController.interrupt()
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }
    }

    companion object {
        const val ACTION_WIDGET_STOP = "com.friday.assistant.action.WIDGET_STOP"

        fun buildRemoteViews(
            context: Context,
            statusText: String,
            wakeActive: Boolean
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_friday)
            views.setTextViewText(R.id.widget_status, statusText)
            views.setTextViewText(R.id.widget_btn_wake, if (wakeActive) "Wake On" else "Wake Off")

            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openAppPending = PendingIntent.getActivity(
                context,
                100,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root, openAppPending)

            val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED

            // If RECORD_AUDIO is granted, use AppWidget FGS exemption; otherwise open MainActivity cleanly.
            val talkPending = if (hasMic) {
                val talkIntent = FridayAssistantService.buildIntent(
                    context = context,
                    action = FridayAssistantService.ACTION_TRIGGER_LISTEN,
                    triggerSource = "WIDGET"
                )
                PendingIntent.getForegroundService(
                    context,
                    101,
                    talkIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            } else {
                val activityTalkIntent = Intent(context, MainActivity::class.java).apply {
                    action = MainActivity.ACTION_TRIGGER_LISTEN
                    putExtra(MainActivity.EXTRA_TRIGGER_SOURCE, "WIDGET")
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
                PendingIntent.getActivity(
                    context,
                    101,
                    activityTalkIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            }
            views.setOnClickPendingIntent(R.id.widget_btn_talk, talkPending)

            val wakePending = if (hasMic) {
                val wakeIntent = FridayAssistantService.buildIntent(
                    context = context,
                    action = FridayAssistantService.ACTION_TOGGLE_WAKE
                )
                PendingIntent.getForegroundService(
                    context,
                    102,
                    wakeIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            } else {
                openAppPending
            }
            views.setOnClickPendingIntent(R.id.widget_btn_wake, wakePending)

            val stopIntent = Intent(context, FridayWidgetProvider::class.java).apply {
                action = ACTION_WIDGET_STOP
            }
            val stopPending = PendingIntent.getBroadcast(
                context,
                103,
                stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_btn_stop, stopPending)

            return views
        }

        fun updateAllWidgets(
            context: Context,
            statusText: String,
            wakeActive: Boolean
        ) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, FridayWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val views = buildRemoteViews(context, statusText, wakeActive)
            manager.updateAppWidget(ids, views)
        }
    }
}
