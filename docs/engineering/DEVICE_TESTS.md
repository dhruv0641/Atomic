# Physical Device Test Log — OnePlus 12 (`CPH2573`)

## Phase 1 Verification Session (2026-12-18)
- **Device:** `adb-28f3c58a-ja6UgA._adb-tls-connect._tcp` (`CPH2573`, Android 17 SDK 37, `SM8650`, 11.48 GB RAM)
- **Upgrade Method:** In-place `:app:installDebug` + `:app:installDebugAndroidTest` (existing settings/DB/permissions preserved)

| Suite / Test | Outcome | Duration | Notes |
|---|---|---|---|
| `PhaseSSpikeInstrumentedTest` (4 tests) | **4/4 PASS** | 14.932s | Includes `spike4` (`Atomic` & `Hey Atomic` TTS 5/5 positives, 0/4 false positives) |
| Full Combined Package (`-e package com.friday.assistant`, 9 classes) | **31/31 PASS** | 171.483s | Zero failures across all 9 instrumented classes |
| Varied-Order (`Phase4 -> Phase2 -> PhaseS`) | **19/19 PASS** | 140.071s | Zero cross-test mic/wake leaks or deadlocks; 50x handover stress passed |
| `dumpsys power` / `dumpsys activity services` | **PASS** | — | 0 active Friday wakelocks; FGS stopped cleanly |
| Logcat Secret Scan | **0 leaks** | — | Checked `\bAIza\|\bsk-[A-Za-z0-9]\|\bnvapi-\|\?key=\|Authorization: Bearer` |

## Baseline Session (2026-12-18)
- `PhaseSSpikeInstrumentedTest`: **3/3 PASS** (9s)
- Combined 8 non-spike classes: **23/26 PASS, 3 FAIL** (`diagnoseLiveMicAndSpeechRecognizerOnDevice`, `wakeCaptureContinuesWhenActivityIsBackgrounded`, `wakeFgsStartsCapturesBenchmarkHandoverAndRespectsBatteryModesAndStop`)
- Isolated `diagnoseLiveMicAndSpeechRecognizerOnDevice`: **1/1 PASS** (14.5s)
