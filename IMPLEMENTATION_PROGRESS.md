# Friday / Atomic — Implementation Progress

**Branch:** `impl/master-transformation` (HEAD `829c08d` + preserved uncommitted work + D-01..D-21 engineering fixes)  
**Target Device:** OnePlus 12 (`CPH2573`, SM8650, Android 17 / SDK 37, `CPH2573_17.0.0.100(EX01)`, 11.48 GB RAM)  
**Last Verified:** 2026-12-21

---

## P0 Wake-Word Lifecycle Resolution (2026-12-22)

- **Status:** `DEVICE_VERIFIED` (automated 50-cycle real-hardware test + live service recovery; physical spoken voice test pending user speech)
- **Root Causes Found:**
  1. `VoiceConversationController.interrupt()` (called by Home Stop button, `FloatingStopOverlayManager`, and `ACTION_STOP_TASK`) left live mic-holding sessions open (`isSessionActive=true`, `activeProviderType != REST`), keeping `holdsSessionMic=true` and blocking wake standby for up to 90s.
  2. `FridayAssistantService` watchdog had a deadlock guard (`if (!shouldCapture || !wakeRuntimeRegistry.state.value.isWakeListening) return@withLock true`) combined with `distinctUntilChanged()` on `PolicySample`: once wake handover set `isWakeListening=false`, the recovery loop never restarted `SherpaWakeWordEngine` if `PolicySample` didn't re-emit a distinct value.
  3. `wakeWordEngine.detections.collect` reset `wakeHandoverInProgress = false` in `finally` without triggering policy reconciliation.
  4. `ensureActiveSessionConnected()` called `wakeCoordinator.stopSilently()`, desynchronizing `wakeRuntimeRegistry` from actual capture state.
  5. `FridayAssistantService.ensureForegroundNotification()` did not guard against `ForegroundServiceStartNotAllowedException` / `SecurityException` on Android 14–17 background restarts.
- **Architectural Fix:**
  - Added `wakeReconcileEvents: SharedFlow<String>` + `isWakeStandbyReady()` to `VoiceConversationController.kt`; `interrupt()` / `endSession()` now immediately release live mic-holding sessions and emit `MANUAL_STOP` / `SESSION_ENDED` (plus `CONVERSATION_TIMEOUT`, `ASR_ERROR`, `TTS_COMPLETED`, `TELEPHONY_ENDED`, `HEADSET_CHANGED`, `PCM_DRAINED`, `SESSION_CLOSED`).
  - Added centralized `reconcileWakePolicy(reason)` + `reconcileRequests` in `FridayAssistantService.kt` triggered by `wakeReconcileEvents`, `CAPTURE_EXITED`, `WAKE_HANDOVER_FINISHED`, `ACTION_STOP_TASK`, `POLICY_STATE_CHANGE`, and the watchdog. Removed the stale `!isWakeListening` deadlock guard; ground truth is `shouldCaptureWakeNow && !isCapturing`.
  - Clearly differentiated stopping the current conversation (`interrupt()` / `ACTION_STOP_TASK` -> returns to `WAKE_STANDBY`, keeps service alive and `wakeWordEnabled=true`) vs explicitly disabling the assistant (`ACTION_STOP_WAKE` -> sets `wakeWordEnabled=false` and stops service).
  - Hardened `SherpaWakeWordEngine.startIfPermitted()` to verify live `audioSessionManager` lease before early return, and added `[LIFECYCLE]` logging across `SherpaWakeWordEngine`, `VoiceConversationController`, and `FridayAssistantService`.
- **Verification Evidence:**
  - `:core:testDebugUnitTest`: **82 passed, 0 failed** (includes new `AudioSessionWakeStandbyCycleTest`: 60 consecutive wake→ASR→conv→stop→wake cycles + 20 concurrent stop/re-acquire cycles, 0 timeouts, 0 leaked leases).
  - `:voice:testDebugUnitTest`: **23 passed, 0 failed**.
  - `:wake:testDebugUnitTest`: **12 passed, 0 failed**.
  - `:app:assembleDebug` & `:app:assembleDebugAndroidTest`: **BUILD SUCCESSFUL**.
  - OnePlus 12 (`CPH2573`, Android 17 / SDK 37) `WakeLifecycleRecoveryInstrumentedTest`: **OK (1 test) in 11.126s** — **50/50** consecutive real hardware `AudioRecord` + `SherpaWakeWordEngine` + `interrupt()` cycles passed, 0 shutdown timeouts, 0 leaked leases, 1 warm model load, `ACTION_STOP_TASK` kept service running & `wakeWordEnabled=true` & `MODE_NORMAL`, screen-off policy matrix verified (`LOW_LATENCY` active, `BALANCED` pauses unplugged & resumes screen-on).
  - Live logcat verified: `[LIFECYCLE] reconcile(CAPTURE_EXITED): starting wake capture (phrase='Atomic', threads=1, screenOn=true)`.
- **Not Verified Without Human Speech / Manual Action:**
  - Physical spoken 50-cycle wake→talk→stop→wake acoustic test and Bluetooth earbud connect/disconnect during active spoken conversation.

---

## Verification Summary (2026-12-21)

- **Gradle Build (`:app:assembleDebug :app:assembleDebugAndroidTest`):** **PASS** (1m 09s)
- **Unit Tests (all 10 modules `testDebugUnitTest`):** **PASS** — `61 suites, 195 tests, 0 failures, 0 errors, 0 skipped`
- **Lint (`:tools:lintDebug :voice:lintDebug :app:lintDebug`):** **PASS** (0 errors)
- **OnePlus 12 Install (`adb install -r -t`):** **PASS** — `com.friday.assistant` v1.0.0 (`minSdk=35 targetSdk=37`), launched cleanly (`pid=5305`)
- **OnePlus 12 Direct Instrumentation (non-mic suites):**
  - `Phase3ToolsAndConfirmationInstrumentedTest` + `Phase3OrchestratorInstrumentedTest`: **3/3 PASS (6.188s)**
  - `Phase5MemoryPrivateModeInstrumentedTest` + `Phase8SecurityAndPerfInstrumentedTest`: **3/3 PASS (15.925s)**
- **Fresh Perf:** `LOCAL_FAST_PATH` `p50=16ms`/`p95=24ms`, `CLOUD_FIRST_AUDIO_LOOPBACK` `p50=63ms`/`p95=235ms`, `totalPss=133.3MB`

---

## Root-Cause Resolution Tracker (D-01 through D-21)

| ID | Issue | Status | Changed Files / Evidence | Remaining Work / Limitations |
|---|---|---|---|---|
| **D-01** | App missing & services unbound on OnePlus 12 | `PARTIALLY_VERIFIED` | Installed `com.friday.assistant` v1.0.0 in-place; launched `MainActivity` cleanly (`pid=5305`) | User must grant runtime permissions (`RECORD_AUDIO`, `POST_NOTIFICATIONS`, `BLUETOOTH_CONNECT`, `SYSTEM_ALERT_WINDOW`, etc.), Unrestricted Battery, and optional Default Assistant / Accessibility / Notification Listener roles |
| **D-02** | Silent BAL failure on background `startActivity()` | `AUTOMATED_TEST_VERIFIED` | Added `ActivityLaunchHelper.kt` (`DISPATCHED`/`BLOCKED_BY_OS`/`MISSING_APP`/`UNSUPPORTED`/`FAILED` + tap-to-open notification fallback); migrated **all 14/14** activity-launching tools (`OpenAppTool`, `OpenWhatsAppChatTool`, `NavigationTool`, `SocialMessageTool`, `EmailTool`, `CallContactTool`, `SendSmsTool`, `AlarmTimerTool`, `CalendarTool`, `ConnectivityTool`, `ContactsTool`, `DisplayControlTool`, `FileManagerTool`, `ShareContentTool`); verified only `ActivityLaunchHelper.kt:137` calls `context.startActivity()`; added `ActivityLaunchHelperTest` (3 tests) | Verify live background Chrome launch on OnePlus 12 once permissions granted |
| **D-03** | Missing Chrome & HTTPS `<queries>` | `AUTOMATED_TEST_VERIFIED` | `app/src/main/AndroidManifest.xml` (`com.android.chrome`, `ACTION_VIEW` `http`/`https`) | None for manifest; verify resolution on device with Chrome |
| **D-04** | Rigid Chrome search regex | `AUTOMATED_TEST_VERIFIED` | `FastPathRouter.kt` (`matchBrowserSearch` covering English, comma-separated, `"google ..."`, `"search for ..."`, Hinglish, plus `"<app> kholo"`); `FastPathRouterTest` expanded | Add spoken device eval across 30 browser search variations |
| **D-05** | `OpenAppTool` strict `package_name`, no fallback, blind verify | `AUTOMATED_TEST_VERIFIED` | `OpenAppTool.kt` (`app_name="Chrome"` / `"browser"` / `"google"` accepted, `url` support, default browser fallback, honest `verify()`) | Add Accessibility foreground transition check when enabled |
| **D-06** | Wake OFF by default & `Balanced` pauses screen-off | `IMPLEMENTED` | Existing `BatteryMode.LOW_LATENCY` / `BALANCED` / `BATTERY_SAVER` preserved | Add explicit user-facing Always Ready consent/copy polish and verify screen-off wake on OnePlus 12 |
| **D-07** | BT `MODE_IN_COMMUNICATION` locked in idle wake standby | `IMPLEMENTED` | Removed unconditional `selectHeadsetInput()` calls from `FridayAssistantService.kt` | Verify with OnePlus Nord Buds 3 Pro connected during standby, wake, ASR, and disconnect |
| **D-08** | Pre-roll PCM silently dropped on ASR fallback | `AUTOMATED_TEST_VERIFIED` | `LiveAsrSession.kt` adds `preRollDroppedOnFallback` + `errorCode` + explicit warning log | Evaluate wiring `SherpaStreamingAsrEngine` directly to consume pre-roll seamlessly on fallback |
| **D-09** | Silent ASR error swallowing & 200ms polling | `AUTOMATED_TEST_VERIFIED` | `VoiceConversationController.kt` (`isSilenceOnlyAsrOutcome`, real errors stop retry loop and surface `errorBanner`, poll `200ms -> 350ms`); tests in `VoiceStopPhraseTest` | Run live device multi-turn error/silence verification |
| **D-10** | No barge-in on local commands / REST TTS | `IMPLEMENTED` | Added `SpeechInputEngine.monitorLocalTtsBargeIn()` with `AudioSessionManager` + AEC + Silero VAD + `BargeInDetector`; wired into `VoiceConversationController.executeLocalPlanViaOrchestrator` | Physical spoken barge-in verification on OnePlus 12 speaker & BT earbuds |
| **D-11** | `SpeechRecognizer` cold churn & `finishListening()` delays | `IMPLEMENTED` | Cut `finishListening()` timeouts (`1800ms -> 1200ms`, `minActiveMs 400 -> 200`, `tailWaitMs 250 -> 120`) | Wire `SherpaStreamingAsrEngine` as local streaming ASR once a model pack is installed |
| **D-12** | Wake-to-ASR handover race & blocking audit log | `IMPLEMENTED` | Added `wakeHandoverInProgress` guard in `FridayAssistantService.kt`, made `auditLogger.log()` async, avoided double-`stop()` before pre-roll drain | Verify 50 consecutive handovers on OnePlus 12 with `RECORD_AUDIO` granted |
| **D-13** | 1s infinite wake recovery loop | `IMPLEMENTED` | Replaced fixed `1_000ms` retry with exponential backoff (`1s -> 2s -> 4s -> 8s -> 16s -> 30s`) in `FridayAssistantService.kt` | Verify standby battery drain in 8h soak |
| **D-14** | Missing `"Atomic"` / `"Hey Atomic"` prefix stripping | `AUTOMATED_TEST_VERIFIED` | Shared `FastPathRouter.stripLeadingWakePrefix()` reused by `IntentRouter.cleanUtterance()`; added Atomic stop phrases (`"atomic stop"`, `"hey atomic stop"`, `"cancel atomic"`); tested in `FastPathRouterTest` & `VoiceStopPhraseTest` | None |
| **D-15** | Wake phoneme count & `numThreads=1` | `UNVERIFIED` | Preserved `WakeKeywordsTest`-verified ARPAbet variants (`48x2`) so `spike4` stays 5/5 TP / 0/4 FP | Re-benchmark `decodeP95Us` on OnePlus 12 with `RECORD_AUDIO` granted |
| **D-16** | Onboarding never auto-launches | `BLOCKED` | Checked `androidTest` (no UI test dependency found) | Implement non-disruptive onboarding prompt / first-launch flow + runtime permission CTA on Home |
| **D-17** | Cold-start `privateMode` wipe | `IMPLEMENTED` | `VoiceConversationController.kt` now wipes active session/transcript only on `false -> true` transition, not cold idle startup | Verify `gu-IN`/`hi-IN` offline model message clearly when Private Mode is ON |
| **D-18** | Android 15–17 boot FGS restrictions | `IMPLEMENTED` | Existing `FridayBootAndPackageReceiver` + `WakeRecoveryNotifier` compliant | Verify reboot recovery notification after granting `POST_NOTIFICATIONS` |
| **D-19** | High-frequency RMS spamming `ConversationUiState` | `IMPLEMENTED` | Added decoupled `AudioTelemetryUi` + `audioTelemetry: StateFlow` in `VoiceConversationController` & `HomeViewModel`; throttled `ConversationUiState` RMS updates to `>= 250ms` | Consume `audioTelemetry` directly in `HomeScreen` meter composable |
| **D-20** | `KT-73255` compiler warnings | `PARTIALLY_VERIFIED` | Fixed `@ApplicationContext` -> `@param:ApplicationContext` in `OpenAppTool.kt` and `OpenWhatsAppChatTool.kt` | 5 remaining `KT-73255` warnings in `AlarmTimerTool`, `CalendarTool`, `CallContactTool`, `SendSmsTool`, `SocialMessageTool` (plus deprecated `resume` warnings in `Phase2ProvidersVoiceInstrumentedTest`) |
| **D-21** | Dirty working tree & stale APKs | `PARTIALLY_VERIFIED` | Preserved all user edits; rebuilt fresh `app-debug.apk` & `app-debug-androidTest.apk` | Create clean local Git checkpoint commit once user approves staging; refresh release APK after remaining BAL migrations |
