# Friday Assistant — Master Implementation Plan

**Authoritative Specification:** [MASTER_IMPLEMENTATION.md](MASTER_IMPLEMENTATION.md)
**Master Tracker:** [TASK_TRACKER.md](TASK_TRACKER.md)
**Engineering Docs:** `docs/engineering/`
**Branch:** `impl/master-transformation`

---

## Execution Strategy & Dependency Order

1. **Preserve Working Foundations:** Keep existing 10-module layout (`:app`, `:core`, `:settings`, `:memory`, `:wake`, `:voice`, `:providers`, `:tools`, `:automation`, `:plugins`), Hilt DI, Android Keystore AES-256-GCM vault, SQLCipher DB, `ConfirmationPolicy`, `ScreenControlPolicy`, `SecretRedactor`, and `sherpa-onnx` wake/VAD assets.
2. **Enforce Single Source of Truth:** Consolidate scattered conversation, audio, routing, and task state into clean domain contracts without introducing duplicate orchestrators.
3. **Verify Every Change Incrementally:** Follow `Analyze → Implement → Build → Test → Verify → Mark DONE → Continue` with real Gradle builds, unit tests, lint, and OnePlus 12 instrumentation.

---

## Milestone Dependency Graph

```text
[Phase 0: Audit & Baseline] (DONE)
         │
         ├──► [Overnight Orchestrator (Codex Primary + Antigravity Fallback)]
         │
         ▼
[Phase 1 (Priority 0): Voice Reliability, Mic Ownership, Quiet Speech, Metadata, Lint, Test Isolation]
         │
         ▼
[Phase 2: Unified Conversation Engine, Authoritative VoiceState, Streaming ASR/TTS, Barge-In, BT/Telephony]
         │
         ▼
[Phase 3: Intelligence Orchestration (IntentRouter, CapabilityRegistry, TaskPlanner, Verifier, Auth, ModelRouter)]
         │
         ├──► [Phase 4: Android & App Control (SAF Files, Email, Semantic Screen, OxygenOS)]
         ├──► [Phase 5: Memory & Personalization (v3 Schema, Hybrid Retrieval, Corrections, Private Mode)]
         └──► [Phase 6: Vision & Document Intelligence (OCR, PDF, CameraX, MediaProjection, Redaction)]
                   │
                   ▼
             [Phase 7: Proactive Automation & Scheduling]
                   │
                   ▼
             [Phase 8: Local Intelligence (SM8650 Probe, LiteRT-LM / llama.cpp Benchmarks, ResourceGovernor)]
                   │
                   ▼
             [Phase 9: Companion Computer (OnePlus 12 ↔ Dell G15 Protocol + ANDROID 17 LAN Permission)]
                   │
                   ▼
             [Phase 10: Production Hardening, Control Center UI, 100-Scenario Eval, Release Verification]
```

---

## Detailed Phase Breakdown

### 1. Overnight Autonomous Orchestrator (`scripts/orchestrator/`)
- **Primary:** `codex.exe exec -s workspace-write --approve-for-me -C <repo> --json`
- **Fallback:** `agy.exe -p <prompt> --mode accept-edits --output-format json`
- **Single-Writer Guarantee:** File lock `.orchestrator/repo.lock` holding PID, agent name, timestamp, and heartbeat; stale-lock reclamation only when PID is dead.
- **Quota & Limit Handling:** Detect Codex rate-limit/usage exhaustion patterns -> immediately record handoff in `.orchestrator/state.json` and switch to Antigravity; if Antigravity hits usage limit (checking `agy.exe usage` reset time or CLI error), sleep with bounded backoff until reset time + jitter, then resume Codex first.
- **Safety:** Never `git push`, never modify `keystore.properties`/`*.jks`, never `adb uninstall`/`pm clear`, max bounded retries per task before marking `[!]` (`BLOCKED`) or rotating to next unblocked dependency.

### 2. Phase 1 — Priority 0 Voice & Baseline Stabilization
- **Wake Lock & SpeechWake Bug (`FridayAssistantService`):** Remove indefinite `PARTIAL_WAKE_LOCK` + continuous `SpeechRecognizer` loop (`startSpeechWake`) in favor of `SherpaWakeWordEngine` KWS + Silero VAD gating (and if `"Atomic"` phrase is selected, either train/phoneme-map KWS or bounded manual/VAD-gated recognition — never untimed wakelock + infinite `SpeechRecognizer` loop per §8.4).
- **Audio Session & Mic Ownership (`:voice`, `:wake`):** Introduce `AudioSessionManager` with monotonic `sessionId`, `AtomicReference` ownership lease, non-blocking `stop()` that calls `AudioRecord.stop()` before joining capture job outside the lifecycle mutex with `withTimeoutOrNull`, `ERROR_DEAD_OBJECT` auto-recreate with backoff, and stale-callback filtering.
- **Quiet Speech Pipeline (`SpeechInputGain` / `AudioCapturePipeline`):** Adaptive noise floor tracker (exponential percentile/minimum tracker during non-speech), SNR-gated gain (only amplify when speech/SNR above noise floor), soft tanh/knee limiter preventing hard digital clipping, clipping counter, 400–600 ms ring pre-roll buffer, and `AudioRecordingConfiguration.isClientSilenced` warning banner + diagnostics.
- **Gemini Metadata (`:providers`):** Audit `OpenAiCompatibleTextProvider`, `GeminiLiveCodec`, and any future native Gemini REST client so `thought_signature` / `extra_content` is preserved losslessly across streaming deltas, multi-tool calls, assistant turns, and failover/retries.
- **Lint Fixes (`:tools`, `:plugins`, `:app`):** Fix `MissingPermission` in `CallContactTool.kt` (explicit permission check before `telecom.placeCall` + safe `ACTION_DIAL` fallback) & `BuiltInPlugins.kt`, and fix `NonObservableLocale` in `HistoryScreen.kt` & `MemoryScreen.kt` using `LocalLocale.current.platformLocale`.
- **Instrumentation Determinism:** Ensure wake/voice tests reset or isolate `wakePhrase = "Hey Friday"`, stop `FridayAssistantService` and active `LiveAsrSession` in `@Before`/`@After` (no reliance on prior device DataStore state!), and make `diagnoseLiveMicAndSpeechRecognizerOnDevice` & `Phase4WakeSystemInstrumentedTest` pass reliably in any order and alongside `PhaseSSpikeInstrumentedTest`.

### 3. Phase 2 — Unified Conversation Engine
- Formal `VoiceState` enum/sealed hierarchy (`DISABLED`, `STANDBY`, `ACTIVATING`, `LISTENING`, `UNDERSTANDING`, `EXECUTING`, `CONFIRMING`, `SPEAKING`, `INTERRUPTING`, `RECOVERING`) plus decoupled `AudioCaptureState`, `PlaybackState`, and `ActiveTaskSummary`.
- Refactor `VoiceConversationController` into focused collaborators (`SessionCoordinator`, `SpeechInputEngine`, `SpeechOutputEngine`, `BargeInDetector`).
- Benchmark `Sherpa-ONNX` streaming ASR vs `AiAi` vs provider streaming across `en-IN`, `hi-IN`, `gu-IN`, Hinglish, Gujarati-English; keep 300–750 ms pre-roll feeding ASR/provider so words right after `"Hey Friday"` are captured.
- Protocol-aware barge-in: Gemini Live interrupt / OpenAI `response.cancel` + `AudioTrack.pause()+flush()` <= 250 ms; TTS reference suppression so Friday never self-triggers.
- Telephony `AudioManager.OnModeChangedListener` + Bluetooth SCO/BLE `AudioDeviceCallback` hot-swap recovery.

### 4. Phase 3 — Intelligence Orchestration
- `ConversationOrchestrator` + `IntentRouter` (Layers 1–4) + `CapabilityRegistry` + `TaskPlanner` (`AgentTask` / `TaskStep` DAG) + `TaskExecutor` + `ObservationEngine` + `ResultVerifier` + `RecoveryCoordinator` + `AuthorizationEngine` (`BiometricPrompt` + action-bound token digest/revision/expiry) + `ModelRouter` (circuit breaker, per-route selection, token/cost budget).

### 5. Phases 4–10
- **Phase 4:** SAF `FileManagerTool`, email OAuth/draft/send verification, calendar conflict detection, semantic `ScreenAutomationEngine` v2, OxygenOS 17 battery/standby UX.
- **Phase 5:** Room/SQLCipher `MIGRATION_2_3` (`MemoryRecord` categories, embeddings blob/table, task/procedural memory), hybrid search + consolidation/supersession, Private Mode strict boundary.
- **Phase 6:** CameraX, one-frame `MediaProjection`, allowlisted Accessibility semantic capture, offline Tesseract en/hi/gu + ZXing (ML Kit evaluated but not initialized), isolated PDF extraction and encrypted document indexing/extractive QA, masked-image review before explicitly confirmed REST vision questions. See `docs/engineering/OCR_EVALUATION.md`, `DOCUMENT_INTELLIGENCE.md`, `VISUAL_CAPTURE.md` and `VISUAL_REDACTION.md` for measured coverage and limitations.
- **Phase 7:** `AutomationRule` SQLCipher store, WorkManager + `AlarmManager`, triggers (`morning briefing`, `low battery`, `Wi-Fi/BT`, `PDF`, `Good night`), NL rule builder, dedup/cooldown/quiet hours.
- **Phase 8:** SM8650 CPU/GPU/NPU probe, LiteRT-LM / `llama.cpp` / ONNX Runtime benchmark, `ResourceGovernor`, local intent/memory offline fallback.
- **Phase 9:** Android 17 `ACCESS_LOCAL_NETWORK`, mutual-auth TLS companion protocol, Dell G15 allowlisted daemon, UI pairing.
- **Phase 10:** Control Center UI polish (`Home`, `Conversation`, `Task Center`, `Memory`, `Automations`, `Intelligence Settings`, `Diagnostics`), 100-scenario eval harness, full OnePlus 12 regression + battery/thermal soak + signed release APK.
