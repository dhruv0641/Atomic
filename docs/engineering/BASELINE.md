# Engineering Baseline (Phase 0 Audit — 2026-12-18)

## 1. Repository & Version Control State
- **Project:** Atom (`Friday Assistant`, `com.friday.assistant`)
- **Workspace:** `C:\Users\dobar_zdc9vhh\AndroidStudioProjects\Atom`
- **Git `master`:** Preserved untouched at `4aa04f4`
- **Implementation branch:** `impl/master-transformation` (baseline checkpoint `75c4dde` preserving 21 pre-existing modified/untracked files + `MASTER_IMPLEMENTATION.md`)
- **SDK Configuration:** `minSdk = 35`, `compileSdk = 37`, `targetSdk = 37`, ABI `arm64-v8a`
- **Gradle Modules (10):** `:app`, `:core`, `:settings`, `:memory`, `:wake`, `:voice`, `:providers`, `:tools`, `:automation`, `:plugins`

## 2. Connected Device Runtime State (OnePlus 12)
- **Model / Board:** `CPH2573` (`OP595DL1`), SoC `SM8650` (Snapdragon 8 Gen 3)
- **OS:** Android `17` (SDK `37`), OxygenOS `CPH2573_17.0.0.100(EX01)`, Security Patch `2026-11-01`
- **Memory:** `MemTotal` `11.48 GB`, `MemAvailable` ~`2.94 GB` at baseline
- **Installed App:** `com.friday.assistant` (`versionCode=1`, `versionName=1.0.0`), debug signing SHA-256 `365df7b8e0ca9f7cc744990e6db41c7aa3f2a374fadcff4260dd0e192889f678`
- **Granted Permissions:** `RECORD_AUDIO=true` (denied: `READ_CONTACTS`, `CALL_PHONE`, `SEND_SMS`, `READ_CALENDAR`, `WRITE_CALENDAR`, `POST_NOTIFICATIONS`)
- **System Bindings:** `FridayAccessibilityService` bound, `deviceidle` whitelisted, Default Assistant = `com.google.android.googlequicksearchbox`
- **Speech Engines:** `AiAiSpeechRecognitionService` (`com.google.android.as`), `GoogleTTSRecognitionService` & `GoogleTtsService` (`com.google.android.tts`), `FridayRecognitionService`, `ClaudeRecognitionService`
- **Active Anomaly Observed Pre-Upgrade:** `PARTIAL_WAKE_LOCK 'Friday:AtomicWake' ACQ=-1h11m8s203ms LONG` held continuously alongside cycling `AudioIn` while `wakePhrase = "Atomic"`.

## 3. Baseline Build, Lint & Test Verification
- `.\gradlew.bat testDebugUnitTest --no-configuration-cache` → **PASS** (29 suites, 79 tests, 0 failed, 0 skipped)
- `.\gradlew.bat :app:assembleDebug --no-configuration-cache` → **PASS**
- `.\gradlew.bat lintDebug --continue --no-configuration-cache` → **FAIL** (6 errors: `:tools` 1 `MissingPermission`, `:plugins` 2 `MissingPermission`, `:app` 3 `NonObservableLocale`)
- `PhaseSSpikeInstrumentedTest` → **PASS** (3/3 in 9s)
- Combined non-spike instrumented run (8 classes, 26 tests) → **FAIL** (23/26 passed, **3 failed** in 173.3s):
  - `Phase2ProvidersVoiceInstrumentedTest#diagnoseLiveMicAndSpeechRecognizerOnDevice` (timed out in combined run; **PASS** `1/1` in 14.5s when run isolated)
  - `Phase4WakeSystemInstrumentedTest#wakeCaptureContinuesWhenActivityIsBackgrounded` (timed out waiting for `SherpaWakeWordEngine` frames because device persisted `wakePhrase = "Atomic"`)
  - `Phase4WakeSystemInstrumentedTest#wakeFgsStartsCapturesBenchmarkHandoverAndRespectsBatteryModesAndStop` (same persisted `"Atomic"` wakePhrase cause)
- **Logcat Secret Scan:** `0` unredacted `AIza` / `sk-` / `nvapi-` / `?key=` leaks.
