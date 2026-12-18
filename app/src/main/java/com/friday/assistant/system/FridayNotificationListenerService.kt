package com.friday.assistant.system

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.friday.assistant.automation.NotificationExtractor
import com.friday.assistant.automation.NotificationHostBridge
import com.friday.assistant.automation.NotificationStore
import com.friday.assistant.core.logging.SafeLog
import dagger.hilt.android.EntryPointAccessors

class FridayNotificationListenerService : NotificationListenerService(), NotificationHostBridge {

    private val entryPoint: FridaySystemEntryPoint by lazy {
        EntryPointAccessors.fromApplication(applicationContext, FridaySystemEntryPoint::class.java)
    }

    private val store: NotificationStore by lazy { entryPoint.notificationStore() }

    override fun onListenerConnected() {
        super.onListenerConnected()
        store.attachHostBridge(this)
        store.setListenerConnected(true)
        SafeLog.i(TAG, "NotificationListener connected")
        syncActiveNotifications()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        store.detachHostBridge()
        store.setListenerConnected(false)
        SafeLog.i(TAG, "NotificationListener disconnected")
    }

    override fun onDestroy() {
        store.detachHostBridge()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val label = resolveAppLabel(sbn.packageName)
        val extracted = NotificationExtractor.extract(sbn, label, packageName) ?: return
        store.onNotificationPosted(extracted.first, extracted.second)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        store.onNotificationRemoved(sbn.key)
    }

    override fun dismissNotification(key: String): Boolean =
        runCatching {
            cancelNotification(key)
            true
        }.getOrDefault(false)

    override fun dismissAllDismissible(): Int {
        val active = runCatching { activeNotifications }.getOrNull() ?: return 0
        var dismissed = 0
        for (sbn in active) {
            if (sbn.packageName == packageName) continue
            val isOngoing = (sbn.notification.flags and Notification.FLAG_ONGOING_EVENT) != 0
            if (isOngoing) continue
            if (dismissNotification(sbn.key)) dismissed++
        }
        return dismissed
    }

    private fun syncActiveNotifications() {
        val list = runCatching { activeNotifications }.getOrNull() ?: return
        val extracted = list.mapNotNull { sbn ->
            NotificationExtractor.extract(sbn, resolveAppLabel(sbn.packageName), packageName)
        }
        store.replaceAllActive(extracted)
    }

    private fun resolveAppLabel(pkg: String): String =
        runCatching {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(pkg)

    companion object {
        private const val TAG = "FridayNotifListener"
    }
}
