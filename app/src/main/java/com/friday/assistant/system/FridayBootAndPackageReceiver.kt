package com.friday.assistant.system

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.settings.BatteryMode
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Handles BOOT_COMPLETED and MY_PACKAGE_REPLACED recovery while respecting Android 15-17
 * microphone foreground service launch restrictions.
 */
class FridayBootAndPackageReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }

        val pendingResult = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val ep = EntryPointAccessors.fromApplication(appContext, FridaySystemEntryPoint::class.java)
                val settings = ep.settingsRepository().settings.first()
                val snapshot = OxygenOsGuideHelper.inspect(appContext)
                ep.accessibilityBridgeState().syncSettingsStatus(snapshot.isAccessibilityEnabled)

                val hasMic = ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED

                val shouldWantWake = settings.wakeWordEnabled &&
                    settings.batteryMode != BatteryMode.BATTERY_SAVER &&
                    hasMic

                if (!shouldWantWake) {
                    if (settings.wakeWordEnabled && !hasMic) {
                        ep.wakeRuntimeRegistry().update {
                            it.copy(
                                requiresUserResume = true,
                                resumeGuidance = "Microphone permission was revoked. Open Friday to re-enable wake listening."
                            )
                        }
                    }
                    return@launch
                }

                if (action == Intent.ACTION_MY_PACKAGE_REPLACED) {
                    val started = FridayAssistantService.tryStartOrSync(appContext)
                    if (!started) {
                        val msg = "App updated. Tap Resume Wake to restart hands-free listening."
                        ep.wakeRuntimeRegistry().update {
                            it.copy(requiresUserResume = true, resumeGuidance = msg, statusMessage = msg)
                        }
                        WakeRecoveryNotifier.postResumeNotification(appContext, msg)
                    }
                } else {
                    // Android 15+ prohibits starting FOREGROUND_SERVICE_TYPE_MICROPHONE directly from BOOT_COMPLETED.
                    val msg = "Device restarted. Open Friday or tap Resume Wake to reactivate hands-free listening."
                    SafeLog.i(TAG, "BOOT_COMPLETED received; posting actionable wake resume guidance")
                    ep.wakeRuntimeRegistry().update {
                        it.copy(
                            isServiceRunning = false,
                            isWakeListening = false,
                            requiresUserResume = true,
                            resumeGuidance = msg,
                            statusMessage = "Tap to resume wake after reboot"
                        )
                    }
                    WakeRecoveryNotifier.postResumeNotification(appContext, msg)
                }

                FridayWidgetProvider.updateAllWidgets(appContext, "Tap to Resume Wake", wakeActive = false)
                FridayTileService.requestTileSync(appContext)
            } catch (t: Throwable) {
                SafeLog.w(TAG, "Recovery receiver error for $action: ${t.message}")
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "FridayBootReceiver"
    }
}
