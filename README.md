# Friday Assistant (`com.friday.assistant`)

A privacy-first, low-latency personal voice assistant for Android 15–17 (`minSdk = 35`, `compileSdk = 37`, `targetSdk = 37`, `arm64-v8a`), built and verified on a **OnePlus 12 (`CPH2573`, Android 17 / OxygenOS, 12 GB RAM)**.

---

## Architecture & Modules

Friday is organized into **10 Gradle modules**:

| Module | Responsibility |
| :--- | :--- |
| `:app` | Jetpack Compose Material 3 UI (`Home`, `Memory`, `Plugins`, `History`, `Settings`, `Permissions`), Hilt wiring, `FridayApplication` crash handler, `microphone` FGS, QS Tile, AppWidget, `VoiceInteractionService`, `RecognitionService`, `NotificationListenerService`, `AccessibilityService`, floating Stop overlay |
| `:core` | Security & safety policies (`ConfirmationPolicy`, `ScreenControlPolicy`, `UntrustedData`), `KeystoreCryptoManager` (AES-256-GCM), `SecretRedactor` & `SafeLog`, `MemorySanitizer`, `LatencyTracker`, `CrashReportStore` & `FridayCrashHandler` |
| `:settings` | DataStore preferences, `EncryptedKeyVault` (Keystore-backed provider & MCP secrets), `BackupExporter` (keys excluded) |
| `:memory` | Encrypted SQLCipher Room database (`audit_logs`, `memory_items`, `conversation_history`, schema v1→v2 migration), `MemoryRepository`, Private Mode isolation |
| `:wake` | On-device `sherpa-onnx` `"Hey Friday"` keyword spotter (`kws-zipformer-zh-en-3M`), Silero VAD (`silero_vad.onnx`), adaptive `BatteryMode` thread/screen-off policy |
| `:voice` | `VoiceConversationController`, `OnDeviceAsrProbe` (`en-IN` / `hi-IN` / `gu-IN` routing), `LiveAsrSession`, `TtsSpeechEngine`, `AudioTrack` playback with hardware AEC + barge-in |
| `:providers` | Multi-provider clients (`GeminiLiveClient`, `OpenAiRealtimeClient`, `OpenAiCompatibleTextClient`), `PcmResampler` (16 kHz / 24 kHz), `SessionResumptionStore`, `FailoverProviderCoordinator`, `ProviderConnectionTester` |
| `:tools` | `ToolRegistry`, zero-cloud `FastPathRouter`, core device tools (flash, volume, media, alarms/timers, reminders, calendar, phone calls, SMS, navigation, app launch, memory CRUD, notification read/reply, screen control, social drafts) |
| `:automation` | `NotificationStore` + `NotificationExtractor` (`RemoteInput` Direct Reply), `ScreenAutomationEngine` (`AutomationLimits(maxSteps = 15, maxFailures = 2)`) |
| `:plugins` | `FridayPlugin` contract, built-in plugins (`CalculatorPlugin`, `DeviceDiagnosticsPlugin`, `ClipboardPlugin`), `McpClient` (Streamable HTTP `2026-07-28` + automatic Legacy HTTP+SSE fallback), `McpRemoteToolAdapter`, `PluginHostManager` |

---

## Security & Privacy Model

- **Hardware-Backed Secret Vaults:** Provider API keys (`provider_keys.enc`) and Remote MCP bearer tokens (`mcp_keys.enc`) are encrypted with **Android Keystore AES-256-GCM** (`noBackupFilesDir/friday_vault/`). `android:allowBackup="false"` is enforced in `AndroidManifest.xml`.
- **SQLCipher Encrypted Storage:** Long-term memories, conversation transcripts, and security audit logs are stored in an encrypted SQLCipher database (`friday_memory.db`) using a Keystore-wrapped 256-bit passphrase.
- **No Secret Leakage:** `SecretRedactor` and `SafeLog` strip API keys (`AIza...`, `sk-...`), `Authorization: Bearer` headers, `?key=` / `?access_token=` query parameters, and full WebSocket URLs before any logcat output, audit entry, backup export, or persisted `last_crash.json` report.
- **Prompt-Injection Defense:** External content across all 5 `UntrustedSource` channels (`NOTIFICATION`, `SCREEN_UI_TREE`, `PLUGIN_OUTPUT`, `INCOMING_MESSAGE`, `WEB_PAGE`) is wrapped in `[UNTRUSTED_DATA source=... instruction_execution=DISABLED] ... [/UNTRUSTED_DATA]`.
- **Code-Enforced Confirmation Gate:** `ConfirmationPolicy` rejects confirmations originating from `NOTIFICATION_TEXT`, `SCREEN_TEXT`, or `ASSISTANT_TTS_AUDIO`, rejects voice confirmation before read-back completes or while Friday is speaking, and always gates `HIGH`-risk actions (`CALL`, `SEND_MESSAGE`, `POST_SOCIAL`, `DELETE`, `INSTALL`, `CHANGE_ACCOUNT`, non-readonly MCP tools, sensitive UI buttons).
- **Screen Control Hard-Blocks:** `ScreenControlPolicy` restricts Accessibility automation to a user-editable allowlist and permanently blocks banking, UPI (`GPay`, `PhonePe`, `Paytm`, `BHIM`), payment wallets, 2FA authenticators, password managers, `com.android.settings`, and `com.oplus.safecenter` / `com.coloros.safecenter`.
- **Private Mode & PII Sanitizer:** `MemorySanitizer` scrubs or blocks credential-only inputs (API keys, OTPs, PINs, passwords, Luhn card numbers, Aadhaar/PAN). **Private Mode** halts all writes to memory, conversation history, and recall context.

---

## Build, Test & Release Signing

### Prerequisites
- Android Studio / JDK 17+ (project tested with Android Studio JBR at `C:\Program Files\Android\Android Studio\jbr`)
- Android SDK Platform 37 (`compileSdk = 37`, `minSdk = 35`)

### Run Unit Tests
```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
.\gradlew.bat testDebugUnitTest --no-configuration-cache
```

### Run Instrumented Tests on Device (Preserving Permissions)
```powershell
.\gradlew.bat :app:installDebug :app:installDebugAndroidTest --no-configuration-cache
adb shell input keyevent KEYCODE_WAKEUP
adb shell am instrument -w -e class "com.friday.assistant.FridayPersistenceInstrumentedTest,com.friday.assistant.Phase2ProvidersVoiceInstrumentedTest,com.friday.assistant.Phase3ToolsAndConfirmationInstrumentedTest,com.friday.assistant.Phase4WakeSystemInstrumentedTest,com.friday.assistant.Phase5MemoryPrivateModeInstrumentedTest,com.friday.assistant.Phase6AutomationAndSocialInstrumentedTest,com.friday.assistant.Phase7PluginsMcpInstrumentedTest,com.friday.assistant.Phase8SecurityAndPerfInstrumentedTest" com.friday.assistant.test/androidx.test.runner.AndroidJUnitRunner
```

### Build & Verify Signed Release APK
`app/build.gradle.kts` reads signing credentials from a gitignored `keystore.properties` file at the project root:
```properties
storeFile=friday-release.jks
storePassword=<keystore-password>
keyAlias=friday-release
keyPassword=<key-password>
```
Build with R8 (`optimization.enable = true`) and verify APK Signature Scheme v2:
```powershell
.\gradlew.bat :app:assembleRelease --no-configuration-cache
apksigner verify --verbose --print-certs app\build\outputs\apk\release\app-release.apk
```
To sideload onto a device that previously had the debug build installed, uninstall the debug package first (signatures differ):
```powershell
adb uninstall com.friday.assistant
adb install app\build\outputs\apk\release\app-release.apk
```

---

## Observed OnePlus 12 (`CPH2573`) Performance & Battery Profile

- **Unit Tests:** `66 passed, 0 failed, 0 skipped` across 26 test files.
- **Instrumented Suite (Phases 1–8 non-spike):** `18 passed, 0 failed, 0 skipped` in `54.217 s` (`0` real secret leaks in `logcat`), plus `3/3` Phase S hardware spike tests.
- **Latency Benchmarks (measured on OnePlus 12):**
  - `END_OF_SPEECH_TO_LOCAL_ACTION` (`n = 10` offline Fast Path): **`p50 = 8 ms`**, **`p95 = 10 ms`**
  - `END_OF_SPEECH_TO_FIRST_CLOUD_AUDIO` (`n = 5` Gemini Live loopback WS + 24→16 kHz resampler + `AudioTrack`): **`p50 = 15 ms`**, **`p95 = 232 ms`** (live Gemini `gemini-4-live` text turn observed at `509 ms`)
  - `WAKE_TO_LISTENING` (`n = 3` live `sherpa-onnx` wake FGS → `OnDevice` ASR handover): **`p50 = 350 ms`**, **`p95 = 350 ms`** (Phase S spike runs measured `367–685 ms` p50, `420–856 ms` p95)
  - Barge-in `AudioTrack.pause() + flush()`: **`3 ms`**
- **Memory Footprint (measured via `Debug.MemoryInfo` after benchmark suite):**
  - `totalPss = 142.1 MB` (`nativePss = 22.0 MB`, `dalvikPss = 3.7 MB`, `javaHeapUsed = 6.5 MB`)
- **8-Hour Screen-Off Wake Battery Estimate (OnePlus 12 `5,400 mAh`):**
  - Phase S `dumpsys batterystats` measured screen-off `Dozing` `microphone` FGS (`numThreads = 2`) at **`~83.7 mAh/hr`** (`cpu:fgs = 24.3 mAh/hr`, `audio:fgs = 54.1 mAh/hr`, `wakelock:fgs = 5.3 mAh/hr`) → `~670 mAh` over 8 hours (**`~12.4%`** of `5,400 mAh`).
  - Production `WakeBatteryPolicy` uses `numThreads = 1` (`Phase 4`) and provides `SCREEN_OFF_ONLY` and `BATTERY_SAVER` (`0 mAh/hr` wake overhead) modes.
- **Release APK:** `app-release.apk` = `50,640,851` bytes (~48.3 MB, `arm64-v8a` native libs + bundled ONNX wake/VAD models, R8 enabled, APK Signature Scheme v2 verified).

---

## Known Limitations & Manual Checks
- `gu-IN` on-device `AiAiSpeechRecognitionService` offline pack is reported `UNSUPPORTED` on OnePlus 12 OxygenOS 17 and therefore routes to the configured cloud provider.
- OxygenOS `OplusHansManager` aggressively freezes background non-FGS processes when the screen locks unless **Unrestricted** battery + Auto-launch are enabled (guided in **Settings → System Integration & OxygenOS 17 Battery Guide**).
- Physical voice/UI interactions (live room wake word, speaker barge-in after `16_000 Hz` AEC alignment, real incoming phone call preemption, live WhatsApp/IG/FB composers, real remote MCP server, and full 8h overnight battery drain) remain tracked for human sign-off in [MANUAL_TESTS.md](file:///C:/Users/dobar_zdc9vhh/AndroidStudioProjects/Atom/MANUAL_TESTS.md).
