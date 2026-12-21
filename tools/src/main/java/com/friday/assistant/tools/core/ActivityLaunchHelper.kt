package com.friday.assistant.tools.core

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.tools.ToolExecutionResult
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Standardized activity-launch result states avoiding false SUCCESS claims when
 * Android 15–17 Background Activity Launch (BAL) restrictions block background launches (D-02).
 */
enum class LaunchStatus {
    DISPATCHED,
    BLOCKED_BY_OS,
    MISSING_APP,
    UNSUPPORTED,
    FAILED
}

data class LaunchOutcome(
    val status: LaunchStatus,
    val packageName: String?,
    val label: String,
    val message: String,
    val notificationPosted: Boolean = false,
    val fallbackUsed: Boolean = false
) {
    val succeeded: Boolean get() = status == LaunchStatus.DISPATCHED

    fun toToolResult(extraFields: Map<String, String> = emptyMap()): ToolExecutionResult =
        ToolExecutionResult(
            success = succeeded,
            outputJson = buildJsonObject {
                put("success", succeeded)
                put("status", status.name)
                put("label", label)
                packageName?.let { put("packageName", it) }
                put("notificationPosted", notificationPosted)
                put("fallbackUsed", fallbackUsed)
                if (!succeeded) put("error", message)
                extraFields.forEach { (k, v) -> put(k, v) }
            }.toString(),
            spokenSummary = message
        )
}

object ActivityLaunchHelper {
    private const val TAG = "ActivityLaunchHelper"
    private const val CHANNEL_ID = "friday_action_handoff_channel"

    /**
     * Pure policy decision (unit-testable) for whether launching an activity directly is safe
     * and permitted without hitting Android's silent Background Activity Launch block.
     */
    fun decideLaunchPolicy(
        isAppForeground: Boolean,
        canDrawOverlays: Boolean,
        canResolve: Boolean
    ): LaunchStatus = when {
        !canResolve -> LaunchStatus.MISSING_APP
        isAppForeground || canDrawOverlays -> LaunchStatus.DISPATCHED
        else -> LaunchStatus.BLOCKED_BY_OS
    }

    fun isProcessInForeground(): Boolean {
        return runCatching {
            val info = ActivityManager.RunningAppProcessInfo()
            ActivityManager.getMyMemoryState(info)
            info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        }.getOrDefault(false)
    }

    fun canResolve(context: Context, intent: Intent): Boolean =
        runCatching { intent.resolveActivity(context.packageManager) != null }.getOrDefault(false)

    fun launch(
        context: Context,
        label: String,
        packageName: String?,
        intent: Intent,
        notificationId: Int = 4201,
        fallbackUsed: Boolean = false
    ): LaunchOutcome {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val resolvable = canResolve(context, intent)
        val foreground = isProcessInForeground()
        val overlayAllowed = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)

        val decision = decideLaunchPolicy(
            isAppForeground = foreground,
            canDrawOverlays = overlayAllowed,
            canResolve = resolvable
        )

        if (decision == LaunchStatus.MISSING_APP) {
            // Package visibility or missing target: still report honestly without claiming success.
            return LaunchOutcome(
                status = LaunchStatus.MISSING_APP,
                packageName = packageName,
                label = label,
                message = "No installed app can handle $label.",
                fallbackUsed = fallbackUsed
            )
        }

        if (decision == LaunchStatus.BLOCKED_BY_OS) {
            val posted = postTapToOpenNotification(context, label, intent, notificationId)
            val msg = if (posted) {
                "Android blocked opening $label from the background. Tap the notification to open it, or grant Display Over Apps in Permissions."
            } else {
                "Android blocked opening $label from the background. Open Friday or enable Notifications and Display Over Apps."
            }
            SafeLog.w(TAG, "BAL prevented direct launch of $label ($packageName); notificationPosted=$posted")
            return LaunchOutcome(
                status = LaunchStatus.BLOCKED_BY_OS,
                packageName = packageName,
                label = label,
                message = msg,
                notificationPosted = posted,
                fallbackUsed = fallbackUsed
            )
        }

        return try {
            context.startActivity(intent)
            LaunchOutcome(
                status = LaunchStatus.DISPATCHED,
                packageName = packageName,
                label = label,
                message = "Opening $label.",
                fallbackUsed = fallbackUsed
            )
        } catch (_: ActivityNotFoundException) {
            LaunchOutcome(
                status = LaunchStatus.MISSING_APP,
                packageName = packageName,
                label = label,
                message = "$label is not installed or cannot handle this request.",
                fallbackUsed = fallbackUsed
            )
        } catch (se: SecurityException) {
            val posted = postTapToOpenNotification(context, label, intent, notificationId)
            SafeLog.w(TAG, "SecurityException launching $label: ${se.message}; notificationPosted=$posted")
            LaunchOutcome(
                status = LaunchStatus.BLOCKED_BY_OS,
                packageName = packageName,
                label = label,
                message = if (posted) {
                    "Android blocked opening $label right now. Tap the notification to open it."
                } else {
                    "Android blocked opening $label right now. Open Friday and try again."
                },
                notificationPosted = posted,
                fallbackUsed = fallbackUsed
            )
        } catch (t: Throwable) {
            SafeLog.e(TAG, "Failed to launch $label ($packageName)", t)
            LaunchOutcome(
                status = LaunchStatus.FAILED,
                packageName = packageName,
                label = label,
                message = "Could not open $label.",
                fallbackUsed = fallbackUsed
            )
        }
    }

    private fun postTapToOpenNotification(
        context: Context,
        label: String,
        intent: Intent,
        notificationId: Int
    ): Boolean {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return runCatching {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return false
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Friday Action Shortcuts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Tap to open apps or searches when Android restricts background launches."
            }
            nm.createNotificationChannel(channel)

            val pending = PendingIntent.getActivity(
                context,
                notificationId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_search)
                .setContentTitle("Tap to open $label")
                .setContentText("Android paused background launch. Tap here to continue.")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pending)
                .build()
            nm.notify(notificationId, notification)
            true
        }.getOrDefault(false)
    }
}
