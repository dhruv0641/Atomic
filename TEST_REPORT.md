# Friday Assistant — Test & Verification Report

**Branch:** `impl/master-transformation` (Phase 4 verified)
**Target Device:** OnePlus 12 (`CPH2573`, Android 17 / SDK 37, `SM8650`)
**Last Updated:** 2026-12-18

---

## Latest Verification Run (Phase 4 Completed — 2026-12-18)

| Check | Command | Result | Details |
|---|---|---|---|
| **Unit Tests (All 10 Modules)** | `.\gradlew.bat testDebugUnitTest "-Pksp.incremental=false" --no-configuration-cache --console=plain` | **PASS** | **41 test suites, 116 tests, 0 failed, 0 skipped** |
| **Lint (All 10 Modules)** | `.\gradlew.bat lintDebug "-Pksp.incremental=false" --no-configuration-cache --console=plain` | **PASS** | **0 errors** across all 10 modules (`ACCESS_NETWORK_STATE` added in `:tools`) |
| **Debug APK & AndroidTest Build** | `.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:installDebug :app:installDebugAndroidTest "-Pksp.incremental=false" --no-configuration-cache` | **PASS** | In-place upgrade preserving app data & permissions |
| **Instrumented (Phase 4 Isolated)** | `adb shell am instrument -w -e class com.friday.assistant.Phase4ToolsAndSystemInstrumentedTest com.friday.assistant.test/androidx.test.runner.AndroidJUnitRunner` | **PASS** | **5/5 passed** (`0.948 s`) |
| **Instrumented (Full Combined Suite)** | `adb shell am instrument -w com.friday.assistant.test/androidx.test.runner.AndroidJUnitRunner` | **PASS** | **41/41 passed** across all 12 test classes (`167.324 s`) |
| **Device Power & Service Audit** | `adb shell dumpsys power` / `dumpsys activity services com.friday.assistant` | **PASS** | `Wake Locks: size=0`; only system-bound `FridayNotificationListenerService` |
| **Logcat Secret Scan** | `adb logcat -d \| Select-String -Pattern "AIzaSy\|sk-proj-\|x-goog-api-key\|Authorization: Bearer"` | **PASS** | `SECRET_LEAKS=0` |

### Phase 4 Verification Highlights
1. **Device & System Tools + Calendar Conflict Fast Path (`Phase4ToolsAndRouterTest`, `Phase4ToolsAndSystemInstrumentedTest`):** Verified Hilt binding of all Phase 4 tools (`manage_connectivity`, `control_display`, `device_diagnostics`, `manage_files`, `manage_contacts`, `manage_email`, `share_content`, `dismiss_notification`), deterministic `FastPathRouter` routing (including `"check calendar conflicts"` / `"am i free"` -> `manage_calendar(check_conflicts)`), and `"Summarize this PDF screenshot..."` escalation to Layer 4 `ComplexReasoning`.
2. **Files, `FileProvider` PDF Stream & Email Attachment Binding:** Verified `FileManagerTool` date-window filtering (`yesterday`), byte formatting, `${applicationId}.fileprovider` content URI opening, and `EmailTool` attachment validation + draft/send separation (`HANDED_OFF` vs `SUBMITTED` in `ResultVerifier`).
3. **Notification Priority, Grouping, TOCTOU & Dismissal (`NotificationAndScreenEnhancedTest`, `Phase4ToolsAndSystemInstrumentedTest`):** Verified `CRITICAL > HIGH > LOW` ranking, grouped notification summaries, ongoing-notification dismissal protection, TOCTOU `expected_post_time_ms` abort, and verified `RemoteInput` `BroadcastReceiver` dispatch -> `ResultVerifier` `SUBMITTED`.
4. **Semantic Screen Automation & OxygenOS 17 Guide:** Verified `permissioncontroller`/`managedprovisioning` hard blocks, `SensitiveDialogDetector` OTP/password halt, `ambiguous_target` halt, duplicate-action immediate halt + `maxUnchangedObservations` cap in `ScreenAutomationEngine`, and `OxygenOsGuideHelper` settings intent resolution.

---

## Historical Run (Phase 3 Completed — 2026-12-18)

| Check | Command | Result | Details |
|---|---|---|---|
| **Unit Tests (All 10 Modules)** | `.\gradlew.bat testDebugUnitTest "-Pksp.incremental=false" --no-configuration-cache --console=plain` | **PASS** | **39 test suites, 111 tests, 0 failed, 0 skipped** |
| **Lint (All 10 Modules)** | `.\gradlew.bat lintDebug "-Pksp.incremental=false" --no-configuration-cache --console=plain` | **PASS** | **0 errors** across all 10 modules |
| **Debug APK & AndroidTest Build** | `.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:installDebug :app:installDebugAndroidTest "-Pksp.incremental=false" --no-configuration-cache` | **PASS** | In-place upgrade preserving app data & permissions |
| **Instrumented (Full Combined Suite)** | `adb shell am instrument -w com.friday.assistant.test/androidx.test.runner.AndroidJUnitRunner` | **PASS** | **36/36 passed** across all 11 test classes (`168.5s`) |
| **Instrumented (Varied Order)** | `Phase4WakeSystemInstrumentedTest#spokenStopPhrase...,Phase3ToolsAndConfirmationInstrumentedTest,Phase3OrchestratorInstrumentedTest` | **PASS** | **4/4 passed** (`8.018s`) |
| **Device Service Audit** | `adb shell dumpsys activity services com.friday.assistant` | **PASS** | Only system-bound `FridayNotificationListenerService`; `FridayAssistantService` stopped cleanly |
| **Logcat Secret Scan** | `adb logcat -d \| Select-String -Pattern "AIzaSy\|sk-proj-\|x-goog-api-key\|Authorization: Bearer"` | **PASS** | `SECRET_LEAKS=0` |

### Phase 3 Verification Highlights
1. **Closed-Loop Intelligence Orchestration (`ConversationOrchestrator`, `TaskPlanner`, `TaskExecutor`):** Chained Layer 2/Layer 3 local plans, cloud tool calls, DAG dependency validation, `ResourceLock` serialization, and live task state wired through `VoiceConversationController` (`activeTask`, `lastRouteDecision`).
2. **Outcome Verification & Recovery (`ObservationEngine`, `ResultVerifier`, `RecoveryCoordinator`):** External pre/post observations + `OutcomeStage` taxonomy never inflate `HANDED_OFF` intents into `DELIVERED`, reconcile non-idempotent ambiguous errors first, and invalidate action-bound approvals on `taskRevision` bump or emergency stop.
3. **Biometric & Policy Enforcement (`AuthorizationEngine`, `AndroidBiometricAuthorizer`):** Real `BiometricPrompt` (`BIOMETRIC_STRONG or DEVICE_CREDENTIAL`) on `FragmentActivity` (`MainActivity`), failing closed if unavailable when `requireBiometricForSensitiveActions = true`; Settings toggle exposed in `SettingsScreen`.
4. **Degraded Permission Tools (`CallContactTool`, `SendSmsTool`, `CalendarTool`):** Preserved Dialer/Composer/Insert fallback when `READ_CONTACTS`/`CALL_PHONE`/`SEND_SMS`/`READ_CALENDAR` are absent via `FridayTool.allowsDegradedPermissionExecution`.
5. **Capability-Driven `ModelRouter`:** Route-aware selection, circuit breakers, spending caps, and strict Private Mode / `localOnlyPrivacyEnforced` cloud blocking verified by `ModelRouterTest` & `Phase3OrchestratorInstrumentedTest`.

---

## Historical Run (Phase 2 Completed — 2026-12-18)

| Check | Command | Result | Details |
|---|---|---|---|
| **Unit Tests (All 10 Modules)** | `.\gradlew.bat testDebugUnitTest "-Pksp.incremental=false" --no-configuration-cache --console=plain` | **PASS** | 35 test suites, **100 tests, 0 failed, 0 skipped** |
| **Lint (All 10 Modules)** | `.\gradlew.bat lintDebug "-Pksp.incremental=false" --no-configuration-cache --console=plain` | **PASS** | **0 errors** across all 10 modules |
| **Debug APK & AndroidTest Build** | `.\gradlew.bat :app:installDebug :app:installDebugAndroidTest "-Pksp.incremental=false" --no-configuration-cache` | **PASS** | In-place upgrade preserving app data & permissions |
| **Instrumented (Full Combined Suite)** | `adb shell am instrument -w com.friday.assistant.test/androidx.test.runner.AndroidJUnitRunner` | **PASS** | **35/35 passed** across all 10 test classes (`167.522s`) |
| **Instrumented (Varied Order)** | `PhaseSSpikeInstrumentedTest,Phase4WakeSystemInstrumentedTest,Phase2VoiceEngineInstrumentedTest,Phase2ProvidersVoiceInstrumentedTest` | **PASS** | **23/23 passed** (`139.446s`) — zero cross-test mic/wake leaks or `AudioSessionMgr` timeouts |
| **Device Power & Wakelock Audit** | `adb shell dumpsys power` | **PASS** | `Wake Locks: size=0` (`0` Friday wakelocks) |
| **Device Service Audit** | `adb shell dumpsys activity services com.friday.assistant` | **PASS** | Only system-bound `FridayNotificationListenerService`; `FridayAssistantService` stopped cleanly |
| **Logcat Secret Scan** | `adb logcat -d \| Select-String -Pattern "AIzaSy\|sk-proj-\|x-goog-api-key\|Authorization: Bearer"` | **PASS** | `REAL_SECRET_LEAKS=0` |

### Phase 2 Verification Highlights
1. **NonCancellable Audio Lease & Recorder Race Fix:** Moved `source`/`leaseId` assignments inside `withContext(NonCancellable)` across `LiveAsrSession`, `SherpaWakeWordEngine`, and `SpeechInputEngine`, eliminating `AudioRecord`/lease leaks when parent coroutines cancel during `open()`. Zero `AudioSessionMgr` timeouts across 35/35 + 23/23 runs.
2. **Unified Conversation Engine:** `VoiceStateMachine` (10 stages + session/turn tokens), `SessionCoordinator`, `SpeechInputEngine`, `SpeechOutputEngine` (`8 ms` PCM flush), `WakeCoordinator` (`pre-roll` + prefix stripping verified on device), `AudioRoutingMonitor` (BT/telephony), `MultilingualAsrRouter` (`docs/engineering/ASR_LANGUAGE_REPORT.md`), and `ConversationContextTracker`.
3. **Post-Stop Fallback Guard:** `AsrAttemptPolicy.shouldRetryWithSystemRecognizer` skips system fallback after `finishRequested` once `readyReached` (`ERROR_NO_MATCH` / `ERROR_SPEECH_TIMEOUT`), keeping silent multi-turn loops under budget.

---

## Historical Run (Phase 1 Completed — 2026-12-18)

| Check | Command | Result | Details |
|---|---|---|---|
| **Unit Tests (All 10 Modules)** | `.\gradlew.bat testDebugUnitTest --no-configuration-cache --console=plain` | **PASS** | 32 test suites, **89 tests, 0 failed, 0 skipped** |
| **Lint (All 10 Modules)** | `.\gradlew.bat lintDebug --no-configuration-cache --console=plain` | **PASS** | **0 errors** across all 10 modules (baseline 6 errors resolved) |
| **Debug APK & AndroidTest Build** | `.\gradlew.bat :app:installDebug :app:installDebugAndroidTest --no-configuration-cache` | **PASS** | In-place upgrade preserving app data & permissions |
| **Instrumented (Phase S Spikes)** | `adb shell am instrument -w -e class com.friday.assistant.PhaseSSpikeInstrumentedTest ...` | **PASS** | **4/4 passed** (`14.932s`) — includes `spike4_ttsAtomicAndHeyAtomicTriggerSherpaAndNegativesDoNot` (5/5 `Atomic`/`Hey Atomic` triggers, 0/4 false positives) |
| **Instrumented (Full Combined Package)** | `adb shell am instrument -w -e package com.friday.assistant com.friday.assistant.test/androidx.test.runner.AndroidJUnitRunner` | **PASS** | **31/31 passed** across all 9 test classes (`171.483s`) |
| **Instrumented (Varied Order)** | `Phase4WakeSystemInstrumentedTest -> Phase2ProvidersVoiceInstrumentedTest -> PhaseSSpikeInstrumentedTest` | **PASS** | **19/19 passed** (`140.071s`) — zero cross-test mic/wake leaks |
| **Device Power & Wakelock Audit** | `adb shell dumpsys power` | **PASS** | `0` active `Friday` / `Friday:AtomicWake` wakelocks (`Wake Locks: size=2`, none from Friday) |
| **Device Service Audit** | `adb shell dumpsys activity services com.friday.assistant` | **PASS** | Only system-bound `FridayNotificationListenerService`; `FridayAssistantService` stopped cleanly |
| **Logcat Secret Scan** | `adb logcat -d \| Select-String -Pattern "\bAIza\|\bsk-[A-Za-z0-9]\|\bnvapi-\|\?key=\|Authorization: Bearer"` | **PASS** | `REAL_SECRET_LEAKS=0` |

---

## Phase 1 Verification Highlights
1. **Wake Word (`Atomic` / `Hey Atomic` & `Hey Friday`):**
   - `WakeKeywords.kt` expanded with CMU ARPAbet variants for `"atomic"` / `"hey atomic"` (`AH0/AH1/AE0/AE1/AA0/AY1` onsets, `T/D` stops, `AA1/AO1` stressed, `IH0/AH0` endings, `HH EY1/HH IY1` prefix) + `SherpaWakeWordEngine.evaluatePcm16kHz` 0.25s leading silence priming for Zipformer2 left context.
   - `Friday:AtomicWake` endless `PARTIAL_WAKE_LOCK` + continuous `SpeechRecognizer` standby loop completely removed.
   - `PhaseSSpikeInstrumentedTest#spike4` verified en-IN & en-US TTS (`"Atomic"`, `"Hey Atomic"`, `"Hey Atomic, turn on the flashlight"`) trigger `[Atomic]` and negative phrases (`"Hello world"`, `"Good morning"`, `"Automated testing"`, `"Hey Adam"`) yield `[]`.
2. **Deterministic Mic Ownership (`AudioSessionManager`):**
   - Added monotonic `sessionId`, bounded shutdown (`AudioRecord.stop()` before coroutine join outside mutex), `ERROR_DEAD_OBJECT` recovery, and stale-callback filtering.
   - `Phase4WakeSystemInstrumentedTest#fiftyConsecutiveWakeAndConversationHandoversNeverDeadlockOrLeak` + `Phase4 -> Phase2 -> PhaseS` varied-order run (`19/19`) passed with zero hangs or leaks.
3. **Quiet Speech & Pre-Roll (`SpeechInputGain` & `PcmPreRollRingBuffer`):**
   - Adaptive noise-floor estimator, SNR gating, soft limiter, clipping detection, route-aware gain calibration, `PcmPreRollRingBuffer`, and `isClientSilenced` diagnostics surfaced to controller/UI.
4. **Gemini Function-Call Metadata:**
   - `OpenAiCompatibleTextProvider` verified for `thought_signature` / `extra_content` preservation across streaming SSE deltas and non-streaming turns (`OpenAiCompatibleTextProviderTest`, 3 tests).
5. **Lint Cleanliness (0 errors):**
   - Fixed `[MissingPermission]` in `CallContactTool.kt` / `tools/AndroidManifest.xml` & `plugins/AndroidManifest.xml`, and `[NonObservableLocale]` in `HistoryScreen.kt` & `MemoryScreen.kt`.

---

## Performance Measurements (Phase 1 Verified on OnePlus 12)
- `PhaseSSpike#spike2`: `en-IN` handover **5/5** (`p50=353ms`, `p95=503ms`)
- `PhaseSSpike#spike3`: `mode 0->3->0`, `speaker=true`, `AEC=true`, `stopMs=7`
- `Phase8Perf` (during full 31/31 combined run):
  - `LOCAL_FAST_PATH`: `p50=7ms`, `p95=14ms`
  - `CLOUD_FIRST_AUDIO_LOOPBACK`: `p50=18ms`, `p95=158ms`
  - `MEMORY`: `totalPss=209.8MB`

---

## Historical Baseline (Phase 0 — 2026-12-18)
- Unit tests: 29 suites, 79 passed; Lint: 6 errors; Combined instrumented: 23/26 passed (3 failures: `diagnoseLiveMicAndSpeechRecognizerOnDevice`, `wakeCaptureContinuesWhenActivityIsBackgrounded`, `wakeFgsStartsCapturesBenchmarkHandoverAndRespectsBatteryModesAndStop`). All 3 combined failures and all 6 lint errors are now **resolved and passing**.
