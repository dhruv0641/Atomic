package com.friday.assistant.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.SystemClock
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.wake.PcmAudioMath
import com.friday.assistant.wake.SherpaSileroVad
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.sin

data class EchoBargeInProbeResult(
    val modeBefore: Int,
    val modeDuring: Int,
    val modeAfter: Int,
    val speakerRouted: Boolean,
    val speakerName: String?,
    val aecAvailable: Boolean,
    val aecEnabled: Boolean,
    val focusGranted: Boolean,
    val micSilencedDuringPlayback: Boolean,
    val playbackPeakMicRmsDbfs: Float,
    val playbackMeanVadProb: Float,
    val playbackMaxVadProb: Float,
    val playbackFalseBargeIns: Int,
    val bargeInStopLatencyMs: Long?,
    val modeChangedEventsObserved: Int,
    val error: String? = null
)

@Singleton
class CommunicationAudioProbe @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sileroVad: SherpaSileroVad
) {
    @SuppressLint("MissingPermission")
    suspend fun runSpeakerAecAndBargeInProbe(): EchoBargeInProbeResult = withContext(Dispatchers.IO) {
        val audioManager = context.getSystemService(AudioManager::class.java)
        val previousMode = audioManager.mode
        if (previousMode == AudioManager.MODE_IN_CALL ||
            previousMode == AudioManager.MODE_RINGTONE
        ) {
            return@withContext EchoBargeInProbeResult(
                modeBefore = previousMode,
                modeDuring = previousMode,
                modeAfter = previousMode,
                speakerRouted = false,
                speakerName = null,
                aecAvailable = false,
                aecEnabled = false,
                focusGranted = false,
                micSilencedDuringPlayback = false,
                playbackPeakMicRmsDbfs = -90f,
                playbackMeanVadProb = 0f,
                playbackMaxVadProb = 0f,
                playbackFalseBargeIns = 0,
                bargeInStopLatencyMs = null,
                modeChangedEventsObserved = 0,
                error = "Active telephony call/ringtone (mode=$previousMode); refused to enter MODE_IN_COMMUNICATION"
            )
        }
        var modeDuring = previousMode
        var speakerRouted = false
        var speakerName: String? = null
        var aecAvailable = false
        var aecEnabled = false
        var focusGranted = false
        var micSilenced = false
        var modeChangedCount = 0

        var aec: AcousticEchoCanceler? = null
        var audioRecord: AudioRecord? = null
        var audioTrack: AudioTrack? = null
        var vadSession: SherpaSileroVad.Session? = null
        var focusRequest: AudioFocusRequest? = null
        var recordingCallback: AudioManager.AudioRecordingCallback? = null

        val modeListener = AudioManager.OnModeChangedListener { newMode ->
            modeChangedCount++
            SafeLog.i(TAG, "AudioManager mode changed -> $newMode")
        }

        val rawResult = try {
            val directExecutor = Executor { it.run() }
            audioManager.addOnModeChangedListener(directExecutor, modeListener)

            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            modeDuring = audioManager.mode

            val speaker = audioManager.availableCommunicationDevices
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            if (speaker != null) {
                speakerRouted = audioManager.setCommunicationDevice(speaker)
                speakerName = "${speaker.productName} (type=${speaker.type})"
            }

            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()

            focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener { change ->
                    SafeLog.d(TAG, "AudioFocus change=$change")
                }
                .build()
            focusGranted = audioManager.requestAudioFocus(focusRequest) ==
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED

            val recMinBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val recFormat = AudioFormat.Builder()
                .setSampleRate(SAMPLE_RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()

            audioRecord = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(recFormat)
                .setBufferSizeInBytes((recMinBuf * 2).coerceAtLeast(WINDOW_SIZE * 2 * 4))
                .build()
            check(audioRecord.state == AudioRecord.STATE_INITIALIZED) {
                "VOICE_COMMUNICATION AudioRecord failed to initialize"
            }

            aecAvailable = AcousticEchoCanceler.isAvailable()
            if (aecAvailable) {
                aec = AcousticEchoCanceler.create(audioRecord.audioSessionId)
                if (aec != null) {
                    aec.enabled = true
                    aecEnabled = aec.enabled
                }
            }

            recordingCallback = object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                    val mine = configs.firstOrNull {
                        it.clientAudioSessionId == audioRecord.audioSessionId
                    } ?: return
                    if (mine.isClientSilenced) micSilenced = true
                }
            }
            audioRecord.registerAudioRecordingCallback(directExecutor, recordingCallback)

            val trackMinBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val trackFormat = AudioFormat.Builder()
                .setSampleRate(SAMPLE_RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()

            audioTrack = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(trackFormat)
                .setBufferSizeInBytes((trackMinBuf * 2).coerceAtLeast(SAMPLE_RATE))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            vadSession = sileroVad.createSession(threshold = 0.5f)

            audioRecord.startRecording()
            audioTrack.play()

            // Play a modulated 350 Hz + 700 Hz speech-band probe tone for ~1.5s while reading mic
            val toneChunk = ShortArray(WINDOW_SIZE)
            var phase = 0.0
            val vadProbs = mutableListOf<Float>()
            var peakRms = -90f
            var falseBargeIns = 0
            val micBuf = ShortArray(WINDOW_SIZE)

            // Let AEC adapt for 400ms (write probe audio + capture mic)
            repeat(45) { step ->
                for (i in toneChunk.indices) {
                    val envelope = if ((step / 8) % 2 == 0) 0.35 else 0.15
                    val sample = (sin(phase * 2.0 * PI * 350.0 / SAMPLE_RATE) * 0.6 +
                        sin(phase * 2.0 * PI * 720.0 / SAMPLE_RATE) * 0.4) * envelope * 32767.0
                    toneChunk[i] = sample.toInt().coerceIn(-32767, 32767).toShort()
                    phase += 1.0
                }
                audioTrack.write(toneChunk, 0, toneChunk.size, AudioTrack.WRITE_BLOCKING)
                val read = audioRecord.read(micBuf, 0, micBuf.size, AudioRecord.READ_BLOCKING)
                if (read == WINDOW_SIZE) {
                    val floats = PcmAudioMath.pcm16ToFloat(micBuf, read)
                    val prob = vadSession.computeProbability(floats)
                    val rms = PcmAudioMath.computeRmsDbfs(micBuf, read)
                    // Skip first 12 windows (~384ms) while AEC converges
                    if (step >= 12) {
                        vadProbs += prob
                        if (rms > peakRms) peakRms = rms
                        if (prob >= 0.65f) falseBargeIns++
                    }
                }
            }

            // Measure immediate AudioTrack pause + flush barge-in stop latency
            val bargeStartNs = SystemClock.elapsedRealtimeNanos()
            audioTrack.pause()
            audioTrack.flush()
            val bargeLatencyMs = (SystemClock.elapsedRealtimeNanos() - bargeStartNs) / 1_000_000L

            // Allow listener delivery
            delay(50L)

            val meanProb = if (vadProbs.isEmpty()) 0f else vadProbs.average().toFloat()
            val maxProb = vadProbs.maxOrNull() ?: 0f

            EchoBargeInProbeResult(
                modeBefore = previousMode,
                modeDuring = modeDuring,
                modeAfter = previousMode, // updated in return after cleanup below
                speakerRouted = speakerRouted,
                speakerName = speakerName,
                aecAvailable = aecAvailable,
                aecEnabled = aecEnabled,
                focusGranted = focusGranted,
                micSilencedDuringPlayback = micSilenced,
                playbackPeakMicRmsDbfs = peakRms,
                playbackMeanVadProb = meanProb,
                playbackMaxVadProb = maxProb,
                playbackFalseBargeIns = falseBargeIns,
                bargeInStopLatencyMs = bargeLatencyMs,
                modeChangedEventsObserved = modeChangedCount
            )
        } catch (t: Throwable) {
            SafeLog.e(TAG, "Speaker AEC probe failed", t)
            EchoBargeInProbeResult(
                modeBefore = previousMode,
                modeDuring = modeDuring,
                modeAfter = audioManager.mode,
                speakerRouted = speakerRouted,
                speakerName = speakerName,
                aecAvailable = aecAvailable,
                aecEnabled = aecEnabled,
                focusGranted = focusGranted,
                micSilencedDuringPlayback = micSilenced,
                playbackPeakMicRmsDbfs = -90f,
                playbackMeanVadProb = 0f,
                playbackMaxVadProb = 0f,
                playbackFalseBargeIns = 0,
                bargeInStopLatencyMs = null,
                modeChangedEventsObserved = modeChangedCount,
                error = t.message ?: t::class.simpleName
            )
        } finally {
            recordingCallback?.let { cb ->
                runCatching { audioRecord?.unregisterAudioRecordingCallback(cb) }
            }
            runCatching { aec?.release() }
            runCatching {
                if (audioRecord?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    audioRecord.stop()
                }
                audioRecord?.release()
            }
            runCatching {
                audioTrack?.stop()
                audioTrack?.release()
            }
            runCatching { vadSession?.close() }
            runCatching { focusRequest?.let { audioManager.abandonAudioFocusRequest(it) } }
            runCatching { audioManager.clearCommunicationDevice() }
            runCatching { audioManager.mode = previousMode }
            runCatching { audioManager.removeOnModeChangedListener(modeListener) }
        }
        return@withContext rawResult.copy(modeAfter = audioManager.mode)
    }

    companion object {
        private const val TAG = "CommAudioProbe"
        private const val SAMPLE_RATE = 16_000
        private const val WINDOW_SIZE = 512
    }
}
