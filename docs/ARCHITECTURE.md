# Friday / Atom — Architecture Discovery (Phase 0)

**Generated:** 2026-12-22  
**Branch / Commit:** `impl/master-transformation` @ `829c08d` (168 uncommitted entries preserved)  
**Package:** `com.friday.assistant` (`rootProject.name = "Friday"`, folder `Atom`)  
**Scope:** Read-only code discovery + baseline build and unit test run. No production code modified.  
**Note:** An earlier, shorter baseline summary also exists at [docs/engineering/ARCHITECTURE.md](engineering/ARCHITECTURE.md). This document is the complete Phase 0 verified reference.

---

## 1. `[VERIFY]` Checklist Results

| Section | Prompt Claim to Verify | Verified Reality in Code |
|---|---|---|
| **3.1 Wake word** | "it appears to use about 96 dynamically generated ARPAbet pronunciation variants" | **Confirmed & nuanced.** [WakeKeywords.kt](../wake/src/main/java/com/friday/assistant/wake/WakeKeywords.kt) computes `6 onsets × 2 stops × 2 stressed × 2 endings = 48` stems (`AH0/AH1/AE0/AE1/AA0/AY1`, `T/D`, `AA1/AO1`, `IH0/AH0`). For **`"hey atomic"`** it emits **96 variants** (`48 × 2` prefixes: `HH EY1`, `HH IY1`). For **`"atomic"`** it emits **144 variants** (`48` bare + `96` hey-prefixed). For **`"hey friday"`** it emits **4 variants**; for **`"friday"`** it emits **8 variants**. Note: [tools/eval_wake.py](../tools/eval_wake.py) only uses 6 hardcoded atomic variants and `keywords_score=1.5` (mismatch vs live `LIVE_KEYWORDS_SCORE = 2.2f` in [SherpaWakeWordEngine.kt](../wake/src/main/java/com/friday/assistant/wake/SherpaWakeWordEngine.kt)). |
| **3.3 Speech recognition** | "Android SpeechRecognizer (on-device where available), Sherpa-ONNX packs, Whisper. [VERIFY] which are integrated." | **Android `SpeechRecognizer` (on-device `AiAi` + system fallback)** is integrated and active in [LiveAsrSession.kt](../voice/src/main/java/com/friday/assistant/voice/LiveAsrSession.kt) & [OnDeviceAsrProbe.kt](../voice/src/main/java/com/friday/assistant/voice/OnDeviceAsrProbe.kt). **Sherpa-ONNX streaming/offline packs (incl. Whisper)** are implemented in [SherpaStreamingAsrEngine.kt](../voice/src/main/java/com/friday/assistant/voice/SherpaStreamingAsrEngine.kt) supporting `ONLINE_ZIPFORMER_TRANSDUCER`, `OFFLINE_WHISPER`, and `OFFLINE_TRANSDUCER` under `filesDir/models/asr/<packId>/`, **but `SherpaStreamingAsrEngine` is NOT yet wired into `LiveAsrSession` live turns.** There is **no standalone `whisper.cpp` dependency** — Whisper runs only via Sherpa-ONNX `OfflineWhisperModelConfig`. **Cloud streaming audio** (`GeminiLiveProvider`, `OpenAiRealtimeProvider`) is integrated for `gu-IN`/code-switching when configured. |
| **3.5 Intents** | Confirm against code: `open_app`, `browser_search`, `call`, `send_sms`, `send_whatsapp`, `set_alarm`, `set_reminder`, `memory_save`, `memory_recall`, `screen_read`, `screen_action`, `weather/info`, `device settings`, `out_of_scope`. | Mapped to tool names in [FastPathRouter.kt](../tools/src/main/java/com/friday/assistant/tools/router/FastPathRouter.kt) and [IntentRouter.kt](../tools/src/main/java/com/friday/assistant/tools/router/IntentRouter.kt): `open_app` (also handles `browser_search` via `search_query` and URLs — there is no separate `browser_search` tool), `place_call`, `send_sms`, `social_message` (`platform=whatsapp|instagram|facebook`) + `open_whatsapp_chat`, `manage_alarm_timer`, `create_reminder`, `remember_fact`, `recall_memory`, `forget_memory`, `screen_control` (`read_screen`, `look_at_screen`, `click_node`, `input_text`, `scroll_forward`, `scroll_backward`, `back`, `home`), `manage_connectivity` / `control_display` / `control_volume` / `set_torch` (device settings/controls). **`weather/info` has NO dedicated local fast-path tool** and falls through to Layer 4 (`ComplexReasoning` / cloud or local LLM). `out_of_scope` maps to `IntentRouteDecision.ComplexReasoning` (labeled `"none"` in `docs/eval/commands_corpus.jsonl`). |

---

## 2. Module Dependency & Package Map

10 Gradle sub-projects (`settings.gradle.kts`):

```text
:app        -> :core, :settings, :memory, :wake, :voice, :providers, :tools, :automation, :plugins
:voice      -> :core, :settings, :wake, :providers, :tools
:plugins    -> :core, :tools, :settings
:tools      -> :core, :settings, :automation
:providers  -> :core, :settings
:memory     -> :core, :settings
:automation -> :core, :settings
:settings   -> :core
:wake       -> :core
:core       -> (AndroidX / Coroutines / Serialization / Hilt)
```

### Section 3 Component-to-File Map

| Section | Component | Module | Key File Paths |
|---|---|---|---|
| **3.1** | Wake word | `:wake`, `:app`, root `tools/` | `wake/src/main/java/com/friday/assistant/wake/WakeWordEngine.kt`, `SherpaWakeWordEngine.kt`, `WakeKeywords.kt`, `WakeBatteryPolicy.kt`, `WakeRuntimeState.kt`, `di/WakeModule.kt`; `wake/src/main/assets/sherpa/kws-zh-en/*` (`encoder/joiner int8.onnx`, `decoder.onnx`, `keywords.txt`, `tokens.txt`); `app/.../system/FridayAssistantService.kt`; `tools/eval_wake.py`, `tools/record_wake.py` |
| **3.2** | Audio capture & VAD | `:core`, `:wake`, `:voice` | `core/.../audio/AudioSessionManager.kt`, `PcmPreRollRingBuffer.kt`, `SpeechInputGain.kt`; `wake/.../SherpaSileroVad.kt`, `wake/src/main/assets/sherpa/silero_vad.onnx`; `voice/.../MicrophonePcmSource.kt`, `SpeechEndpointDetector.kt`, `AudioRoutingMonitor.kt`, `CommunicationAudioProbe.kt`, `SpeechInputEngine.kt` |
| **3.3** | Speech recognition | `:voice` | `voice/.../LiveAsrSession.kt`, `OnDeviceAsrProbe.kt`, `MultilingualAsrRouter.kt`, `SherpaStreamingAsrEngine.kt`, `WakePhrasePrefixStripper.kt` |
| **3.4** | Language handling & normalization | `:core`, `:tools`, `:voice` | `core/.../intelligence/LocalSemanticRouter.kt`; `tools/.../router/FastPathRouter.kt`, `IntentRouter.kt`; `voice/.../TtsSpeechEngine.kt` (`PronunciationNormalizer`). **Gap:** no external data-file ASR-error alias table and no multilingual number/date/time canonicalizer yet (rules live inline in Kotlin). |
| **3.5** | Intent routing & slot extraction | `:tools`, `:core`, `:providers`, `:voice` | `tools/.../router/FastPathRouter.kt` (1,055 lines), `IntentRouter.kt` (438 lines); `core/.../intelligence/LocalSemanticRouter.kt`, `LocalInferenceBackend.kt`, `ResourceGovernor.kt`; `providers/.../LiteRtLmBackend.kt`, `ModelRouter.kt`, `FailoverProviderCoordinator.kt`, `GeminiLiveProvider.kt`, `OpenAiRealtimeProvider.kt`, `OpenAiCompatibleTextProvider.kt`; `voice/.../ConversationOrchestrator.kt`, `TaskPlanner.kt` |
| **3.6** | Tool executor & safety | `:tools`, `:core`, `:plugins`, `:voice` | `tools/.../FridayTool.kt`, `ToolRegistry.kt`, `CapabilityRegistry.kt`, `ObservationVerifier.kt`, `JsonSchemaHelpers.kt`, `di/ToolsModule.kt`, `core/*Tool.kt`, `core/ActivityLaunchHelper.kt`, `core/ContactsLookupHelper.kt`, `documents/*`, `vision/*`; `core/.../safety/ConfirmationPolicy.kt`, `AuthorizationEngine.kt`, `ScreenControlPolicy.kt`, `UntrustedData.kt`, `RiskLevel.kt`, `VisualRedactionPolicy.kt`; `voice/.../TaskExecutor.kt`, `RecoveryCoordinator.kt`; `plugins/.../PluginContracts.kt`, `PluginHostManager.kt`, `BuiltInPlugins.kt`, `McpClient.kt`, `McpRemoteToolAdapter.kt`, `companion/CompanionClient.kt`, `companion/CompanionPlugin.kt` |
| **3.7** | Screen understanding | `:app`, `:automation`, `:tools` | Text path: `app/.../system/FridayAccessibilityService.kt`, `AccessibilityBridgeState.kt`, `app/src/main/res/xml/friday_accessibility_service.xml`, `automation/.../ScreenAutomationEngine.kt`, `AppCompatibilityMatrix.kt`, `AutomationContracts.kt`. Visual path: `app/.../system/VoiceScreenCaptureCoordinator.kt`, `app/.../ui/vision/ScreenCaptureConsentActivity.kt`, `ScreenCaptureRequest.kt`, `ScreenCaptureService.kt`, `RgbaFrameDecoder.kt`, `VisionActivity.kt`, `VisionScreen.kt`, `VisionViewModel.kt`, `VisionModelClient.kt`, `CameraCaptureDialog.kt`, `VisualReviewPanel.kt`; `tools/.../vision/OfflineOcrEngine.kt`, `OfflineBarcodeDecoder.kt`, `LocalImageInput.kt`, `VisualRedactor.kt` |
| **3.8** | Memory & context | `:core`, `:memory`, `:voice` | Short-term: `voice/.../ConversationContextTracker.kt`, `VoiceConversationController.kt`, `VoiceStateMachine.kt`. Long-term: `core/.../memory/MemoryModels.kt`, `MemorySanitizer.kt`, `MemoryStore.kt`, `NoOpMemoryStore.kt`; `memory/.../FridayDatabase.kt` (v4, SQLCipher), `SqlCipherPassphraseProvider.kt`, `MemoryItemDao.kt`, `MemoryItemEntity.kt`, `MemoryRepositoryImpl.kt`, `HybridMemoryRetriever.kt`, `ConversationHistoryDao.kt`, `ConversationHistoryEntity.kt`, `AuditLogDao.kt`, `AuditLoggerImpl.kt`, `AutomationDao.kt`, `AutomationEntities.kt`, `AutomationRepositoryImpl.kt`, `di/MemoryModule.kt` |
| **3.9** | Response generation & TTS | `:voice`, `:providers` | `voice/.../TtsSpeechEngine.kt`, `SpeechOutputEngine.kt`, `BargeInDetector.kt`, `SessionCoordinator.kt`, `VoiceConversationController.kt` (2,204 lines); `providers/.../PcmResampler.kt`, `GeminiLiveCodec.kt`, `OpenAiRealtimeCodec.kt`, `SessionResumptionStore.kt` |
| **3.10** | UI & settings | `:app`, `:settings` | `app/.../MainActivity.kt` (tabs: Home, History, Memory, Plugins, Settings); `ui/home/HomeScreen.kt`, `HomeViewModel.kt`; `ui/history/HistoryScreen.kt`, `HistoryViewModel.kt`; `ui/memory/MemoryScreen.kt`, `MemoryViewModel.kt`; `ui/plugins/PluginsScreen.kt`, `PluginsViewModel.kt`; `ui/settings/SettingsScreen.kt` (1,790 lines), `SettingsViewModel.kt`, `LocalIntelligenceCard.kt`, `CompanionPcCard.kt`; `ui/onboarding/PermissionsOnboardingScreen.kt`; `ui/vision/VisionActivity.kt`, `VisionScreen.kt`; `ui/automations/AutomationsActivity.kt`, `AutomationsScreen.kt`, `AutomationsViewModel.kt`; `settings/.../FridaySettings.kt`, `SettingsRepository.kt`, `ProviderConfig.kt`, `ProviderRepository.kt`, `EncryptedKeyVault.kt`, `BackupExporter.kt`, `di/SettingsModule.kt` |
| **3.11** | Background execution & battery | `:app`, `:wake`, `:core` | `app/.../system/FridayAssistantService.kt`, `FridayBootAndPackageReceiver.kt`, `WakeRecoveryNotifier.kt`, `OxygenOsGuideHelper.kt`, `FloatingStopOverlayManager.kt`, `FridayTileService.kt`, `FridayWidgetProvider.kt`, `FridayVoiceInteractionService.kt`, `FridayVoiceInteractionSession.kt`, `FridayVoiceInteractionSessionService.kt`, `FridayRecognitionService.kt`, `FridayNotificationListenerService.kt`, `system/automation/*`; `wake/.../WakeBatteryPolicy.kt` |
| **3.12** | Telemetry & logging | `:core`, `:memory` | `core/.../logging/SafeLog.kt`, `SecretRedactor.kt`; `core/.../diagnostics/CrashReportStore.kt`, `FridayCrashHandler.kt`, `TraceContext.kt` (`StructuredTimelineRecorder`); `core/.../metrics/LatencyTracker.kt`; `core/.../audit/AuditEvent.kt`, `AuditLogger.kt`; `memory/.../AuditLoggerImpl.kt` |

---

## 3. Android Build Configuration, Dependencies & ML Runtimes

Verified from [gradle/libs.versions.toml](../gradle/libs.versions.toml), [gradle-wrapper.properties](../gradle/wrapper/gradle-wrapper.properties), [build.gradle.kts](../build.gradle.kts), [app/build.gradle.kts](../app/build.gradle.kts), [tools/build.gradle.kts](../tools/build.gradle.kts), [tools/ocr-models.gradle.kts](../tools/ocr-models.gradle.kts), and [settings.gradle.kts](../settings.gradle.kts):

- **SDK / Java:** `minSdk = 35`, `targetSdk = 37`, `compileSdk = 37`, `sourceCompatibility/targetCompatibility = JavaVersion.VERSION_17`, `abiFilters = ["arm64-v8a"]`, `versionCode = 1`, `versionName = "1.0.0"`.
- **Toolchain:** Gradle `9.6.0`, AGP `9.5.3`, Kotlin `2.2.10`, KSP `2.3.15`, Hilt `2.61` (`androidx-hilt-navigation-compose 1.4.0`).
- **Release Optimization:** R8 enabled via AGP `optimization { enable = true; packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**") }`; optional `keystore.properties` signing config (gitignored).
- **Coverage:** JaCoCo `0.8.15` enabled on debug unit tests across all sub-projects.
- **Gradle Workaround:** `gradle.properties` sets `org.gradle.configuration-cache=true`, but [docs/testing.md](testing.md) requires `-Pksp.incremental=false --no-configuration-cache` to avoid KSP incremental snapshot mismatches.
- **Custom Repositories:** `https://jitpack.io` (scoped to `cz.adaptech.tesseract4android`) and local `${rootDir}/third_party/m2` (hosting `sherpa-onnx-2.0.4.aar`).

### Key Libraries & ML Runtimes

| Category | Dependency | Version | Module(s) |
|---|---|---|---|
| **Wake / VAD / Local ASR** | `com.k2fsa.sherpa:sherpa-onnx` (local `third_party/m2` AAR) | `2.0.4` | `:wake`, `:voice` |
| **Local LLM Runtime** | `com.google.ai.edge.litertlm:litertlm-android` | `0.16.1` | `:providers` (pinned below `0.17.0` due to Kotlin `2.2.10` metadata limit) |
| **OCR & Vision** | `cz.adaptech.tesseract4android:tesseract4android` + `tessdata_fast` (`eng`, `hin`, `guj`, SHA-256 pinned in `tools/ocr-models.gradle.kts`) | `4.9.0` / `4.1.0` | `:tools` |
| **Barcode** | `com.google.zxing:core` | `3.5.3` | `:tools`, `:app` (androidTest) |
| **Camera / EXIF** | CameraX (`core`, `camera2`, `lifecycle`, `view`) / `exifinterface` | `1.5.3` / `1.4.2` | `:app` / `:tools` |
| **Whisper (standalone)** | *None* (supported only via Sherpa-ONNX `OfflineWhisperModelConfig`) | — | `:voice` |
| **UI / Compose** | Compose BOM / Material3 / Navigation Compose / Activity Compose / Lifecycle | `2026.09.00` / `2.10.2` / `1.13.0` / `2.11.1` | `:app` |
| **Persistence / Crypto** | Room / SQLite / SQLCipher / DataStore Preferences | `2.8.5` / `2.7.1` / `4.22.0` / `1.3.0` | `:memory`, `:settings`, `:plugins` |
| **Async / Serialization / Net** | Coroutines / `kotlinx-serialization-json` / OkHttp / WorkManager | `1.11.0` / `1.11.0` / `5.5.1` / `2.12.0` | shared / `:providers`, `:plugins`, `:app` |
| **Biometric / Core** | `androidx.biometric` / `fragment-ktx` / `core-ktx` | `1.1.0` / `1.5.6` / `1.19.1` | `:app` / shared |
| **Testing** | JUnit / AndroidX JUnit / Espresso / MockK (declared in catalog, unused in modules) / `work-testing` / `mockwebserver` | `4.13.2` / `1.3.0` / `3.7.0` / `1.14.13` / `2.12.0` / `5.5.1` | test / androidTest |

### Bundled ML Assets (`wake/src/main/assets/sherpa/`)
- `kws-zh-en/encoder-epoch-13-avg-2-chunk-16-left-64.int8.onnx`
- `kws-zh-en/decoder-epoch-13-avg-2-chunk-16-left-64.onnx`
- `kws-zh-en/joiner-epoch-13-avg-2-chunk-16-left-64.int8.onnx`
- `kws-zh-en/keywords.txt` (4 `Hey_Friday` lines; overridden at runtime by `WakeKeywords.phonemes()`)
- `kws-zh-en/tokens.txt` (264 tokens)
- `silero_vad.onnx`
- Tesseract OCR assets are **generated at build time** into `tools/build/generated/ocrAssets/tessdata/` by `PrepareOcrModels` (`eng`, `hin`, `guj`, `LICENSE`, SHA-256 verified).
- `.litertlm` LLM weights are **never bundled**; users supply an external path.

---

## 4. Manifest Inventory

Verified across [app/src/main/AndroidManifest.xml](../app/src/main/AndroidManifest.xml), [tools/src/main/AndroidManifest.xml](../tools/src/main/AndroidManifest.xml), and [plugins/src/main/AndroidManifest.xml](../plugins/src/main/AndroidManifest.xml) (all other 7 library manifests are empty stubs).

### Permissions (merged)
- Network/LAN/Location: `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `ACCESS_LOCAL_NETWORK` (Android 17 LAN), `ACCESS_COARSE_LOCATION`, `ACCESS_FINE_LOCATION`
- Audio/BT/Camera: `BLUETOOTH_CONNECT`, `RECORD_AUDIO`, `CAMERA`, `MODIFY_AUDIO_SETTINGS`
- Foreground/System/Power: `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`, `POST_NOTIFICATIONS`, `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED`, `SYSTEM_ALERT_WINDOW`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `USE_BIOMETRIC`
- Alarms/Contacts/Phone/SMS/Calendar: `com.android.alarm.permission.SET_ALARM`, `SCHEDULE_EXACT_ALARM`, `READ_CONTACTS`, `CALL_PHONE`, `SEND_SMS`, `READ_CALENDAR`, `WRITE_CALENDAR`

### Features & Native Libraries
- Optional `uses-feature`: `camera`, `camera.autofocus`, `telephony`, `camera.flash` (all `required="false"`)
- Optional `uses-native-library`: `libvndksupport.so`, `libOpenCL.so` (both `required="false"`)
- Security attributes: `android:allowBackup="false"`, `backup_rules.xml` & `data_extraction_rules.xml` exclude all domains (`database`, `sharedpref`, `file`, `root`), `network_security_config.xml` forbids cleartext except `localhost` and `127.0.0.1`.

### Activities
| Component | Exported | Notes |
|---|---|---|
| `.MainActivity` | `true` | `MAIN/LAUNCHER`, `singleTop`, `adjustResize` |
| `.ui.vision.VisionActivity` | `false` | `adjustResize` |
| `.ui.vision.ScreenCaptureConsentActivity` | `false` | `excludeFromRecents="true"`, `Theme.Translucent.NoTitleBar` |
| `.ui.automations.AutomationsActivity` | `false` | `adjustResize` |

### Services
| Component | Exported | `foregroundServiceType` / Process | Permission / Metadata |
|---|---|---|---|
| `.system.FridayAssistantService` | `false` | `microphone` | Persistent wake / active voice turn |
| `.ui.vision.ScreenCaptureService` | `false` | `mediaProjection` | Single-frame fallback capture (10s max) |
| `.system.FridayTileService` | `true` | — | `BIND_QUICK_SETTINGS_TILE` (`ACTIVE_TILE`, `TOGGLEABLE_TILE`) |
| `.system.FridayVoiceInteractionService` | `true` | — | `BIND_VOICE_INTERACTION` (`@xml/voice_interaction_service`) |
| `.system.FridayVoiceInteractionSessionService` | `true` | — | `BIND_VOICE_INTERACTION` |
| `.system.FridayRecognitionService` | `true` | — | `@xml/recognition_service` |
| `.system.FridayNotificationListenerService` | `true` | — | `BIND_NOTIFICATION_LISTENER_SERVICE` |
| `.system.FridayAccessibilityService` | `true` | — | `BIND_ACCESSIBILITY_SERVICE` (`@xml/friday_accessibility_service`, **`canTakeScreenshot="true"`**, `canRetrieveWindowContent="true"`, `canPerformGestures="false"`) |
| `com.friday.assistant.tools.documents.IsolatedPdfService` (`:tools`) | `false` | `isolatedProcess="true"`, `process=":pdf"` | Sandboxed PDF parsing |

### Receivers & Providers
- `androidx.core.content.FileProvider` (`${applicationId}.fileprovider`, `exported="false"`, `grantUriPermissions="true"`)
- `.system.FridayWidgetProvider` (`exported="true"`, `APPWIDGET_UPDATE`)
- `.system.FridayBootAndPackageReceiver` (`exported="true"`, `BOOT_COMPLETED`, `MY_PACKAGE_REPLACED` — posts resume notification on boot due to Android 15+ FGS mic restriction)
- `.system.automation.AutomationAlarmReceiver` (`exported="false"`)
- `.system.automation.AutomationRescheduleReceiver` (`exported="false"`, `BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`, `TIME_SET`, `TIMEZONE_CHANGED`, `SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`)
- `com.friday.assistant.tools.core.ReminderBroadcastReceiver` (`:tools`, `exported="false"`)

### `<queries>`
Launcher intents, `TTS_SERVICE`, `RecognitionService`, `VoiceInteractionService`, `SET_ALARM`, `SET_TIMER`, `SHOW_ALARMS`, `SHOW_TIMERS`, `google.navigation`, `geo`, `application/pdf`, `mailto`, `SEND */*`, `http`/`https`, plus packages: `com.android.chrome`, `com.google.android.gm`, `com.whatsapp`, `com.whatsapp.w4b`, `com.instagram.android`, `com.facebook.katana`, `com.facebook.orca`.

---

## 5. End-to-End Voice Pipeline Data Flow

```mermaid
flowchart TD
    A["Mic PCM 16kHz Mono 16-bit"] --> B["AudioSessionManager Lease + SpeechInputGain"]
    B --> C["SherpaWakeWordEngine (KWS Zipformer2 int8, 32ms chunks)"]
    B --> D["PcmPreRollRingBuffer (500ms default, 300-750ms drain)"]
    C -->|"WakeDetectionEvent (1.5s cooldown)"| E["FridayAssistantService -> VoiceConversationController"]
    D --> E
    E --> F["SpeechInputEngine / LiveAsrSession (AiAi on-device or System fallback)"]
    F -->|"Note: Pre-roll dropped on System fallback"| G["WakePhrasePrefixStripper + Utterance"]
    G --> H["IntentRouter (4 Layers)"]
    H -->|"L1: ImmediateControl"| I["Stop / Pause / Mute / Emergency Stop"]
    H -->|"L2: FastPathRouter (deterministic)"| J["CapabilityRegistry Schema Check"]
    H -->|"L3: Polite strip + LocalSemanticRouter"| J
    H -->|"L4: ComplexReasoning"| K["ModelRouter -> LiteRT-LM (if loaded) or Cloud Failover"]
    K -->|"Structured Tool Call"| J
    J --> L["FridayTool.prepare() (Contacts / Allowlist / Disambiguation)"]
    L --> M["ConfirmationPolicy + AuthorizationEngine (Biometric/Read-back)"]
    M -->|"Approved"| N["TaskExecutor -> FridayTool.execute() + verify()"]
    N -->|"screen_control look_at_screen"| O["VoiceScreenCaptureCoordinator (A11y takeScreenshot -> MediaProjection fallback -> OfflineOcrEngine)"]
    O --> N
    N --> P["Response Text / Provider Audio Stream"]
    P --> Q["SpeechOutputEngine / TtsSpeechEngine (PronunciationNormalizer) + PcmResampler"]
    Q --> R["Speaker / BT Headset (BargeInDetector can flush)"]
    N --> S["MemoryRepositoryImpl (SQLCipher, sanitized, Private Mode gated)"]
    E --> T["AuditLogger + LatencyTracker + SafeLog (SecretRedactor)"]
```

---

## 6. Threading, Coroutine & Blocking-Work Audit

| Component | Dispatcher / Thread | Notes & Main-Thread / Blocking Risks |
|---|---|---|
| `SherpaWakeWordEngine` | `SupervisorJob() + Dispatchers.Default`, `Process.THREAD_PRIORITY_AUDIO` | Blocking `AudioRecord.read()` runs on audio loop thread; `stop()` calls `AudioRecord.stop()` before bounded `withTimeoutOrNull(1500ms)` join outside wait lock. Holds `Friday:WakeCapture` `PARTIAL_WAKE_LOCK` (10-min lease, renewed every 5 min). |
| `MicrophonePcmSource` | Caller coroutine (`IO`/`Default`) | `AudioRecord.READ_BLOCKING` + `ParcelFileDescriptor` pipe write. `finish()` calls `recorder.stop()` to unblock read. |
| `FridayAssistantService` | `SupervisorJob() + Dispatchers.Default`, `mainExecutor` for `OnModeChangedListener` | Holds `Friday:Conversation` `PARTIAL_WAKE_LOCK` (10-min lease, renewed every 5 min) only while `isConversationActive`. |
| `LiveAsrSession` / `OnDeviceAsrProbe` | `Dispatchers.Main` for `SpeechRecognizer` APIs | Android requires `SpeechRecognizer` creation/callbacks on Main; recognition work runs in IPC service. |
| `TtsSpeechEngine` | `Dispatchers.Main` for `TextToSpeech(...)` construction | Lightweight constructor; wait uses `CompletableDeferred` + `withTimeoutOrNull(6000ms)`. |
| `FridayAccessibilityService` | `mainExecutor` callback for `takeScreenshot` | **`wrapHardwareBuffer` + `wrapped.copy(ARGB_8888, false)` runs on `mainExecutor` (main thread)!** Copying a full-resolution display frame (e.g., 1440×3168) can exceed the **16 ms frame budget** — candidate to move off Main in Phase 1. |
| `ScreenCaptureService` | `Handler(Looper.getMainLooper())` | `ImageReader` callback (`RgbaFrameDecoder.pixels` + `Bitmap.createBitmap`) runs on main looper — can exceed **16 ms**. |
| `ProvidersModule` (`OkHttpClient`) | OkHttp worker threads | Line 37: `PrivateModeInterceptor { runBlocking { settingsRepository.settings.first().privateMode } }` — blocks OkHttp thread on DataStore read (not Main unless misused, but avoid `runBlocking` per standard). |
| `VisionModelClient` | `Dispatchers.IO` + OkHttp interceptor | Line 99: `runBlocking { settings.settings.first() }` inside OkHttp interceptor. |
| `LiteRtLmBackend` | Dedicated single-thread daemon executor (`friday-litert-lm`) | Safe: never initializes or runs inference on Main; closes `conversation` before `engine`. |
| `PluginHostManager` | `SupervisorJob() + Dispatchers.IO` | Safe; `StateFlow` `SharingStarted.Eagerly` reads DataStore on IO. |
| `FridayBootAndPackageReceiver` | `goAsync()` + unowned `CoroutineScope(SupervisorJob() + Dispatchers.IO)` | Scope is not cancelled after `pendingResult.finish()` (minor leak if long work remains). |
| `EncryptedKeyVault` | `Dispatchers.IO` under `Mutex` | Safe atomic temp-file rename in `noBackupFilesDir`. |
| `VisionViewModel` | `Dispatchers.IO` / `Dispatchers.Default` | Safe off-main decoding/OCR. |
| **GlobalScope / `TODO`/`FIXME`/`HACK`** | — | **0 occurrences** of `GlobalScope`, `TODO`, `FIXME`, or `HACK` found across all `src/main` files. |

---

## 7. Complete Tool Registry

### 7.1 Built-in Tools (`:tools`, bound in [ToolsModule.kt](../tools/src/main/java/com/friday/assistant/tools/di/ToolsModule.kt)) — 29 Tools

Confirmation defaults reflect [ConfirmationPolicy.kt](../core/src/main/java/com/friday/assistant/core/safety/ConfirmationPolicy.kt) with default `ConfirmationRules` (`confirmCalls/Messages/Posts/Deletes = true`): any `RiskLevel.HIGH` or `INSTALL`/`CHANGE_ACCOUNT` unconditionally requires confirmation; `CALL`/`SEND_MESSAGE`/`POST_SOCIAL`/`DELETE` obey toggle flags (all `true` by default).

| # | Tool Name | Args Schema (`*` = required) | Risk / Category | Confirm (default) | Permissions | Timeout |
|---:|---|---|---|---|---|---:|
| 1 | `set_torch` | `action` (`on\|off\|toggle`), `enabled` (bool) | `LOW` / `DEVICE_CONTROL` | No | — | 3s |
| 2 | `control_volume` | `action*` (`up\|down\|mute\|unmute\|set\|get`), `stream`, `percent` (int) | `LOW` / `DEVICE_CONTROL` | No | — | 3s |
| 3 | `control_media` | `action*` (`play\|pause\|toggle\|next\|previous\|stop`) | `LOW` / `DEVICE_CONTROL` | No | — | 3s |
| 4 | `manage_alarm_timer` | `kind*` (`alarm\|timer\|show_alarms\|show_timers`), `hour`, `minute`, `duration_seconds`, `label` | `LOW` / `DEVICE_CONTROL` | No | `SET_ALARM` | 4s |
| 5 | `open_app` | `app_name`, `package_name`, `search_query`, `url` | `LOW` / `DEVICE_CONTROL` | No | — | 4s |
| 6 | `open_whatsapp_chat` | `contact_query`, `phone_number`, `resolved_name` | `LOW` / `DEVICE_CONTROL` | No | — | 8s |
| 7 | `navigate_to` | `destination*`, `mode` (`driving\|walking\|bicycling\|transit`) | `LOW` / `DEVICE_CONTROL` | No | — | 4s |
| 8 | `place_call` | `contact_query`, `phone_number`, `resolved_name` | `HIGH` / `CALL` | **Yes** | `READ_CONTACTS`, `CALL_PHONE` (degraded dial fallback) | 10s |
| 9 | `send_sms` | `recipient_query`, `phone_number`, `resolved_name`, `message*` | `HIGH` / `SEND_MESSAGE` | **Yes** | `READ_CONTACTS`, `SEND_SMS` (degraded fallback) | 10s |
| 10 | `manage_calendar` | `action*` (`list_upcoming\|check_conflicts\|create_event`), `hours_ahead`, `title`, `start_epoch_ms`, `duration_minutes` | `READ` / `READ_INFO` | No (prepare checks `create_event`) | `READ_CALENDAR` | 5s |
| 11 | `create_reminder` | `title*`, `delay_minutes`, `trigger_epoch_ms` | `LOW` / `DEVICE_CONTROL` | No | — | 3s |
| 12 | `remember_fact` | `content*`, `key`, `category`, `pinned` (bool) | `LOW` / `DEVICE_CONTROL` | No | — | 5s |
| 13 | `recall_memory` | `query`, `limit` (int) | `READ` / `READ_INFO` | No | — | 5s |
| 14 | `forget_memory` | `query*` | `HIGH` / `DELETE` | **Yes** | — | 5s |
| 15 | `read_notifications` | `app_or_sender`, `mode` (`recent\|prioritized\|grouped`), `priority_only` (bool), `limit` | `READ` / `READ_INFO` | No | — (needs NLS) | 5s |
| 16 | `reply_notification` | `notification_key`, `expected_post_time_ms` (TOCTOU), `query`, `message*` | `HIGH` / `SEND_MESSAGE` | **Yes** | — (needs NLS) | 10s |
| 17 | `dismiss_notification` | `notification_key`, `query` | `LOW` / `DEVICE_CONTROL` | No | — (needs NLS) | 5s |
| 18 | `screen_control` | `action*` (`read_screen\|look_at_screen\|click_node\|input_text\|scroll_forward\|scroll_backward\|back\|home`), `question`, `target`, `view_id`, `role`, `expected_package`, `clickable_only`, `editable_only`, `text` | `LOW` / `SCREEN_STEP` | Sensitive targets force confirm in `prepare()` | — (needs A11y + allowlist) | 22s |
| 19 | `social_message` | `platform*` (`whatsapp\|instagram\|facebook`), `action`, `recipient_query`, `phone_number`, `resolved_name`, `message*` | `HIGH` / `SEND_MESSAGE` | **Yes** | — | 15s |
| 20 | `manage_connectivity` | `action*` (`status`, settings opens, etc.) | `READ` / `DEVICE_CONTROL` | No | — | 5s |
| 21 | `control_display` | `action*` (`status\|set_brightness\|open_display_settings`), `brightness_percent` | `LOW` / `DEVICE_CONTROL` | No | — (`WRITE_SETTINGS` for brightness) | 5s |
| 22 | `device_diagnostics` | (read-only system RAM/storage/battery) | `READ` / `READ_INFO` | No | — | 5s |
| 23 | `share_content` | `text`, `subject`, `uri`, `mime_type` | `LOW` / `DEVICE_CONTROL` | No | — | 5s |
| 24 | `manage_contacts` | `action*` (`search\|create_draft\|edit_draft`), `query`, `name`, `phone_number`, `email` | `READ` / `READ_INFO` | No (`draft` intents only) | `READ_CONTACTS` | 5s |
| 25 | `manage_files` | `action*`, `query`, `extension`, `mime_type`, `date_filter`, `min_size_mb`, `uri`, `target_tree_uri`, `new_name`, `limit` | `LOW` / `DEVICE_CONTROL` | `prepare()` checks delete | — (SAF URIs) | 15s |
| 26 | `manage_email` | `action` (`draft\|send`), `recipient_query`, `to_email`, `resolved_name`, `subject*`, `body*`, `attachment_uri` | `HIGH` / `SEND_MESSAGE` | **Yes** | `READ_CONTACTS` (degraded fallback) | 10s |
| 27 | `read_barcode` | local image URI | `READ` / `READ_INFO` | No | — | 15s |
| 28 | `read_image_text` | local image URI + language | `READ` / `READ_INFO` | No | — | 25s |
| 29 | `read_pdf` | `action` (`extract\|summarize\|ask\|index\|search_index`), `uri`, `query`, `start_page`, `page_limit` | `READ` / `READ_INFO` | No | — (`:pdf` isolated process) | 20s |

### 7.2 Built-in Plugin Tools (`:plugins`) — 11 Tools + Dynamic MCP

| Plugin | Tool Name | Args (`*` = required) | Risk / Category | Confirm | Timeout |
|---|---|---|---|---|---:|
| Calculator | `plugin_calculate` | expression / unit conversion | `READ` / `PLUGIN_TOOL` | No | 3s |
| Diagnostics | `plugin_device_status` | `{}` | `READ` / `PLUGIN_TOOL` | No | 4s |
| Clipboard (`defaultEnabled=false`) | `plugin_read_clipboard` | `{}` (redacted, tagged untrusted) | `READ` / `PLUGIN_TOOL` | No | 3s |
| Clipboard (`defaultEnabled=false`) | `plugin_copy_clipboard` | `text*` | `HIGH` / `PLUGIN_TOOL` | **Yes** | 3s |
| Companion PC (`ACCESS_LOCAL_NETWORK`) | `companion_status` | `{}` | `READ` / `PLUGIN_TOOL` | No | 20s |
| Companion PC | `companion_file_list` | `path` | `READ` / `PLUGIN_TOOL` | No | 20s |
| Companion PC | `companion_open_app` | `appId*` | `HIGH` / `PLUGIN_TOOL` | **Yes** | 20s |
| Companion PC | `companion_run_task` | `taskId*` | `HIGH` / `PLUGIN_TOOL` | **Yes** | 20s |
| Companion PC | `companion_wake` | `{}` | `LOW` / `PLUGIN_TOOL` | No | 20s |
| Companion PC | `companion_lock` | `{}` | `HIGH` / `PLUGIN_TOOL` | **Yes** | 20s |
| Companion PC | `companion_shutdown` | `{}` | `HIGH` / `PLUGIN_TOOL` | **Yes** | 20s |
| MCP Remote (`McpRemoteToolAdapter`) | dynamic `discovered.registeredToolName` | server-supplied schema | `HIGH` by default unless `readOnlyHint && !destructiveHint` / `DELETE` or `PLUGIN_TOOL` | **Yes** when `HIGH`, `!readOnlyHint`, or `destructiveHint` | 20s |

---

## 8. Settings & Persistent Storage Map

All sensitive files live in `noBackupFilesDir` (excluded from cloud backup & device transfer).

| Store | Storage Location / Key | Encryption | Contents |
|---|---|---|---|
| **App Settings** (`SettingsRepository`) | `noBackupFilesDir/friday_datastore/settings.preferences_pb` (`friday_settings_json`) | OS file sandbox (non-backed-up JSON) | `language` (`EN_IN`, `HI`, `GU`, `HINGLISH`, `GUJARATI_ENGLISH`), `voiceName`, `speechRate`, `voicePitch`, `speakingStyle`, `pauseDurationMs`, `responseLength`, `humourLevel`, `pronunciationOverrides`, `conversationWindowMs`, `persistentConversationEnabled`, `wakeWordEnabled`, `wakePhrase`, `wakeSensitivity`, `assistantName`, `personalityPrompt`, `confirmationRules` (`confirmCalls`, `confirmMessages`, `confirmPosts`, `confirmDeletes`, `allowVoiceConfirmationAfterReadback`, `requireBiometricForSensitiveActions`), `routeBindings`, `routeBudget` (`dailySpendCapUsd`, `monthlySpendCapUsd`, `localOnlyPrivacyEnforced`, `preferLocalRoutesWhenAvailable`, `localModelPath`, `localModelBackend`), `screenControlAllowlist`, `memoryEnabled`, `memoryLearningEnabled`, `memoryRetentionDays`, `privateMode`, `automationsSuspended`, `automationResumeAfterMs`, `batteryMode` (`BALANCED`, `LOW_LATENCY`, `BATTERY_SAVER`), `themeMode`, `onboardingCompleted` |
| **Provider Configs** (`ProviderRepository`) | `noBackupFilesDir/friday_datastore/providers.preferences_pb` (`providers_json`) | OS file sandbox (keys excluded) | `List<ProviderConfig>` (`id`, `name`, `type`, `baseUrl`, `model`, `priority`, `timeoutMs`, `enabled`) |
| **Provider API Keys** (`EncryptedKeyVault`) | `noBackupFilesDir/friday_vault/provider_keys.enc` | Android Keystore AES-256-GCM | Map of `providerId -> apiKey` |
| **Plugins & MCP Configs** (`PluginHostManager`) | `noBackupFilesDir/friday_datastore/plugins.preferences_pb` (`builtin_plugin_overrides_json`, `mcp_servers_json`) | OS file sandbox (tokens excluded) | Built-in plugin enable/disable overrides, MCP server configs |
| **MCP Auth Tokens** (`EncryptedKeyVault`) | `noBackupFilesDir/friday_vault/mcp_keys.enc` | Android Keystore AES-256-GCM | MCP server tokens |
| **Companion Pairing Bundle** (`CompanionPairingStore`) | Keystore-encrypted file in `noBackupFilesDir` (in `:plugins/companion`) | Android Keystore AES-256-GCM | Paired Dell G15 URL, device ID, cert SHA-256 pin, HMAC secret |
| **Structured DB** (`FridayDatabase` v4) | `databases/friday_encrypted.db` (Room migrations `1->2->3->4`) | **SQLCipher 4.22.0** (Keystore-wrapped passphrase) | `memory_items`, `conversation_history`, `audit_logs`, `automation_rules`, `automation_runs` |
| **Crash Report** (`CrashReportStore`) | `noBackupFilesDir/friday_crash/last_crash.json` | Redacted via `SecretRedactor` | Latest uncaught crash summary + truncated stack |

**Missing settings requested in Section 3 (not yet stored):**
- Wake word `keywordsThreshold` (currently derived linearly from `wakeSensitivity`), `keywordsScore` (hardcoded `2.2f`), noise-floor margin (`MIN_SPEECH_SNR_DB = 4.0`, `1.45×` floor), and variant set / "save debug clips" toggle.
- Configurable VAD/endpointing parameters (`speechStartProbability`, `minSilenceDuration`, max utterance length, silence timeout).
- Per-language ASR engine override and per-language TTS voice selection.
- User-configurable banking/UPI screen capture package denylist (hardcoded in `ScreenControlPolicy.kt`).
- Diagnostics debug-mode toggle and rotating redacted log file exporter (currently only last crash report + in-memory `StructuredTimelineRecorder`).

---

## 9. Known Failures, Gaps, Discrepancies & Dead Code

1. **Doc/Code mismatch — Sherpa ASR pack path:** [docs/engineering/ASR_LANGUAGE_REPORT.md](engineering/ASR_LANGUAGE_REPORT.md) states `filesDir/asr-models/<locale>`, whereas [SherpaStreamingAsrEngine.kt](../voice/src/main/java/com/friday/assistant/voice/SherpaStreamingAsrEngine.kt) actually reads `filesDir/models/asr/<packId>/`.
2. **Eval script mismatch — wake variants & score:** [tools/eval_wake.py](../tools/eval_wake.py) uses 6 `"atomic"` variants and `keywords_score=1.5`, whereas [WakeKeywords.kt](../wake/src/main/java/com/friday/assistant/wake/WakeKeywords.kt) uses 96 (`"hey atomic"`) / 144 (`"atomic"`) variants and [SherpaWakeWordEngine.kt](../wake/src/main/java/com/friday/assistant/wake/SherpaWakeWordEngine.kt) uses `LIVE_KEYWORDS_SCORE = 2.2f`.
3. **`SherpaStreamingAsrEngine` unwired (`D-11`):** Implemented and discovered by `MultilingualAsrRouter`, but `LiveAsrSession` does not invoke it during live recognition turns.
4. **Pre-roll dropped on System `SpeechRecognizer` fallback (`D-08`):** Flagged via `preRollDroppedOnFallback` in `AsrRecognitionOutcome`.
5. **Visual screen capture gaps (Phase 1 targets):**
   - `FridayAccessibilityService.takeScreenshotBitmap()` and `VoiceScreenCaptureCoordinator` already exist with `canTakeScreenshot="true"` and `ScreenCaptureConsentActivity` fallback, **but**:
     - Blank / all-black `FLAG_SECURE` frame pixel check is not performed after `wrapHardwareBuffer` / `MediaProjection` capture.
     - `wrapped.copy(ARGB_8888, false)` runs on `mainExecutor` (main thread) — potential `>16 ms` jank.
     - If `fgPkg == null` (e.g., transient window change), `VoiceScreenCaptureCoordinator` skips allowlist/denylist check instead of failing safe or warning clearly.
     - `ScreenControlPolicy` denylist is hardcoded rather than configurable.
6. **Main-thread / `runBlocking` findings:** `ProvidersModule.kt:37` and `VisionModelClient.kt:99` use `runBlocking` inside OkHttp interceptors; `ScreenCaptureService` runs `RgbaFrameDecoder.pixels` on main looper.
7. **Monolithic files:** `VoiceConversationController.kt` (2,204 lines), `SettingsScreen.kt` (1,790 lines), `FastPathRouter.kt` (1,055 lines), `HomeScreen.kt` (908 lines), `FileManagerTool.kt` (842 lines), `McpClient.kt` (795 lines).
8. **Tiny/empty/dead artifacts:** `app/Master_Plan` is a **0-byte file**. `app/src/test/java/com/friday/assistant/ExampleUnitTest.kt` actually holds `FridayAppUnitTest` (filename mismatch). `mockk` is declared in `libs.versions.toml` but unused.
9. **On-device LLM missing (`P8-2`):** No `.litertlm` model file is present on the connected OnePlus 12.
10. **Open runtime/device items (from [KNOWN_ISSUES.md](../KNOWN_ISSUES.md)):** Fresh-install permissions (`D-01`), live background app launch check (`D-02`), `MainActivity` `showOnboarding = false` (`D-16`), `gu-IN` offline ASR unsupported in `AiAi` (`D-17`), Android 15–17 boot FGS mic restriction (`D-18`), `HomeScreen` throttled RMS (`D-19`), dirty working tree (`168` entries, `D-21`).
11. **Zero `TODO`/`FIXME`/`HACK`/`GlobalScope`** hits in `src/main`.

---

## 10. Test Inventory & Baseline Verification (2026-12-22)

### Baseline Command Executed
```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat :app:assembleDebug testDebugUnitTest '-Pksp.incremental=false' --no-configuration-cache --console=plain
```
- **Result:** `BUILD SUCCESSFUL in 57s` (`332 actionable tasks: 36 executed, 296 up-to-date`).
- **Connected Device Detected:** OnePlus 12 (`CPH2573`, wireless ADB `adb-28f3c58a-ja6UgA._adb-tls-connect._tcp`). *Instrumented tests were NOT re-run in Phase 0.*

### Unit Test Inventory (`testDebugUnitTest`) — 63 Suites, 200 Tests, 0 Failures

| Module | Suites | Tests | Failures | Errors | Skipped | Test Classes |
|---|---:|---:|---:|---:|---:|---|
| `:app` | 2 | 3 | 0 | 0 | 0 | `ExampleUnitTest` (`FridayAppUnitTest`), `RgbaFrameDecoderTest` |
| `:automation` | 2 | 4 | 0 | 0 | 0 | `NotificationAndScreenEnhancedTest`, `NotificationAndScreenPolicyTest` |
| `:core` | 22 | 82 | 0 | 0 | 0 | `AudioSessionManagerTest`, `AudioSessionWakeStandbyCycleTest`, `PcmPreRollRingBufferTest`, `SpeechInputGainTest`, `Automation*Test` (6), `CrashHandlerTest`, `StructuredTimelineRecorderTest`, `LocalIntelligenceTest`, `SecretRedactorTest`, `MemorySanitizerTest`, `LatencyTrackerTest`, `AuthorizationEngineTest`, `ConfirmationPolicyTest`, `PromptInjectionRedTeamTest`, `ScreenControlPolicyTest`, `SecurityRegressionSuiteTest`, `VisualRedactionPolicyTest` |
| `:memory` | 3 | 11 | 0 | 0 | 0 | `AuditLoggerRedactionTest`, `HybridMemoryRetrieverTest`, `MemoryRepositoryTest` |
| `:plugins` | 2 | 6 | 0 | 0 | 0 | `McpAndPluginsUnitTest`, `CompanionProtocolAndClientTest` |
| `:providers` | 7 | 19 | 0 | 0 | 0 | `FailoverAndTesterTest`, `GeminiLiveCodecTest`, `ModelRouterTest`, `OpenAiCompatibleTextProviderTest`, `OpenAiRealtimeCodecTest`, `PcmResamplerTest`, `PrivateModeInterceptorTest` |
| `:settings` | 3 | 4 | 0 | 0 | 0 | `BackupExporterTest`, `PrivacyWriteGateTest`, `ProviderRepositoryTest` |
| `:tools` | 13 | 36 | 0 | 0 | 0 | `ActivityLaunchHelperTest`, `AutonomousScenarioEvalHarnessTest` (100/100 scenarios in 1 test), `ConfirmationAndRegistryTest`, `CorpusEvalRunnerTest`, `DocumentEvidenceTest`, `FastPathMemoryTest`, `FastPathPhase6Test`, `FastPathPhase7Test`, `FastPathRouterTest`, `LocalSemanticRouterIntegrationTest`, `OfflineBarcodeDecoderTest`, `Phase3ToolsOrchestrationTest`, `Phase4ToolsAndRouterTest` |
| `:voice` | 6 | 23 | 0 | 0 | 0 | `ConversationContextTrackerTest`, `LiveAsrSessionPolicyTest`, `SpeechPipelineUnitTests`, `TaskOrchestratorUnitTest`, `VoiceStateMachineTest`, `VoiceStopPhraseTest` |
| `:wake` | 3 | 12 | 0 | 0 | 0 | `PcmAudioMathTest`, `WakeBatteryPolicyTest`, `WakeKeywordsTest` |
| **TOTAL** | **63** | **200** | **0** | **0** | **0** | **0 failing** |

### Eval Runner Snapshot (`CorpusEvalRunnerTest`, seed data — ALL `"generated": true`)
- `docs/eval/commands_corpus.jsonl` (**25 rows total**, far below the 500+ target):
  - `dev` (`n=12`): Intent `12/12 (100.0%)`, Exact slot `12/12 (100.0%)`, Confirm `12/12 (100.0%)` (`en=9/9`, `hinglish=2/2`, `gujlish=1/1`)
  - `test` (`n=13`): Intent `13/13 (100.0%)`, Exact slot `13/13 (100.0%)`, Confirm `13/13 (100.0%)` (`en=10/10`, `hinglish=3/3`)
- `docs/eval/safety.jsonl` (**9 rows total**, target 100): `9/9 (100.0%)`
- `docs/eval/multiturn.jsonl`: **4 rows** (target 100; not yet run by `CorpusEvalRunnerTest`)
- Missing under `docs/eval/`: `asr_eval.jsonl`, `screen_trees.jsonl`, `wake_data/positive`, `wake_data/negative`.

### Instrumented Test Inventory (`app/src/androidTest/`) — 30 Classes (not re-run in Phase 0)
`AutomationEventTriggersInstrumentedTest`, `AutomationSchedulingInstrumentedTest`, `AutomationStorageInstrumentedTest`, `AutomationsUiInstrumentedTest`, `BarcodeInstrumentedTest`, `CompanionLivePairingInstrumentedTest`, `FridayPersistenceInstrumentedTest`, `ImageOrientationInstrumentedTest`, `LocalIntelligenceInstrumentedTest`, `MemoryManagementUiInstrumentedTest`, `MemorySchemaMigrationInstrumentedTest`, `OcrInstrumentedTest`, `PdfExtractionInstrumentedTest`, `Phase2ProvidersVoiceInstrumentedTest`, `Phase2VoiceEngineInstrumentedTest`, `Phase3OrchestratorInstrumentedTest`, `Phase3ToolsAndConfirmationInstrumentedTest`, `Phase4ToolsAndSystemInstrumentedTest`, `Phase4WakeSystemInstrumentedTest`, `Phase5MemoryPrivateModeInstrumentedTest`, `Phase6AutomationAndSocialInstrumentedTest`, `Phase7PluginsMcpInstrumentedTest`, `Phase8SecurityAndPerfInstrumentedTest`, `PhaseSSpikeInstrumentedTest`, `PrivateModeBoundaryInstrumentedTest`, `ScreenCaptureInstrumentedTest`, `VisionUiInstrumentedTest`, `VisionUploadInstrumentedTest`, `VisualRedactionInstrumentedTest`, `WakeLifecycleRecoveryInstrumentedTest`.
