package com.friday.assistant.wake

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import com.friday.assistant.core.audio.AudioClientRole
import com.friday.assistant.core.audio.AudioInputRoute
import com.friday.assistant.core.audio.AudioSessionManager
import com.friday.assistant.core.audio.PcmPreRollRingBuffer
import com.friday.assistant.core.audio.SpeechInputGain
import com.friday.assistant.core.logging.SafeLog
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ceil
import kotlin.math.log10
import kotlin.math.sqrt

enum class WakeModelProfile {
    ZH_EN_PHONEME
}

data class WakeCaptureDiagnostics(
    val isCapturing: Boolean = false,
    val isClientSilenced: Boolean = false,
    val framesProcessed: Long = 0L,
    val rmsDbfs: Float = -90f,
    val noiseFloorDbfs: Float = -90f,
    val snrDb: Float = 0f,
    val appliedGain: Float = 1f,
    val clippedSamples: Long = 0L,
    val decodeP50Us: Long = 0L,
    val decodeP95Us: Long = 0L,
    val activeAudioDevice: String? = null,
    val audioSessionId: Long? = null,
    val keywordsThreshold: Float = 0.25f,
    val numThreads: Int = 1,
    val modelProfile: WakeModelProfile = WakeModelProfile.ZH_EN_PHONEME,
    val lastError: String? = null,
    val modelLoadCount: Int = 0
)

object PcmAudioMath {
    fun pcm16ToFloat(pcm: ShortArray, count: Int = pcm.size): FloatArray {
        val out = FloatArray(count)
        for (i in 0 until count) {
            out[i] = pcm[i] / 32768.0f
        }
        return out
    }

    fun computeRmsDbfs(pcm: ShortArray, count: Int = pcm.size): Float {
        if (count <= 0) return -90f
        var sumSq = 0.0
        for (i in 0 until count) {
            val s = pcm[i] / 32768.0
            sumSq += s * s
        }
        val rms = sqrt(sumSq / count)
        return if (rms <= 1e-6) -90f else (20.0 * log10(rms)).toFloat()
    }

    fun computeRmsDbfs(samples: FloatArray, count: Int = samples.size): Float {
        if (count <= 0) return -90f
        var sumSq = 0.0
        for (i in 0 until count) {
            val s = samples[i].toDouble()
            sumSq += s * s
        }
        val rms = sqrt(sumSq / count)
        return if (rms <= 1e-6) -90f else (20.0 * log10(rms)).toFloat()
    }

    fun sensitivityToThreshold(sensitivity: Float): Float {
        val clamped = sensitivity.coerceIn(0f, 1f)
        return (0.42f - clamped * 0.34f).coerceIn(0.08f, 0.42f)
    }

    fun percentile(values: List<Long>, p: Double): Long {
        if (values.isEmpty()) return 0L
        val sorted = values.sorted()
        val idx = (ceil(p * sorted.size).toInt() - 1).coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }
}

@Singleton
class SherpaWakeWordEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val audioSessionManager: AudioSessionManager
) : WakeWordEngine {

    constructor(context: Context) : this(context, AudioSessionManager())

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lifecycleMutex = Mutex()
    private val preRollBuffer = PcmPreRollRingBuffer(PcmPreRollRingBuffer.DEFAULT_PREROLL_SAMPLES)

    @Volatile
    private var captureJob: Job? = null
    @Volatile
    private var activeAudioRecord: AudioRecord? = null
    @Volatile
    private var activeLeaseId: Long? = null
    @Volatile
    private var stopRequested: Boolean = false

    private var cachedSpotter: KeywordSpotter? = null
    private var cachedThreshold: Float? = null
    private var cachedThreads: Int? = null
    private var modelLoads = 0
    private var activeKeywords: String? = null

    private val _detections = MutableSharedFlow<WakeDetectionEvent>(extraBufferCapacity = 16)
    override val detections: Flow<WakeDetectionEvent> = _detections.asSharedFlow()

    private val _diagnostics = MutableStateFlow(WakeCaptureDiagnostics())
    val diagnostics: StateFlow<WakeCaptureDiagnostics> = _diagnostics.asStateFlow()

    override suspend fun start(keyword: String, sensitivity: Float, numThreads: Int) {
        startIfPermitted(keyword, sensitivity, numThreads) { true }
    }

    override suspend fun startIfPermitted(
        keyword: String,
        sensitivity: Float,
        numThreads: Int,
        canStart: () -> Boolean
    ) {
        lifecycleMutex.withLock {
            if (!canStart()) return
            val threads = numThreads.coerceIn(1, 2)
            val threshold = PcmAudioMath.sensitivityToThreshold(sensitivity)
            val keywords = WakeKeywords.phonemes(keyword)
            if (captureJob?.isActive == true && activeKeywords == keywords &&
                activeLeaseId != null && audioSessionManager.isLeaseActive(activeLeaseId!!) &&
                _diagnostics.value.keywordsThreshold == threshold && _diagnostics.value.numThreads == threads
            ) return
            stopActiveCaptureLocked()
            activeKeywords = keywords
            stopRequested = false
            _diagnostics.value = WakeCaptureDiagnostics(
                isCapturing = true,
                keywordsThreshold = threshold,
                numThreads = threads,
                modelLoadCount = modelLoads
            )
            captureJob = scope.launch {
                runCaptureLoop(keyword, threshold, threads, keywords)
            }
        }
    }

    override suspend fun stop() {
        lifecycleMutex.withLock {
            stopActiveCaptureLocked()
        }
    }

    private suspend fun stopActiveCaptureLocked() {
        val job = captureJob
        captureJob = null
        stopRequested = true
        requestStopActiveRecorder()
        if (job != null) {
            job.cancel()
            val joined = withTimeoutOrNull(SHUTDOWN_JOIN_TIMEOUT_MS) {
                job.join()
                true
            } ?: false
            if (!joined) {
                SafeLog.w(TAG, "Wake capture join timed out after ${SHUTDOWN_JOIN_TIMEOUT_MS}ms; forcing lease release")
                activeLeaseId?.let { audioSessionManager.release(it) }
                activeLeaseId = null
            }
        }
        _diagnostics.value = _diagnostics.value.copy(isCapturing = false)
    }

    // Service destruction cannot launch cleanup in a scope it immediately cancels.
    fun cancelCapture() {
        stopRequested = true
        requestStopActiveRecorder()
        captureJob?.cancel()
        captureJob = null
        activeLeaseId?.let { audioSessionManager.release(it) }
        activeLeaseId = null
        _diagnostics.value = _diagnostics.value.copy(isCapturing = false)
    }

    override fun drainPreRollPcm16(maxSamples: Int): ShortArray {
        val raw = preRollBuffer.snapshotAndClear()
        val boundedMax = maxSamples.coerceIn(MIN_PREROLL_SAMPLES, MAX_PREROLL_SAMPLES)
        return if (raw.size <= boundedMax) {
            raw
        } else {
            raw.copyOfRange(raw.size - boundedMax, raw.size)
        }
    }

    private fun requestStopActiveRecorder() {
        val rec = activeAudioRecord
        if (rec != null) {
            runCatching {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop()
                }
            }
        }
    }

    fun createSpotter(
        keywordsThreshold: Float = 0.25f,
        keywordsScore: Float = LIVE_KEYWORDS_SCORE,
        numThreads: Int = 1
    ): KeywordSpotter {
        val transducer = OnlineTransducerModelConfig(
            encoder = "$ZH_EN_DIR/encoder-epoch-13-avg-2-chunk-16-left-64.int8.onnx",
            decoder = "$ZH_EN_DIR/decoder-epoch-13-avg-2-chunk-16-left-64.onnx",
            joiner = "$ZH_EN_DIR/joiner-epoch-13-avg-2-chunk-16-left-64.int8.onnx"
        )
        val dir = ZH_EN_DIR
        val config = KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = transducer,
                tokens = "$dir/tokens.txt",
                modelType = "zipformer2",
                numThreads = numThreads.coerceIn(1, 2)
            ),
            maxActivePaths = 4,
            keywordsFile = "$dir/keywords.txt",
            keywordsScore = keywordsScore,
            keywordsThreshold = keywordsThreshold,
            numTrailingBlanks = 2
        )
        return KeywordSpotter(assetManager = context.assets, config = config)
    }

    suspend fun evaluatePcm16kHz(
        samples: FloatArray,
        keywordsThreshold: Float = 0.25f,
        keywordsScore: Float = 1.5f,
        keyword: String = "Hey Friday"
    ): List<WakeDetectionEvent> = withContext(Dispatchers.Default) {
        val spotter = createSpotter(keywordsThreshold, keywordsScore)
        val stream = spotter.createStream(keywords = WakeKeywords.phonemes(keyword))
        val inputGain = SpeechInputGain()
        val found = mutableListOf<WakeDetectionEvent>()
        try {
            // Prime chunked zipformer left context with 0.25s silence (live mic always has standby context)
            stream.acceptWaveform(FloatArray(SAMPLE_RATE / 4), SAMPLE_RATE)
            val chunkSize = 1600 // 100 ms at 16 kHz
            var offset = 0
            while (offset < samples.size) {
                val end = (offset + chunkSize).coerceAtMost(samples.size)
                val chunk = samples.copyOfRange(offset, end)
                inputGain.apply(chunk)
                stream.acceptWaveform(chunk, SAMPLE_RATE)
                while (spotter.isReady(stream)) {
                    spotter.decode(stream)
                    val res = spotter.getResult(stream)
                    if (res.keyword.isNotBlank()) {
                        if (WakeKeywords.accepts(keyword, res.keyword)) found += WakeDetectionEvent(
                            keyword = res.keyword.trim(),
                            confidence = 1.0f,
                            detectedAtElapsedMs = SystemClock.elapsedRealtime()
                        )
                        spotter.reset(stream)
                    }
                }
                offset = end
            }
            // Flush trailing context with 0.5s silence
            stream.acceptWaveform(FloatArray(SAMPLE_RATE / 2), SAMPLE_RATE)
            stream.inputFinished()
            while (spotter.isReady(stream)) {
                spotter.decode(stream)
                val res = spotter.getResult(stream)
                if (res.keyword.isNotBlank()) {
                    if (WakeKeywords.accepts(keyword, res.keyword)) found += WakeDetectionEvent(
                        keyword = res.keyword.trim(),
                        confidence = 1.0f,
                        detectedAtElapsedMs = SystemClock.elapsedRealtime()
                    )
                    spotter.reset(stream)
                }
            }
        } finally {
            stream.release()
            spotter.release()
        }
        found
    }

    @SuppressLint("MissingPermission")
    private suspend fun runCaptureLoop(
        rawPhrase: String,
        keywordsThreshold: Float,
        numThreads: Int,
        keywords: String
    ) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        var spotter: KeywordSpotter? = null
        var stream: com.k2fsa.sherpa.onnx.OnlineStream? = null
        var audioRecord: AudioRecord? = null
        var recordingCallback: AudioManager.AudioRecordingCallback? = null
        var captureWakeLock: PowerManager.WakeLock? = null
        var leaseId: Long? = null

        try {
            withContext(kotlinx.coroutines.NonCancellable) {
                val lease = audioSessionManager.acquire(
                    role = AudioClientRole.WAKE_WORD,
                    ownerTag = "SherpaWakeWordEngine",
                    shutdownTimeoutMs = SHUTDOWN_JOIN_TIMEOUT_MS
                ) { revokedId ->
                    if (activeLeaseId == revokedId) {
                        stopRequested = true
                        requestStopActiveRecorder()
                        captureJob?.cancel()
                    }
                }
                leaseId = lease.sessionId
                activeLeaseId = lease.sessionId
                _diagnostics.value = _diagnostics.value.copy(audioSessionId = lease.sessionId)
            }
            val acquiredLeaseId = leaseId!!

            if (stopRequested || !currentCoroutineContext().isActive) return

            captureWakeLock = context.getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Friday:WakeCapture")
                .apply {
                    setReferenceCounted(false)
                    acquire(10 * 60_000L)
                }
            var renewWakeLockAt = SystemClock.elapsedRealtime() + 5 * 60_000L
            // Retain model weights between commands; each turn gets a fresh decoder stream.
            if (cachedThreshold != keywordsThreshold || cachedThreads != numThreads) {
                cachedSpotter?.release()
                cachedSpotter = null
            }
            spotter = cachedSpotter ?: createSpotter(
                keywordsThreshold = keywordsThreshold, numThreads = numThreads
            ).also {
                cachedSpotter = it
                cachedThreshold = keywordsThreshold
                cachedThreads = numThreads
                modelLoads++
            }
            _diagnostics.value = _diagnostics.value.copy(modelLoadCount = modelLoads)
            stream = spotter.createStream(keywords = keywords)

            val minBufBytes = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBufBytes <= 0) {
                throw IllegalStateException("AudioRecord.getMinBufferSize failed: $minBufBytes")
            }
            val bufferSizeBytes = (minBufBytes * 2).coerceAtLeast(CHUNK_SAMPLES * 2 * 4)

            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()

            val audioManager = context.getSystemService(AudioManager::class.java)
            val bluetoothInput = audioManager.mode == AudioManager.MODE_IN_COMMUNICATION &&
                audioManager.availableCommunicationDevices.any {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
            audioRecord = AudioRecord.Builder()
                .setAudioSource(if (bluetoothInput) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSizeBytes)
                .build()

            if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                audioRecord.release()
                audioRecord = AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.MIC)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufferSizeBytes)
                    .build()
            }
            check(audioRecord.state == AudioRecord.STATE_INITIALIZED) {
                "AudioRecord failed to initialize (state=${audioRecord.state})"
            }
            activeAudioRecord = audioRecord

            val sessionIdForCallback = acquiredLeaseId
            val clientAudioSessionId = audioRecord.audioSessionId
            recordingCallback = object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                    if (stopRequested || !audioSessionManager.isLeaseActive(sessionIdForCallback)) {
                        audioSessionManager.recordStaleCallbackDropped()
                        return
                    }
                    val mine = configs.firstOrNull {
                        it.clientAudioSessionId == clientAudioSessionId
                    } ?: return
                    val silenced = mine.isClientSilenced
                    val devName = mine.audioDevice?.let {
                        "${it.productName} (type=${it.type})"
                    }
                    _diagnostics.value = _diagnostics.value.copy(
                        isClientSilenced = silenced,
                        activeAudioDevice = devName
                    )
                    if (silenced) {
                        SafeLog.w(TAG, "AudioRecord client silenced by system capture policy")
                    }
                }
            }
            val directExecutor = Executor { it.run() }
            audioRecord.registerAudioRecordingCallback(directExecutor, recordingCallback)

            audioRecord.startRecording()
            check(audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                "AudioRecord failed to start recording"
            }

            val pcmBuffer = ShortArray(CHUNK_SAMPLES)
            val decodeTimingsUs = ArrayDeque<Long>(TIMING_WINDOW)
            val inputGain = SpeechInputGain(
                adaptiveNoiseFloor = true,
                route = if (bluetoothInput) AudioInputRoute.BLUETOOTH_SCO else AudioInputRoute.VOICE_RECOGNITION
            )
            preRollBuffer.clear()
            var framesProcessed = 0L
            var clippedTotal = 0L
            var lastDetectMs = 0L
            // Re-apply on the actual loop thread after suspension points so OxygenOS OGuard
            // does not migrate audio decode onto throttled efficiency cores when backgrounded.
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }

            while (currentCoroutineContext().isActive && !stopRequested) {
                if (SystemClock.elapsedRealtime() >= renewWakeLockAt) {
                    captureWakeLock.acquire(10 * 60_000L)
                    renewWakeLockAt = SystemClock.elapsedRealtime() + 5 * 60_000L
                }
                val read = audioRecord.read(pcmBuffer, 0, pcmBuffer.size, AudioRecord.READ_BLOCKING)
                if (read < 0) {
                    if (read == AudioRecord.ERROR_DEAD_OBJECT) {
                        audioSessionManager.recordDeadObjectRecovery()
                        SafeLog.w(TAG, "AudioRecord ERROR_DEAD_OBJECT; stopping capture for clean recovery")
                        _diagnostics.value = _diagnostics.value.copy(lastError = "AudioRecord.ERROR_DEAD_OBJECT")
                    } else if (!stopRequested) {
                        SafeLog.w(TAG, "AudioRecord.read returned error=$read")
                        _diagnostics.value = _diagnostics.value.copy(lastError = "AudioRecord.read=$read")
                    }
                    break
                }
                if (read == 0) continue

                preRollBuffer.write(pcmBuffer, read)
                val startNs = SystemClock.elapsedRealtimeNanos()
                val floats = PcmAudioMath.pcm16ToFloat(pcmBuffer, read)
                val metrics = inputGain.applyWithMetrics(floats)
                clippedTotal += metrics.clippedSamples

                stream.acceptWaveform(floats, SAMPLE_RATE)
                while (spotter.isReady(stream)) {
                    spotter.decode(stream)
                    val res = spotter.getResult(stream)
                    if (res.keyword.isNotBlank()) {
                        val now = SystemClock.elapsedRealtime()
                        if (WakeKeywords.accepts(rawPhrase, res.keyword) && now - lastDetectMs > COOLDOWN_MS) {
                            lastDetectMs = now
                            SafeLog.i(TAG, "Wake detected: ${res.keyword}")
                            _detections.tryEmit(
                                WakeDetectionEvent(
                                    keyword = res.keyword.trim(),
                                    confidence = 1.0f,
                                    detectedAtElapsedMs = now
                                )
                            )
                        }
                        spotter.reset(stream)
                    }
                }

                val elapsedUs = (SystemClock.elapsedRealtimeNanos() - startNs) / 1000L
                if (decodeTimingsUs.size >= TIMING_WINDOW) decodeTimingsUs.removeFirst()
                decodeTimingsUs.addLast(elapsedUs)
                framesProcessed++

                if (framesProcessed % 10L == 0L) {
                    val timingsSnapshot = decodeTimingsUs.toList()
                    _diagnostics.value = _diagnostics.value.copy(
                        framesProcessed = framesProcessed,
                        rmsDbfs = metrics.rmsDbfs,
                        noiseFloorDbfs = metrics.noiseFloorDbfs,
                        snrDb = metrics.snrDb,
                        appliedGain = metrics.appliedGain,
                        clippedSamples = clippedTotal,
                        decodeP50Us = PcmAudioMath.percentile(timingsSnapshot, 0.50),
                        decodeP95Us = PcmAudioMath.percentile(timingsSnapshot, 0.95)
                    )
                    if (framesProcessed % 150L == 0L) {
                        val d = _diagnostics.value
                        SafeLog.d(
                            TAG,
                            "KWS phrase='$rawPhrase' frames=$framesProcessed rms=${"%.1f".format(d.rmsDbfs)}dB " +
                                "floor=${"%.1f".format(d.noiseFloorDbfs)}dB snr=${"%.1f".format(d.snrDb)}dB " +
                                "gain=${"%.2f".format(d.appliedGain)}x thr=${"%.3f".format(d.keywordsThreshold)} " +
                                "score=${"%.1f".format(LIVE_KEYWORDS_SCORE)} p95=${d.decodeP95Us}us silenced=${d.isClientSilenced}"
                        )
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            SafeLog.e(TAG, "Wake capture failed", t)
            _diagnostics.value = _diagnostics.value.copy(
                isCapturing = false,
                lastError = t.message ?: t::class.simpleName
            )
        } finally {
            SafeLog.i(
                TAG,
                "[LIFECYCLE] Wake capture exiting (leaseId=$leaseId, stopRequested=$stopRequested)"
            )
            activeAudioRecord = null
            recordingCallback?.let { cb ->
                runCatching { audioRecord?.unregisterAudioRecordingCallback(cb) }
            }
            runCatching {
                if (audioRecord?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    audioRecord.stop()
                }
            }
            runCatching { audioRecord?.release() }
            runCatching { stream?.release() }
            // Model stays warm for the next turn; the stream and microphone are per capture.
            runCatching { if (captureWakeLock?.isHeld == true) captureWakeLock.release() }
            if (leaseId != null) {
                if (activeLeaseId == leaseId) activeLeaseId = null
                audioSessionManager.release(leaseId)
            }
            _diagnostics.value = _diagnostics.value.copy(isCapturing = false)
        }
    }

    companion object {
        private const val TAG = "SherpaWake"
        private const val SAMPLE_RATE = 16_000
        private const val CHUNK_SAMPLES = 512 // 32 ms
        private const val COOLDOWN_MS = 1500L
        private const val TIMING_WINDOW = 200
        private const val SHUTDOWN_JOIN_TIMEOUT_MS = 1_500L
        private const val MIN_PREROLL_SAMPLES = 4_800 // 300 ms @ 16 kHz
        private const val MAX_PREROLL_SAMPLES = 12_000 // 750 ms @ 16 kHz
        private const val LIVE_KEYWORDS_SCORE = 2.2f // Boosted for 1m far-field wake recall
        private const val ZH_EN_DIR = "sherpa/kws-zh-en"
    }
}
