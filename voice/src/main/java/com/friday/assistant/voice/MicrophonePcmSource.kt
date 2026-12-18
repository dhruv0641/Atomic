package com.friday.assistant.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.friday.assistant.core.audio.AudioClientRole
import com.friday.assistant.core.audio.AudioInputRoute
import com.friday.assistant.core.audio.AudioSessionLease
import com.friday.assistant.core.audio.AudioSessionManager
import com.friday.assistant.core.audio.SpeechInputGain
import com.friday.assistant.core.logging.SafeLog
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import java.util.concurrent.atomic.AtomicBoolean

data class AudioCaptureTelemetry(
    val rmsDbfs: Float = -90f,
    val noiseFloorDbfs: Float = -90f,
    val snrDb: Float = 0f,
    val appliedGain: Float = 1f,
    val isClientSilenced: Boolean = false,
    val activeAudioDevice: String? = null
)

/** Owns live 16 kHz mono PCM input supplied through RecognizerIntent.EXTRA_AUDIO_SOURCE. */
@SuppressLint("MissingPermission")
internal class MicrophonePcmSource private constructor(
    private val audioSessionManager: AudioSessionManager,
    private val lease: AudioSessionLease,
    private val route: AudioInputRoute,
    private val recorder: AudioRecord,
    private val pipe: Array<ParcelFileDescriptor>,
    private val preRollPcm16: ShortArray
) {
    private val finished = AtomicBoolean(false)
    private val released = AtomicBoolean(false)
    private val clientSilenced = AtomicBoolean(false)
    private val recordStateLock = Any()
    @Volatile
    private var activeDeviceLabel: String? = null
    private var recordingCallback: AudioManager.AudioRecordingCallback? = null

    val readFd: ParcelFileDescriptor get() = pipe[0]

    suspend fun stream(
        onLevel: (Float) -> Unit,
        onTelemetry: (AudioCaptureTelemetry) -> Unit = {}
    ) {
        val cb = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                if (finished.get() || !audioSessionManager.isLeaseActive(lease.sessionId)) {
                    audioSessionManager.recordStaleCallbackDropped()
                    return
                }
                val mine = configs.firstOrNull {
                    it.clientAudioSessionId == recorder.audioSessionId
                } ?: return
                val silenced = mine.isClientSilenced
                val dev = mine.audioDevice?.let { "${it.productName} (type=${it.type})" }
                clientSilenced.set(silenced)
                activeDeviceLabel = dev
                if (silenced) {
                    SafeLog.w("LiveAsrSession", "ASR AudioRecord client silenced by system capture policy")
                }
                onTelemetry(
                    AudioCaptureTelemetry(
                        isClientSilenced = silenced,
                        activeAudioDevice = dev
                    )
                )
            }
        }
        recordingCallback = cb
        runCatching {
            recorder.registerAudioRecordingCallback({ it.run() }, cb)
        }

        try {
            ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { output ->
                synchronized(recordStateLock) {
                    if (finished.get()) return
                    recorder.startRecording()
                    check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        "Microphone failed to start"
                    }
                }

                val leveler = SpeechInputGain(adaptiveNoiseFloor = true, route = route)
                if (preRollPcm16.isNotEmpty() && !finished.get()) {
                    val preBytes = ByteArray(preRollPcm16.size * 2)
                    leveler.applyPcm16(preRollPcm16, preRollPcm16.size, preBytes)
                    output.write(preBytes)
                }

                val samples = ShortArray(320)
                val bytes = ByteArray(640)
                var nextLevelLogAt = 0L
                while (currentCoroutineContext().isActive && !finished.get()) {
                    val count = recorder.read(samples, 0, samples.size, AudioRecord.READ_BLOCKING)
                    if (count < 0) {
                        if (count == AudioRecord.ERROR_DEAD_OBJECT) {
                            audioSessionManager.recordDeadObjectRecovery()
                            SafeLog.w("LiveAsrSession", "Microphone AudioRecord ERROR_DEAD_OBJECT")
                            break
                        }
                        if (!finished.get()) {
                            SafeLog.w("LiveAsrSession", "Microphone read failed: $count")
                        }
                        break
                    }
                    if (count == 0) continue

                    val metrics = leveler.applyPcm16(samples, count, bytes)
                    onLevel(metrics.rmsDbfs)
                    val dev = activeDeviceLabel ?: recorder.routedDevice?.let {
                        "${it.productName} (type=${it.type})"
                    }
                    onTelemetry(
                        AudioCaptureTelemetry(
                            rmsDbfs = metrics.rmsDbfs,
                            noiseFloorDbfs = metrics.noiseFloorDbfs,
                            snrDb = metrics.snrDb,
                            appliedGain = metrics.appliedGain,
                            isClientSilenced = clientSilenced.get(),
                            activeAudioDevice = dev
                        )
                    )
                    val now = SystemClock.elapsedRealtime()
                    if (now >= nextLevelLogAt) {
                        SafeLog.d(
                            "LiveAsrSession",
                            "Mic rawDbfs=${metrics.rmsDbfs.toInt()} floor=${metrics.noiseFloorDbfs.toInt()} " +
                                "snr=${"%.1f".format(metrics.snrDb)}dB gain=${"%.2f".format(metrics.appliedGain)} " +
                                "silenced=${clientSilenced.get()} routedDevice=${recorder.routedDevice?.type}"
                        )
                        nextLevelLogAt = now + 1_000L
                    }
                    output.write(bytes, 0, count * 2)
                }
            }
        } catch (error: Exception) {
            if (!finished.get()) SafeLog.w("LiveAsrSession", "Microphone pipe failed: ${error.message}")
        } finally {
            finish()
            runCatching { pipe[1].close() }
        }
    }

    fun finish() {
        if (finished.compareAndSet(false, true)) {
            synchronized(recordStateLock) {
                runCatching {
                    if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        recorder.stop()
                    }
                }
            }
        }
    }

    fun closePipe() {
        runCatching { pipe[0].close() }
        runCatching { pipe[1].close() }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        finish()
        recordingCallback?.let { cb ->
            runCatching { recorder.unregisterAudioRecordingCallback(cb) }
        }
        recordingCallback = null
        closePipe()
        synchronized(recordStateLock) {
            runCatching { recorder.release() }
        }
        audioSessionManager.release(lease.sessionId)
    }

    companion object {
        suspend fun open(
            context: Context,
            audioSessionManager: AudioSessionManager,
            preRollPcm16: ShortArray = ShortArray(0)
        ): MicrophonePcmSource {
            lateinit var sourceRef: MicrophonePcmSource
            var created = false
            val lease = audioSessionManager.acquire(
                role = AudioClientRole.ASR_CAPTURE,
                ownerTag = "MicrophonePcmSource"
            ) {
                if (created) {
                    sourceRef.finish()
                    sourceRef.closePipe()
                }
            }

            try {
                val audioManager = context.getSystemService(AudioManager::class.java)
                val bleDevice = audioManager.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
                val scoDevice = audioManager.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                }
                val wiredDevice = audioManager.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_USB_HEADSET
                }
                val headsetActive = audioManager.mode == AudioManager.MODE_IN_COMMUNICATION &&
                    (bleDevice != null || scoDevice != null)
                val route = when {
                    headsetActive && bleDevice != null -> AudioInputRoute.BLE_HEADSET
                    headsetActive -> AudioInputRoute.BLUETOOTH_SCO
                    wiredDevice != null -> AudioInputRoute.WIRED_HEADSET
                    else -> AudioInputRoute.VOICE_RECOGNITION
                }

                val format = AudioFormat.Builder()
                    .setSampleRate(16_000)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
                val bufSize = AudioRecord.getMinBufferSize(
                    16_000,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(1280) * 4

                var recorder = AudioRecord.Builder()
                    .setAudioSource(
                        if (headsetActive) MediaRecorder.AudioSource.VOICE_COMMUNICATION
                        else MediaRecorder.AudioSource.VOICE_RECOGNITION
                    )
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufSize)
                    .build()

                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    recorder.release()
                    recorder = AudioRecord.Builder()
                        .setAudioSource(MediaRecorder.AudioSource.MIC)
                        .setAudioFormat(format)
                        .setBufferSizeInBytes(bufSize)
                        .build()
                }
                check(recorder.state == AudioRecord.STATE_INITIALIZED) {
                    recorder.release()
                    "Microphone failed to initialize"
                }

                val pipe = try {
                    ParcelFileDescriptor.createPipe()
                } catch (err: Throwable) {
                    recorder.release()
                    throw err
                }

                sourceRef = MicrophonePcmSource(
                    audioSessionManager = audioSessionManager,
                    lease = lease,
                    route = route,
                    recorder = recorder,
                    pipe = pipe,
                    preRollPcm16 = preRollPcm16
                )
                created = true
                return sourceRef
            } catch (t: Throwable) {
                audioSessionManager.release(lease.sessionId)
                throw t
            }
        }
    }
}
