# Friday Assistant — Master Task Tracker

**Branch:** `impl/master-transformation` (base `master` @ `4aa04f4`, baseline commit `75c4dde`)
**Target Device:** OnePlus 12 (`CPH2573`, Snapdragon 8 Gen 3 / `SM8650`, Android 17 / SDK 37, OxygenOS `CPH2573_17.0.0.100(EX01)`, 11.48 GB RAM)
**Lifecycle:** `Analyze → Implement → Build → Test → Verify → Mark DONE → Continue`
**Last Updated:** 2026-12-18

---

## Overall Progress Summary

| Phase | Scope | Completed | Total | % Complete | Status |
|---|---|---:|---:|---:|---|
| **Phase 0** | Audit, Git Checkpoint, Device Inspection & Baseline Docs | 7 | 7 | 100% | DONE |
| **Orchestrator** | Codex Primary + Antigravity Fallback Overnight Runner & Tests | 5 | 5 | 100% | DONE |
| **Phase 1 (P0)** | Voice Reliability, Mic Ownership, Quiet Speech, Gemini Metadata, Test Stability & Lint | 8 | 8 | 100% | DONE |
| **Phase 2** | Unified Conversation Engine, Streaming ASR/TTS, Barge-In, Multilingual, BT/Telephony | 8 | 8 | 100% | DONE |
| **Phase 3** | Centralized Intelligence Orchestrator, Intent Router, Planner, Auth, Verifier & Replanning | 8 | 8 | 100% | DONE |
| **Phase 4** | Expanded Android & Application Control, OxygenOS Reliability & File/Email/System Flows | 7 | 7 | 100% | DONE |
| **Phase 5** | Personal Memory Upgrade, Hybrid Retrieval, Corrections, Task/Procedural Memory & Private Mode | 0 | 7 | 0% | IN_PROGRESS |
| **Phase 6** | Vision, OCR (Latin/Devanagari/Gujarati), CameraX, MediaProjection & Document Intelligence | 0 | 7 | 0% | TODO |
| **Phase 7** | Proactive Intelligence, Event-Driven Automations, WorkManager/Alarms & Briefings | 0 | 7 | 0% | TODO |
| **Phase 8** | Local Intelligence Benchmarks (SM8650 CPU/GPU/NPU) & Resource-Aware Model Routing | 0 | 6 | 0% | TODO |
| **Phase 9** | Companion Computer (OnePlus 12 ↔ Dell G15) Secure Pairing & Capability Protocol | 0 | 7 | 0% | TODO |
| **Phase 10** | Production Hardening, 100-Scenario Eval Harness, Battery/Thermal Soak & Signed Release | 0 | 9 | 0% | TODO |
| **TOTAL** | **All Phases (0–10 + Orchestrator)** | **43** | **86** | **50%** | **IN_PROGRESS** |

> **Rule:** Mark a task `[x]` (`DONE`) **only** after code + build + test/device verification pass cleanly. Mark `[!]` (`BLOCKED`) if human action or unavailable hardware prevents completion, and continue independent tasks.

---

## Phase 0 — Audit and Reproducibility (`7/7` — `100%`)
- [x] **P0-1:** Complete repository audit across all 10 modules, manifests, builds, assets, services, DB, security, and tests. (`DONE`)
- [x] **P0-2:** Preserve `master` (`4aa04f4`) and create `impl/master-transformation` checkpoint (`75c4dde`) preserving pre-existing work and excluding credentials/keystores. (`DONE`)
- [x] **P0-3:** Inspect connected OnePlus 12 (`CPH2573`) read-only via ADB (`getprop`, `meminfo`, `package`, `services`, `audio`, `accessibility`, `power`, `thermalservice`, `deviceidle`). (`DONE`)
- [x] **P0-4:** Run fresh baseline unit tests (`testDebugUnitTest`: 29 suites, 79/79 passed). (`DONE`)
- [x] **P0-5:** Run fresh baseline `:app:assembleDebug` (PASSED) and `lintDebug --continue` (6 errors across `:tools`, `:plugins`, `:app`). (`DONE`)
- [x] **P0-6:** Run fresh baseline instrumented tests on OnePlus 12 (`PhaseSSpikeInstrumentedTest` 3/3 passed; Phases 1–8 non-spike 23/26 passed, 3 baseline failures captured). (`DONE`)
- [x] **P0-7:** Create `TASK_TRACKER.md`, `IMPLEMENTATION_PLAN.md`, `TEST_REPORT.md`, update `PROGRESS.md`, and author `docs/engineering/*` baseline suite. (`DONE`)

---

## Overnight Orchestrator — Codex Primary + Antigravity Fallback (`5/5` — `100%`)
- [x] **ORCH-1:** Implement `scripts/orchestrator/overnight_orchestrator.ps1` with single-writer `.orchestrator/repo.lock` (PID + stale-lock cleanup), Git clean/checkpoint safety, and bounded retries. (`DONE`)
- [x] **ORCH-2:** Implement Codex CLI primary runner (`codex.exe exec -s workspace-write --approve-for-me -C <repo> --json`) with quota/rate-limit error detection and JSON/output capture. (`DONE`)
- [x] **ORCH-3:** Implement automatic handoff to Google Antigravity CLI (`agy.exe -p ... --mode accept-edits --output-format json`) reading shared `TASK_TRACKER.md`/`PROGRESS.md`/`IMPLEMENTATION_PLAN.md`. (`DONE`)
- [x] **ORCH-4:** Implement dual-limit cooldown/wait loop (polling `agy.exe usage` reset timestamps / Codex availability) and safe resume without losing unfinished work. (`DONE`)
- [x] **ORCH-5:** Test orchestrator end-to-end (lock exclusivity + stale-lock recovery, quota detection, Codex→Antigravity handoff preserving unfinished edits + checkpointing, live CLI probe, and real-repo dry-run). (`DONE`)

---

## Phase 1 (Priority 0) — Voice Reliability & Baseline Defect Fixes (`8/8` — `100%`)
- [x] **P1-1:** Eliminate `Friday:AtomicWake` endless `PARTIAL_WAKE_LOCK` + continuous `SpeechRecognizer` loop; keep standby lightweight and wakelock-bounded. (`DONE`)
- [x] **P1-2:** Implement deterministic microphone ownership (`AudioSessionManager`) with unique session IDs, non-deadlocking bounded shutdown (fix `SherpaWakeWordEngine` mutex+join & `MicrophonePcmSource` blocking `AudioRecord.read`), `ERROR_DEAD_OBJECT` recovery, and stale-callback dropping. (`DONE`)
- [x] **P1-3:** Upgrade `SpeechInputGain` / audio capture diagnostics: adaptive noise-floor estimation, SNR gating, soft limiter, clipping detection, pre-roll ring buffer, route-aware calibration, and `isClientSilenced` UI/controller surfacing. (`DONE`)
- [x] **P1-4:** Audit & harden Gemini function-call `thought_signature` / `extra_content` preservation across streaming/non-streaming OpenAI-compatible and native Gemini Live protocols with sanitized regression fixtures. (`DONE`)
- [x] **P1-5:** Fix baseline lint errors (`CallContactTool` `[MissingPermission]`, `BuiltInPlugins` `[MissingPermission]`, `HistoryScreen`/`MemoryScreen` `[NonObservableLocale]`) so full `lintDebug` passes across all 10 modules. (`DONE`)
- [x] **P1-6:** Fix instrumentation isolation & baseline failures (`diagnoseLiveMicAndSpeechRecognizerOnDevice`, `wakeCaptureContinuesWhenActivityIsBackgrounded`, `wakeFgsStartsCapturesBenchmarkHandoverAndRespectsBatteryModesAndStop`, and combined `PhaseSSpike` handover race). (`DONE`)
- [x] **P1-7:** Harden Accessibility & Wake-service recovery across upgrades, process recreation, permission revocation, and `BOOT_COMPLETED` / user-visible resume guidance. (`DONE`)
- [x] **P1-8:** Verify 50–100 consecutive mic/wake handovers, cancellations, and combined instrumented suite in varied order on OnePlus 12 without deadlock or resource leaks. (`DONE`)

---

## Phase 2 — Unified Conversation Engine (`8/8` — `100%`)
- [x] **P2-1:** Implement authoritative `VoiceState` machine (`Disabled`, `Standby`, `Activating`, `Listening`, `Understanding`, `Executing`, `Confirming`, `Speaking`, `Interrupting`, `Recovering`) with session/turn IDs and stale-event dropping. (`DONE`)
- [x] **P2-2:** Decompose monolithic `VoiceConversationController` into clean coordinated components (`SessionCoordinator`, `AudioSessionManager`, `WakeCoordinator`, `SpeechInputEngine`, `SpeechOutputEngine`, `AudioRoutingMonitor`, `ConversationContextTracker`). (`DONE`)
- [x] **P2-3:** Evaluate and integrate streaming on-device/offline multilingual ASR options (`MultilingualAsrRouter`, `SherpaStreamingAsrEngine`, `OnDeviceAsrProbe`) and publish per-language report (`docs/engineering/ASR_LANGUAGE_REPORT.md`). (`DONE`)
- [x] **P2-4:** Improve speech endpoint detection (`SpeechEndpointDetector`) and 300–750 ms pre-roll continuity (`WakeCoordinator` + `WakePhrasePrefixStripper`) so speech immediately after wake phrases (`Hey Friday ...`) is never clipped. (`DONE`)
- [x] **P2-5:** Harden full-duplex barge-in across hardware AEC + Silero VAD + TTS reference awareness (`BargeInDetector`, `CommunicationAudioProbe`), protocol-specific stream cancellation, and immediate `AudioTrack` flush (`8ms <= 250ms`). (`DONE`)
- [x] **P2-6:** Implement incremental phrase-level TTS streaming (`SpeechClauseSplitter`, `SpeechOutputEngine`) + configurable voice/speed/pitch/pause/tone/personality/humour settings. (`DONE`)
- [x] **P2-7:** Implement multi-turn conversational continuity (`ConversationContextTracker`): adaptive windows, reference resolution (`"him"`, `"the second one"`, `"tomorrow"`), mid-utterance corrections, and silent-turn handling. (`DONE`)
- [x] **P2-8:** Verify Bluetooth SCO/BLE headset connect/disconnect transitions and incoming telephony `MODE_IN_CALL`/`MODE_RINGTONE` preemption & safe recovery on OnePlus 12 (`AudioRoutingMonitor`, `SessionCoordinator`, `Phase2VoiceEngineInstrumentedTest`). (`DONE`)

---

## Phase 3 — Intelligence Orchestration (`8/8` — `100%`)
- [x] **P3-1:** Centralize layered `IntentRouter` (Layer 1 Immediate Control, Layer 2 Local Deterministic Fast Path, Layer 3 Local Semantic/Entity/Memory, Layer 4 Complex Reasoning). (`DONE`)
- [x] **P3-2:** Implement central `CapabilityRegistry` metadata contract (permissions, app dependencies, schemas, risk, offline flag, verification & fallback strategy) unifying local tools, plugins, and MCP tools. (`DONE`)
- [x] **P3-3:** Implement typed `AgentTask` / `TaskStep` DAG planner (`TaskPlanner`) and `TaskExecutor` supporting dependencies, deadlines, idempotency keys, and concurrent safe execution. (`DONE`)
- [x] **P3-4:** Implement `ConversationOrchestrator` closed-loop lifecycle (`Understand → Plan → Validate → Authorize → Observe → Execute → Observe → Verify → Recover/Complete`). (`DONE`)
- [x] **P3-5:** Implement `ObservationEngine` and `ResultVerifier` enforcing externally observable outcome evidence (never claiming "sent"/"created" from unverified tool return). (`DONE`)
- [x] **P3-6:** Strengthen `AuthorizationEngine` (`ConfirmationPolicy` + task ID/revision/recipient/digest/expiration binding + `BiometricPrompt` gating for sensitive/critical actions). (`DONE`)
- [x] **P3-7:** Implement live task revision & dynamic replanning (`RecoveryCoordinator` error taxonomy, bounded retries/replans, ambiguous outcome reconciliation, emergency stop invalidating approvals). (`DONE`)
- [x] **P3-8:** Build capability-driven `ModelRouter` with per-route provider selection, health checks, circuit breakers, token/cost accounting, spending limits, and strict local-to-cloud privacy boundary. (`DONE`)

---

## Phase 4 — Android & Application Control (`7/7` — `100%`)
- [x] **P4-1:** Expand device & system tools (connectivity status/settings intents, display/brightness, battery/storage/diagnostics, contacts disambiguation, calendar conflict detection, sharing). (`DONE`)
- [x] **P4-2:** Implement full Storage Access Framework / MediaStore file management (`search`, `open`, `copy`, `rename`, `organize`, confirmed `delete` + PDF discovery for workflows like "find PDF downloaded yesterday"). (`DONE`)
- [x] **P4-3:** Upgrade email & communication workflows (authorized Gmail/OAuth or intent draft/attach/send separation + WhatsApp/SMS/Call confirmation binding). (`DONE`)
- [x] **P4-4:** Enhance `NotificationStore` / `NotificationExtractor` prioritization, grouping, summarization, dismissal, and action-bound `RemoteInput` verification. (`DONE`)
- [x] **P4-5:** Upgrade `ScreenAutomationEngine` to semantic-selector-first observation loop (package/window/resId/role/bounds reacquisition, no fixed sleeps, unexpected-screen halt, compatibility matrix). (`DONE`)
- [x] **P4-6:** Harden default assistant (`VoiceInteractionService`/`Session`), QS Tile, AppWidget, recognition service, and OxygenOS 17 battery/standby resilience. (`DONE`)
- [x] **P4-7:** Verify expanded Android & app capabilities via unit tests, UI/integration tests, and OnePlus 12 tests. (`DONE`)

---

## Phase 5 — Personal Memory & Contextual Intelligence (`0/7` — `0%`)
- [ ] **P5-1:** Upgrade encrypted Room/SQLCipher schema (`MIGRATION_2_3` with automated migration tests) supporting categories (Working, Episodic, Semantic, Profile, Relationship, Task, Procedural, Habit, Document, Cross-device) and full metadata. (`TODO`)
- [ ] **P5-2:** Implement hybrid memory retrieval (exact, entity, FTS/keyword, bounded local embeddings/similarity, recency/relevance/importance scoring, sensitivity filtering). (`TODO`)
- [ ] **P5-3:** Implement duplicate detection, contradiction resolution, user corrections (`"Update my preferred language"`), fact supersession, confidence thresholds, and expiration. (`TODO`)
- [ ] **P5-4:** Implement complete deletion propagation across source records, summaries, FTS/vector indexes, and sync queues (`"Forget what I told you yesterday"`). (`TODO`)
- [ ] **P5-5:** Enforce Private Mode across every infrastructure boundary (zero persistent conversation/memory/transcript writes, zero cloud calls, zero sync, clear temp context on exit). (`TODO`)
- [ ] **P5-6:** Expose Memory management UI (search, category filter, source attribution, edit, delete, redacted export, retention & learning preferences). (`TODO`)
- [ ] **P5-7:** Verify memory migrations, hybrid retrieval, correction/deletion, and Private Mode isolation in unit + instrumented tests. (`TODO`)

---

## Phase 6 — Vision & Document Intelligence (`0/7` — `0%`)
- [ ] **P6-1:** Evaluate and integrate on-device OCR (ML Kit Text Recognition v2 Latin+Devanagari + Gujarati OCR evaluation) and QR/barcode scanning. (`TODO`)
- [ ] **P6-2:** Implement PDF & document text extraction, indexing, summarization, and grounded QA (`PdfRenderer` / PDF text extraction + Document memory). (`TODO`)
- [ ] **P6-3:** Implement explicit user-authorized CameraX visual capture & analysis session (no passive background capture). (`TODO`)
- [ ] **P6-4:** Implement compliant `MediaProjection` + Accessibility semantic screen capture lifecycle (Android 14–17 termination callbacks, secure-window respect). (`TODO`)
- [ ] **P6-5:** Implement on-device sensitive-region / PII redaction before permitted external multimodal model routing. (`TODO`)
- [ ] **P6-6:** Wire multimodal routing & UI surfaces (attach image/PDF, camera sheet, grounded citations, error/form troubleshooting). (`TODO`)
- [ ] **P6-7:** Verify vision/OCR/PDF workflows on OnePlus 12 with unit + instrumented tests. (`TODO`)

---

## Phase 7 — Proactive Assistance & Automation (`0/7` — `0%`)
- [ ] **P7-1:** Design and persist structured `AutomationRule` schema in SQLCipher (`trigger`, `conditions`, `actions`, `permissions`, `quietHours`, `cooldown`, `maxExecutions`, `expiration`, `history`). (`TODO`)
- [ ] **P7-2:** Implement WorkManager workers + `AlarmManager` exact-alarm eligibility handling for morning/end-of-day briefings, reminders, and recurring routines. (`TODO`)
- [ ] **P7-3:** Implement event/contextual triggers (battery `<20%`, Wi-Fi/BT device transitions, calendar conflicts/meetings, downloaded PDF availability, `"Good night, Friday"` routine). (`TODO`)
- [ ] **P7-4:** Implement duplicate-trigger suppression, cooldowns, quiet hours, loop prevention, missed-event reconciliation, and TZ/DST safety. (`TODO`)
- [ ] **P7-5:** Implement natural-language workflow parser + structured preview & confirmation before activating automations. (`TODO`)
- [ ] **P7-6:** Build Automations UI screen (NL creation, preview, enable/pause/delete, execution history, emergency stop suspension). (`TODO`)
- [ ] **P7-7:** Verify rule scheduling, cooldown/dedup, and UI controls via unit + instrumented tests. (`TODO`)

---

## Phase 8 — Local Intelligence (`0/6` — `0%`)
- [ ] **P8-1:** Probe Snapdragon 8 Gen 3 (`SM8650`) CPU, GPU (Vulkan/OpenCL), and NPU/HTP runtime compatibility on OnePlus 12 (`DeviceCapabilityProbe`). (`TODO`)
- [ ] **P8-2:** Benchmark candidate local runtimes/models (LiteRT-LM / `llama.cpp` / ONNX Runtime Mobile, 0.5B–1.5B router + 2B–4B planner) for TTFT, tok/s, PSS, thermal, and audio impact. (`TODO`)
- [ ] **P8-3:** Integrate selected local inference backend behind `ModelRouter` with explicit model management and `ResourceGovernor` lifecycle (auto-unload on idle/thermal/low-mem). (`TODO`)
- [ ] **P8-4:** Upgrade Layer 3 local semantic intent/entity routing and offline memory QA using verified local inference. (`TODO`)
- [ ] **P8-5:** Implement Intelligence Settings local model management UI (download/import, active route binding, memory/battery trade-off controls). (`TODO`)
- [ ] **P8-6:** Verify zero-network local routing, thermal throttling backoff, and audio non-interference on OnePlus 12. (`TODO`)

---

## Phase 9 — Companion Computer (`OnePlus 12 ↔ Dell G15`) (`0/7` — `0%`)
- [ ] **P9-1:** Audit Android 17 `ACCESS_LOCAL_NETWORK` permission & LAN discovery requirements (`NsdManager` / mDNS + TLS). (`TODO`)
- [ ] **P9-2:** Design capability-based authenticated companion protocol (explicit QR/PIN pairing, per-device keys, mutual auth, replay nonces, expiration, revocation — NO unrestricted remote shell). (`TODO`)
- [ ] **P9-3:** Implement Android companion client (`:companion` or `:plugins` extension) with encrypted transport, path validation, file SHA-256 verification, and audit logging. (`TODO`)
- [ ] **P9-4:** Implement lightweight Dell G15 companion daemon (Python/Node/Go/Rust or PowerShell/Python service with explicit allowlisted apps, registered project tasks, WOL, status, screenshot, file transfer, confirmed shutdown). (`TODO`)
- [ ] **P9-5:** Integrate companion tools into `CapabilityRegistry` & `AuthorizationEngine` (confirmation for shutdown/task execution; offline graceful fallback). (`TODO`)
- [ ] **P9-6:** Build Companion PC pairing & management UI in Settings / Home / Diagnostics. (`TODO`)
- [ ] **P9-7:** Verify protocol security, replay protection, disconnection recovery via unit/loopback tests (and live Dell G15 test if reachable, or mark physical pair `BLOCKED` if remote/unreachable). (`TODO`)

---

## Phase 10 — Production Hardening, UI Polish & Evaluation (`0/9` — `0%`)
- [ ] **P10-1:** Upgrade Application UI/UX across all §22 control-center surfaces (`Home`, `Conversation`, `Task Center`, `Memory`, `Automations`, `Intelligence Settings`, `Diagnostics` separated from plain-English UI). (`TODO`)
- [ ] **P10-2:** Implement full structured observability (`TraceId`, `SessionId`, `TurnId`, `TaskId`, `Revision`, monotonic stage timeline, privacy-safe opt-in redacted export) & `ResourceGovernor` operating modes. (`TODO`)
- [ ] **P10-3:** Build 100-scenario state-based Autonomous Task Evaluation Harness (20 basic, 15 NL, 15 multi-step, 10 interruptions, 10 memory/refs, 10 recovery, 10 app, 10 security) + Voice Eval runner. (`TODO`)
- [ ] **P10-4:** Expand Security Regression suite covering all §25.6 attack invariants (0 unauthorized sensitive accepts, 0 private cloud sends, 0 secret leaks, 0 duplicate committed retries). (`TODO`)
- [ ] **P10-5:** Run full regression (`testDebugUnitTest`, `lintDebug`, combined `connectedDebugAndroidTest` on OnePlus 12) with 100% deterministic pass rate. (`TODO`)
- [ ] **P10-6:** Measure latency (`p50`/`p90`/`p95`/worst), RAM, thermal, and standby battery on OnePlus 12 and verify against §21 targets. (`TODO`)
- [ ] **P10-7:** Verify Room DB migrations (`v1 → v2 → v3...`) and upgrade-in-place continuity without data loss. (`TODO`)
- [ ] **P10-8:** Build & verify R8-optimized signed release APK (`:app:assembleRelease`, `apksigner verify`) if `keystore.properties` is configured and verified safe. (`TODO`)
- [ ] **P10-9:** Complete final engineering report, `docs/engineering/*`, `MANUAL_TESTS.md`, and clean Git checkpoint. (`TODO`)
