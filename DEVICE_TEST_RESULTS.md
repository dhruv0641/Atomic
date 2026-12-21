# OnePlus 12 Real-Device Test Results

**Date:** 2026-12-21  
**Device:** OnePlus 12 (`CPH2573`, Snapdragon 8 Gen 3 / `SM8650`, Android 17 / SDK 37, `CPH2573_17.0.0.100(EX01)`)  
**RAM:** `MemTotal: 11,482,916 kB`, `MemAvailable: 3,507,440 kB`  
**Installed Package:** `com.friday.assistant` v1.0.0 (`versionCode=1`, `minSdk=35`, `targetSdk=37`)

---

## Live Permission & Binding State (Verified 2026-12-21)

| Item | State |
|---|---|
| `RECORD_AUDIO` | **`granted=true`** |
| `POST_NOTIFICATIONS` | **`granted=true`** |
| `BLUETOOTH_CONNECT` | **`granted=true`** |
| `CAMERA` | **`granted=true`** |
| `READ_CONTACTS` / `CALL_PHONE` / `SEND_SMS` / `READ_CALENDAR` | **`granted=true`** |
| `ACCESS_LOCAL_NETWORK` | **`granted=true`** |
| `SYSTEM_ALERT_WINDOW` | **`allow`** |
| Doze whitelist (`deviceidle`) | **`user,com.friday.assistant,10473`** |
| Accessibility | **`FridayAccessibilityService` bound & active** |
| Notification Listener | **`FridayNotificationListenerService` bound & active** |
| `voice_interaction_service` | Google (`GsaVoiceInteractionService`) — optional to switch |
| `com.android.chrome` | Installed |

---

## Fresh Direct Instrumentation Results (`am instrument -w -r`)

| Suite / Tests | Result | Duration | Notes |
|---|---|---:|---|
| `Phase3ToolsAndConfirmationInstrumentedTest` + `Phase3OrchestratorInstrumentedTest` | **3/3 PASS** | `6.019s` | All 14 tools migrated to `ActivityLaunchHelper` |
| `Phase5MemoryPrivateModeInstrumentedTest` + `Phase8SecurityAndPerfInstrumentedTest` | **3/3 PASS** | `15.925s` | SQLCipher v1→v4, prompt injection, redaction, perf |
| `Phase4WakeSystemInstrumentedTest` (7 tests) | **7/7 PASS** | included below | Incl. `fiftyConsecutiveWakeAndConversationHandoversNeverDeadlockOrLeak`, `atomicStandbyYieldsMicrophoneToConversationAndRestartsAfterEnd`, `wakeCaptureContinuesWhenActivityIsBackgrounded`, `conversationKeepsListeningAcrossSilentTurnsUntilExplicitEnd` |
| `Phase2VoiceEngineInstrumentedTest` (4 tests) | **4/4 PASS** | included below | Incl. `wakePreRollContinuityAndPrefixStrippingOnDevice` |
| `PhaseSSpikeInstrumentedTest` (4 tests run, 1 opt-in skipped) | **4/4 PASS (1 skipped)** | `93.708s` total | `liveSpeakerToMicrophoneTriggersWake` skipped (`-e acousticWake true` required) |
| `Phase2ProvidersVoiceInstrumentedTest` (audio-mode pair) | **2/2 PASS** | `7.264s` | `voiceControllerPlaysResampledAudioAndRestoresAudioMode` & `voiceControllerQuickTapPromotesPttAndSuspendsCommunicationModeDuringAsr` |

**Post-Test Health Check:** `mAudioModeOwner: mMode=0` (`MODE_NORMAL`), `Bluetooth SCO on: requested=false, applied=false`, zero held `Friday:WakeCapture` wakelocks.

---

## Performance Snapshot (OnePlus 12)

- `LOCAL_FAST_PATH (n=10)`: `p50=16ms`, `p95=24ms` (target: `p95 ≤ 100–150ms`)
- `CLOUD_FIRST_AUDIO_LOOPBACK (n=5)`: `p50=63ms`, `p95=235ms`
- `MEMORY`: `totalPss=133.3MB`, `nativePss=16.2MB`, `dalvikPss=7.5MB`, `javaHeapUsed=10.7MB`
- **Crashes / FATAL exceptions:** `0`
