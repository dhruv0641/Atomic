# Physical Device Test Log — OnePlus 12 (`CPH2573`)

## Phase 2 Verification Session (2026-12-18)
- **Device:** `adb-28f3c58a-ja6UgA._adb-tls-connect._tcp` (`CPH2573`, Android 17 SDK 37, `SM8650`, 11.48 GB RAM)
- **Upgrade Method:** In-place `:app:installDebug` + `:app:installDebugAndroidTest` (existing settings/DB/permissions preserved)

| Suite / Test | Outcome | Duration | Notes |
|---|---|---|---|
| Full Combined Suite (`am instrument -w`, all 10 classes) | **35/35 PASS** | 167.522s | Zero failures across all 10 instrumented test classes |
| Varied-Order (`PhaseSSpike`, `Phase4WakeSystem`, `Phase2VoiceEngine`, `Phase2ProvidersVoice`) | **23/23 PASS** | 139.446s | Zero `AudioSessionMgr` timeouts, zero cross-test mic/wake leaks |
| `Phase2VoiceEngineInstrumentedTest` (4 tests) | **4/4 PASS** | — | Multilingual ASR probe, wake pre-roll + stripping (`raw='hey Friday turn on the flashlight'`), `AudioTrack` barge-in flush (`8ms`), `AudioRoutingMonitor` |
| `Phase4WakeSystemInstrumentedTest` (7 tests) | **7/7 PASS** | — | Includes 50x handover stress (`deadObject=0`, `staleDropped=12`) & backgrounded capture |
| `dumpsys power` / `dumpsys activity services` | **PASS** | — | `Wake Locks: size=0` (0 Friday wakelocks); `FridayAssistantService` FGS stopped cleanly |
| Logcat Secret Scan | **0 leaks** | — | Checked `AIzaSy\|sk-proj-\|x-goog-api-key\|Authorization: Bearer` |

## Phase 1 Verification Session (2026-12-18)
- `PhaseSSpikeInstrumentedTest`: **4/4 PASS** (`14.932s`)
- Full Combined Package (`-e package com.friday.assistant`): **31/31 PASS** (`171.483s`)
- Varied-Order (`Phase4 -> Phase2 -> PhaseS`): **19/19 PASS** (`140.071s`)

## Baseline Session (2026-12-18)
- `PhaseSSpikeInstrumentedTest`: **3/3 PASS** (9s)
- Combined 8 non-spike classes: **23/26 PASS, 3 FAIL** (`diagnoseLiveMicAndSpeechRecognizerOnDevice`, `wakeCaptureContinuesWhenActivityIsBackgrounded`, `wakeFgsStartsCapturesBenchmarkHandoverAndRespectsBatteryModesAndStop`)
