# Known Issues & Open Defects (Updated 2026-12-18 — Phase 1 Verified)

| ID | Severity | Component | Description | Status / Target Phase |
|---|---|---|---|---|
| **KI-01** | **CRITICAL** | `FridayAssistantService` | `startSpeechWake()` held untimed `PARTIAL_WAKE_LOCK ('Friday:AtomicWake')` and looped `SpeechRecognizer` indefinitely for `"Atomic"`. | **RESOLVED (`P1-1`)** — Replaced with Sherpa-ONNX ARPAbet variants + priming; `0` active wakelocks in `dumpsys power`. |
| **KI-02** | **CRITICAL** | `SherpaWakeWordEngine` / `MicrophonePcmSource` | `start()`/`stop()` held `lifecycleMutex` while `cancelAndJoin()` waited on blocking `AudioRecord.read()`. | **RESOLVED (`P1-2`)** — Added `AudioSessionManager` monotonic lease, `AudioRecord.stop()` before bounded join outside mutex, `ERROR_DEAD_OBJECT` recovery, 50x handover stress pass. |
| **KI-03** | **HIGH** | `Phase2ProvidersVoiceInstrumentedTest` | `diagnoseLiveMicAndSpeechRecognizerOnDevice` failed in combined run (`rawDbfs=-90`) due to cross-test mic/wake service contention. | **RESOLVED (`P1-6`)** — Deterministic `@Before`/`@After` mic & service cleanup; `31/31` combined and `19/19` varied-order pass. |
| **KI-04** | **HIGH** | `Phase4WakeSystemInstrumentedTest` | Two wake tests timed out when device DataStore held `"Atomic"`. | **RESOLVED (`P1-6`)** — Explicit test isolation + Sherpa `"Atomic"` phoneme support; all `Phase4` tests pass in any order. |
| **KI-05** | **HIGH** | `SpeechInputGain` / `:voice` | Static floor (`rms < 0.00015`) lacked adaptive noise floor, SNR gate, soft limiter, clipping detection, pre-roll, `isClientSilenced`. | **RESOLVED (`P1-3`)** — Full adaptive DSP + `PcmPreRollRingBuffer` + `isClientSilenced` diagnostics surfacing. |
| **KI-06** | **MEDIUM** | `:tools`, `:plugins`, `:app` | 6 Lint errors failed `lintDebug`. | **RESOLVED (`P1-5`)** — `lintDebug` passes with **0 errors** across all 10 modules. |
| **KI-07** | **MEDIUM** | `:voice` | `VoiceConversationController` (~2,255 lines) mixes session/audio/tool/UI state; needs decomposition & authoritative `VoiceState` machine. | **OPEN → Phase 2 (`P2-1`, `P2-2`)** |
| **KI-08** | **INFO (Platform)** | OxygenOS 17 / `AiAi` | `gu-IN` on-device offline ASR pack is `UNSUPPORTED` in `AiAiSpeechRecognitionService` on CPH2573; routes to cloud/selected ASR engine. | **OPEN → Phase 2 (`P2-3`)** |
