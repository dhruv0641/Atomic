# Engineering Decision Records

## ADR-001: Preserve `master` & Execute on `impl/master-transformation`
- **Problem:** Repository had 21 uncommitted/untracked changes plus `MASTER_IMPLEMENTATION.md` on `master`.
- **Alternatives Evaluated:** (a) Work directly on `master`; (b) Reset working tree; (c) Commit pre-existing work to a dedicated implementation branch keeping `master` clean.
- **Selected Approach:** Created `impl/master-transformation` from `master` (`4aa04f4`) and recorded checkpoint `75c4dde` excluding `.idea/` and keystores.
- **Trade-offs / Rollback:** `git checkout master` restores exact untouched baseline instantaneously.

## ADR-002: Preserve Debug Signing & App Data Across Device Test Cycles
- **Problem:** Connected OnePlus 12 has an installed debug-signed `com.friday.assistant` (`SHA-256: 365df7b8...`) with live user settings and granted `RECORD_AUDIO`.
- **Selected Approach:** Always deploy with `:app:installDebug` / `adb install -r`; never run `adb uninstall` or `pm clear` during development/testing unless explicitly authorized by user for release testing.
- **Trade-offs:** Instrumentation tests must restore or isolate any settings/DB state they touch without relying on cleared DataStore.

## ADR-003: Single-Writer Overnight Orchestrator (Codex Primary → Antigravity Fallback)
- **Problem:** Unattended multi-hour autonomous execution requires using Codex CLI until quota exhaustion, then seamlessly handing off to Antigravity CLI without concurrent file corruption or lost state.
- **Selected Approach:** PowerShell orchestrator holding `.orchestrator/repo.lock` (PID + liveness check), dispatching 1 bounded task per invocation against shared `TASK_TRACKER.md`/`PROGRESS.md`, committing local Git checkpoints only on verified passes, and polling quota reset windows when both CLIs hit usage limits.
- **Trade-offs:** Slightly more inter-invocation prompt startup overhead (~5–10s), in exchange for strict single-writer safety and full session recovery.

## ADR-004: Replace `Friday:AtomicWake` SpeechRecognizer Loop with Sherpa-ONNX ARPAbet Variants + Priming
- **Problem:** Continuous `SpeechRecognizer` standby for `"Atomic"` held an indefinite `PARTIAL_WAKE_LOCK` (`1h11m+`) and stalled mic handovers.
- **Selected Approach:** Expand CMU ARPAbet phoneme variants for `"atomic"` and `"hey atomic"` in `WakeKeywords.kt` and prime chunked Zipformer2 with `0.25s` leading silence in `SherpaWakeWordEngine.evaluatePcm16kHz`.
- **Verification:** `PhaseSSpikeInstrumentedTest#spike4` achieved 5/5 en-IN/en-US TTS triggers and 0/4 false positives without any wake lock or `SpeechRecognizer` loop.

## ADR-005: Non-Cancellable Ownership Assignment for Native Audio Leases
- **Problem:** Cancelling a coroutine while `withContext(NonCancellable + Dispatchers.IO) { MicrophonePcmSource.open(...) }` returned could throw `CancellationException` before `val source = ...` assigned in the outer scope, leaking `AudioRecord` and blocking subsequent turns for 1500 ms.
- **Selected Approach:** Commit `source` / `leaseId` ownership fields *inside* the `NonCancellable` block prior to `currentCoroutineContext().ensureActive()` across `LiveAsrSession`, `SherpaWakeWordEngine`, and `SpeechInputEngine`.
- **Verification:** `0` `AudioSessionMgr` timeouts and `0` leaks across 35/35 full instrumented tests and 23/23 varied-order tests including 50x handover stress (`p50=0ms, p95=0ms`).

## ADR-006: Multilingual ASR Routing & Optional Local Pack Layout
- **Problem:** OnePlus 12 `AiAi` supports `en-IN` offline (`INSTALLED`), `hi-IN` (`SUPPORTED_DOWNLOADABLE`), and `UNSUPPORTED` for `gu-IN`.
- **Selected Approach:** `MultilingualAsrRouter` prioritizes verified `AiAi` -> installed local Sherpa pack (`filesDir/asr-models/<locale>`) -> streaming provider audio -> system `SpeechRecognizer`; Hinglish and Gujarati-English use `en-IN` `AiAi` + LLM code-switching normalization or native audio providers.

## ADR-007: Closed-Loop Orchestration, Fail-Closed Biometrics & Degraded Tool Fallbacks
- **Problem:** Direct tool invocation lacked typed DAG planning, live revision invalidation of approvals, post-execution verification, and biometric gating; blocking on `requiredPermissions` up front broke Dialer/Composer fallbacks when `CALL_PHONE`/`SEND_SMS` were ungranted.
- **Selected Approach:** Wire all local and cloud tool execution through `ConversationOrchestrator` (`IntentRouter` -> `TaskPlanner` -> `TaskExecutor` -> `AuthorizationEngine` -> `ObservationEngine`/`ResultVerifier` -> `RecoveryCoordinator`), attach `AndroidBiometricAuthorizer` (`FragmentActivity`) failing closed when biometrics are required and unavailable, and allow `allowsDegradedPermissionExecution` on tools that handle per-argument permissions and intent fallbacks inside `prepare()`/`execute()`.
- **Verification:** `111/111` unit tests (`39` suites), `lintDebug` `0` errors, `36/36` instrumented tests + `4/4` varied-order instrumented tests passing on OnePlus 12.

