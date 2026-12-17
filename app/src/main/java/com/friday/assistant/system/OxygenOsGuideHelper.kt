package com.friday.assistant.system

import android.app.StatusBarManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.core.app.NotificationManagerCompat
import com.friday.assistant.R

data class SystemIntegrationSnapshot(
    val isIgnoringBatteryOptimizations: Boolean = false,
    val canDrawOverlays: Boolean = false,
    val isAssistantRoleAvailable: Boolean = false,
    val isDefaultAssistant: Boolean = false,
    val isNotificationListenerEnabled: Boolean = false,
    val isAccessibilityEnabled: Boolean = false
)

object OxygenOsGuideHelper {

    fun inspect(context: Context): SystemIntegrationSnapshot {
        val powerManager = context.getSystemService(PowerManager::class.java)
        val roleManager = context.getSystemService(RoleManager::class.java)
        val roleAvailable = roleManager?.isRoleAvailable(RoleManager.ROLE_ASSISTANT) == true
        val roleHeld = roleAvailable && roleManager.isRoleHeld(RoleManager.ROLE_ASSISTANT)
        val notifEnabled = NotificationManagerCompat.getEnabledListenerPackages(context)
            .contains(context.packageName)
        val a11yManager = context.getSystemService(AccessibilityManager::class.java)
        val expectedA11yId = ComponentName(context, FridayAccessibilityService::class.java).flattenToString()
        val expectedA11yShort = ComponentName(context, FridayAccessibilityService::class.java).flattenToShortString()
        val a11yEnabled = a11yManager
            ?.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            ?.any { info ->
                info.id == expectedA11yId || info.id == expectedA11yShort ||
                    info.resolveInfo?.serviceInfo?.name == FridayAccessibilityService::class.java.name
            } == true
        return SystemIntegrationSnapshot(
            isIgnoringBatteryOptimizations =
                powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true,
            canDrawOverlays = Settings.canDrawOverlays(context),
            isAssistantRoleAvailable = roleAvailable,
            isDefaultAssistant = roleHeld,
            isNotificationListenerEnabled = notifEnabled,
            isAccessibilityEnabled = a11yEnabled
        )
    }

    fun buildBatteryOptimizationIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}")
        )

    fun buildAppDetailsIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")
        )

    fun buildOverlayPermissionIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        )

    fun buildNotificationListenerSettingsIntent(): Intent =
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)

    fun buildAccessibilitySettingsIntent(): Intent =
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)

    fun buildAssistantRoleIntent(context: Context): Intent {
        val roleManager = context.getSystemService(RoleManager::class.java)
        return if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) {
            roleManager.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT)
        } else {
            Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)
        }
    }

    fun requestAddQuickSettingsTile(
        context: Context,
        onStatus: (Int) -> Unit
    ) {
        val statusBarManager = context.getSystemService(StatusBarManager::class.java)
        if (statusBarManager == null) {
            onStatus(-1)
            return
        }
        statusBarManager.requestAddTileService(
            ComponentName(context, FridayTileService::class.java),
            context.getString(R.string.tile_label_friday),
            Icon.createWithResource(context, R.drawable.ic_friday_tile),
            context.mainExecutor,
            onStatus
        )
    }

    val oxygenOsSteps: List<String> = listOf(
        "1. Tap 'Allow Unrestricted Battery' below to exempt Friday from Android Doze.",
        "2. Open App Info -> Battery usage -> enable 'Allow background activity' and 'Allow auto-launch'.",
        "3. Open Recent Tasks, tap the menu on Friday's card, and tap 'Lock' so OxygenOS does not swipe-kill wake listening.",
        "4. Choose 'Balanced' (screen-on/charging wake) or 'Low Latency' (24/7 screen-off wake) in Battery Mode."
    )
}
