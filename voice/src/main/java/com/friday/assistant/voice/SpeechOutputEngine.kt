package com.friday.assistant.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.providers.PcmResampler
import com.friday.assistant.settings.FridaySettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Splits streamed assistant text deltas at meaningful sentence or clause boundaries
 * for low-latency incremental TTS playback (§8.7 / P2-6).
 */
class SpeechClauseSplitter(
    private val minSentenceChars: Int = 10,
    private val minClauseChars: Int = 24
) {
    private val buffer = StringBuilder()
    private var receivedDelta = false

    fun appendDelta(delta: String): List<String> {
        if (delta.isEmpty()) return emptyList()
        receivedDelta = true
        buffer.append(delta)
        val ready = mutableListOf<String>()
        while (true) {
            val text = buffer.toString()
            val strongIdx = text.indexOfAny(charArrayOf('.', '!', '?', '\n'))
            if (strongIdx >= minSentenceChars) {
                val chunk = text.substring(0, strongIdx + 1).trim()
                buffer.delete(0, strongIdx + 1)
                if (chunk.isNotEmpty()) ready += chunk
                continue
            }
            val softIdx = text.indexOfAny(charArrayOf(',', ';', ':', '—'))
            if (softIdx >= minClauseChars) {
                val chunk = text.substring(0, softIdx + 1).trim()
                buffer.delete(0, softIdx + 1)
                if (chunk.isNotEmpty()) ready += chunk
                continue
            }
            break
        }
        return ready
    }

    fun flushFinal(finalText: String? = null): String {
        val remaining = buffer.toString().trim()
        buffer.clear()
        val hadDeltas = receivedDelta
        receivedDelta = false
        return remaining.ifEmpty { if (hadDeltas) "" else finalText?.trim().orEmpty() }
    }

    fun clear() {
        buffer.clear()
        receivedDelta = false
    }

    fun isEmpty(): Boolean = buffer.isEmpty()
}

/**
 * Dedicated audio output coordinator managing 16 kHz `AudioTrack` PCM streaming,
 * incremental clause-level TTS playback, immediate barge-in flush, and playback telemetry.
 */
class SpeechOutputEngine(
    private val ttsSpeechEngine: TtsSpeechEngine,
    private val stateMachine: VoiceStateMachine
) {
    private val clauseSplitter = SpeechClauseSplitter()
    private var playbackQueue = Channel<ByteArray>(Channel.UNLIMITED)
    private var playbackJob: Job? = null
    @Volatile
    private var audioTrackRef: AudioTrack? = null

    private val pendingAudioChunks = AtomicInteger(0)
    private val writtenFrames = AtomicLong(0L)
    private val pcmPlaybackStartedElapsedMs = AtomicLong(0L)
    private val ignoreCurrentTurnAudio = AtomicBoolean(false)
    private val serverTurnComplete = AtomicBoolean(false)

    val isTtsSpeaking: Boolean get() = ttsSpeechEngine.isSpeaking.value
    val isPcmPlaying: Boolean get() = audioTrackRef?.playState == AudioTrack.PLAYSTATE_PLAYING
    val hasPendingPcm: Boolean get() = pendingAudioChunks.get() > 0

    fun activePlaybackStartedElapsedMs(): Long {
        val pcmStart = pcmPlaybackStartedElapsedMs.get()
        if (pcmStart > 0L && isPcmPlaying) return pcmStart
        val ttsStart = ttsSpeechEngine.playbackStartedElapsedMs.value
        if (ttsStart > 0L && isTtsSpeaking) return ttsStart
        return 0L
    }

    fun resetTurnAudioSuppression() {
        ignoreCurrentTurnAudio.set(false)
        serverTurnComplete.set(false)
    }

    fun markServerTurnComplete() {
        serverTurnComplete.set(true)
        ignoreCurrentTurnAudio.set(false)
    }

    fun isBufferEmpty(): Boolean = clauseSplitter.isEmpty()

    fun startPcmLoop(
        scope: CoroutineScope,
        attrs: AudioAttributes,
        onPcmDrained: () -> Unit
    ) {
        playbackQueue = Channel(Channel.UNLIMITED)
        pendingAudioChunks.set(0)
        playbackJob = scope.launch(Dispatchers.IO) {
            runAudioPlaybackLoop(attrs, onPcmDrained)
        }
    }

    suspend fun stopPcmLoop() {
        runCatching { playbackQueue.close() }
        runCatching { playbackJob?.cancelAndJoin() }
        playbackJob = null
        audioTrackRef = null
    }

    fun enqueuePcmAudio(pcmBytes: ByteArray, sampleRateHz: Int, sessionId: Long): Boolean {
        if (ignoreCurrentTurnAudio.get()) return false
        serverTurnComplete.set(false)
        val resampledPcm = if (sampleRateHz == OUTPUT_SAMPLE_RATE_HZ) {
            pcmBytes
        } else {
            PcmResampler.resamplePcm16Bytes(
                pcm16Bytes = pcmBytes,
                fromRateHz = sampleRateHz,
                toRateHz = OUTPUT_SAMPLE_RATE_HZ
            )
        }
        stateMachine.updatePlaybackState(PlaybackState.PLAYING_PCM, expectedSessionId = sessionId)
        pendingAudioChunks.incrementAndGet()
        if (playbackQueue.trySend(resampledPcm).isFailure) {
            pendingAudioChunks.decrementAndGet()
            return false
        }
        return true
    }

    fun enqueueTextDeltaForTts(
        scope: CoroutineScope,
        delta: String,
        isFinal: Boolean,
        settings: FridaySettings,
        sessionId: Long,
        onSpeechStarting: () -> Unit
    ) {
        val locale = settings.language.asrLocaleBcp47
        if (!isFinal && delta.isNotEmpty()) {
            val phrases = clauseSplitter.appendDelta(delta)
            if (phrases.isNotEmpty()) {
                onSpeechStarting()
                stateMachine.updatePlaybackState(PlaybackState.PLAYING_TTS, expectedSessionId = sessionId)
                phrases.forEach { phrase ->
                    scope.launch {
                        ttsSpeechEngine.speak(
                            text = phrase,
                            localeBcp47 = locale,
                            speechRate = settings.speechRate,
                            pitch = settings.voicePitch,
                            voiceName = settings.voiceName,
                            pauseAfterMs = settings.pauseDurationMs,
                            pronunciationOverrides = settings.pronunciationOverrides,
                            flushQueue = false
                        )
                    }
                }
            }
        } else if (isFinal) {
            val finalClause = clauseSplitter.flushFinal(delta)
            if (finalClause.isNotEmpty()) {
                onSpeechStarting()
                stateMachine.updatePlaybackState(PlaybackState.PLAYING_TTS, expectedSessionId = sessionId)
                scope.launch {
                    ttsSpeechEngine.speak(
                        text = finalClause,
                        localeBcp47 = locale,
                        speechRate = settings.speechRate,
                        pitch = settings.voicePitch,
                        voiceName = settings.voiceName,
                        pauseAfterMs = settings.pauseDurationMs,
                        pronunciationOverrides = settings.pronunciationOverrides,
                        flushQueue = false
                    )
                }
            }
        }
    }

    fun flushRemainingTts(scope: CoroutineScope, settings: FridaySettings) {
        val remaining = clauseSplitter.flushFinal()
        if (remaining.isNotEmpty()) {
            scope.launch {
                ttsSpeechEngine.speak(
                    text = remaining,
                    localeBcp47 = settings.language.asrLocaleBcp47,
                    speechRate = settings.speechRate,
                    pitch = settings.voicePitch,
                    voiceName = settings.voiceName,
                    pauseAfterMs = settings.pauseDurationMs,
                    pronunciationOverrides = settings.pronunciationOverrides,
                    flushQueue = false
                )
            }
        }
    }

    suspend fun speakSingleAndAwait(
        text: String,
        settings: FridaySettings,
        flushQueue: Boolean = true
    ): Boolean {
        stateMachine.updatePlaybackState(PlaybackState.PLAYING_TTS)
        val ok = ttsSpeechEngine.speakAndAwait(
            text = text,
            localeBcp47 = settings.language.asrLocaleBcp47,
            speechRate = settings.speechRate,
            pitch = settings.voicePitch,
            voiceName = settings.voiceName,
            pauseAfterMs = 0L,
            pronunciationOverrides = settings.pronunciationOverrides,
            flushQueue = flushQueue
        )
        stateMachine.updatePlaybackState(PlaybackState.IDLE)
        return ok
    }

    fun flushImmediate(suppressRemainingTurnAudio: Boolean) {
        if (suppressRemainingTurnAudio) {
            ignoreCurrentTurnAudio.set(true)
        }
        stateMachine.updatePlaybackState(PlaybackState.FLUSHING)
        while (playbackQueue.tryReceive().isSuccess) {
            // Drain pending audio frames immediately
        }
        pendingAudioChunks.set(0)
        audioTrackRef?.let { pauseAndFlushTrack(it) }
        clauseSplitter.clear()
        ttsSpeechEngine.stop()
        stateMachine.updatePlaybackState(PlaybackState.IDLE)
    }

    private suspend fun runAudioPlaybackLoop(
        attrs: AudioAttributes,
        onPcmDrained: () -> Unit
    ) {
        val minBuf = AudioTrack.getMinBufferSize(
            OUTPUT_SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val format = AudioFormat.Builder()
            .setSampleRate(OUTPUT_SAMPLE_RATE_HZ)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()

        val track = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format)
            .setBufferSizeInBytes((minBuf * 2).coerceAtLeast(OUTPUT_SAMPLE_RATE_HZ))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        audioTrackRef = track
        writtenFrames.set(0L)

        var isPlaying = false
        var emptyStallMs = 0L

        try {
            while (playbackJob?.isActive == true) {
                if (!isPlaying) {
                    val firstChunk = playbackQueue.receiveCatching().getOrNull() ?: break
                    if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                        track.play()
                        pcmPlaybackStartedElapsedMs.set(SystemClock.elapsedRealtime())
                    }
                    isPlaying = true
                    emptyStallMs = 0L
                    writeAudioChunk(track, firstChunk)
                } else {
                    if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                        isPlaying = false
                        emptyStallMs = 0L
                        continue
                    }
                    val polled = playbackQueue.tryReceive()
                    if (polled.isClosed) break
                    val nextNow = polled.getOrNull()
                    if (nextNow != null) {
                        emptyStallMs = 0L
                        writeAudioChunk(track, nextNow)
                        continue
                    }

                    delay(30L)
                    emptyStallMs += 30L

                    val afterDelay = playbackQueue.tryReceive()
                    if (afterDelay.isClosed) break
                    val nextChunk = afterDelay.getOrNull()
                    if (nextChunk != null) {
                        emptyStallMs = 0L
                        writeAudioChunk(track, nextChunk)
                        continue
                    }

                    val head = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                    val target = writtenFrames.get()
                    val drained = head >= target
                    if (serverTurnComplete.get() && (drained || emptyStallMs >= 360L)) {
                        pauseAndFlushTrack(track)
                        isPlaying = false
                        emptyStallMs = 0L
                        stateMachine.updatePlaybackState(PlaybackState.IDLE)
                        onPcmDrained()
                    } else if (!serverTurnComplete.get() && emptyStallMs >= 900L && drained) {
                        pauseAndFlushTrack(track)
                        isPlaying = false
                        emptyStallMs = 0L
                        stateMachine.updatePlaybackState(PlaybackState.BUFFERING)
                    }
                }
            }
        } catch (t: Throwable) {
            if (t !is CancellationException) {
                SafeLog.w(TAG, "Playback loop stopped: ${t.message}")
            }
        } finally {
            audioTrackRef = null
            writtenFrames.set(0L)
            pcmPlaybackStartedElapsedMs.set(0L)
            runCatching {
                track.pause()
                track.flush()
                track.stop()
                track.release()
            }
            stateMachine.updatePlaybackState(PlaybackState.IDLE)
        }
    }

    private fun writeAudioChunk(track: AudioTrack, chunk: ByteArray) {
        try {
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                track.play()
                pcmPlaybackStartedElapsedMs.set(SystemClock.elapsedRealtime())
            }
            val writtenBytes = track.write(chunk, 0, chunk.size, AudioTrack.WRITE_BLOCKING)
            if (writtenBytes > 0) {
                writtenFrames.addAndGet((writtenBytes / 2).toLong())
            }
        } finally {
            pendingAudioChunks.updateAndGet { cur -> (cur - 1).coerceAtLeast(0) }
        }
    }

    private fun pauseAndFlushTrack(track: AudioTrack) {
        runCatching {
            track.pause()
            track.flush()
        }
        writtenFrames.set(0L)
        pcmPlaybackStartedElapsedMs.set(0L)
    }

    companion object {
        private const val TAG = "SpeechOutputEngine"
        const val OUTPUT_SAMPLE_RATE_HZ = 16_000
    }
}
