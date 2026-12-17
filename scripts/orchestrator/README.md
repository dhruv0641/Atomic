# Overnight Autonomous Orchestrator (`Codex` Primary → `Antigravity` Fallback)

## Overview
- **Primary Agent:** `codex.exe exec -s workspace-write --approve-for-me -C <repo> --json`
- **Fallback Agent:** `agy.exe -p <promptFile> --mode accept-edits --sandbox --output-format json`
- **Single-Writer Lock:** `.orchestrator/repo.lock` (atomic create, PID-verified, stale-lock recovery)
- **Shared Progress State:** `TASK_TRACKER.md`, `PROGRESS.md`, `IMPLEMENTATION_PLAN.md`, `TEST_REPORT.md`

## Usage
```powershell
# Run automated verification suite (lock, quota detection, handoff, checkpointing)
powershell -ExecutionPolicy Bypass -File .\scripts\orchestrator\Test-Orchestrator.ps1 -IncludeLiveCliProbe

# Dry-run on Atom repository (2 iterations, no edits)
powershell -ExecutionPolicy Bypass -File .\scripts\orchestrator\overnight_orchestrator.ps1 -DryRun -MaxIterations 2

# Run overnight autonomous execution with local Git checkpoints
powershell -ExecutionPolicy Bypass -File .\scripts\orchestrator\overnight_orchestrator.ps1 -CommitCheckpoints
```

## Safety Guarantees
- Only one agent process can hold `.orchestrator/repo.lock` at any time.
- Unfinished work on disk when Codex hits a usage limit is preserved verbatim for Antigravity.
- Never runs `git push`, `git reset --hard`, `adb uninstall`, `pm clear`, or commits `*.jks` / `keystore.properties` / `.orchestrator/`.
- Bounded non-quota retries (`MaxRetriesPerTask = 3`) escalate genuinely stuck tasks to `BLOCKED` (`[!]`) without infinite loops.
- When both Codex and Antigravity exhaust usage limits, sleeps until the parsed reset window (plus safety margin) and resumes automatically.
