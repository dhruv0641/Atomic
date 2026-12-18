package com.friday.assistant.voice

import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.friday.assistant.settings.LanguageOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechPipelineUnitTests {

    @Test
    fun endpointDetectorRespectsSpeechOnsetAndHangover() {
        val detector = SpeechEndpointDetector(
            frameDurationMs = 32L,
            minSpeechFrames = 3,
            baseTrailingSilenceMs = 640L,
            longUtteranceTrailingSilenceMs = 860L,
            wakeGraceWindowMs = 1_200L
        )

        // Initial silence does not trigger endpoint before speech begins
        repeat(10) {
            assertEquals(
                SpeechEndpointDetector.Signal.WAITING_FOR_SPEECH,
                detector.processFrame(vadProbability = 0.1f, snrDb = 2f)
            )
        }

        // 3 consecutive speech frames start utterance
        assertEquals(SpeechEndpointDetector.Signal.WAITING_FOR_SPEECH, detector.processFrame(0.8f, 12f))
        assertEquals(SpeechEndpointDetector.Signal.WAITING_FOR_SPEECH, detector.processFrame(0.8f, 12f))
        assertEquals(SpeechEndpointDetector.Signal.SPEECH_STARTED, detector.processFrame(0.8f, 12f))
        assertTrue(detector.hasSpeechStarted())

        // Trailing silence reaches endpoint after hangover (~20 frames = 640ms)
        var lastSignal = SpeechEndpointDetector.Signal.SPEECH_CONTINUING
        repeat(21) {
            lastSignal = detector.processFrame(vadProbability = 0.1f, snrDb = 1f, fromWakeHandover = false)
        }
        assertEquals(SpeechEndpointDetector.Signal.ENDPOINT_REACHED, lastSignal)
    }

    @Test
    fun wakePrefixStripperPreservesImmediateCommandAfterWakePhrase() {
        assertEquals(
            "turn on the flashlight",
            WakePhrasePrefixStripper.stripIfFollowedByCommand("Hey Friday turn on the flashlight", "Hey Friday")
        )
        assertEquals(
            "what is the weather today",
            WakePhrasePrefixStripper.stripIfFollowedByCommand("Friday, what is the weather today", "Hey Friday")
        )
        assertEquals(
            "set a timer for 5 minutes",
            WakePhrasePrefixStripper.stripIfFollowedByCommand("Atomic set a timer for 5 minutes", "Atomic")
        )
        assertEquals(
            "Hey Friday",
            WakePhrasePrefixStripper.stripIfFollowedByCommand("Hey Friday", "Hey Friday")
        )
    }

    @Test
    fun bargeInDetectorSuppressesSelfPlaybackWithoutAecAndTriggersOnStrongNearEndSpeech() {
        val detector = BargeInDetector(
            baseVadThreshold = 0.70f,
            baseMinRmsDbfs = -38.0f,
            baseMinSnrDb = 6.0f,
            requiredConsecutiveFrames = 3,
            aecConvergenceMs = 400L
        )

        // During AEC convergence window -> never triggers
        repeat(5) {
            assertFalse(
                detector.evaluateFrame(
                    isPlaybackActive = true,
                    elapsedSincePlaybackStartMs = 200L,
                    vadProbability = 0.95f,
                    rmsDbfs = -20f,
                    snrDb = 18f,
                    aecEnabled = true,
                    isTtsPlayback = false
                )
            )
        }

        // Moderate TTS bleed without hardware AEC -> suppressed
        repeat(5) {
            assertFalse(
                detector.evaluateFrame(
                    isPlaybackActive = true,
                    elapsedSincePlaybackStartMs = 1_000L,
                    vadProbability = 0.76f,
                    rmsDbfs = -35f,
                    snrDb = 8f,
                    aecEnabled = false,
                    isTtsPlayback = true
                )
            )
        }

        // Strong near-end speech with hardware AEC -> triggers on 3rd consecutive frame
        assertFalse(detector.evaluateFrame(true, 1_000L, 0.85f, -26f, 14f, aecEnabled = true, isTtsPlayback = true))
        assertFalse(detector.evaluateFrame(true, 1_032L, 0.85f, -26f, 14f, aecEnabled = true, isTtsPlayback = true))
        assertTrue(detector.evaluateFrame(true, 1_064L, 0.85f, -26f, 14f, aecEnabled = true, isTtsPlayback = true))
    }

    @Test
    fun clauseSplitterAndPronunciationNormalizerWorkCorrectly() {
        val splitter = SpeechClauseSplitter(minSentenceChars = 8, minClauseChars = 20)
        assertTrue(splitter.appendDelta("Hello ").isEmpty())
        val first = splitter.appendDelta("there! How are you doing today?")
        assertEquals(listOf("Hello there!", "How are you doing today?"), first)
        assertEquals("", splitter.flushFinal())

        val normalized = PronunciationNormalizer.apply(
            "Open Friday on OnePlus",
            mapOf("Friday" to "Fry day", "OnePlus" to "One Plus")
        )
        assertEquals("Open Fry day on One Plus", normalized)
    }

    @Test
    fun multilingualAsrRouterSelectsExpectedStrategies() {
        val enReport = MultilingualAsrRouter.selectRoute(
            language = LanguageOption.EN_IN,
            aiaiStatus = OnDeviceLocaleSupportStatus.INSTALLED,
            sherpaPackInstalled = false,
            hasStreamingAudioProvider = true
        )
        assertEquals(AsrBackendStrategy.ON_DEVICE_AIAI, enReport.primaryStrategy)

        val guReport = MultilingualAsrRouter.selectRoute(
            language = LanguageOption.GU,
            aiaiStatus = OnDeviceLocaleSupportStatus.SUPPORTED_DOWNLOADABLE,
            sherpaPackInstalled = false,
            hasStreamingAudioProvider = true
        )
        assertEquals(AsrBackendStrategy.PROVIDER_NATIVE_AUDIO, guReport.primaryStrategy)

        val sherpaReport = MultilingualAsrRouter.selectRoute(
            language = LanguageOption.HI,
            aiaiStatus = OnDeviceLocaleSupportStatus.SUPPORTED_DOWNLOADABLE,
            sherpaPackInstalled = true,
            hasStreamingAudioProvider = true
        )
        assertEquals(AsrBackendStrategy.LOCAL_SHERPA_STREAMING, sherpaReport.primaryStrategy)
    }

    @Test
    fun audioRoutingHelpersPrioritizeBluetoothAndDetectTelephony() {
        assertEquals(
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioRoutingMonitor.selectPreferredDeviceType(
                listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_BLE_HEADSET)
            )
        )
        assertEquals(
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioRoutingMonitor.selectPreferredDeviceType(
                listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
            )
        )
        assertEquals(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioRoutingMonitor.selectPreferredDeviceType(listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        )

        assertTrue(AudioRoutingMonitor.isTelephonyMode(AudioManager.MODE_IN_CALL))
        assertTrue(AudioRoutingMonitor.isTelephonyMode(AudioManager.MODE_RINGTONE))
        assertFalse(AudioRoutingMonitor.isTelephonyMode(AudioManager.MODE_IN_COMMUNICATION))
        assertFalse(AudioRoutingMonitor.isTelephonyMode(AudioManager.MODE_NORMAL))
    }
}
