package com.friday.assistant.system

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.friday.assistant.automation.NotificationExtractor
import com.friday.assistant.automation.NotificationStore
import com.friday.assistant.core.logging.SafeLog
import dagger.hilt.android.EntryPointAccessors

class FridayNotificationListenerService : NotificationListenerService() {

    private val entryPoint: FridaySystemEntryPoint by lazy {
        EntryPointAccessors.fromApplication(applicationContext, FridaySystemEntryPoint::class.java)
    }

    private val store: NotificationStore by lazy { entryPoint.notificationStore() }

    override fun onListenerConnected() {
        super.onListenerConnected()
        store.setListenerConnected(true)
        SafeLog.i(TAG, "NotificationListener connected")
        syncActiveNotifications()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        store.setListenerConnected(false)
        SafeLog.i(TAG, "NotificationListener disconnected")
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
