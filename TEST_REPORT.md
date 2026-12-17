# Friday Assistant — Test & Verification Report

**Branch:** `impl/master-transformation` (`75c4dde`)
**Target Device:** OnePlus 12 (`CPH2573`, Android 17 / SDK 37, `SM8650`)
**Last Updated:** 2026-12-18

---

## Latest Verification Run (Phase 0 Baseline — 2026-12-18)

| Check | Command | Result | Details |
|---|---|---|---|
| **Unit Tests** | `.\gradlew.bat testDebugUnitTest --no-configuration-cache` | **PASS** | 29 test suites, **79 tests, 0 failed, 0 skipped** (43s) |
| **Debug Build** | `.\gradlew.bat :app:assembleDebug --no-configuration-cache` | **PASS** | All 10 modules compiled cleanly |
| **Lint (All Modules)** | `.\gradlew.bat lintDebug --continue --no-configuration-cache` | **FAIL (Baseline)** | 7 modules passed (`:automation`, `:core`, `:memory`, `:providers`, `:settings`, `:voice`, `:wake`); 3 modules failed: `:tools` (1 err, 10 warn), `:plugins` (2 err), `:app` (3 err, 48 warn) |
| **Instrumented (Phase S Spikes)** | `adb shell am instrument -w -e class com.friday.assistant.PhaseSSpikeInstrumentedTest ...` | **PASS** | **3/3 passed** (9s) |
| **Instrumented (Phases 1–8 Combined)** | `adb shell am instrument -w -e class <8 classes> ...` | **FAIL (Baseline)** | **26 run, 23 passed, 3 failed** (173.3s) — captures real P0 voice/wake test instability |
| **Instrumented (Isolated `diagnoseLiveMic`)** | `adb shell am instrument -w -e class ...#diagnoseLiveMicAndSpeechRecognizerOnDevice ...` | **PASS** | **1/1 passed** (14.5s) — proves cross-test / wake-service interference in combined run |
| **Logcat Secret Scan** | `adb logcat -d \| Select-String "AIza\|sk-\|nvapi-\|\?key="` | **PASS** | **0** credential/key leaks detected |

---

## Detailed Baseline Failures (Tracked for Phase 1 / Priority 0)

### 1. Combined Instrumented Run Failures (3/26)
1. **`Phase2ProvidersVoiceInstrumentedTest#diagnoseLiveMicAndSpeechRecognizerOnDevice`**
   - **Result in Combined Run:** `FAIL` — `AssertionError: Production live microphone path must recognize the spoken diagnostic, got=AsrRecognitionOutcome(text=null, usedOnDevice=true, errorMessage=Speech recognition timed out.)`
   - **Result in Isolated Run:** `PASS` (14.5s, `REAL_MIC outcome=turn on the flashlight`, `MIC_PIPE outcome=turn on the flashlight`).
   - **Root Cause Hypothesis:** Cross-test state leakage or active `FridayAssistantService` (`Friday:AtomicWake`) / prior ASR turn interfering with microphone / `SpeechRecognizer` availability during combined run. (Notice log line at `01:24:26.826`: `Mic rawDbfs=-90 gain=1.0 routedDevice=15`.)
2. **`Phase4WakeSystemInstrumentedTest#wakeCaptureContinuesWhenActivityIsBackgrounded`**
   - **Result:** `FAIL` — `TimeoutCancellationException: Timed out waiting for 20000 ms` polling `wakeWordEngine.diagnostics.value.framesProcessed < 20L`.
   - **Root Cause:** Device persisted `wakePhrase = "Atomic"` in DataStore; test only updated `wakeWordEnabled = true, batteryMode = LOW_LATENCY`, causing `FridayAssistantService` to run `startSpeechWake()` instead of `SherpaWakeWordEngine`.
3. **`Phase4WakeSystemInstrumentedTest#wakeFgsStartsCapturesBenchmarkHandoverAndRespectsBatteryModesAndStop`**
   - **Result:** `FAIL` — `TimeoutCancellationException: Timed out waiting for 45000 ms` for the same persisted `"Atomic"` `wakePhrase` + `startSpeechWake` loop issue.

### 2. Baseline Lint Errors (6 total across 3 modules)
1. **`:tools` (1 error, 10 warnings):**
   - `CallContactTool.kt:134` `[MissingPermission]`: `telecom.placeCall(telUri, null)` without explicit `ContextCompat.checkSelfPermission(..., CALL_PHONE)` guard recognized by Lint.
2. **`:plugins` (2 errors):**
   - `BuiltInPlugins.kt:270` `[MissingPermission]`: `cm?.activeNetwork` / `cm.getNetworkCapabilities(it)` requires `ACCESS_NETWORK_STATE` in `:plugins` AndroidManifest or explicit `@SuppressLint`/manifest declaration.
3. **`:app` (3 errors, 48 warnings):**
   - `HistoryScreen.kt:177`, `HistoryScreen.kt:222`, `MemoryScreen.kt:399` `[NonObservableLocale]`: `Locale.getDefault()` called inside Compose UI instead of `LocalLocale.current.platformLocale`.

---

## Baseline Performance Observations (OnePlus 12)
- `Phase8Perf` (during combined run): `LOCAL_FAST_PATH(n=10): p50=8ms p95=10ms` | `CLOUD_FIRST_AUDIO_LOOPBACK(n=5): p50=12ms p95=124ms` | `MEMORY: totalPss=147.0MB nativePss=24.3MB dalvikPss=4.1MB javaHeapUsed=7.2MB`.
- Pre-upgrade `dumpsys power` revealed live battery/wakelock bug: `PARTIAL_WAKE_LOCK 'Friday:AtomicWake' ACQ=-1h11m8s203ms LONG` held continuously while `wakePhrase = "Atomic"`.

---

## Suite Inventory (Unit Tests — 79 total across 29 files)
- `:app` (1 file): `ExampleUnitTest`
- `:automation` (1 file): `NotificationAndScreenPolicyTest`
- `:core` (8 files): `SpeechInputGainTest`, `CrashHandlerTest`, `SecretRedactorTest`, `MemorySanitizerTest`, `LatencyTrackerTest`, `ConfirmationPolicyTest`, `PromptInjectionRedTeamTest`, `ScreenControlPolicyTest`
- `:memory` (2 files): `AuditLoggerRedactionTest`, `MemoryRepositoryTest`
- `:plugins` (1 file): `McpAndPluginsUnitTest`
- `:providers` (4 files): `FailoverAndTesterTest`, `GeminiLiveCodecTest`, `OpenAiRealtimeCodecTest`, `PcmResamplerTest`
- `:settings` (2 files): `BackupExporterTest`, `ProviderRepositoryTest`
- `:tools` (5 files): `ConfirmationAndRegistryTest`, `FastPathMemoryTest`, `FastPathPhase6Test`, `FastPathPhase7Test`, `FastPathRouterTest`
- `:voice` (2 files): `LiveAsrSessionPolicyTest`, `VoiceStopPhraseTest`
- `:wake` (3 files): `PcmAudioMathTest`, `WakeBatteryPolicyTest`, `WakeKeywordsTest`
