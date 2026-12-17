# Physical Device Test Log — OnePlus 12 (`CPH2573`)

## Baseline Session (2026-12-18)
- **Device:** `adb-28f3c58a-ja6UgA._adb-tls-connect._tcp` (`CPH2573`, Android 17 SDK 37, `SM8650`, 11.48 GB RAM)
- **Upgrade Method:** In-place `:app:installDebug` + `:app:installDebugAndroidTest` (debug cert `365df7b8...`, existing settings/DB/permissions preserved)

| Suite / Test | Outcome | Duration | Notes |
|---|---|---|---|
| `PhaseSSpikeInstrumentedTest` (3 tests) | **3/3 PASS** | 9s | Ran standalone cleanly |
| Combined 8 non-spike classes (26 tests) | **23/26 PASS, 3 FAIL** | 173.3s | Failed: `diagnoseLiveMicAndSpeechRecognizerOnDevice`, `wakeCaptureContinuesWhenActivityIsBackgrounded`, `wakeFgsStartsCapturesBenchmarkHandoverAndRespectsBatteryModesAndStop` |
| `Phase2ProvidersVoiceInstrumentedTest#diagnoseLiveMicAndSpeechRecognizerOnDevice` (isolated) | **1/1 PASS** | 14.5s | `REAL_MIC` & `MIC_PIPE` both recognized `"turn on the flashlight"` cleanly (`rawDbfs=-53`→`-36`); proves combined-run contention |
| Logcat Secret Scan | **0 leaks** | — | Checked `AIza`, `sk-`, `nvapi-`, `?key=` |
