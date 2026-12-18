package com.friday.assistant.voice

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.friday.assistant.core.logging.SafeLog
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executor

data class AudioRouteSnapshot(
    val audioMode: Int = AudioManager.MODE_NORMAL,
    val isInTelephonyCall: Boolean = false,
    val hasBluetoothHeadset: Boolean = false,
    val hasWiredOrUsbHeadset: Boolean = false,
    val preferredDeviceLabel: String? = null
)

sealed interface AudioRouteEvent {
    data class TelephonyPreempted(val mode: Int) : AudioRouteEvent
    data object TelephonyEnded : AudioRouteEvent
    data class HeadsetChanged(val connected: Boolean, val deviceLabel: String?) : AudioRouteEvent
}

/**
 * Monitors Bluetooth SCO/BLE/wired audio device hot-swapping and Android telephony
 * call state transitions (`MODE_IN_CALL`, `MODE_RINGTONE`) with deterministic recovery (§8.3 / P2-8).
 */
class AudioRoutingMonitor(context: Context) {

    private val audioManager: AudioManager = context.getSystemService(AudioManager::class.java)
    private val _snapshot = MutableStateFlow(inspectCurrentSnapshot())
    val snapshot: StateFlow<AudioRouteSnapshot> = _snapshot.asStateFlow()

    private val _events = MutableSharedFlow<AudioRouteEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<AudioRouteEvent> = _events.asSharedFlow()

    private var modeListener: AudioManager.OnModeChangedListener? = null
    private var deviceCallback: AudioDeviceCallback? = null
    private var started = false

    fun start() {
        if (started) return
        started = true
        _snapshot.value = inspectCurrentSnapshot()

        val directExecutor = Executor { it.run() }
        val modeCb = AudioManager.OnModeChangedListener { newMode ->
            val prev = _snapshot.value
            val inCall = isTelephonyMode(newMode)
            val updated = inspectCurrentSnapshot().copy(audioMode = newMode, isInTelephonyCall = inCall)
            _snapshot.value = updated
            if (inCall && !prev.isInTelephonyCall) {
                SafeLog.w(TAG, "Telephony call preempted audio mode ($newMode)")
                _events.tryEmit(AudioRouteEvent.TelephonyPreempted(newMode))
            } else if (!inCall && prev.isInTelephonyCall && newMode == AudioManager.MODE_NORMAL) {
                SafeLog.i(TAG, "Telephony call ended; audio mode returned to MODE_NORMAL")
                _events.tryEmit(AudioRouteEvent.TelephonyEnded)
            }
        }
        modeListener = modeCb
        runCatching { audioManager.addOnModeChangedListener(directExecutor, modeCb) }

        val devCb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                val hadHeadset = _snapshot.value.hasBluetoothHeadset || _snapshot.value.hasWiredOrUsbHeadset
                val next = inspectCurrentSnapshot()
                _snapshot.value = next
                val hasHeadsetNow = next.hasBluetoothHeadset || next.hasWiredOrUsbHeadset
                if (!hadHeadset && hasHeadsetNow) {
                    SafeLog.i(TAG, "Headset connected: ${next.preferredDeviceLabel}")
                    _events.tryEmit(AudioRouteEvent.HeadsetChanged(true, next.preferredDeviceLabel))
                }
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                val hadHeadset = _snapshot.value.hasBluetoothHeadset || _snapshot.value.hasWiredOrUsbHeadset
                val next = inspectCurrentSnapshot()
                _snapshot.value = next
                val hasHeadsetNow = next.hasBluetoothHeadset || next.hasWiredOrUsbHeadset
                if (hadHeadset && !hasHeadsetNow) {
                    SafeLog.i(TAG, "Headset disconnected; reverting communication route")
                    _events.tryEmit(AudioRouteEvent.HeadsetChanged(false, next.preferredDeviceLabel))
                }
            }
        }
        deviceCallback = devCb
        runCatching { audioManager.registerAudioDeviceCallback(devCb, Handler(Looper.getMainLooper())) }
    }

    fun stop() {
        if (!started) return
        started = false
        modeListener?.let { runCatching { audioManager.removeOnModeChangedListener(it) } }
        deviceCallback?.let { runCatching { audioManager.unregisterAudioDeviceCallback(it) } }
        modeListener = null
        deviceCallback = null
    }

    fun inspectCurrentSnapshot(): AudioRouteSnapshot {
        val mode = runCatching { audioManager.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        val devices = runCatching { audioManager.availableCommunicationDevices }.getOrDefault(emptyList())
        val btDevice = findBluetoothCommunicationDevice(devices)
        val wiredDevice = devices.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
        val speakerDevice = devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        val preferred = btDevice ?: wiredDevice ?: speakerDevice
        return AudioRouteSnapshot(
            audioMode = mode,
            isInTelephonyCall = isTelephonyMode(mode),
            hasBluetoothHeadset = btDevice != null,
            hasWiredOrUsbHeadset = wiredDevice != null,
            preferredDeviceLabel = preferred?.let { "${it.productName} (type=${it.type})" }
        )
    }

    fun routePreferredCommunicationDevice(): AudioDeviceInfo? {
        if (isTelephonyMode(audioManager.mode)) return null
        val devices = audioManager.availableCommunicationDevices
        val preferred = findBluetoothCommunicationDevice(devices)
            ?: devices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_USB_HEADSET
            }
            ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        preferred?.let { audioManager.setCommunicationDevice(it) }
        return preferred
    }

    companion object {
        private const val TAG = "AudioRoutingMonitor"

        fun isTelephonyMode(mode: Int): Boolean =
            mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_RINGTONE

        fun findBluetoothCommunicationDevice(devices: List<AudioDeviceInfo>): AudioDeviceInfo? =
            devices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            }

        fun selectPreferredDeviceType(availableTypes: List<Int>): Int? = when {
            AudioDeviceInfo.TYPE_BLE_HEADSET in availableTypes -> AudioDeviceInfo.TYPE_BLE_HEADSET
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO in availableTypes -> AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            AudioDeviceInfo.TYPE_WIRED_HEADSET in availableTypes -> AudioDeviceInfo.TYPE_WIRED_HEADSET
            AudioDeviceInfo.TYPE_USB_HEADSET in availableTypes -> AudioDeviceInfo.TYPE_USB_HEADSET
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER in availableTypes -> AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            else -> availableTypes.firstOrNull()
        }
    }
}
