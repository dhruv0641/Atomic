package com.friday.assistant.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.audio.SpeechInputGain
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.log10
import kotlin.math.sqrt

/** Owns live 16 kHz mono PCM input supplied through RecognizerIntent.EXTRA_AUDIO_SOURCE. */
@SuppressLint("MissingPermission")
internal class MicrophonePcmSource(context: Context) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val headsetInput = audioManager.mode == AudioManager.MODE_IN_COMMUNICATION &&
        audioManager.availableCommunicationDevices.any {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }
    private val finished = AtomicBoolean(false)
    private val recorder = AudioRecord.Builder()
        .setAudioSource(if (headsetInput) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.MIC)
        .setAudioFormat(
            AudioFormat.Builder()
                .setSampleRate(16_000)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build()
        )
        .setBufferSizeInBytes(
            AudioRecord.getMinBufferSize(16_000, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(1280) * 4
        )
        .build()
    private val pipe = try {
        check(recorder.state == AudioRecord.STATE_INITIALIZED) { "Microphone failed to initialize" }
        ParcelFileDescriptor.createPipe()
    } catch (error: Throwable) {
        recorder.release()
        throw error
    }
    val readFd: ParcelFileDescriptor get() = pipe[0]

    suspend fun stream(onLevel: (Float) -> Unit) {
        try {
            ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { output ->
                if (finished.get()) return
                recorder.startRecording()
                check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    "Microphone failed to start"
                }
                val samples = ShortArray(320)
                val bytes = ByteArray(640)
                val leveler = SpeechInputGain()
                var nextLevelLogAt = 0L
                while (currentCoroutineContext().isActive && !finished.get()) {
                    val count = recorder.read(samples, 0, samples.size, AudioRecord.READ_BLOCKING)
                    if (count < 0) {
                        check(finished.get()) { "Microphone read failed: $count" }
                        break
                    }
                    if (count == 0) continue
                    var sum = 0.0
                    for (index in 0 until count) {
                        val sample = samples[index].toInt()
                        val normalized = sample / 32768.0
                        sum += normalized * normalized
                    }
                    val rms = sqrt(sum / count)
                    val gain = leveler.gainForRms(rms)
                    for (index in 0 until count) {
                        val sample = (samples[index] * gain).toInt().coerceIn(-32768, 32767)
                        bytes[index * 2] = sample.toByte()
                        bytes[index * 2 + 1] = (sample shr 8).toByte()
                    }
                    val dbfs = if (rms <= 1e-6) -90f else (20 * log10(rms)).toFloat()
                    onLevel(dbfs)
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now >= nextLevelLogAt) {
                        SafeLog.d("LiveAsrSession", "Mic rawDbfs=${dbfs.toInt()} gain=$gain routedDevice=${recorder.routedDevice?.type}")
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
        finished.set(true)
        runCatching { recorder.stop() }
    }

    fun closePipe() {
        runCatching { pipe[0].close() }
        runCatching { pipe[1].close() }
    }

    fun release() {
        recorder.release()
    }
}
