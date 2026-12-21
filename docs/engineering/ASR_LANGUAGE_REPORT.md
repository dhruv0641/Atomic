# Multilingual Speech Recognition Report — OnePlus 12 (`CPH2573`)

**Device:** OnePlus 12 (`CPH2573`, Snapdragon 8 Gen 3 `SM8650`, Android 17 / SDK 37, OxygenOS `CPH2573_17.0.0.100(EX01)`)  
**Probe Run:** `Phase2VoiceEngineInstrumentedTest#multilingualAsrProbeAndRoutingOnOnePlus12` (`2026-12-18`)

---

## 1. On-Device `AiAiSpeechRecognitionService` Locale Inventory

Observed installed/supported packs on `CPH2573`:
- **Installed offline (`INSTALLED`):** `en-IN`
- **Supported & downloadable (`SUPPORTED_DOWNLOADABLE`):** `hi-IN`, `en-US`, `de-DE`, `es-ES`, `fr-FR`, `it-IT`, `en-AU`, `en-GB`, `en-IE`, `en-SG`, `ja-JP`, `de-AT`, `de-BE`, `de-CH`, `en-CA`, `es-US`, `fr-BE`, `fr-CA`, `fr-CH`, `id-ID`, `it-CH`, `ko-KR`, `pt-BR`, `th-TH`, `cmn-Hans-CN`, `cmn-Hant-TW`, `pl-PL`, `ru-RU`, `tr-TR`, `vi-VN`
- **Unsupported on-device (`UNSUPPORTED`):** `gu-IN`

---

## 2. Per-Language Strategy Matrix (`MultilingualAsrRouter`)

| Language | BCP-47 | On-Device `AiAi` Status | Bundled Sherpa Pack | Primary Route (When No Live Audio Provider) | Primary Route (With Live Audio Provider) | Fallback Route | Notes |
|---|---|---|---|---|---|---|---|
| **English (India)** | `en-IN` | `INSTALLED` | `false` | `ON_DEVICE_AIAI` | `ON_DEVICE_AIAI` | `SYSTEM_SPEECH_RECOGNIZER` | Verified offline recognition on device (`turn on the flashlight` / `Hey Friday ...` ~353–400 ms handover) |
| **Hindi** | `hi-IN` | `SUPPORTED_DOWNLOADABLE` | `false` | `SYSTEM_SPEECH_RECOGNIZER` | `PROVIDER_NATIVE_AUDIO` | `SYSTEM_SPEECH_RECOGNIZER` | Offline pack downloadable via Android Speech Services (`triggerModelDownload` / Settings) |
| **Gujarati** | `gu-IN` | `UNSUPPORTED` | `false` | `SYSTEM_SPEECH_RECOGNIZER` | `PROVIDER_NATIVE_AUDIO` | `SYSTEM_SPEECH_RECOGNIZER` | Not supported on `AiAi`; routes to Gemini Live / OpenAI Realtime native audio or system recognizer |
| **Hinglish** | `hi-Latn-IN` | `INSTALLED` (`en-IN`) | `false` | `ON_DEVICE_AIAI` | `ON_DEVICE_AIAI` | `PROVIDER_NATIVE_AUDIO` / `SYSTEM_SPEECH_RECOGNIZER` | Uses `en-IN` on-device `AiAi` + LLM code-switching normalization |
| **Gujarati-English** | `gu-Latn-IN` | `INSTALLED` (`en-IN`) | `false` | `ON_DEVICE_AIAI` | `ON_DEVICE_AIAI` | `PROVIDER_NATIVE_AUDIO` / `SYSTEM_SPEECH_RECOGNIZER` | Uses `en-IN` on-device `AiAi` + LLM code-switching normalization |

---

## 3. Sherpa-ONNX Streaming / Offline ASR Pack Support (`SherpaStreamingAsrEngine`)
- Implemented `SherpaStreamingAsrEngine` supporting dynamic local model pack discovery in `filesDir/asr-models/<locale>` (streaming Zipformer/transducer & Whisper ONNX artifacts) so optional offline packs for `hi-IN`, `gu-IN`, or `en-US` can be sideloaded without shipping multi-hundred-MB APKs by default.
- Measured live pre-roll + prefix-stripping pipeline (`Phase2VoiceEngineInstrumentedTest#wakePreRollContinuityAndPrefixStrippingOnDevice`):
  - Spoken `"Hey Friday turn on the flashlight"` with `450 ms` pre-roll audio -> raw `"hey Friday turn on the flashlight"`, stripped `"turn on the flashlight"` (`usedOnDevice=true`).
