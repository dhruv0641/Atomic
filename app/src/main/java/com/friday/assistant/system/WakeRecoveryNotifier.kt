package com.friday.assistant.system

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.friday.assistant.MainActivity
import com.friday.assistant.R

object WakeRecoveryNotifier {
    private const val CHANNEL_ID = "friday_recovery_channel"
    private const val NOTIFICATION_ID = 4102

    fun postResumeNotification(context: Context, reason: String) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Friday Wake Recovery",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Prompts when Android restricts automatic background microphone start."
        }
        nm.createNotificationChannel(channel)

        val resumeServiceIntent = PendingIntent.getForegroundService(
            context,
            101,
            FridayAssistantService.buildIntent(context, FridayAssistantService.ACTION_START_WAKE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openAppIntent = PendingIntent.getActivity(
            context,
            102,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_friday_tile)
            .setContentTitle("Friday Wake Standby Paused")
            .setContentText(reason)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
            .setAutoCancel(true)
            .setContentIntent(openAppIntent)
            .addAction(0, "Resume Wake", resumeServiceIntent)
            .build()

        nm.notify(NOTIFICATION_ID, notification)
    }

    fun clear(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.cancel(NOTIFICATION_ID)
    }
}
