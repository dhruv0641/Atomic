package com.friday.assistant.system.automation

import android.Manifest
import android.bluetooth.*
import android.content.*
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.*
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.provider.CalendarContract
import android.provider.DocumentsContract
import androidx.core.content.ContextCompat
import com.friday.assistant.core.automation.*
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

data class AutomationContextObservation(val token: String?)

/** Reads current context, never accepts notification/Intent text as evidence of a condition. */
@Singleton
class AutomationContextSource @Inject constructor(@ApplicationContext private val context: Context) {
    private val batteryLoopGuard = AutomationLoopGuard()
    @Volatile var foreground: Boolean = false

    suspend fun sample(rule: AutomationRule): AutomationContextObservation? = withContext(Dispatchers.IO) {
        try {
            when (val trigger = rule.trigger) {
                is AutomationTrigger.BatteryBelow -> {
                    val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                        ?: return@withContext null
                    val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                    if (level < 0 || scale <= 0) null else {
                        val percent = (100L * level / scale).toInt().coerceIn(0, 100)
                        val currentlyLow = rule.eventCursor.token == "battery_low"
                        AutomationContextObservation(
                            batteryLoopGuard.batteryLowToken(percent, trigger.percent, currentlyLow)
                        )
                    }
                }
                is AutomationTrigger.WifiConnected -> wifi(trigger)
                is AutomationTrigger.BluetoothConnected -> {
                    if (!granted(Manifest.permission.BLUETOOTH_CONNECT)) return@withContext null
                    val addresses = connectedBluetoothAddresses() ?: return@withContext null
                    AutomationContextObservation(if (addresses.any { it.equals(trigger.deviceAddress, true) }) "bluetooth_connected" else null)
                }
                is AutomationTrigger.CalendarBefore -> calendar(trigger)
                is AutomationTrigger.DownloadedPdf -> downloadedPdf(rule, trigger)
                is AutomationTrigger.VoicePhrase -> AutomationContextObservation(rule.eventCursor.token.takeIf {
                    rule.eventCursor.pendingAtMs?.let { at -> System.currentTimeMillis() - at in 0..5 * 60_000L } == true
                })
                else -> null
            }
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (_: SecurityException) { null
        } catch (_: Exception) { null }
    }

    @Suppress("DEPRECATION")
    private fun wifi(trigger: AutomationTrigger.WifiConnected): AutomationContextObservation? {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val onWifi = connectivity.allNetworks.any { connectivity.getNetworkCapabilities(it)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
        if (!onWifi) return AutomationContextObservation(null)
        if (trigger.networkName == null) return AutomationContextObservation("wifi_connected")
        // A foreground location grant is not background SSID access. Redaction/unknown identity never matches.
        if (!foreground || !granted(Manifest.permission.ACCESS_FINE_LOCATION) ||
            !context.getSystemService(LocationManager::class.java).isLocationEnabled) return null
        val raw = context.getSystemService(WifiManager::class.java).connectionInfo.ssid
        if (raw == WifiManager.UNKNOWN_SSID || raw.isBlank()) return null
        val ssid = raw.removeSurrounding("\"")
        return AutomationContextObservation(if (ssid == trigger.networkName) "wifi_connected" else null)
    }

    private suspend fun connectedBluetoothAddresses(): Set<String>? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return null
        val manager = context.getSystemService(BluetoothManager::class.java)
        val adapter = manager.adapter ?: return emptySet()
        if (!adapter.isEnabled) return emptySet()
        val addresses = mutableSetOf<String>()
        addresses += manager.getConnectedDevices(BluetoothProfile.GATT).map { it.address }
        for (profile in listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET, BluetoothProfile.LE_AUDIO)) {
            val connected = withTimeoutOrNull(600) {
                suspendCancellableCoroutine<Set<String>> { continuation ->
                    val finished = AtomicBoolean()
                    val proxy = AtomicReference<BluetoothProfile?>()
                    fun close(value: BluetoothProfile) { runCatching { adapter.closeProfileProxy(profile, value) } }
                    continuation.invokeOnCancellation { finished.set(true); proxy.getAndSet(null)?.let(::close) }
                    val requested = adapter.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
                        override fun onServiceConnected(type: Int, service: BluetoothProfile) {
                            proxy.set(service)
                            if (finished.compareAndSet(false, true)) {
                                val result = try {
                                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)
                                        service.connectedDevices.map { it.address }.toSet() else emptySet()
                                } catch (_: SecurityException) { emptySet() }
                                proxy.getAndSet(null)?.let(::close)
                                continuation.resume(result)
                            } else proxy.getAndSet(null)?.let(::close)
                        }
                        override fun onServiceDisconnected(type: Int) {
                            if (finished.compareAndSet(false, true)) continuation.resume(emptySet())
                        }
                    }, profile)
                    if (!requested && finished.compareAndSet(false, true)) continuation.resume(emptySet())
                }
            }
            // Unknown profile state fails closed rather than falsely confirming a disconnect.
            if (connected == null) return null
            addresses += connected
        }
        return addresses
    }

    private fun calendar(trigger: AutomationTrigger.CalendarBefore): AutomationContextObservation? {
        if (!granted(Manifest.permission.READ_CALENDAR)) return null
        val now = System.currentTimeMillis()
        val entries = mutableListOf<AutomationCalendarOccurrence>()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, now - 15 * 60_000L)
            ContentUris.appendId(it, now + (trigger.leadMinutes + 60) * 60_000L)
        }.build()
        context.contentResolver.query(uri, arrayOf(CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END, CalendarContract.Instances.STATUS, CalendarContract.Instances.SELF_ATTENDEE_STATUS,
            CalendarContract.Instances.ALL_DAY), null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { cursor ->
            var inspected = 0
            while (inspected++ < 100 && cursor.moveToNext()) {
                if (cursor.getInt(3) == CalendarContract.Events.STATUS_CANCELED ||
                    cursor.getInt(4) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED || cursor.getInt(5) != 0) continue
                entries += AutomationCalendarOccurrence(cursor.getLong(0), cursor.getLong(1), cursor.getLong(2))
            }
        } ?: return null
        return AutomationContextObservation(AutomationContextPolicy.calendarToken(entries, trigger, now))
    }

    private fun downloadedPdf(rule: AutomationRule, trigger: AutomationTrigger.DownloadedPdf): AutomationContextObservation? {
        val raw = trigger.treeUri ?: return null
        val tree = Uri.parse(raw)
        if (tree.scheme != "content" || tree.authority !in LOCAL_DOCUMENTS || !DocumentsContract.isTreeUri(tree) ||
            context.contentResolver.persistedUriPermissions.none { it.isReadPermission && it.uri == tree }) return null
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        var latest: Pair<String, Long>? = null
        context.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_SIZE), null, null, DocumentsContract.Document.COLUMN_LAST_MODIFIED + " DESC")?.use { cursor ->
            var inspected = 0
            while (inspected++ < 100 && cursor.moveToNext()) {
                if (cursor.getString(1) != "application/pdf") continue
                val modified = cursor.getLong(2)
                val size = cursor.getLong(3)
                if (modified < rule.updatedAtMs || modified > System.currentTimeMillis() || size !in 1..32L * 1024 * 1024) continue
                val document = DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0)).toString()
                if (latest == null || modified > latest!!.second) latest = document to modified
            }
        } ?: return null
        val token = latest?.let { (document, modified) ->
            "pdf:" + MessageDigest.getInstance("SHA-256").digest(document.toByteArray())
                .joinToString("") { "%02x".format(it) } + ":" + modified
        }
        return AutomationContextObservation(token)
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    companion object {
        private val LOCAL_DOCUMENTS = setOf("com.android.externalstorage.documents", "com.android.providers.downloads.documents")
    }
}
