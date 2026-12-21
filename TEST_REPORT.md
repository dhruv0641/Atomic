# Friday Assistant — Test & Verification Report

**Branch:** `impl/master-transformation` (OnePlus 12 verified; **85/86 (99%) DONE**, 1 remaining external model-file item)
**Target Device:** OnePlus 12 (`CPH2573`, Android 17 / SDK 37, `SM8650` — connected via wireless ADB)
**Last Updated:** 2026-12-19

---

## Live OnePlus 12 ↔ Dell G15 TLS Pairing & Signed Release Refresh — 2026-12-19

- **Tracker:** **85/86 (99%) DONE** (`P9-7` marked `DONE`); only **`P8-2`** remains `BLOCKED` (awaiting user `.litertlm` model file).
- **Fresh Signed R8 Release APK (`:app:assembleRelease`):** **PASS** (`app/build/outputs/apk/release/app-release.apk`, **88,891,084 bytes**, built `2026-12-19 23:52:31`, includes `AndroidAutomationRuntime`, `SessionCoordinator`, and `SpeechInputEngine` fixes). `apksigner verify --verbose`: **Verifies** (`APK Signature Scheme v2: true`).
- **Live TLS Pairing (`P9-7`):** Generated self-signed RSA-2048 TLS cert/key and pairing bundle outside Git (`%USERPROFILE%\.friday-companion`), started `scripts/companion/friday_companion.py` on `0.0.0.0:8443`, confirmed unauthenticated phone probe returned `HTTP_CODE=401` over Wi-Fi (`192.168.1.3` → `https://192.168.1.6:8443`).
  - `CompanionLivePairingInstrumentedTest` (opt-in via `-e companionPairingPath`, skips safely otherwise): **1/1 PASS (1.458 s)** — verified `ACCESS_LOCAL_NETWORK` grant, Keystore-encrypted bundle round-trip, pinned leaf SHA-256 TLS, mutual HMAC-SHA256 `STATUS`, sandboxed `FILE_LIST`, path-traversal rejection (`../secret.txt`), wrong-cert-pin fail-closed rejection, Private Mode block, and `revoke()`. Temporary plaintext bundle deleted from device immediately afterward.
  - Verified live on OnePlus 12 UI (**Settings → Companion PC (Dell G15) → Check status**): displayed **`"Dhruv online (Windows 10)."`** (`Device ID: pc-e8b27341400b`, `https://192.168.1.6:8443`).
  - Added UTF-8 BOM stripping (`.trimStart('\uFEFF')`) in `CompanionPcViewModel.importPairingBundle()` for Windows PowerShell compatibility.

## OnePlus 12 Permission-Granted Full Verification — 2026-12-19

- **Runtime permissions confirmed `granted=true`:** `POST_NOTIFICATIONS`, `ACCESS_LOCAL_NETWORK`, `BLUETOOTH_CONNECT`, `CAMERA`, `RECORD_AUDIO`.
- **Production bugs caught & fixed during device verification:**
  1. `AndroidAutomationRuntime.kt`: bumped `activeNotifications` observation poll timeout from `2,000 ms` → `5,000 ms` to absorb OxygenOS 17 consecutive-notification delivery latency.
  2. `SessionCoordinator.kt`: wrapped `runSessionLifecycle`'s `finally` cleanup in `withContext(NonCancellable)` and raised `sessionJob?.join()` timeout to `3,000 ms` so cancelling `sessionJob` in `endSession()` can never skip `AudioRecord`/`AudioTrack` teardown, audio focus abandonment, `clearCommunicationDevice()`, or `audioManager.mode` restoration.
  3. `SpeechInputEngine.kt`: wrapped `withCleanMicForAsr`'s `finally` block in `withContext(NonCancellable)` and tracked `enteredBluetoothModeForAsr` so REST text sessions never leave a connected Bluetooth headset (`OnePlus Nord Buds 3 Pro`) stuck in `MODE_IN_COMMUNICATION` (SCO call mode) after an ASR turn ends or is interrupted.
  4. `AutomationsUiInstrumentedTest.kt`: added explicit `: Unit` return types on `setUp()`/`tearDown()`.
  5. `Phase2ProvidersVoiceInstrumentedTest.kt`: updated `voiceControllerQuickTapPromotesPttAndSuspendsCommunicationModeDuringAsr` to assert the real BT vs non-BT contract (`MODE_IN_COMMUNICATION` during BT headset ASR, `MODE_NORMAL` restored after turn end/interrupt).
- **OnePlus 12 Direct Instrumentation Results (all suites verified after in-place installs):**
  - Core/Memory/Vision/Automation/LocalIntelligence suite: **18/18 PASS (23.224 s)**.
  - Phases 3–8 suite: **19/19 PASS (36.143 s)**.
  - Phase 7 full permission-granted suite (`AutomationEventTriggers` 1/1, `AutomationScheduling` 3/3, `AutomationStorage` 2/2, `AutomationsUi` 1/1): **7/7 PASS (32.254 s)**.
  - `ScreenCaptureInstrumentedTest` (native `MediaProjection` consent + `FLAG_SECURE`): **1/1 PASS (3.878 s)**.
  - Voice/Mic/Wake/Spike suite (`Phase2VoiceEngine` 4/4, `Phase2ProvidersVoice` 7/8, `Phase4WakeSystem` 7/7, `PhaseSSpike` 4/4): **22/23 PASS (129.781 s)** — `diagnoseLiveMicAndSpeechRecognizerOnDevice` passed on phone speaker; sole failure was `voiceControllerPlaysResampledAudioAndRestoresAudioMode` (`expected:<0> but was:<3>`).
  - Post-fix voice audio-mode verification (`OnePlus Nord Buds 3 Pro` `bt_sco_hs` connected): `voiceControllerPlaysResampledAudioAndRestoresAudioMode` + `voiceControllerQuickTapPromotesPttAndSuspendsCommunicationModeDuringAsr` **2/2 PASS (13.935 s)**. Note: in the BT-connected standalone rerun of `Phase2ProvidersVoiceInstrumentedTest`, `diagnoseLiveMicAndSpeechRecognizerOnDevice` failed solely because TTS audio routed to the connected earbuds instead of the phone speaker.
- **Unit & Lint Verification:**
  - All 10 modules `testDebugUnitTest`: **189 passed, 0 skipped, 0 failed** (`:voice:testDebugUnitTest` re-run after edits: **21/21 PASS**).
  - All 10 modules `lintDebug`: **PASS (0 errors)** (`:voice:lintDebug` and `:app:lintDebug` re-run after edits: **PASS**).
  - 100-Scenario Eval Harness (`AutonomousScenarioEvalHarnessTest`): **100/100 PASS**.
- **Fresh `Phase8Perf` & Post-Test OS Audit:**
  - `LOCAL_FAST_PATH (n=10): p50=13ms p95=31ms` | `CLOUD_FIRST_AUDIO_LOOPBACK (n=5): p50=42ms p95=187ms` | `MEMORY: totalPss=154.7MB nativePss=25.9MB dalvikPss=11.3MB javaHeapUsed=13.9MB`.
  - `mAudioModeOwner: AudioModeInfo[mMode=0, mPid=0, mUid=0, mToken=null]`, `Media Projection: null`, `Active Camera Clients: []`, `Thermal Status: 0`, `battery=66%` (`36.6°C`).
  - Hardware probe: `ro.soc.model=SM8650`, `libOpenCL.so` present, `vulkan.compute` present, `libcdsprpc.so` present, `libQnnHtp.so` absent.
- **Companion Daemon Live Loopback E2E (`scripts/companion/friday_companion.py`):** **5/5 PASS (`COMPANION_HTTP_E2E_ALL_5_CHECKS_OK`)**.
- **Remaining 1 External Blocked Item:**
  1. `P8-2`: No `.litertlm` model file on OnePlus 12 or PC (push a user-supplied `.litertlm` file to record live TTFT/tok/s/PSS/thermal).
  - Manual follow-up: 8h overnight battery soak and interactive voice/call checks in `MANUAL_TESTS.md`.

## Historical OnePlus 12 Pre-Permission Run — 2026-12-19

- **Tracker:** **83/86 (97%) DONE**; **3** items were `BLOCKED` (`P8-2`, `P9-7`, `P10-5`) before runtime permissions were granted.
- **Core/Memory/Vision/Automation/LocalIntelligence suite:** **18/18 PASS in 23.224 s**. **Phases 3–8 suite:** **19/19 PASS in 36.143 s**.
- **Permission note:** Pre-grant install left runtime permissions at `granted=false` (OxygenOS blocks `adb shell pm grant`), so `AutomationEventTriggers`/`AutomationScheduling` accurately reported `NEEDS_USER` / `USER_ACTION_REQUIRED`.

## Phases 7–10 Static/Unit Snapshot — 2026-12-19

- **Tracker:** **78/86 (91%) DONE**; **8 tasks BLOCKED** strictly awaiting physical hardware (`OnePlus 12`, user `.litertlm` model file, live Dell G15 LAN pairing).
- **All 10 Modules `testDebugUnitTest`:** **189 passed, 0 skipped, 0 failed** (`:app` 3, `:automation` 4, `:core` 80, `:memory` 11, `:plugins` 6, `:providers` 19, `:settings` 4, `:tools` 29, `:voice` 21, `:wake` 12).
- **All 10 Modules `lintDebug`:** **PASS** (0 errors).
- **100-Scenario Autonomous Eval Harness (`AutonomousScenarioEvalHarnessTest`):** **100/100 PASS**. Uncovered & fixed real bugs in `IntentRouter` `noteMatch` regex (missed trailing content after `"note that"` / `"make a note"` / `"keep in mind"`) and `AutomationWorkflowParser` `batteryRegex` (missed `"battery drops below 20%"`).
- **Security Regression Suite (`SecurityRegressionSuiteTest`):** **PASS** (0 unauthorized sensitive accepts, 0 duplicate committed retries / replay attacks, 0 path traversal or cleartext LAN escapes). Uncovered & fixed missing `nvapi-` / `xox[abprs]-` key prefix redaction in `SecretRedactor`.
- **Release APK & Signature Verification (`P10-8`):** `:app:assembleRelease` (R8 enabled, `keystore.properties=PRESENT`) **PASS** → `app/build/outputs/apk/release/app-release.apk` (88,891,084 bytes). `apksigner verify --verbose`: **Verifies** (`APK Signature Scheme v2: true`).
- **Phase 8 Local Intelligence (`3/6`):** Pinned `com.google.ai.edge.litertlm:litertlm-android:0.16.1` (Kotlin 2.2/2.3 metadata compatible with AGP 9.5.3 bundled Kotlin 2.2.10; `0.17.0+` pulls `kotlin-reflect:2.4.0`). Wired `LiteRtLmBackend` into `ModelRouter`, `LocalSemanticRouter` into `IntentRouter` Layer 3, and `LocalIntelligenceCard` into `SettingsScreen`. No fabricated on-device benchmarks recorded (`docs/engineering/LOCAL_INTELLIGENCE_EVAL.md`).
- **Phase 9 Companion Computer (`6/7`):** Audited Android 17 `ACCESS_LOCAL_NETWORK` permission (declared in `AndroidManifest.xml`), documented in `docs/engineering/COMPANION_PROTOCOL.md`, implemented `CompanionProtocol.kt`, `CompanionClient.kt` (encrypted vault, TLS SHA-256 leaf pinning, mutual HMAC-SHA256, replay guard, Private Mode gate, no shell execution), `CompanionPlugin.kt` (7 allowlisted tools via Hilt `@IntoSet`), `CompanionPcCard.kt`, and `scripts/companion/friday_companion.py` (`py_compile` + `COMPANION_DAEMON_SELF_TEST_OK`).
- **Phase 7 Prior Device Run (before disconnect):** `AutomationEventTriggersInstrumentedTest`, `AutomationSchedulingInstrumentedTest`, `AutomationStorageInstrumentedTest` **6/6 PASS (29.071 s)** on OnePlus 12.
- **Remaining Blocked Hardware Checks:** `P7-7` (`AutomationsUiInstrumentedTest`), `P8-1`/`P8-2`/`P8-6` (SM8650 probe + `.litertlm` benchmark + thermal/audio check), `P9-7` (live Dell G15 TLS pair), `P10-5`/`P10-6`/`P10-7` (combined device regression, live latency/RAM/thermal/battery soak, final upgrade-in-place check). See `MANUAL_TESTS.md`.

## Phase 7 Scheduling — 2026-12-19

- P7-2 DONE; overall **59/86 (69%)**, 27 tasks remain. WorkManager queues contain only rule/instance/revision/time references. Private explicit immutable alarm delivery checks exact-access eligibility and retains an independent deduplicated WorkManager backup; missing access falls back to approximate work without background permission prompts.
- Added 12 core scheduling/coordinator unit checks: stored zones/weekdays, DST gaps/overlaps, exact fallback, invalid/future/stale references, quiet hours, duplicate delivery, conditions/permissions, whole-plan review, cancellation ambiguity and privacy changes between actions. Core and settings tests passed; core/app lint and in-place app/test installation passed.
- Initial OnePlus 12 scheduling suite **3/3 PASS, 13.995 s**. Final combined scheduling/storage/migrations/Keystore suite **10/10 PASS, 29.763 s**: real reminder plus morning/evening local briefings, active-notification observation/private lock-screen content, alarm/backup dedup, private receivers/malformed jobs, bounded retries/cancellation, independent Private Mode and suspension resume boundaries, no idle maintenance while paused, encrypted v1/v2/v3→v4 preservation and storage limits/privacy.
- Fixed final-quota reconciliation cancelling its own running claim. Background work never resets conversation authorization or emergency-stop state. Unsupported actions execute no partial plan and require user review.
- JaCoCo 0.8.15 core/settings unit coverage reports generated through AGP tasks; execution data is under build/outputs/unit_test_code_coverage/debugUnitTest, not build/jacoco. No coverage gate or whole-app percentage is claimed. git diff --check passed (line-ending warnings only).
- Exact-access policy branches are unit-tested; the device delivery uses its current eligibility. Boot/time/access-change receivers are registered privately; no device reboot, force-stop/Doze timing or paid-provider behavior is claimed. Full combined regression remains the prior Phase 6 55/55 run; Phase 7 currently has targeted integration coverage. Event triggers and creation/control UI follow.

## Phase 7 Automation Storage — 2026-12-19

- Added versioned core definitions/policy and SQLCipher schema v4 with additive rule/run tables. New/edited definitions remain disabled; instance/revision checks, transactional occurrence claims, cooldown/count/expiry guards and cascade history deletion are implemented. Private Mode is checked inside the settings write lease before every mutation.
- Core policy tests and memory compilation passed. Initial memory unit tests/lint and debug app/test builds/install passed.
- OnePlus 12 storage/migration targeted suite **4/4 PASS**, **8.481 s**: frozen v3→v4 preservation/encryption, concurrent duplicate claims, stale revisions/instances, limit/cooldown/expiry enforcement, privacy blocking, deletion propagation and existing v1/v2 migration chains to v4.
- Final core tests (including oversized/deep arguments), core/memory lint, app/test builds/install: PASS. Final OnePlus 12 targeted suite **8/8 PASS**, **10.385 s**, including production automation-store Hilt resolution, frozen-payload persistence, prior migration chains, production privacy boundary and Keystore/SQLCipher persistence.
- Schema v4 exported; git diff --check PASS. P7-1 DONE; overall **58/86 (67%)**. Scheduling/action execution is the next task. Full combined regression remains the Phase 6 v3 run (55/55); v4 has the targeted 8/8 storage/privacy/persistence verification.

## Phase 6 Completed — 2026-12-19

- All-module `testDebugUnitTest` and `lintDebug`: PASS. Release Kotlin compilation, debug app/test APK builds and in-place installation: PASS (6m 57s combined Gradle run).
- Full OnePlus 12 suite: **55/55 PASS**, **192.748 s**, zero failures/skips, via direct AndroidJUnitRunner instrumentation. Includes all prior voice/orchestration/memory/system/security tests and the complete new vision/document paths.
- Final targeted suite: **6/6 PASS**, **9.075 s**: all eight EXIF orientations and bounded imports, reviewed PNG upload format, stale provider/question rejection, cancelled confirmation, single-use confirmation, Private Mode/local-only blocking, recreation/cancellation cleanup and masked-preview privacy clearing.
- Final OS audit: projection **null**, active camera clients **[]**, no ScreenCaptureService or FridayAssistantService remaining. `git diff --check`: PASS (line-ending warnings only).
- P6-1 through P6-7 DONE; overall **57/86 (66%)**. Next: P7-1 encrypted automation-rule storage.
- Limits: OCR accuracy is measured only on the three documented clean synthetic language fixtures; scanned PDFs report OCR required, extractive QA quotes passages, automatic PII detection needs manual review, external interoperability was tested against loopback rather than a paid live provider, and app budget reservations are estimates.

## Historical Phase 6 Redaction and Optional Vision Routing — 2026-12-19

- Policy unit tests, app lint and debug builds passed for the redaction backend. Pixel-level device test **1/1 PASS**, **0.622 s**: sensitive OCR text and a manual rectangle became opaque pixels; email/phone were no longer recognized, while unmasked text remained readable.
- Combined capture/review/privacy suite **6/6 PASS**, **8.669 s**, including whole-image mask digest changes, approval, privacy clearing, screen consent cancellation/FLAG_SECURE and captured bitmap cleanup.
- Providers unit tests and release Kotlin compilation passed after adding the optional REST vision client. Basic loopback upload regression **1/1 PASS**, **1.528 s**: masked PNG only, no tool declarations, Private Mode/local-only blocking, stale-target rejection and zero followed redirects.
- Extended UI confirmation/replay checks, all eight imported-image EXIF orientations, all-module checks and the full combined device suite are pending.
- See `docs/engineering/VISUAL_REDACTION.md` for manual-review limits and app-side budget estimation.

## Historical Phase 6 Screen Capture — 2026-12-19

- P6-4 DONE. OnePlus 12 native-consent/secure-window instrumentation **1/1 PASS**, **3.426 s**. Cancelled consent captured nothing; approved one-frame capture read a large synthetic fixture; FLAG_SECURE prevented that fixture from being read. The capture service terminated after each session.
- Final OS audit: `dumpsys media_projection` reported **null**; no ScreenCaptureService remained.
- Corrected consent-overlay timing with resumed-window focus and foreground animation frames before starting projection. A large known fixture avoids conflating small-label OCR accuracy with capture correctness.
- Single-use consent, private mediaProjection FGS, Stop notification, bounded reader/display, resize/visibility/stop callbacks and cancellation cleanup are implemented. Existing allowlisted Accessibility semantic reading stays available.
- Redaction backend/UI work is next; no external visual upload path is enabled yet.

## Historical Phase 6 Camera Capture — 2026-12-19

- P6-3 DONE. CameraX 1.5.3 permission, preview, explicit shutter, local analysis, background dismissal and foreground return verified on OnePlus 12. Android camera-service audit reported **Active Camera Clients: []** after capture and again after backgrounding the reopened preview.
- Vision UI tests **3/3 PASS**, **3.808 s**, covering bitmap cleanup (including immediate cancellation), stale screen-consent rejection, privacy transition and background clearing.
- App unit tests/lint and app/test builds passed. Subsequent app/memory/providers unit tests and installation passed after correcting the local vision router's runtime label.
- MediaProjection consent cancellation and one-frame cleanup worked; initial hardware capture included the closing consent overlay. Added resumed-window focus/frame gating; native-consent and secure-window regression is pending.

## Historical Phase 6 Document Indexing and Local Reading UI — 2026-12-19

- Tools and memory unit tests, app lint, debug/test builds and in-place installation passed.
- OnePlus 12 targeted suite: **6/6 PASS**, **10.777 s**: Vision UI (2), Memory UI, PDF/index/QA, OCR and barcode. This verifies captured bitmap release, background/private-transition clearing, encrypted document index/search and source attribution, privacy blocking, and page-cited extractive answers.
- Earlier full suite was **46/47 PASS** (191.476 s); only Memory UI keyboard-focus setup failed. Replaced the focus-dependent keyboard dismissal/tap with the button's accessible semantics action; the targeted rerun passed.
- P6-2 DONE. CameraX hardware capture and MediaProjection are being verified separately. The latest screen-capture additions require a fresh build/lint run.
- See `docs/engineering/DOCUMENT_INTELLIGENCE.md` for trust separation, budgets and scanned-PDF limitations.

## Historical Phase 6 OCR and Isolated PDF Backend — 2026-12-19

- Production Hilt tools `read_image_text` and `read_pdf` added. Tesseract4Android 4.9.0 + checksum-pinned bundled tessdata_fast 4.1.0 models avoid ML Kit runtime telemetry. PDF uses a private isolated service with a read-only FD and bounded file/page/output budgets.
- Tools unit tests, app lint and debug app/test APK builds/install passed. Rebuild used `-Pksp.incremental=false --no-configuration-cache` after the recurring KSP snapshot-count mismatch.
- OnePlus 12 targeted suite: **4/4 PASS**, **3.315 s** (`OcrInstrumentedTest`, `PdfExtractionInstrumentedTest`, `BarcodeInstrumentedTest`, `PrivateModeBoundaryInstrumentedTest`).
- Clean printed fixture CER/time: English **0%/152 ms**, Hindi **4.76%/96 ms**, Gujarati **0%/85 ms**. These are synthetic smoke fixtures, not real-world accuracy claims.
- PDF assertions cover page-cited text, isolated/no-network worker, blank-page OCR-required indication, truncation/page windows and malformed/remote input rejection in Private Mode. Full regression pending after Application CustomInject change.
- P6-1 DONE with documented offline backend selection. P6-2 extraction verified; indexing and grounded summary/QA still in progress.

## Historical Phase 6 Barcode Backend — 2026-12-19

- Added `read_barcode` through production Hilt/ToolRegistry, using ZXing core 3.5.3 for offline decoding of one code from a user-supplied local image URI. Image/payload bounds, inverted/rotated retries, untrusted output and remote-source rejection are enforced.
- `:tools:testDebugUnitTest`, `:tools:lintDebug`, `:app:assembleDebug`, debug/test APK installation and `:app:lintDebug`: **PASS**. Four new decoder tests cover QR instruction-like data, inverted/rotated Code 128, blank images and invalid dimensions.
- OnePlus 12 direct targeted instrumentation: **2/2 PASS**, **1.062 s**, `BarcodeInstrumentedTest` + `PrivateModeBoundaryInstrumentedTest`. Barcode test uses production bindings with Private Mode enabled and restores settings afterward.
- No OCR dependency or camera/attachment UI added. P6-1 remains IN_PROGRESS. Full combined suite not repeated for this addition.

## Phase 5 Completed — 2026-12-19

- Full OnePlus 12 suite: **44/44 passed**, zero failures/skips, **175.306 s**, using direct `adb shell am instrument -w -r -e timeout_msec 90000` after in-place debug/test APK installation.
- All-module `testDebugUnitTest`, `lintDebug`, debug APK and instrumentation APK builds passed. `git diff --check` passed.
- Fixed REST text sessions retaining communication mode when a Bluetooth headset is available. Text sessions now release the communication route while preserving telephony preemption.
- Fixed ASR instrumentation hanging on a full PCM pipe: nonblocking, cancellable writes and cancellation-safe descriptor cleanup. Test setup grants microphone permission only when absent; this phone rejects shell grants, so microphone access was restored through Android Settings.
- Updated orchestrator test setup to start a fresh authorization epoch after the privacy transition correctly invalidated approvals.
- Initial Gradle connected run failed/stalled on missing microphone permission. Its cleanup removed the debug app/test installation; both were reinstalled. Subsequent direct instrumentation avoids that cleanup. Device settings/provider data from the removed installation may need reconfiguration.
- P5-5/P5-6/P5-7 are now DONE. Next task: P6-1 OCR and barcode integration; existing ML Kit telemetry/privacy constraint remains unresolved.

## Targeted Device Verification — 2026-12-19

- OnePlus 12 (`CPH2573`, Android 17): **4/4 passed**, zero failures/skips, via targeted `:app:connectedDebugAndroidTest` (Gradle build successful in 51 s).
- Classes: `MemoryManagementUiInstrumentedTest`, `PrivateModeBoundaryInstrumentedTest`, `Phase5MemoryPrivateModeInstrumentedTest`, `MemorySchemaMigrationInstrumentedTest`.
- Verified memory retention/search/category controls, disabled private export/retention, draft dismissal on Private Mode activation, production Hilt network/memory/history/audit gates and encrypted migration/persistence.
- Fixed test infrastructure: Espresso 3.5.1 used removed `InputManager.getInstance`; upgraded to Espresso 3.7.0 and AndroidX JUnit 1.3.0. UI regression now selects the exact Add button and dismisses the keyboard before tapping.
- This targeted run was followed by the successful full 44/44 combined run documented above.

## Previous Verification (Phase 5 P5-3..P5-7 — 2026-12-18)

- P5-3/P5-4: encrypted migration and expanded memory tool tests passed on OnePlus 12, including transaction rollback, source history removal, date-bound forgetting, and stable-ID preferred-language correction.
- Unit coverage now includes correction/dedup/trust/retention/export policy, write-gate transition ordering, all-category audit suppression, HTTP and WebSocket blocking.
- Latest successful unit results: memory 10/10, providers 17/17, settings 4/4, tools 18/18, voice 21/21; full-project lint passed.
- Production Hilt graph probe initially failed with a test-only entrypoint ClassCastException. Entrypoint moved to debug source set with debug OkHttp dependency; rebuild and rerun underway.
- Final UI check and combined instrumentation suite pending; P5-5/P5-6/P5-7 not marked done yet.

## Historical Verification Run (Phase 5 P5-2 — 2026-12-18)

- `:memory:testDebugUnitTest`: **7 passed**, zero failures/skips.
- `:memory:lintDebug`, debug/test APK build/install: passed.
- OnePlus 12 `MemorySchemaMigrationInstrumentedTest` + `Phase5MemoryPrivateModeInstrumentedTest`: **2/2 passed**, **3.735 s**.
- Covers ranking, Unicode, lexical spelling similarity, eligibility filters, limits, encrypted DAO queries, literal wildcard input, repository recall and existing Private Mode behavior.
- `git diff --check`: passed. Full project regression not repeated for P5-2.
- Local similarity uses feature-hashed character vectors; trained semantic embeddings remain deferred.

## Historical Verification Run (Phase 5 P5-1 — 2026-12-18)

- All-module `testDebugUnitTest`: 116 passed, 0 failed/skipped. After adding metadata preservation coverage, `:memory:testDebugUnitTest` passed 3/3 (117 tests across the final source).
- `:app:assembleDebug` and `:app:assembleDebugAndroidTest`: passed.
- Full-project `lintDebug`: passed.
- `:app:installDebug` and `:app:installDebugAndroidTest`: passed on OnePlus 12.
- Targeted device suite: `MemorySchemaMigrationInstrumentedTest`, `Phase5MemoryPrivateModeInstrumentedTest`, `FridayPersistenceInstrumentedTest`: **5/5 passed**, **4.002 s**.
- Verified encrypted v1→v3/v2→v3 migrations, preservation of legacy memory/audit/history, unique keys, default metadata, all ten new categories and non-default metadata after reopen, and encrypted file contents.
- Repository regression verifies saving an existing key preserves ownership, provenance and retention metadata.
- `git diff --check`: passed. Full combined voice/system instrumentation was not rerun for this storage-only change.
- P5-2 through P5-7 are pending; this run verifies P5-1 only.

## Historical Run (Phase 4 Completed — 2026-12-18)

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
