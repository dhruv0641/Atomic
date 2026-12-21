package com.friday.assistant

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.voice.CommunicationAudioProbe
import com.friday.assistant.voice.OnDeviceAsrProbe
import com.friday.assistant.wake.SherpaSileroVad
import com.friday.assistant.wake.SherpaWakeWordEngine
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.coroutines.resume

@RunWith(AndroidJUnit4::class)
class PhaseSSpikeInstrumentedTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun ensureCleanAudioBeforeSpike(): Unit = runBlocking {
        val ep = dagger.hilt.android.EntryPointAccessors.fromApplication(
            context.applicationContext,
            com.friday.assistant.system.FridaySystemEntryPoint::class.java
        )
        ep.voiceController().interrupt()
        ep.voiceController().endSession()
        ep.wakeWordEngine().stop()
        com.friday.assistant.system.FridayAssistantService.stopService(context)
        ep.audioSessionManager().revokeCurrent()
    }

    @After
    fun cleanAudioAfterSpike(): Unit = runBlocking {
        val ep = dagger.hilt.android.EntryPointAccessors.fromApplication(
            context.applicationContext,
            com.friday.assistant.system.FridaySystemEntryPoint::class.java
        )
        ep.voiceController().interrupt()
        ep.wakeWordEngine().stop()
        com.friday.assistant.system.FridayAssistantService.stopService(context)
        ep.audioSessionManager().revokeCurrent()
    }

    @Test
    fun spike1_ttsHeyFridayTriggersAndNegativesDoNot() = runBlocking {
        val wakeEngine = SherpaWakeWordEngine(context)
        val sileroVad = SherpaSileroVad(context)
        val vadSession = sileroVad.createSession(threshold = 0.5f)
        var tts: TextToSpeech? = null
        try {
            val initOk = withTimeoutOrNull(10_000L) {
                suspendCancellableCoroutine { cont ->
                    tts = TextToSpeech(context) { status ->
                        if (cont.isActive) cont.resume(status == TextToSpeech.SUCCESS)
                    }
                }
            } ?: false
            assertTrue("TextToSpeech failed to initialize", initOk && tts != null)
            val engine = tts!!

            val cases = listOf(
                Triple("Hey Friday", Locale.forLanguageTag("en-IN"), true),
                Triple("Hey Friday.", Locale.US, true),
                Triple("Hello world", Locale.forLanguageTag("en-IN"), false),
                Triple("Set an alarm for seven AM", Locale.forLanguageTag("en-IN"), false),
                Triple("Good morning", Locale.US, false)
            )

            var positiveHits = 0
            var falsePositives = 0
            for ((idx, tc) in cases.withIndex()) {
                val (phrase, locale, expectedHit) = tc
                engine.language = locale
                val wavFile = File(context.cacheDir, "inst_tts_$idx.wav")
                wavFile.delete()
                val synthOk = withTimeoutOrNull(10_000L) {
                    suspendCancellableCoroutine { cont ->
                        val uid = "inst_$idx"
                        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) {}
                            override fun onDone(utteranceId: String?) {
                                if (utteranceId == uid && cont.isActive) cont.resume(true)
                            }
                            @Deprecated("Deprecated in Java")
                            override fun onError(utteranceId: String?) {
                                if (utteranceId == uid && cont.isActive) cont.resume(false)
                            }
                            override fun onError(utteranceId: String?, errorCode: Int) {
                                if (utteranceId == uid && cont.isActive) cont.resume(false)
                            }
                        })
                        if (engine.synthesizeToFile(phrase, null, wavFile, uid) != TextToSpeech.SUCCESS) {
                            if (cont.isActive) cont.resume(false)
                        }
                    }
                } ?: false
                assertTrue("TTS synthesis failed for $phrase", synthOk && wavFile.exists())

                val samples = decodeWavTo16kMonoFloat(wavFile)
                var maxVadProb = 0f
                var offset = 0
                while (offset + 512 <= samples.size) {
                    val p = vadSession.computeProbability(samples.copyOfRange(offset, offset + 512))
                    if (p > maxVadProb) maxVadProb = p
                    offset += 512
                }

                val hitsZhEn = wakeEngine.evaluatePcm16kHz(
                    samples,
                    keywordsThreshold = 0.25f,
                    keywordsScore = 1.5f
                )
                SafeLog.i(
                    TAG,
                    "TTS_CASE phrase='$phrase' locale=${locale.toLanguageTag()} samples=${samples.size} " +
                        "maxVad=${"%.3f".format(maxVadProb)} expected=$expectedHit " +
                        "zhEnHits=${hitsZhEn.map { it.keyword }}"
                )
                if (expectedHit && hitsZhEn.isNotEmpty()) positiveHits++
                if (!expectedHit && hitsZhEn.isNotEmpty()) falsePositives++
            }

            // Also verify silence gives low VAD prob and zero KWS hits
            val silence = FloatArray(16_000)
            val silenceVad = vadSession.computeProbability(FloatArray(512))
            val silenceHits = wakeEngine.evaluatePcm16kHz(silence)
            SafeLog.i(TAG, "SILENCE_CASE vad=${"%.4f".format(silenceVad)} hits=${silenceHits.size}")

            assertTrue("Expected zero false positives, got $falsePositives", falsePositives == 0)
            assertTrue("Expected both en-IN and en-US Hey Friday detections, got $positiveHits/2", positiveHits == 2)
            assertTrue("Expected silence VAD < 0.2, got $silenceVad", silenceVad < 0.2f)
        } finally {
            vadSession.close()
            runCatching { tts?.stop() }
            runCatching { tts?.shutdown() }
        }
    }

    @Test
    fun spike2_checkOnDeviceLocalesAndMicHandover() = runBlocking {
        val wakeEngine = SherpaWakeWordEngine(context)
        val probe = OnDeviceAsrProbe(context, wakeEngine)
        val locales = probe.checkLocales(listOf("en-IN", "hi-IN", "gu-IN", "en-US"))
        locales.forEach { report ->
            SafeLog.i(TAG, "LOCALE_REPORT ${report.locale} -> ${report.status} | ${report.detail}")
        }
        assertTrue("Expected locale report for en-IN", locales.any { it.locale == "en-IN" })

        val handover = probe.benchmarkMicHandover(locale = "en-IN", iterations = 5)
        SafeLog.i(
            TAG,
            "HANDOVER_REPORT en-IN: successes=${handover.successes}/${handover.iterations} " +
                "p50=${handover.p50Ms}ms p95=${handover.p95Ms}ms samples=${handover.samplesMs} err=${handover.lastError}"
        )
        assertTrue(
            "Expected all 5 mic handovers to succeed, got ${handover.successes}/5 (err=${handover.lastError})",
            handover.successes == 5 && handover.failures == 0
        )
    }

    @Test
    fun spike3_speakerAecAndModeRestore() = runBlocking {
        val sileroVad = SherpaSileroVad(context)
        val probe = CommunicationAudioProbe(context, sileroVad)
        val res = probe.runSpeakerAecAndBargeInProbe()
        SafeLog.i(
            TAG,
            "AEC_REPORT mode=${res.modeBefore}->${res.modeDuring}->${res.modeAfter} " +
                "speaker=${res.speakerRouted}(${res.speakerName}) aecAvail=${res.aecAvailable} " +
                "aecOn=${res.aecEnabled} focus=${res.focusGranted} silenced=${res.micSilencedDuringPlayback} " +
                "peakRms=${"%.1f".format(res.playbackPeakMicRmsDbfs)} vadMean=${"%.3f".format(res.playbackMeanVadProb)} " +
                "vadMax=${"%.3f".format(res.playbackMaxVadProb)} falseBarge=${res.playbackFalseBargeIns} " +
                "stopMs=${res.bargeInStopLatencyMs} err=${res.error}"
        )
        assertTrue("Expected AEC probe error == null, got ${res.error}", res.error == null)
        assertTrue("Expected MODE_IN_COMMUNICATION (3) during call, got ${res.modeDuring}", res.modeDuring == 3)
        assertTrue("Expected audio mode restored to modeBefore (${res.modeBefore}), got ${res.modeAfter}", res.modeAfter == res.modeBefore)
        assertTrue("Expected speaker routed = true", res.speakerRouted)
        assertTrue("Expected mic not silenced during playback", !res.micSilencedDuringPlayback)
    }

    @Test
    fun spike4_ttsAtomicAndHeyAtomicTriggerSherpaAndNegativesDoNot() = runBlocking {
        val wakeEngine = SherpaWakeWordEngine(context)
        var tts: TextToSpeech? = null
        try {
            val initOk = withTimeoutOrNull(10_000L) {
                suspendCancellableCoroutine { cont ->
                    tts = TextToSpeech(context) { status ->
                        if (cont.isActive) cont.resume(status == TextToSpeech.SUCCESS)
                    }
                }
            } ?: false
            assertTrue("TextToSpeech failed to initialize", initOk && tts != null)
            val engine = tts!!
            engine.language = Locale.forLanguageTag("en-IN")

            val cases = listOf(
                Triple("Atomic", Locale.forLanguageTag("en-IN"), true),
                Triple("Hey Atomic", Locale.forLanguageTag("en-IN"), true),
                Triple("Hey Atomic, turn on the flashlight", Locale.forLanguageTag("en-IN"), true),
                Triple("Atomic", Locale.US, true),
                Triple("Hey Atomic", Locale.US, true),
                Triple("Hello world", Locale.forLanguageTag("en-IN"), false),
                Triple("Good morning", Locale.US, false),
                Triple("Automated testing", Locale.forLanguageTag("en-IN"), false),
                Triple("Hey Adam", Locale.forLanguageTag("en-IN"), false)
            )
            var positiveHits = 0
            var falsePositives = 0

            for ((idx, tc) in cases.withIndex()) {
                val (spokenPhrase, locale, expectedHit) = tc
                engine.language = locale
                val wakeKeyword = if (spokenPhrase == "Hey Atomic") "Hey Atomic" else "Atomic"
                val wavFile = File(context.cacheDir, "inst_atomic_tts_$idx.wav")
                wavFile.delete()
                val synthOk = withTimeoutOrNull(10_000L) {
                    suspendCancellableCoroutine { cont ->
                        val uid = "atomic_inst_$idx"
                        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) {}
                            override fun onDone(utteranceId: String?) {
                                if (utteranceId == uid && cont.isActive) cont.resume(true)
                            }
                            @Deprecated("Deprecated in Java")
                            override fun onError(utteranceId: String?) {
                                if (utteranceId == uid && cont.isActive) cont.resume(false)
                            }
                            override fun onError(utteranceId: String?, errorCode: Int) {
                                if (utteranceId == uid && cont.isActive) cont.resume(false)
                            }
                        })
                        if (engine.synthesizeToFile(spokenPhrase, null, wavFile, uid) != TextToSpeech.SUCCESS) {
                            if (cont.isActive) cont.resume(false)
                        }
                    }
                } ?: false
                assertTrue("TTS synthesis failed for $spokenPhrase", synthOk && wavFile.exists())

                val rawSamples = decodeWavTo16kMonoFloat(wavFile)
                val hits = wakeEngine.evaluatePcm16kHz(
                    samples = rawSamples,
                    keywordsThreshold = 0.25f,
                    keywordsScore = 1.5f,
                    keyword = wakeKeyword
                )
                wavFile.delete()
                SafeLog.i(
                    TAG,
                    "ATOMIC_TTS phrase='$spokenPhrase' loc=${locale.toLanguageTag()} kw='$wakeKeyword' len=${rawSamples.size} " +
                        "hits25=${hits.map { it.keyword }}"
                )
                if (expectedHit && hits.isNotEmpty()) positiveHits++
                if (!expectedHit && hits.isNotEmpty()) falsePositives++
            }

            assertTrue("Expected zero false positives for Atomic, got $falsePositives", falsePositives == 0)
            assertTrue("Expected all 5 Atomic/Hey Atomic TTS phrases to trigger Sherpa KWS, got $positiveHits/5", positiveHits == 5)
        } finally {
            runCatching { tts?.stop() }
            runCatching { tts?.shutdown() }
        }
    }

    /** Opt-in acoustic test: changes media volume temporarily and restores it in finally. */
    @Test
    fun liveSpeakerToMicrophoneTriggersWake() = runBlocking {
        org.junit.Assume.assumeTrue(
            "Pass -e acousticWake true to play diagnostic speech",
            androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("acousticWake") == "true"
        )
        val audio = context.getSystemService(android.media.AudioManager::class.java)
        val previousVolume = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        val wake = SherpaWakeWordEngine(context)
        val hits = java.util.concurrent.atomic.AtomicInteger()
        var peakRms = -90f
        var tts: TextToSpeech? = null
        val collector = launch { wake.detections.collect { hits.incrementAndGet() } }
        val metrics = launch {
            wake.diagnostics.collect { peakRms = maxOf(peakRms, it.rmsDbfs) }
        }
        try {
            val ready = withTimeout(10_000L) {
                suspendCancellableCoroutine { cont ->
                    tts = TextToSpeech(context) { status ->
                        if (cont.isActive) cont.resume(status == TextToSpeech.SUCCESS)
                    }
                }
            }
            assertTrue("TTS unavailable", ready)
            tts!!.language = Locale.forLanguageTag("en-IN")
            tts!!.setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                (audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC) * 0.65f).toInt().coerceAtLeast(1), 0)
            wake.start("Hey Friday", 0.83f)
            withTimeout(15_000L) {
                while (wake.diagnostics.value.framesProcessed < 20L) {
                    wake.diagnostics.value.lastError?.let { error("Wake capture failed: $it") }
                    delay(50L)
                }
            }
            repeat(3) { attempt ->
                tts!!.speak("Hey Friday", TextToSpeech.QUEUE_FLUSH, null, "wake_acoustic_$attempt")
                delay(3_000L)
            }
            SafeLog.i(TAG, "LIVE_WAKE hits=${hits.get()} peakRms=$peakRms diagnostics=${wake.diagnostics.value}")
            assertTrue("No wake from real microphone; peakRms=$peakRms diagnostics=${wake.diagnostics.value}", hits.get() > 0)
        } finally {
            tts?.stop()
            tts?.shutdown()
            wake.stop()
            collector.cancel()
            metrics.cancel()
            audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, previousVolume, 0)
        }
    }

    private fun decodeWavTo16kMonoFloat(wavFile: File): FloatArray {
        val bytes = wavFile.readBytes()
        if (bytes.size < 44) return FloatArray(0)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val channels = buf.getShort(22).toInt().coerceAtLeast(1)
        val sampleRate = buf.getInt(24).coerceAtLeast(8000)
        var pos = 12
        var dataStart = 44
        var dataLen = bytes.size - 44
        while (pos + 8 <= bytes.size) {
            val chunkId = String(bytes, pos, 4, Charsets.US_ASCII)
            val chunkSize = buf.getInt(pos + 4)
            if (chunkId == "data") {
                dataStart = pos + 8
                dataLen = chunkSize.coerceAtMost(bytes.size - dataStart)
                break
            }
            pos += 8 + chunkSize
        }
        val totalFrames = dataLen / (2 * channels)
        val mono = FloatArray(totalFrames)
        var byteOffset = dataStart
        for (i in 0 until totalFrames) {
            var sum = 0f
            for (c in 0 until channels) {
                sum += buf.getShort(byteOffset) / 32768.0f
                byteOffset += 2
            }
            mono[i] = sum / channels
        }
        if (sampleRate == 16_000) return mono
        val outLen = (totalFrames.toDouble() * 16_000.0 / sampleRate).toInt().coerceAtLeast(1)
        val resampled = FloatArray(outLen)
        val ratio = (totalFrames - 1).toDouble() / (outLen - 1).coerceAtLeast(1)
        for (i in 0 until outLen) {
            val srcIdx = i * ratio
            val i0 = srcIdx.toInt().coerceIn(0, totalFrames - 1)
            val i1 = (i0 + 1).coerceIn(0, totalFrames - 1)
            val frac = (srcIdx - i0).toFloat()
            resampled[i] = mono[i0] * (1f - frac) + mono[i1] * frac
        }
        return resampled
    }

    companion object {
        private const val TAG = "SpikeTest"
    }
}
