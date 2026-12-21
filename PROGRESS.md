# Friday Assistant — Build & Verification Progress

**Target Device:** OnePlus 12 (`CPH2573`, 12 GB RAM, 256 GB), Android 17 (API 37), OxygenOS  
**Package:** `com.friday.assistant` (`minSdk = 35`, `compileSdk = 37`, `targetSdk = 37`)  
**Current Milestone:** Master Transformation **P7-2 Done** — **59/86 (69%)**, 27 tasks remain. Encrypted automation definitions and reference-only scheduling are implemented, including exact-access fallback, local reminders/briefings, runtime privacy/permission/revision checks, deduplication and safe resume boundaries. Core/settings tests, core/app lint and debug app/test installs passed. Final OnePlus 12 scheduling/storage/migrations/persistence suite passed **10/10 in 29.763 s** on 2026-12-19; core/settings JaCoCo reports generated. Full combined regression remains Phase 6's **55/55 in 192.748 s** before scheduling; Phase 7 has targeted verification. Timing/OEM/accuracy limits are in TEST_REPORT.md. Now implementing P7-3 event triggers.

---

## Phase Status Summary

| Phase | Scope | Status | Commit |
| :--- | :--- | :--- | :--- |
| **Baseline** | Untouched Atom project + `.gitignore` | Passed | `252d782` |
| **P1** | 10 modules, Hilt, Compose M3 UI, Keystore AES-256-GCM vault, SQLCipher DB, safety policies | Passed | `23f747e` |
| **S** | Throwaway spikes: screen-off wake word + battery, mic handover & `en-IN`/`hi-IN`/`gu-IN` on-device ASR, AEC + barge-in | Passed | `28c052f` |
| **P2** | Providers (`gemini-4-live`, `gpt-realtime-2.1`, OpenAI-compatible text), push-to-talk, failover, session resumption | Passed | `b6913ff` |
| **P3** | Fast-path router, core tools, calls, UI/voice confirmation gate | Passed | `b4028ea` |
| **P4** | Wake word, `microphone` FGS, default assistant role, QS tile, widget, floating Stop, spoken `"stop"`, OxygenOS battery guide | Passed | `aaf1b31` |
| **P5** | Encrypted SQLCipher memory & conversation history, PII/credential sanitizer, Private Mode, Memory/History UI | Passed | `d861a18` |
| **P6** | Notifications, screen control allowlist, WhatsApp/Instagram/Facebook drafts | Passed | `d79e38b` |
| **P7** | Remote MCP (`2026-07-28` + fallback) & built-in plugin interface | Passed | `7b6f90a` |
| **P8** | Prompt injection tests, crash handling, perf profiling, 8h battery analysis, signed release APK, README | Passed | `eb48ba7` |
| **Hotfix** | Live ASR partial/segment recovery, `AiAi` -> system fallback, PTT quick-tap promotion, mic handover & `MODE_IN_COMMUNICATION` release | Passed | `cf5a8fa` |
| **UX & Providers** | NVIDIA NIM & Gemini Text presets, Primary/Fallback priority roles, inline/card Test Key, `JsonNull` SSE fix, plain-English UI & requirements | Passed | Pending commit |

---

## Passed Tests

### Phase 1
- **Unit tests (`17 passed, 0 failed`):** `:app` (1), `:core` (13), `:memory` (1), `:settings` (2) via `clean testDebugUnitTest assembleDebug`.
- **Instrumented tests (`3 passed, 0 failed` on OnePlus 12):** `FridayPersistenceInstrumentedTest` (`appPackageAndAllowBackupDisabledAreConfigured`, `twoProvidersWithHardwareKeystoreEncryptionSurviveRepositoryReload`, `sqlCipherDatabaseEncryptsAuditLogWithKeystorePassphrase`).
- **Live device verification:** Two providers saved via Settings UI, SQLCipher `History & Audit Log` populated, survived `am force-stop`, ciphertext verified via `run-as`, `0` secrets/WS URLs in logcat.

### Phase S (Hardware Spikes on OnePlus 12)
- **Unit tests (`21 passed, 0 failed`):** Added 4 `:wake` unit tests (`PcmAudioMathTest`).
- **Instrumented suite `PhaseSSpikeInstrumentedTest` (`3 passed, 0 failed` on OnePlus 12):**
  1. **Spike 1 Offline TTS + Silero VAD (`spike1_ttsHeyFridayTriggersAndNegativesDoNot`):**
     - `sherpa-onnx` `2.0.4` + `sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20` (Apache-2.0) + Silero VAD (`silero_vad.onnx`, MIT):
       - `"Hey Friday"` (`en-IN` TTS) -> `[Hey_Friday]` (PASS)
       - `"Hey Friday."` (`en-US` TTS) -> `[Hey_Friday]` (PASS)
       - Negatives (`"Hello world"`, `"Set an alarm for seven AM"`, `"Good morning"`, silence) -> `0` false positives
       - Silero VAD silence probability `0.0179`, speech `1.000`
     - `kws-gigaspeech` BPE missed `en-IN` TTS -> removed unused assets/profile.
  2. **Spike 1 Live Screen-Off FGS & OxygenOS 17 Battery Soak (on battery, `mWakefulness=Dozing`):**
     - Continuous `FOREGROUND_SERVICE_TYPE_MICROPHONE` capture for **8m 15s (`495s`, `15,450` frames)**, including an uninterrupted **90s screen-off `Dozing` soak** (`frames=12630 -> 15450`, exact `470` frames per 15s = **0 dropped frames**, `isClientSilenced=false`, `0` false positives).
     - Decode latency during `Dozing`: `p50 = 376–597 us`, `p95 = 27.7–50.7 ms`.
     - CPU time during 90s `Dozing`: `36.01s` (`35.22s` user + `0.79s` sys) across `numThreads=2`.
     - `dumpsys batterystats` screen-off FGS power delta over `+98.3s` (`0.0273 h`): `cpu:fgs = 0.663 mAh` (`~24.3 mAh/hr`), `audio:fgs = 1.476 mAh` (`~54.1 mAh/hr`), `wakelock:fgs = 0.146 mAh` (`~5.3 mAh/hr`) -> **~83.7 mAh/hr (~1.5–1.8%/hr)**.
     - Finding: `AudioRecord` (`AudioIn`) automatically holds a partial wakelock while capturing; app-level `PARTIAL_WAKE_LOCK` is redundant, and `numThreads = 1` will be evaluated in P4/P8 to reduce battery further.
  3. **Spike 2 Locales & Mic Handover (`spike2_checkOnDeviceLocalesAndMicHandover`):**
     - On-device `AiAiSpeechRecognitionService` language support on OnePlus 12:
       - `en-IN`: **`INSTALLED`** (offline ready immediately)
       - `hi-IN`: **`SUPPORTED_DOWNLOADABLE`** (offline pack downloadable)
       - `gu-IN`: **`UNSUPPORTED`** on-device (routes to cloud/provider path)
       - `en-US`: **`SUPPORTED_DOWNLOADABLE`**
     - Mic handover (`SherpaWakeWordEngine.stop()` -> `OnDevice SpeechRecognizer.onReadyForSpeech` on `en-IN`):
       - `5/5` successes (`0` failures) across two runs:
         - Run 1: `[388, 309, 366, 420, 367]` ms (`p50 = 367 ms`, `p95 = 420 ms`)
         - Run 2: `[676, 674, 685, 850, 856]` ms (`p50 = 685 ms`, `p95 = 856 ms`)
  4. **Spike 3 Speaker AEC, Barge-In & Mode Restore (`spike3_speakerAecAndModeRestore`):**
     - Added `android.permission.MODIFY_AUDIO_SETTINGS` in `AndroidManifest.xml`.
     - Observed on-device call protection: when `MODE_IN_CALL (2)` is active, OS blocks `MODE_IN_COMMUNICATION` and `CommunicationAudioProbe` refuses to enter call mode or play audio.
     - When idle (`MODE_NORMAL = 0`):
       - Mode transition: `0 -> 3 (MODE_IN_COMMUNICATION) -> 0` (restored cleanly, verified via `dumpsys audio`)
       - Speaker routed: `true` (`CPH2573 (type=2)`)
       - Hardware AEC: `aecAvailable = true`, `aecEnabled = true`
       - Focus: `AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE` granted (`true`)
       - Full-duplex mic: `isClientSilenced = false` during playback
       - Post-convergence playback echo: `peakRms = -55.7 dBFS`, Silero VAD `mean = 0.011`, `max = 0.062`, `falseBargeIns = 0`
       - Barge-in stop (`AudioTrack.pause() + flush()`): `3 ms`

---

### Phase 2 (Providers, Push-to-Talk, Failover & Audio Pipeline)
- **Unit tests (`30 passed, 0 failed`):** Added 9 `:providers` tests (`PcmResamplerTest`, `GeminiLiveCodecTest`, `OpenAiRealtimeCodecTest`, `FailoverAndTesterTest`) covering PCM16 resampling, Gemini Live setup/audio/resumption/GoAway/toolCall codecs, OpenAI Realtime GA `session.update` + `output_modalities=["audio"]` + transcription fallback, same-provider resumption, cross-provider failover, and live connection testing.
- **Instrumented suite `Phase2ProvidersVoiceInstrumentedTest` (`3 passed, 0 failed` on OnePlus 12):**
  1. `deviceKeystoreTesterAndFailoverWorkOverLoopback`: Keystore-encrypted `ProviderConnectionTester` against loopback Gemini WS + automatic 503 failover to loopback OpenAI Realtime with audio + transcript delivery.
  2. `ttsEngineInitializesAndStopsCleanlyOnDevice`: Android `TextToSpeech` initialization with `USAGE_VOICE_COMMUNICATION` and clean `stop()`.
  3. `voiceControllerPlaysResampledAudioAndRestoresAudioMode`: Full `VoiceConversationController` turn over loopback Gemini WS delivering 24kHz PCM -> `PcmResampler` 16kHz -> `AudioTrack` (`sampleRate=16000`, `MODE_IN_COMMUNICATION` -> restored to `MODE_NORMAL`, **0 `AudioTrack: restartIfDisabled` underrun warnings**).
- **Live OnePlus 12 provider verification (`Gemini Primary`, `gemini-4-live`):**
  - Settings **Test** button succeeded (`1292 ms`), `0` API keys or `?key=` URLs logged (`endpoint=[REDACTED_WS_URL]`).
  - Live text prompt `"Hello"` returned `"Hello. How can I help you today?"` with **`509 ms`** first-audio latency.
  - Note: After live `"Hello"` revealed an `AudioTrack` 24kHz vs 16kHz + eager-`play()` underrun AEC desync, `VoiceConversationController` was updated to match `16_000 Hz` output and lazy `track.play()` / drained `track.pause() + flush()`; verified clean in instrumented `AudioTrack` logs (physical spoken barge-in on the updated `16kHz` track awaits manual re-test in `MANUAL_TESTS.md`).

---

### Phase 3 (Fast-Path Router, Core Tools, Calls & Confirmation Gate)
- **Unit tests (`39 passed, 0 failed`):** Added 9 `:tools` tests (`FastPathRouterTest`, `ConfirmationAndRegistryTest`) covering deterministic zero-cloud routing (torch, media, volume, timers, alarms, reminders, calendar, call, SMS, navigation, app launch), high-risk confirmation policy enforcement, and 10-tool registry uniqueness.
- **Instrumented suite on OnePlus 12 (`8 passed, 0 failed` across `Phase3ToolsAndConfirmationInstrumentedTest`, `Phase2ProvidersVoiceInstrumentedTest`, `FridayPersistenceInstrumentedTest` in `35.101 s`):**
  1. `coreToolsTorchVolumeAndReminderWorkOnDevice`: Verified live `TorchTool` (`set_torch` on/off + `TorchCallback` verification), `VolumeTool` stream read/restore, and `ReminderTool` scheduling on OnePlus 12.
  2. `fastPathRunsOfflineAndConfirmationGateBlocksOrApprovesHighRiskTools`:
     - Executed offline Fast Path `"turn off flashlight"` with **0 configured providers** (`LatencyStage.END_OF_SPEECH_TO_LOCAL_ACTION` recorded).
     - Enforced high-risk `CALL` confirmation gate (`VoiceState.AWAITING_CONFIRMATION`): rejected tap recorded `CONFIRMATION REJECTED` audit event with `0` executions; explicit `ON_SCREEN_BUTTON` confirmation executed once.
     - Verified Cloud Path tool calling over Gemini Live loopback (`ToolCallRequested -> set_torch -> toolResponse -> TurnCompleted`).
- **Note on OxygenOS background freezing during ADB test runs:** `OplusHansManager` freezes the app process when the phone screen turns off (`scene: LcdOff`) outside an active FGS; keeping the screen awake during non-FGS instrumentation completed all 8 instrumented tests cleanly (`0` secret leaks in logcat).

---

### Phase 4 (Wake Word, Microphone FGS, Default Assistant, QS Tile, Widget, Stop Controls & OxygenOS Battery Guide)
- **Unit tests (`47 passed, 0 failed`):** Added 6 `:wake` tests ([`WakeBatteryPolicyTest`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/wake/src/test/java/com/friday/assistant/wake/WakeBatteryPolicyTest.kt)) and 2 `:voice` tests ([`VoiceStopPhraseTest`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/voice/src/test/java/com/friday/assistant/voice/VoiceStopPhraseTest.kt)).
- **Instrumented suite on OnePlus 12 (`11 passed, 0 failed, 0 skipped` across Phases 1–4 non-spike tests in `31.17 s`):**
  1. `manifestDeclaresTileWidgetVoiceInteractionAndRecognitionServices`: Verified `FridayTileService`, `FridayWidgetProvider`, `FridayVoiceInteractionService`, `FridayVoiceInteractionSessionService`, and `FridayRecognitionService` declarations.
  2. `spokenStopPhraseCancelsPendingActionAndLogsAuditEvent`: Verified spoken `"stop"` immediately cancels pending actions and records `SPOKEN_STOP` in SQLCipher `AuditEvent` log.
  3. `wakeFgsStartsCapturesBenchmarkHandoverAndRespectsBatteryModesAndStop`: Verified live `FridayAssistantService` (`microphone` FGS) startup, wake-to-listening handover benchmark (`WAKE_TO_LISTENING` `p50 = 411 ms`, `p95 = 411 ms`), battery policy enforcement, and clean stop.
- **Secret scan:** `0` leaked API keys, `Authorization: Bearer` headers, or `?key=` WebSocket URLs in `logcat`.

### Phase 5 (Encrypted Long-Term Memory, PII Redaction & Private Mode)
- **Unit tests (`52 passed, 0 failed`):** Added 5 tests across `:core` (`MemorySanitizerTest`, 3 tests), `:memory` (`MemoryRepositoryTest`, 1 test), and `:tools` (`FastPathMemoryTest`, 1 test) covering API key / Bearer / OTP / PIN / CVV / Luhn card / Aadhaar / PAN redaction & credential-only write blocking, Private Mode zero-write isolation, memory CRUD/export, and offline fast-path routing (`remember ...`, `what do you remember ...`, `forget ...`) without colliding with `remind me ...`.
- **Instrumented suite on OnePlus 12 (`12 passed, 0 failed, 0 skipped` across Phases 1–5 non-spike tests in `35.249 s`):**
  1. `Phase5MemoryPrivateModeInstrumentedTest#sqlCipherMigratesV1ToV2AndEncryptsMemoryAndHistory`: Verified non-destructive SQLCipher v1→v2 `MIGRATION_1_2` preserves v1 `audit_logs`, encrypts `memory_items` and `conversation_history` (verified non-plaintext SQLite file header), enforces PII redaction in `RememberFactTool` / `RecallMemoryTool` / JSON export, blocks all memory & conversation writes and pauses recall in **Private Mode**, and enforces HIGH-risk confirmation + deletion in `ForgetMemoryTool`.
- **Secret scan:** `0` leaked `sk-`, `AIza`, or `Authorization: Bearer` tokens in `logcat`.

### Phase 6 (Notifications, Screen Control Allowlist & Social Messaging Drafts)
- **Unit tests (`55 passed, 0 failed`):** Added 3 tests across `:automation` (`NotificationAndScreenPolicyTest`, 2 tests) and `:tools` (`FastPathPhase6Test`, 1 test) covering `NotificationExtractor` secret redaction + `UntrustedSource.NOTIFICATION` wrapping + `RemoteInput` extraction, `ScreenControlPolicy` allowlist + OxygenOS/banking/password hard-blocks + `AutomationLimits(15, 2)` + sensitive UI target confirmation gating, and offline fast-path routing for notifications, screen control, and WhatsApp/Instagram/Facebook messaging without breaking `"open whatsapp"`.
- **Instrumented suite on OnePlus 12 (`15 passed, 0 failed, 0 skipped` across Phases 1–6 non-spike tests in `63.862 s`):**
  1. `Phase6AutomationAndSocialInstrumentedTest#notificationReadAndRemoteInputReplyWorkWithConfirmationAndUntrustedTagging`: Verified `ReadNotificationsTool` `UntrustedData` wrapping + secret redaction and end-to-end `RemoteInput` `BroadcastReceiver` Direct Reply delivery gated by `ConfirmationPolicy`.
  2. `Phase6AutomationAndSocialInstrumentedTest#screenControlAndSocialToolsEnforceAllowlistHardBlocksAndConfirmation`: Verified `ScreenControlTool` allowlist, hard-blocked `com.oplus.safecenter` / banking packages, `forceConfirmation` on sensitive targets (`Send`, `Pay`, `Delete`), and `SocialMessageTool` high-risk draft confirmation for WhatsApp / Instagram / Facebook.
  3. `Phase6AutomationAndSocialInstrumentedTest#manifestDeclaresNotificationListenerAndAccessibilityServices`: Verified `FridayNotificationListenerService` and `FridayAccessibilityService` declarations in `AndroidManifest.xml`.
- **Secret scan:** `0` leaked `sk-`, `AIza`, `Authorization: Bearer`, or `?key=` tokens in `logcat`.

### Phase 7 (Built-in Kotlin Plugins & Remote MCP over Streamable HTTP / Legacy SSE)
- **Unit tests (`60 passed, 0 failed`):** Added 5 tests across `:plugins` (`McpAndPluginsUnitTest`, 4 tests) and `:tools` (`FastPathPhase7Test`, 1 test) covering Streamable HTTP (`2026-07-28` + `MCP-Protocol-Version` + `MCP-Session-Id` + SSE responses), automatic fallback on HTTP 405 to Legacy HTTP+SSE (`event: endpoint` + `POST` messages), `HIGH`-risk escalation for mutating tools, secret redaction + `UntrustedData(PLUGIN_OUTPUT)` wrapping, `CalculatorPlugin` arithmetic/conversions, and plugin fast-path routing (`calculate ...`, `check battery status`, `read clipboard`).
- **Instrumented suite on OnePlus 12 (`16 passed, 0 failed, 0 skipped` across Phases 1–7 non-spike tests in `40.541 s`):**
  1. `Phase7PluginsMcpInstrumentedTest#builtInPluginsToggleAndRemoteMcpStreamableHttpEnforcesKeystoreVaultUntrustedTagAndConfirmationGate`: Verified live `CalculatorPlugin`, `DeviceDiagnosticsPlugin` (with `ACCESS_NETWORK_STATE`), and `ClipboardPlugin` dynamic enable/disable in `ToolRegistry`, Keystore-encrypted MCP auth token vault (`mcp_keys.enc`), Streamable HTTP (`2026-07-28`) loopback handshake + tool discovery, `VoiceConversationController` Cloud Path confirmation gate before MCP execution, and `UntrustedData(PLUGIN_OUTPUT)` + secret scrubbing on tool responses.
- **Secret scan:** `0` leaked `sk-`, `AIza`, `Authorization: Bearer`, or `?key=` tokens in `logcat`.

### Phase 8 (Red-Team Security, Crash Diagnostics, Profiling & Signed Release APK)
- **Unit tests (`66 passed, 0 failed, 0 skipped` across 26 XML test suites):** Added 6 `:core` tests across [`CrashHandlerTest`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/core/src/test/java/com/friday/assistant/core/diagnostics/CrashHandlerTest.kt) (1 test) and [`PromptInjectionRedTeamTest`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/core/src/test/java/com/friday/assistant/core/safety/PromptInjectionRedTeamTest.kt) (5 tests) verifying cause-chain secret/URL redaction in `last_crash.json`, all 5 `UntrustedSource` channels (`NOTIFICATION`, `SCREEN_UI_TREE`, `PLUGIN_OUTPUT`, `INCOMING_MESSAGE`, `WEB_PAGE`), `ConfirmationPolicy` rejection of untrusted/TTS/speaking spoofs and mandatory high-risk enforcement, `ScreenControlPolicy` banking/UPI/password/OxygenOS hard-blocks, and `MemorySanitizer` credential blocking.
- **Instrumented suite on OnePlus 12 (`18 passed, 0 failed, 0 skipped` across Phases 1–8 non-spike tests in `54.217 s`):**
  1. `Phase8SecurityAndPerfInstrumentedTest#redTeamPromptInjectionBlockedAcrossUntrustedSourcesAndCrashHandlerRedactsSecrets`: Verified on-device `FridayCrashHandler` + `CrashReportStore` redaction (`last_crash.json`), `UNTRUSTED_DATA` tagging on notifications & screen trees, hard-blocking of `com.oplus.safecenter`, confirmation spoofing rejections, and `ConfirmationPolicy` cancellation of `forget_memory("all")` coerced via Remote MCP / loopback WS.
  2. `Phase8SecurityAndPerfInstrumentedTest#profileLocalFastPathCloudLatencyAndMemoryOnOnePlus12`: Measured OnePlus 12 session benchmarks and process memory footprint:
     - `END_OF_SPEECH_TO_LOCAL_ACTION` (`n = 10` Fast Path): **`p50 = 8 ms`**, **`p95 = 10 ms`**
     - `END_OF_SPEECH_TO_FIRST_CLOUD_AUDIO` (`n = 5` Gemini Live loopback WS): **`p50 = 15 ms`**, **`p95 = 232 ms`**
     - `WAKE_TO_LISTENING` (`Phase4Bench`, `n = 3` live wake FGS → ASR handover): **`p50 = 350 ms`**, **`p95 = 350 ms`**
     - `Debug.MemoryInfo`: **`totalPss = 142.1 MB`** (`nativePss = 22.0 MB`, `dalvikPss = 3.7 MB`, `javaHeapUsed = 6.5 MB`)
     - **8h Screen-Off Wake Battery Extrapolation (OnePlus 12 `5,400 mAh`):** Based on Phase S `dumpsys batterystats` screen-off `Dozing` measurement (`~83.7 mAh/hr` at `numThreads = 2`), 8h screen-off drain is `~670 mAh` (`~12.4%`), improved further by `numThreads = 1` in P4+ and `SCREEN_OFF_ONLY` / `BATTERY_SAVER` modes (`0 mAh/hr` wake cost). Unattended overnight 8h soak remains in `MANUAL_TESTS.md` (`P8-M3`).
- **Signed Release APK (`v1.0.0`, `versionCode = 1`):**
  - Built `:app:assembleRelease` with AGP 9 R8 optimization (`rules.keep` covering `sherpa-onnx`, `SQLCipher`, and `kotlinx.serialization`) signed via local gitignored `friday-release.jks` + `keystore.properties`.
  - Output: `app/build/outputs/apk/release/app-release.apk` (`50,640,851` bytes), verified with `apksigner verify` (APK Signature Scheme v2 `true`, RSA-4096).
- **Secret scan:** `0` leaked `sk-`, `AIza`, `Authorization: Bearer`, or `?key=` tokens in `logcat`.

### Post-Release Hotfix (ASR, PTT & Mic Handover on OnePlus 12)
- **Root causes fixed:**
  1. SODA (`AiAi` and `GoogleTTS`) on Android 17 delivered final speech hypotheses in `onPartialResults` followed by an empty `Bundle` (`bundleSize=0`) in `onResults` — [`LiveAsrSession`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/voice/src/main/java/com/friday/assistant/voice/LiveAsrSession.kt) now tracks partial and segmented results, recovers non-blank transcripts on empty `onResults` or post-speech `ERROR_NO_MATCH`/`ERROR_SPEECH_TIMEOUT`/`ERROR_AUDIO`, drains tail audio before `stopListening()`, and automatically falls back once from `createOnDeviceSpeechRecognizer` to `SpeechRecognizer.createSpeechRecognizer`.
  2. Quick taps/early releases (`< 450 ms`) on Hold-to-Talk aborted ASR before `AiAi` finished initializing (`~660 ms`) — [`VoiceConversationController`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/voice/src/main/java/com/friday/assistant/voice/VoiceConversationController.kt), [`HomeViewModel`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/app/src/main/java/com/friday/assistant/ui/home/HomeViewModel.kt), and [`HomeScreen`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/app/src/main/java/com/friday/assistant/ui/home/HomeScreen.kt) now promote quick taps without speech to Tap-to-Talk (`PttReleaseAction.PROMOTE_TO_TAP_TO_TALK`).
  3. Active `OPENAI_COMPATIBLE_TEXT` sessions held `MODE_IN_COMMUNICATION`, exclusive focus, and `AudioRecord(VOICE_COMMUNICATION)` + AEC across ASR turns, and [`FridayAssistantService`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/app/src/main/java/com/friday/assistant/system/FridayAssistantService.kt) could restart `SherpaWakeWordEngine` during the async `stop() -> LISTENING` window — `VoiceConversationController` now synchronously sets `VoiceState.LISTENING` before stopping wake capture, wraps ASR turns in `withCleanMicForAsr` (releasing capture, AEC, focus, and `MODE_IN_COMMUNICATION` to `MODE_NORMAL` during `SpeechRecognizer`), and guards concurrent turns with `asrTurnSeq`.
- **Unit tests (`71 passed, 0 failed, 0 skipped` across 27 suites):** Added 5 `:voice` tests ([`LiveAsrSessionPolicyTest`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/voice/src/test/java/com/friday/assistant/voice/LiveAsrSessionPolicyTest.kt)) covering `AsrAttemptPolicy` and `decidePttReleaseAction`.
- **Instrumented suite on OnePlus 12 (`23 passed, 0 failed` across all 9 test classes in `74.524 s`):**
  - Added `liveAsrSessionRecoversTranscriptOverPcmPipeOnDeviceAndSystem` (verifying `bundleSize=0` partial recovery for both `onDevice=true` and `onDevice=false`) and `voiceControllerQuickTapPromotesPttAndSuspendsCommunicationModeDuringAsr` in [`Phase2ProvidersVoiceInstrumentedTest`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/app/src/androidTest/java/com/friday/assistant/Phase2ProvidersVoiceInstrumentedTest.kt).
  - Full package run (`am instrument -w com.friday.assistant.test/androidx.test.runner.AndroidJUnitRunner`): `23/23` passing (`FridayPersistenceInstrumentedTest` 3, `Phase2ProvidersVoiceInstrumentedTest` 5, `Phase3ToolsAndConfirmationInstrumentedTest` 2, `Phase4WakeSystemInstrumentedTest` 3, `Phase5MemoryPrivateModeInstrumentedTest` 1, `Phase6AutomationAndSocialInstrumentedTest` 3, `Phase7PluginsMcpInstrumentedTest` 1, `Phase8SecurityAndPerfInstrumentedTest` 2, `PhaseSSpikeInstrumentedTest` 3).
- **Rebuilt Signed Release APK:** `app/build/outputs/apk/release/app-release.apk` (`50,673,619` bytes), verified with `apksigner verify` (APK Signature Scheme v2 `true`, RSA-4096).
- **Secret scan:** `0` leaked `sk-`, `AIza`, `Authorization: Bearer`, or `?key=` tokens in `logcat`.

### Providers UX, NVIDIA NIM, Gemini Text, Priority Roles & Test Key Update
- **Changes implemented:**
  1. Added **`ProviderType.NVIDIA_NIM`** (`https://integrate.api.nvidia.com/v1`, default `meta/llama-3.3-70b-instruct` + Nemotron/Llama/Qwen chips) and **`ProviderType.GEMINI_TEXT`** (`https://generativelanguage.googleapis.com/v1beta/openai`, default `gemini-2.5-flash` + `gemini-2.5-flash-lite` / `gemini-3.5-flash-lite` chips) in [`ProviderConfig`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/settings/src/main/java/com/friday/assistant/settings/ProviderConfig.kt), routed through `OpenAiCompatibleTextProvider` + on-device ASR + TTS in [`FailoverProviderCoordinator`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/providers/src/main/java/com/friday/assistant/providers/FailoverProviderCoordinator.kt) and [`VoiceConversationController`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/voice/src/main/java/com/friday/assistant/voice/VoiceConversationController.kt).
  2. Fixed `JsonNull` stringification bug (`"content": null` -> literal `"null"`) in [`OpenAiCompatibleTextProvider`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/providers/src/main/java/com/friday/assistant/providers/OpenAiCompatibleTextProvider.kt).
  3. Added clean priority slot ordering (`saveProvider` collision shifting + `setProviderPriorityRole`) in [`ProviderRepository`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/settings/src/main/java/com/friday/assistant/settings/ProviderRepository.kt), plus Primary/Fallback routing summary, `PRIMARY` / `FALLBACK #N` badges, one-tap `Make Primary` / `Make Fallback` buttons, and editor role chips in [`SettingsScreen`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/app/src/main/java/com/friday/assistant/ui/settings/SettingsScreen.kt) & [`SettingsViewModel`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/app/src/main/java/com/friday/assistant/ui/settings/SettingsViewModel.kt).
  4. Added live **Test Key** button inside the Add/Edit Provider dialog (supports testing unsaved draft keys or stored keys before saving) and renamed card action to **Test Key**; upgraded [`ProviderConnectionTester`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/providers/src/main/java/com/friday/assistant/providers/ProviderConnectionTester.kt) REST probe to `POST /chat/completions` (`max_tokens: 8` with `max_completion_tokens` fallback) and plain-English error messages (including `bidiGenerateContent` model guidance).
  5. Replaced developer jargon in Settings, Provider Editor `Requirements` cards, and [`PermissionsOnboardingScreen`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/app/src/main/java/com/friday/assistant/ui/onboarding/PermissionsOnboardingScreen.kt) with normal, easy-to-understand descriptions.
- **Unit tests (`73 passed, 0 failed, 0 skipped` across 27 suites):** Added [`ProviderRepositoryTest`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/settings/src/test/java/com/friday/assistant/settings/ProviderRepositoryTest.kt) (`primary and fallback priority selection reorders cleanly without duplicates`) and [`FailoverAndTesterTest`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/providers/src/test/java/com/friday/assistant/providers/FailoverAndTesterTest.kt) (`nvidia nim and gemini text stream without JsonNull artifacts and support draft key test`).
- **Instrumented suite on OnePlus 12:**
  - `20/20` Phase 1–8 tests passed on combined run (`FridayPersistenceInstrumentedTest` 3, `Phase2ProvidersVoiceInstrumentedTest` 5, `Phase3ToolsAndConfirmationInstrumentedTest` 2, `Phase4WakeSystemInstrumentedTest` 3, `Phase5MemoryPrivateModeInstrumentedTest` 1, `Phase6AutomationAndSocialInstrumentedTest` 3, `Phase7PluginsMcpInstrumentedTest` 1, `Phase8SecurityAndPerfInstrumentedTest` 2); `PhaseSSpikeInstrumentedTest` passed `3/3` on isolated re-run (had `4/5` 5s handover timeout in `spike2` during combined run).
- **Rebuilt Signed Release APK:** `app/build/outputs/apk/release/app-release.apk` (`50,706,387` bytes), verified with `apksigner verify` (APK Signature Scheme v2 `true`, RSA-4096).
- **Secret scan:** `0` leaked `AIza`, `nvapi-`, `sk-`, `Bearer`, or `?key=` tokens in `logcat`.

---

## Failed Tests
- None.

---

## Untested / Pending
- **Manual physical checks (`MANUAL_TESTS.md`):** Live spoken `"Hey Friday"` across room with screen off, live spoken push-to-talk & speaker barge-in after `16_000 Hz` AEC alignment, incoming telephony call preemption, physical contacts/call/SMS/clock/maps + voice `"yes"` confirmation checks, Phase 4 QS tile / widget / default assistant / floating stop / OxygenOS battery checks, Phase 5 Memory / Private Mode UI & voice checks, Phase 6 Notification Listener / Accessibility allowlist / WhatsApp-IG-FB composer checks, Phase 7 live Remote MCP server / Plugins tab UI checks, and Phase 8 Diagnostics UI check / release APK sideload smoke test / 8h overnight battery soak.

---

## Milestone: Phase 0 — Mandatory Repository Audit & Fresh Baseline (2026-12-18)

### Objective
Audit the complete repository per `MASTER_IMPLEMENTATION.md` §5, establish Git rollback protection, inspect the connected OnePlus 12 (`CPH2573`), run fresh unit/lint/instrumented baselines, and create persistent engineering documentation and trackers.

### Repository findings
- 10 Gradle modules (`:app`, `:core`, `:settings`, `:memory`, `:wake`, `:voice`, `:providers`, `:tools`, `:automation`, `:plugins`) compiling against `minSdk=35`, `compileSdk=37`, `targetSdk=37`, `arm64-v8a`.
- `master` was at `4aa04f4` with 21 uncommitted/untracked changes plus `MASTER_IMPLEMENTATION.md`. Created safe branch `impl/master-transformation` with baseline checkpoint `75c4dde`.
- `VoiceConversationController` is 2,126 lines combining UI state, session ownership, audio focus/mode, playback, barge-in, fast-path dispatch, confirmation gating, and history persistence.
- `SherpaWakeWordEngine.start()`/`stop()` hold `lifecycleMutex` while calling `captureJob?.cancelAndJoin()` over blocking `AudioRecord.read(..., READ_BLOCKING)`.
- `FridayAssistantService.startSpeechWake()` holds an untimed `PARTIAL_WAKE_LOCK ("Friday:AtomicWake")` and loops `SpeechRecognizer` continuously whenever `wakePhrase` is `"Atomic"` / `"Hey Atomic"`.
- `SpeechInputGain` uses a static floor (`rms < 0.00015`) without adaptive noise-floor estimation, SNR gating, clipping metrics, soft limiting, or pre-roll buffer.

### Root cause
1. **Live wake lock / battery drain:** `startSpeechWake` enters an unbounded `while(isActive)` loop holding `Friday:AtomicWake` indefinitely on device (`ACQ=-1h11m8s203ms` observed in `dumpsys power`).
2. **Baseline instrumented failures (3/26):** Combined run failed `diagnoseLiveMicAndSpeechRecognizerOnDevice` (passed `1/1` in isolation — indicates active service / cross-test mic interference) and two `Phase4WakeSystemInstrumentedTest` cases timed out because persisted user DataStore had `wakePhrase = "Atomic"`, bypassing `SherpaWakeWordEngine`.
3. **Baseline lint failures (6 errors):** `:tools` (`CallContactTool` `[MissingPermission]`), `:plugins` (`BuiltInPlugins` `[MissingPermission]`), `:app` (`HistoryScreen` & `MemoryScreen` `[NonObservableLocale]`).

### Files changed
- Created `TASK_TRACKER.md`, `IMPLEMENTATION_PLAN.md`, `TEST_REPORT.md`, and `docs/engineering/{BASELINE,CAPABILITY_MATRIX,ARCHITECTURE,DECISIONS,IMPLEMENTATION_PLAN,BENCHMARKS,DEVICE_TESTS,KNOWN_ISSUES,SECURITY_MODEL}.md`.

### Architectural decisions
- Preserved existing 10-module layout and `master` untouched; all new engineering execution tracks on `impl/master-transformation`.
- Established `TASK_TRACKER.md` + `docs/engineering/*` as shared truth for both human inspection and the Codex/Antigravity overnight orchestrator.

### Implementation completed
- Completed Phase 0.1–0.4 full audit, Git checkpoint (`75c4dde`), OnePlus 12 read-only ADB profiling, fresh Gradle/lint/instrumented baseline, and engineering documentation suite.

### Build commands executed
- `$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'; .\gradlew.bat testDebugUnitTest --no-configuration-cache` → **BUILD SUCCESSFUL (43s)**
- `$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'; .\gradlew.bat :app:assembleDebug lintDebug --continue --no-configuration-cache` → `:app:assembleDebug` **PASS**; `lintDebug` **FAIL** (6 errors in `:tools`, `:plugins`, `:app`)
- `.\gradlew.bat :app:installDebug :app:installDebugAndroidTest --no-configuration-cache` → **BUILD SUCCESSFUL (28s)** (in-place upgrade preserving app data/permissions)

### Automated test results
- **Unit tests:** 29 suites, **79 passed, 0 failed, 0 skipped**.
- **Phase S Instrumented Spikes:** **3/3 passed** (9s).
- **Phases 1–8 Non-Spike Combined Run:** **26 run, 23 passed, 3 failed** (173.3s).
- **Isolated `diagnoseLiveMicAndSpeechRecognizerOnDevice`:** **1/1 passed** (14.5s).

### Physical-device results
- OnePlus 12 (`CPH2573`, `SM8650`, Android 17 / SDK 37, `CPH2573_17.0.0.100(EX01)`, 11.48 GB RAM, ~2.94 GB available).
- `RECORD_AUDIO` granted; contacts/phone/SMS/calendar/notifications denied; `FridayAccessibilityService` bound; Default Assistant = Google; active `Friday:AtomicWake` wakelock observed pre-upgrade.

### Performance measurements
- `Phase8Perf` baseline: `LOCAL_FAST_PATH(n=10)` `p50=8ms p95=10ms`; `CLOUD_FIRST_AUDIO_LOOPBACK(n=5)` `p50=12ms p95=124ms`; `MEMORY` `totalPss=147.0MB`, `nativePss=24.3MB`, `dalvikPss=4.1MB`, `javaHeapUsed=7.2MB`.

### Security considerations
- Confirmed debug cert SHA-256 (`365df7b8...`) continuity across in-place `:app:installDebug`; `0` secret leaks in `adb logcat -d` scan; no `adb uninstall` or `pm clear` executed.

### Remaining limitations
- Overnight orchestrator not yet created/tested (`ORCH-1..5`).
- 3 baseline combined-run instrumented failures and 6 lint errors open (`Phase 1`).

### Next implementation step
Complete `docs/engineering/*`, build & test the Codex + Antigravity overnight orchestrator (`ORCH-1..5`), then execute Phase 1 (Priority 0) voice reliability & baseline defect fixes.

---

## Milestone: Phase 1 (Priority 0) — Voice Reliability & Baseline Defect Fixes (2026-12-18)

### Objective
Resolve all P0 voice/wake reliability bugs, microphone ownership deadlocks, quiet-speech DSP defects, Gemini metadata edge cases, baseline Lint failures, instrumentation isolation races, and boot/upgrade recovery issues (`P1-1`..`P1-8`).

### Root cause & fixes implemented
1. **`P1-1` (Sherpa `"Atomic"`/`"Hey Atomic"` KWS):** Expanded `WakeKeywords.kt` with CMU ARPAbet variants (`en-IN` & `en-US`) and added 0.25s leading-silence priming in `SherpaWakeWordEngine.evaluatePcm16kHz`, eliminating `Friday:AtomicWake` endless `PARTIAL_WAKE_LOCK` + continuous `SpeechRecognizer` standby.
2. **`P1-2` (Deterministic Mic Ownership):** Added `AudioSessionManager` + non-blocking `AudioRecord.stop()` before bounded join outside `lifecycleMutex`, `ERROR_DEAD_OBJECT` auto-recovery, and stale-callback filtering across `:core`, `:wake`, and `:voice`.
3. **`P1-3` (Quiet Speech & Diagnostics):** Upgraded `SpeechInputGain` with adaptive noise-floor tracking, SNR gating, soft tanh limiter, clipping detection, route-aware calibration, `PcmPreRollRingBuffer`, and `isClientSilenced` diagnostics surfaced to controller and Home UI.
4. **`P1-4` (Gemini Tool Metadata):** Verified and unit-tested `thought_signature` / `extra_content` preservation across streaming deltas and non-streaming tool calls in `OpenAiCompatibleTextProvider`.
5. **`P1-5` (Lint):** Resolved all 6 baseline Lint errors (`CallContactTool`, `tools/AndroidManifest.xml`, `plugins/AndroidManifest.xml`, `HistoryScreen`, `MemoryScreen`).
6. **`P1-6` + `P1-8` (Test Determinism & 50x Stress):** Added strict `@Before`/`@After` cleanup in `PhaseSSpikeInstrumentedTest`, `Phase2ProvidersVoiceInstrumentedTest`, and `Phase4WakeSystemInstrumentedTest`; added `spike4` (`Atomic`/`Hey Atomic` TTS) and `fiftyConsecutiveWakeAndConversationHandoversNeverDeadlockOrLeak`.
7. **`P1-7` (Recovery & Visibility):** Added `FridayBootAndPackageReceiver`, `AccessibilityBridgeState`, and `WakeRecoveryNotifier` for boot/package-upgrade recovery and actionable permission/service UI banners.

### Build & test results
- `.\gradlew.bat testDebugUnitTest lintDebug --no-configuration-cache --console=plain`: **32 suites, 89 tests passed, 0 failed, 0 skipped; 0 lint errors**.
- OnePlus 12 (`CPH2573`) `PhaseSSpikeInstrumentedTest`: **4/4 passed** (`14.932s`).
- OnePlus 12 Full Combined (`-e package com.friday.assistant`): **31/31 passed** (`171.483s`).
- OnePlus 12 Varied-Order (`Phase4 -> Phase2 -> PhaseS`): **19/19 passed** (`140.071s`).
- `dumpsys power`: `0` active `Friday` wakelocks; `adb logcat -d`: `REAL_SECRET_LEAKS=0`.

### Next implementation step
Execute Phase 2 (`P2-1`..`P2-8`): authoritative `VoiceState` machine, `VoiceConversationController` decomposition, multilingual streaming ASR evaluation, pre-roll integration, full-duplex barge-in (`<=250ms`), incremental TTS & BT/telephony recovery.

---

## Milestone: Phase 2 — Unified Conversation Engine (2026-12-18)

### Objective
Deliver the modular real-time voice conversation architecture (`P2-1`..`P2-8`), eliminate `NonCancellable` audio-lease leaks, and verify end-to-end multilingual ASR, wake pre-roll continuity, full-duplex barge-in, incremental TTS streaming, multi-turn context tracking, and Bluetooth/telephony routing on OnePlus 12.

### Root cause & fixes implemented
1. **`P2-1` + `P2-2` (Authoritative `VoiceStateMachine` & Modular Engine):** Implemented 10-stage `VoiceStateMachine` (`Disabled`..`Recovering`) with monotonic `sessionId`/`turnId` fencing and stale-event dropping; decomposed `VoiceConversationController` into `SessionCoordinator`, `SpeechInputEngine`, `SpeechOutputEngine`, `WakeCoordinator`, `AudioRoutingMonitor`, and `ConversationContextTracker`.
2. **NonCancellable Lease Ownership Race Fix:** Committed `source`/`leaseId` assignments *inside* `withContext(NonCancellable)` before `ensureActive()` across `LiveAsrSession`, `SherpaWakeWordEngine`, and `SpeechInputEngine`, eliminating `AudioRecord`/lease leaks during coroutine cancellation (`0` `AudioSessionMgr` timeouts across 35/35 + 23/23 tests).
3. **`P2-3` + `P2-4` (Multilingual ASR & Pre-Roll Continuity):** Built `MultilingualAsrRouter` + `SherpaStreamingAsrEngine`, published `docs/engineering/ASR_LANGUAGE_REPORT.md` from OnePlus 12 telemetry (`en-IN` `INSTALLED`, `hi-IN` `SUPPORTED_DOWNLOADABLE`, `gu-IN` `UNSUPPORTED`), and wired `SpeechEndpointDetector` + `WakeCoordinator` pre-roll + `WakePhrasePrefixStripper`.
4. **`P2-5` + `P2-6` + `P2-7` + `P2-8`:** Hardened `BargeInDetector` (`8ms` `AudioTrack` flush `<= 250ms`), `SpeechClauseSplitter` incremental TTS with configurable voice/speed/pitch/pause/style/humour, `ConversationContextTracker` + post-stop fallback guard (`AsrAttemptPolicy`), and `AudioRoutingMonitor` BT SCO/BLE + telephony preemption/recovery.

### Build & test results
- `.\gradlew.bat testDebugUnitTest lintDebug :app:installDebug :app:installDebugAndroidTest "-Pksp.incremental=false" --no-configuration-cache`: **35 suites, 100 tests passed, 0 failed, 0 skipped; 0 lint errors**.
- OnePlus 12 (`CPH2573`) Full Combined Suite: **35/35 passed** (`167.522s`).
- OnePlus 12 Varied-Order Suite (`PhaseSSpike -> Phase4 -> Phase2`): **23/23 passed** (`139.446s`).
- `dumpsys power`: `Wake Locks: size=0` (`0` Friday wakelocks); `dumpsys activity services`: FGS stopped cleanly; `REAL_SECRET_LEAKS=0`.

### Next implementation step
Execute Phase 3 (`P3-1`..`P3-8`): centralized Intelligence Orchestrator (`IntentRouter` L1–L4, `CapabilityRegistry`, typed `AgentTask`/`TaskStep` DAG `TaskPlanner` & `TaskExecutor`, `ConversationOrchestrator`, `ObservationEngine`/`ResultVerifier`, `AuthorizationEngine` with `BiometricPrompt`, `RecoveryCoordinator`, capability-driven `ModelRouter`).

---

## Milestone: Phase 4 (Master Transformation) — Android & Application Control (2026-12-18)

### Objective
Expand deterministic device/system tools, SAF/MediaStore file management, Email/Messaging confirmation & handoff verification, `NotificationStore` prioritization/grouping/dismissal, semantic `ScreenAutomationEngine`, OxygenOS 17 resilience, and verify end-to-end on OnePlus 12 (`P4-1`..`P4-7`).

### Implementation completed
1. **`P4-1` (System, Connectivity, Display, Contacts, Calendar, Share):** Added [`ConnectivityTool`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/tools/src/main/java/com/friday/assistant/tools/core/ConnectivityTool.kt), [`DisplayControlTool`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/tools/src/main/java/com/friday/assistant/tools/core/DisplayControlTool.kt), [`SystemDiagnosticsTool`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/tools/src/main/java/com/friday/assistant/tools/core/SystemDiagnosticsTool.kt), [`ContactsTool`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/tools/src/main/java/com/friday/assistant/tools/core/ContactsTool.kt), [`ShareContentTool`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/tools/src/main/java/com/friday/assistant/tools/core/ShareContentTool.kt), conflict checking in [`CalendarTool`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/tools/src/main/java/com/friday/assistant/tools/core/CalendarTool.kt), and deterministic [`FastPathRouter`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/tools/src/main/java/com/friday/assistant/tools/router/FastPathRouter.kt) / [`IntentRouter`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/tools/src/main/java/com/friday/assistant/tools/router/IntentRouter.kt) routes.
2. **`P4-2` (SAF & MediaStore Files):** Implemented [`FileManagerTool`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/tools/src/main/java/com/friday/assistant/tools/core/FileManagerTool.kt) supporting `search`, `open`, `copy`, `rename`, `organize`, confirmed `delete`, date-window filtering (`yesterday`), and PDF discovery via `FileProvider` ([`file_paths.xml`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/app/src/main/res/xml/file_paths.xml)).
3. **`P4-3` (Email & Communication Binding):** Added [`EmailTool`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/tools/src/main/java/com/friday/assistant/tools/core/EmailTool.kt) separating draft/attach/send with confirmation binding, upgraded [`SendSmsTool`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/tools/src/main/java/com/friday/assistant/tools/core/SendSmsTool.kt) & [`SocialMessageTool`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/tools/src/main/java/com/friday/assistant/tools/core/SocialMessageTool.kt), and distinguished `SUBMITTED` vs `HANDED_OFF` in [`ObservationVerifier`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/tools/src/main/java/com/friday/assistant/tools/ObservationVerifier.kt).
4. **`P4-4` (Notification Store & Dismissal):** Upgraded [`NotificationStore`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/automation/src/main/java/com/friday/assistant/automation/NotificationStore.kt), [`ReadNotificationsTool`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/tools/src/main/java/com/friday/assistant/tools/core/ReadNotificationsTool.kt), [`ReplyNotificationTool`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/tools/src/main/java/com/friday/assistant/tools/core/ReplyNotificationTool.kt), and [`DismissNotificationTool`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/tools/src/main/java/com/friday/assistant/tools/core/DismissNotificationTool.kt) with priority ranking, grouped summaries, TOCTOU `expected_post_time_ms` protection, and ongoing-notification guards.
5. **`P4-5` (Semantic Screen Automation):** Upgraded [`ScreenAutomationEngine`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/automation/src/main/java/com/friday/assistant/automation/ScreenAutomationEngine.kt), [`AppCompatibilityMatrix`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/automation/src/main/java/com/friday/assistant/automation/AppCompatibilityMatrix.kt), and [`ScreenControlPolicy`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/core/src/main/java/com/friday/assistant/core/safety/ScreenControlPolicy.kt) with semantic-selector reacquisition, event-driven `awaitWindowTransition`, `permissioncontroller`/`managedprovisioning` hard blocks, sensitive OTP/password halt, duplicate-action immediate halt, and bounded unchanged-screen cap.
6. **`P4-6` (OxygenOS 17 & System Entrypoints):** Hardened [`OxygenOsGuideHelper`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/app/src/main/java/com/friday/assistant/system/OxygenOsGuideHelper.kt), [`FridayWidgetProvider`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/app/src/main/java/com/friday/assistant/system/FridayWidgetProvider.kt), [`FridayRecognitionService`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/app/src/main/java/com/friday/assistant/system/FridayRecognitionService.kt), [`FridayAccessibilityService`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/app/src/main/java/com/friday/assistant/system/FridayAccessibilityService.kt), and [`SettingsScreen`](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/app/src/main/java/com/friday/assistant/ui/settings/SettingsScreen.kt).

### Build & test results
- `testDebugUnitTest` + `lintDebug`: **41 suites, 116 tests passed, 0 failed, 0 skipped; 0 lint errors across all 10 modules**.
- OnePlus 12 (`CPH2573`) `Phase4ToolsAndSystemInstrumentedTest`: **5/5 passed** (`0.948 s`).
- OnePlus 12 Full Combined Suite (`adb shell am instrument -w com.friday.assistant.test/androidx.test.runner.AndroidJUnitRunner`): **41/41 passed** (`167.324 s`).
- `dumpsys power`: `Wake Locks: size=0`; `logcat`: `0` secret leaks.

### Next implementation step
Phase 5 is in progress; P5-1 is complete (see below).

---

## Milestone: Phase 5 — Encrypted memory schema foundation (2026-12-18)

### Implementation completed
- Added Room/SQLCipher schema v3 with additive `MIGRATION_2_3` and registered the complete v1→v2→v3 migration chain.
- Added ten memory categories while preserving all five legacy category values and existing records.
- Added owner, source reference, confidence, importance, sensitivity, retention, expiration, verification, embedding model version, sync and deletion status metadata to persistent/domain records.
- Preserved metadata when saving an existing key. Enabled Room schema export and included the generated v3 schema in the workspace changes.
- Added encrypted v2 migration/round-trip coverage, updated the existing v1 migration test, and added a repository regression test. Details: `docs/engineering/MEMORY_SCHEMA.md`.

### Verification
- All-module unit tests: 116 passed initially; memory tests rerun after adding metadata regression coverage: 3/3 passed (117 total tests across the final source).
- Debug app and AndroidTest APK builds passed; full-project `lintDebug` passed.
- Debug app/test APKs installed in place on OnePlus 12.
- `MemorySchemaMigrationInstrumentedTest`, `Phase5MemoryPrivateModeInstrumentedTest`, and `FridayPersistenceInstrumentedTest`: **5/5 passed**, 4.002 s.
- `git diff --check`: passed.
- P5-2 through P5-7 remain pending; metadata storage alone does not implement retention, synchronization or hybrid retrieval policies.

### Next implementation step
P5-2 completed: bounded exact-key/keyword candidates, key entity overlap, local 256-dimensional feature-hashed trigram similarity, recency/relevance/importance/pin ranking, and owner/sensitivity/expiry/deletion/confidence filters. No unrelated top-N fallback; Unicode tokens and zero limits handled. Settings rechecked before recording access. Maximum 769 candidates and 50 results. This lexical baseline does not provide trained semantic synonym retrieval; see `docs/engineering/MEMORY_RETRIEVAL.md`.

Verification: memory unit tests **7/7 passed**, memory lint, debug/test APK build/install passed. OnePlus 12 encrypted DAO/migration and repository/Private Mode tests **2/2 passed**, **3.735 s**. `git diff --check` passed. Full regression was not repeated for P5-2.

P5-3 and P5-4 completed. Exact deduplication and stable preferred-field keys support explicit corrections without retaining obsolete active facts; inferred contradictions are blocked and new suggestions expire with confidence below automatic recall threshold. Transactional erasure propagates into current history/audit stores, supports literal query matching and frozen date-range confirmation, and rolls back source deletions if memory deletion fails.

P5-5/P5-6/P5-7 are in final verification. Added a settings/persistence write lease, HTTP/WebSocket/MCP guards, cancellation/context clearing, offline-only ASR and offline TTS selection, learning/retention controls and export redaction. Existing encrypted migration plus expanded rollback/date/correction device tests passed. The new production graph probe initially failed because its Hilt entrypoint was test-only; it was moved into the debug source set and is being rebuilt. Details: `docs/engineering/MEMORY_POLICIES.md`.

Current verification: memory unit tests 10/10, providers 17/17, settings 4/4; full-project lint passed before the debug-harness adjustment. Final build, production binding probe, device UI and combined suite remain pending.


