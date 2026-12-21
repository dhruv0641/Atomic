package com.friday.assistant.voice

import com.friday.assistant.settings.LanguageOption
import javax.inject.Inject
import javax.inject.Singleton

enum class AsrBackendStrategy {
    ON_DEVICE_AIAI,
    LOCAL_SHERPA_STREAMING,
    PROVIDER_NATIVE_AUDIO,
    SYSTEM_SPEECH_RECOGNIZER
}

data class LanguageAsrCapabilityReport(
    val language: LanguageOption,
    val primaryStrategy: AsrBackendStrategy,
    val fallbackStrategy: AsrBackendStrategy?,
    val aiaiStatus: OnDeviceLocaleSupportStatus,
    val sherpaPackInstalled: Boolean,
    val notes: String
)

/**
 * Evaluates and selects ASR backends per language per MASTER_IMPLEMENTATION §8.4:
 * 1. Verified on-device recognizer (`AiAi`)
 * 2. Installed local Sherpa-ONNX streaming/offline model pack
 * 3. Streaming audio provider (Gemini Live / OpenAI Realtime for gu-IN & code-switching)
 * 4. System SpeechRecognizer fallback
 */
@Singleton
class MultilingualAsrRouter @Inject constructor(
    private val asrProbe: OnDeviceAsrProbe,
    private val sherpaStreamingAsrEngine: SherpaStreamingAsrEngine
) {
    suspend fun evaluateAllLanguages(
        hasStreamingAudioProvider: Boolean
    ): List<LanguageAsrCapabilityReport> {
        val reports = runCatching {
            asrProbe.checkLocales(listOf("en-IN", "hi-IN", "gu-IN", "en-US"))
        }.getOrDefault(emptyList()).associateBy { it.locale }

        return LanguageOption.entries.map { lang ->
            val probeLocale = lang.asrLocaleBcp47
            val aiaiStatus = reports[probeLocale]?.status ?: OnDeviceLocaleSupportStatus.CHECK_ERROR
            val sherpaPack = sherpaStreamingAsrEngine.findPackForLocale(lang.bcp47)
                ?: sherpaStreamingAsrEngine.findPackForLocale(probeLocale)
            selectRoute(
                language = lang,
                aiaiStatus = aiaiStatus,
                sherpaPackInstalled = sherpaPack != null,
                hasStreamingAudioProvider = hasStreamingAudioProvider
            )
        }
    }

    companion object {
        fun selectRoute(
            language: LanguageOption,
            aiaiStatus: OnDeviceLocaleSupportStatus,
            sherpaPackInstalled: Boolean,
            hasStreamingAudioProvider: Boolean
        ): LanguageAsrCapabilityReport {
            val aiaiReady = aiaiStatus == OnDeviceLocaleSupportStatus.INSTALLED
            return when {
                aiaiReady && !language.supportsCodeSwitching -> LanguageAsrCapabilityReport(
                    language = language,
                    primaryStrategy = AsrBackendStrategy.ON_DEVICE_AIAI,
                    fallbackStrategy = if (sherpaPackInstalled) {
                        AsrBackendStrategy.LOCAL_SHERPA_STREAMING
                    } else {
                        AsrBackendStrategy.SYSTEM_SPEECH_RECOGNIZER
                    },
                    aiaiStatus = aiaiStatus,
                    sherpaPackInstalled = sherpaPackInstalled,
                    notes = "On-device AiAi installed and ready offline"
                )
                sherpaPackInstalled -> LanguageAsrCapabilityReport(
                    language = language,
                    primaryStrategy = AsrBackendStrategy.LOCAL_SHERPA_STREAMING,
                    fallbackStrategy = if (hasStreamingAudioProvider) {
                        AsrBackendStrategy.PROVIDER_NATIVE_AUDIO
                    } else {
                        AsrBackendStrategy.SYSTEM_SPEECH_RECOGNIZER
                    },
                    aiaiStatus = aiaiStatus,
                    sherpaPackInstalled = true,
                    notes = "Local Sherpa-ONNX pack installed for ${language.label}"
                )
                language.supportsCodeSwitching && aiaiReady -> LanguageAsrCapabilityReport(
                    language = language,
                    primaryStrategy = AsrBackendStrategy.ON_DEVICE_AIAI,
                    fallbackStrategy = if (hasStreamingAudioProvider) {
                        AsrBackendStrategy.PROVIDER_NATIVE_AUDIO
                    } else {
                        AsrBackendStrategy.SYSTEM_SPEECH_RECOGNIZER
                    },
                    aiaiStatus = aiaiStatus,
                    sherpaPackInstalled = false,
                    notes = "Code-switching (${language.label}) uses ${language.asrLocaleBcp47} AiAi + LLM normalization; native audio stream preferred if configured"
                )
                hasStreamingAudioProvider -> LanguageAsrCapabilityReport(
                    language = language,
                    primaryStrategy = AsrBackendStrategy.PROVIDER_NATIVE_AUDIO,
                    fallbackStrategy = AsrBackendStrategy.SYSTEM_SPEECH_RECOGNIZER,
                    aiaiStatus = aiaiStatus,
                    sherpaPackInstalled = false,
                    notes = "On-device pack unavailable (${aiaiStatus.name}); routes to streaming audio provider or system ASR"
                )
                else -> LanguageAsrCapabilityReport(
                    language = language,
                    primaryStrategy = AsrBackendStrategy.SYSTEM_SPEECH_RECOGNIZER,
                    fallbackStrategy = null,
                    aiaiStatus = aiaiStatus,
                    sherpaPackInstalled = false,
                    notes = "On-device pack unavailable (${aiaiStatus.name}); using system SpeechRecognizer"
                )
            }
        }
    }
}
