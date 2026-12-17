# Known Issues & Open Defects (Baseline 2026-12-18)

| ID | Severity | Component | Description | Target Phase |
|---|---|---|---|---|
| **KI-01** | **CRITICAL** | `FridayAssistantService` | `startSpeechWake()` holds untimed `PARTIAL_WAKE_LOCK ('Friday:AtomicWake')` and loops `SpeechRecognizer` indefinitely when `wakePhrase = "Atomic"`. Observed active for `1h11m8s` in `dumpsys power`. | Phase 1 (`P1-1`) |
| **KI-02** | **CRITICAL** | `SherpaWakeWordEngine` / `MicrophonePcmSource` | `SherpaWakeWordEngine.start()`/`stop()` hold `lifecycleMutex` while `cancelAndJoin()` waits on blocking `AudioRecord.read(..., READ_BLOCKING)`; lacks session-ID lease, bounded timeout outside mutex, and `ERROR_DEAD_OBJECT` recovery. | Phase 1 (`P1-2`) |
| **KI-03** | **HIGH** | `Phase2ProvidersVoiceInstrumentedTest` | `diagnoseLiveMicAndSpeechRecognizerOnDevice` passes in isolation (`14.5s`) but times out (`Speech recognition timed out.`) in combined instrumented run (`rawDbfs=-90`), indicating cross-test mic/service/recognizer contention. | Phase 1 (`P1-6`) |
| **KI-04** | **HIGH** | `Phase4WakeSystemInstrumentedTest` | `wakeCaptureContinuesWhenActivityIsBackgrounded` and `wakeFgsStartsCapturesBenchmarkHandoverAndRespectsBatteryModesAndStop` fail when device DataStore has `wakePhrase = "Atomic"`. | Phase 1 (`P1-6`) |
| **KI-05** | **HIGH** | `SpeechInputGain` / `:voice` | Static floor (`rms < 0.00015`) lacks adaptive noise-floor tracking, SNR gating, soft limiter, clipping counter, pre-roll ring buffer, and `isClientSilenced` UI surfacing. | Phase 1 (`P1-3`) |
| **KI-06** | **MEDIUM** | `:tools`, `:plugins`, `:app` | 6 Lint errors fail `lintDebug` (`CallContactTool` & `BuiltInPlugins` `[MissingPermission]`, `HistoryScreen` & `MemoryScreen` `[NonObservableLocale]`). | Phase 1 (`P1-5`) |
| **KI-07** | **MEDIUM** | `:voice` | `VoiceConversationController` is 2,126 lines mixing session/audio/tool/UI state; needs decomposition & authoritative `VoiceState` machine. | Phase 2 (`P2-1`, `P2-2`) |
| **KI-08** | **INFO (Platform)** | OxygenOS 17 / `AiAi` | `gu-IN` on-device offline ASR pack is `UNSUPPORTED` in `AiAiSpeechRecognitionService` on CPH2573; routes to cloud/selected ASR engine. | Phase 2 (`P2-3`) |
