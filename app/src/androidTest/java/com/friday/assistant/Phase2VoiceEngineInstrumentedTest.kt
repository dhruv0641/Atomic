package com.friday.assistant

import android.media.AudioAttributes
import android.media.AudioManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.providers.PcmResampler
import com.friday.assistant.settings.LanguageOption
import com.friday.assistant.system.FridayAssistantService
import com.friday.assistant.system.FridaySystemEntryPoint
import com.friday.assistant.voice.AudioRoutingMonitor
import com.friday.assistant.voice.LiveAsrSession
import com.friday.assistant.voice.OnDeviceAsrProbe
import com.friday.assistant.voice.PlaybackState
import com.friday.assistant.voice.SpeechOutputEngine
import com.friday.assistant.voice.TtsSpeechEngine
import com.friday.assistant.voice.VoiceStage
import com.friday.assistant.voice.VoiceStateMachine
import com.friday.assistant.voice.WakePhrasePrefixStripper
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class Phase2VoiceEngineInstrumentedTest {

    private var savedWakeEnabled: Boolean? = null

    private fun entryPoint(): FridaySystemEntryPoint {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        return EntryPointAccessors.fromApplication(appContext, FridaySystemEntryPoint::class.java)
    }

    @Before
    fun isolateBeforeTest(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ep = entryPoint()
        val current = ep.settingsRepository().settings.first()
        savedWakeEnabled = current.wakeWordEnabled
        if (current.wakeWordEnabled) {
            ep.settingsRepository().update { it.copy(wakeWordEnabled = false) }
        }
        FridayAssistantService.stopService(context)
        ep.voiceController().interrupt()
        ep.voiceController().endSession()
        ep.wakeWordEngine().stop()
        ep.audioSessionManager().revokeCurrent()
        withTimeout(3_000L) {
            while (ep.wakeWordEngine().diagnostics.value.isCapturing ||
                ep.wakeRuntimeRegistry().state.value.isServiceRunning
            ) {
                delay(25L)
            }
        }
    }

    @After
    fun restoreAfterTest(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ep = entryPoint()
        ep.voiceController().interrupt()
        ep.voiceController().endSession()
        ep.wakeWordEngine().stop()
        ep.audioSessionManager().revokeCurrent()
        FridayAssistantService.stopService(context)
        savedWakeEnabled?.let { wasEnabled ->
            ep.settingsRepository().update { it.copy(wakeWordEnabled = wasEnabled) }
        }
    }

    @Test
    fun multilingualAsrProbeAndRoutingOnOnePlus12(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ep = entryPoint()
        val probe = OnDeviceAsrProbe(context, ep.wakeWordEngine())
        val rawReports = probe.checkLocales(listOf("en-IN", "hi-IN", "gu-IN", "en-US"))
        rawReports.forEach { report ->
            SafeLog.i("Phase2Asr", "LOCALE=${report.locale} STATUS=${report.status} DETAIL=${report.detail}")
        }

        val capabilityReports = ep.voiceController().evaluateAsrLanguages()
        assertEquals(LanguageOption.entries.size, capabilityReports.size)
        capabilityReports.forEach { report ->
            SafeLog.i(
                "Phase2Asr",
                "ROUTE lang=${report.language.bcp47} primary=${report.primaryStrategy} fallback=${report.fallbackStrategy} aiai=${report.aiaiStatus} sherpa=${report.sherpaPackInstalled} notes=${report.notes}"
            )
        }
        assertTrue(
            "en-IN must report a non-empty note",
            capabilityReports.first { it.language == LanguageOption.EN_IN }.notes.isNotBlank()
        )
    }

    @Test
    fun wakePreRollContinuityAndPrefixStrippingOnDevice(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ep = entryPoint()
        val drained = ep.wakeWordEngine().drainPreRollPcm16(7_200)
        assertTrue("Idle drain must be bounded", drained.size <= 7_200)

        val ready = CompletableDeferred<Boolean>()
        val tts = TextToSpeech(context) { status ->
            ready.complete(status == TextToSpeech.SUCCESS)
        }
        val asr = LiveAsrSession(context, OnDeviceAsrProbe(context, ep.wakeWordEngine()))
        val file = File(context.cacheDir, "wake_preroll_command.wav")
        try {
            assertTrue(withTimeout(10_000L) { ready.await() })
            tts.language = Locale.forLanguageTag("en-IN")
            val synthesized = CompletableDeferred<Boolean>()
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) {
                    synthesized.complete(true)
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    synthesized.complete(false)
                }
            })
            assertEquals(
                TextToSpeech.SUCCESS,
                tts.synthesizeToFile("Hey Friday turn on the flashlight", null, file, "wake-cmd")
            )
            assertTrue(withTimeout(10_000L) { synthesized.await() })

            asr.prewarmLocale("en-IN")
            val pcm = decodeWavTo16kPcmBytes(file.readBytes())
            val pipe = ParcelFileDescriptor.createPipe()
            val captureComplete = AtomicBoolean(false)
            val readyForSpeech = CompletableDeferred<Unit>()
            val writer = launch(Dispatchers.IO) {
                try {
                    ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { output ->
                        // Lead with 450 ms pre-roll silence/room floor before the command audio
                        repeat(12) {
                            output.write(ByteArray(640))
                            delay(20L)
                        }
                        kotlinx.coroutines.withTimeoutOrNull(1_500L) { readyForSpeech.await() }
                        repeat(10) {
                            output.write(ByteArray(640))
                            delay(20L)
                        }
                        var offset = 0
                        while (offset < pcm.size) {
                            val len = minOf(640, pcm.size - offset)
                            output.write(pcm, offset, len)
                            offset += len
                            delay(20L)
                        }
                        repeat(45) {
                            output.write(ByteArray(640))
                            delay(20L)
                        }
                    }
                } catch (e: IOException) {
                    if (!captureComplete.get()) throw e
                }
            }
            try {
                val result = withTimeout(14_000L) {
                    asr.recognizeFromPcmPipeForTest(
                        localeBcp47 = "en-IN",
                        audioSourcePipe = pipe[0],
                        onReadyForSpeech = { readyForSpeech.complete(Unit) }
                    )
                }
                val rawText = result.text.orEmpty()
                val stripped = WakePhrasePrefixStripper.stripIfFollowedByCommand(rawText, "Hey Friday")
                SafeLog.i("Phase2WakePreRoll", "raw='$rawText' stripped='$stripped' usedOnDevice=${result.usedOnDevice}")
                assertTrue("Expected ASR transcript containing flashlight, got '$rawText'", rawText.contains("flashlight", ignoreCase = true))
                assertFalse("Wake prefix should be stripped from '$stripped'", stripped.startsWith("hey friday", ignoreCase = true))
                assertTrue("Stripped command must preserve flashlight: '$stripped'", stripped.contains("flashlight", ignoreCase = true))
            } finally {
                captureComplete.set(true)
                runCatching { pipe[0].close() }
                runCatching { pipe[1].close() }
                writer.cancel()
                writer.join()
            }
        } finally {
            file.delete()
            asr.cancel()
            tts.shutdown()
        }
    }

    @Test
    fun speechOutputEngineBargeInFlushCompletesWithin250ms(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val tts = TtsSpeechEngine(context)
        val sm = VoiceStateMachine(VoiceStage.STANDBY)
        val sessionId = sm.startNewSession("barge-in-test")
        val (_, turnId) = sm.beginNewTurn("barge-in-turn")
        assertTrue(sm.transition(VoiceStage.LISTENING, sessionId, turnId))
        assertTrue(sm.transition(VoiceStage.SPEAKING, sessionId, turnId))

        val outputEngine = SpeechOutputEngine(tts, sm)
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        try {
            outputEngine.startPcmLoop(scope, attrs) {}
            // Enqueue 1.2s of soft 220 Hz sine PCM @ 16 kHz
            val chunk = ByteArray(6_400) // 200ms
            val samples = chunk.size / 2
            for (i in 0 until samples) {
                val v = (sin(2.0 * PI * 220.0 * i / 16_000.0) * 1_800.0).toInt().toShort()
                chunk[i * 2] = (v.toInt() and 0xFF).toByte()
                chunk[i * 2 + 1] = ((v.toInt() shr 8) and 0xFF).toByte()
            }
            repeat(6) {
                assertTrue(outputEngine.enqueuePcmAudio(chunk, 16_000, sessionId))
            }

            withTimeout(2_000L) {
                while (!outputEngine.isPcmPlaying) {
                    delay(10L)
                }
            }

            val startMs = SystemClock.elapsedRealtime()
            val canceled = sm.interruptSpeech("Barge-in verification")
            outputEngine.flushImmediate(suppressRemainingTurnAudio = true)
            val flushLatencyMs = SystemClock.elapsedRealtime() - startMs

            SafeLog.i("Phase2BargeIn", "PCM flush latency=${flushLatencyMs}ms canceledTasks=${canceled.size}")
            assertTrue("Barge-in flush must complete <= 250ms (was ${flushLatencyMs}ms)", flushLatencyMs <= 250L)
            assertEquals(VoiceStage.INTERRUPTING, sm.current.stage)
            assertEquals(PlaybackState.IDLE, sm.current.playbackState)
            assertFalse(outputEngine.hasPendingPcm)
        } finally {
            outputEngine.stopPcmLoop()
            tts.stop()
            tts.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun audioRoutingMonitorAndControllerSnapshotWorkCleanly(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ep = entryPoint()
        val monitor = AudioRoutingMonitor(context)
        try {
            monitor.start()
            val snap = monitor.inspectCurrentSnapshot()
            SafeLog.i(
                "Phase2AudioRoute",
                "mode=${snap.audioMode} bt=${snap.hasBluetoothHeadset} wired=${snap.hasWiredOrUsbHeadset} preferred=${snap.preferredDeviceLabel}"
            )
            assertFalse("Idle device should not be in telephony call mode", snap.isInTelephonyCall)
            assertFalse(AudioRoutingMonitor.isTelephonyMode(AudioManager.MODE_NORMAL))
            assertTrue(AudioRoutingMonitor.isTelephonyMode(AudioManager.MODE_IN_CALL))
            monitor.routePreferredCommunicationDevice()

            val controllerSnap = ep.voiceController().engineSnapshot.value
            assertTrue(
                "Controller should be in STANDBY or DISABLED at rest, was ${controllerSnap.stage}",
                controllerSnap.stage == VoiceStage.STANDBY || controllerSnap.stage == VoiceStage.DISABLED
            )
        } finally {
            monitor.stop()
            val audioManager = context.getSystemService(AudioManager::class.java)
            audioManager.clearCommunicationDevice()
        }
    }

    private fun decodeWavTo16kPcmBytes(bytes: ByteArray): ByteArray {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val channels = buf.getShort(22).toInt().coerceAtLeast(1)
        val sampleRate = buf.getInt(24).coerceAtLeast(8_000)
        var pos = 12
        var dataStart = 44
        var dataLen = bytes.size - 44
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val sz = buf.getInt(pos + 4)
            if (id == "data") {
                dataStart = pos + 8
                dataLen = sz.coerceAtMost(bytes.size - dataStart)
                break
            }
            pos += 8 + sz
        }
        val frames = dataLen / (2 * channels)
        val mono = ShortArray(frames)
        var off = dataStart
        for (i in 0 until frames) {
            var sum = 0
            for (c in 0 until channels) {
                sum += buf.getShort(off).toInt()
                off += 2
            }
            mono[i] = (sum / channels).toShort()
        }
        val rawMono = PcmResampler.shortsToBytes(mono)
        return if (sampleRate == 16_000) rawMono else PcmResampler.resamplePcm16Bytes(rawMono, sampleRate, 16_000)
    }
}
