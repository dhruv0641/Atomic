# Engineering Implementation Plan (Docs Mirror)

Authoritative root plan: [../../IMPLEMENTATION_PLAN.md](../../IMPLEMENTATION_PLAN.md)
Authoritative live tracker: [../../TASK_TRACKER.md](../../TASK_TRACKER.md)

## Immediate Execution Sequence
1. **Overnight Orchestrator (`ORCH-1..5`):** Implement & validate `scripts/orchestrator/overnight_orchestrator.ps1` (lock exclusivity, Codex primary, Antigravity fallback, quota wait/resume, safe Git checkpoints).
2. **Phase 1 — Priority 0 Voice Reliability (`P1-1..8`):**
   - Eliminate `Friday:AtomicWake` endless wakelock + `SpeechRecognizer` loop.
   - Refactor audio ownership (`AudioSessionManager`), fix `SherpaWakeWordEngine` mutex/join deadlock, bound native `AudioRecord` shutdown, handle `ERROR_DEAD_OBJECT`.
   - Upgrade `SpeechInputGain` + audio pipeline (adaptive noise floor, SNR gate, soft limiter, clipping detection, 400–600 ms pre-roll, `isClientSilenced` diagnostics).
   - Audit Gemini `thought_signature` / `extra_content` preservation across all paths + tests.
   - Fix all 6 baseline lint errors across `:tools`, `:plugins`, `:app`.
   - Stabilize instrumentation tests (`Phase2#diagnoseLiveMic`, `Phase4` DataStore `wakePhrase` isolation, combined `PhaseSSpike` handover race) and pass 100% repeatedly.
3. **Phases 2–10:** Execute sequentially per [../../IMPLEMENTATION_PLAN.md](../../IMPLEMENTATION_PLAN.md), updating [../../TASK_TRACKER.md](../../TASK_TRACKER.md) and [../../TEST_REPORT.md](../../TEST_REPORT.md) after every verified milestone.
