# Friday Assistant — Benchmarks & Telemetry

## Phase 2 Verified Measurements (OnePlus 12 `CPH2573`, `SM8650`, 2026-12-18)

| Benchmark | Conditions | p50 | p95 | Target (§21) | Status |
|---|---|---:|---:|---:|---|
| `LOCAL_FAST_PATH` (`n=10`) | Full 35/35 combined run offline FastPath | 11 ms | 14 ms | `<= 1000 ms` | PASS |
| `CLOUD_FIRST_AUDIO_LOOPBACK` (`n=5`) | Gemini Live loopback WS + 24→16 kHz resampler + `AudioTrack` | 13 ms | 91 ms | `<= 1500 ms` | PASS |
| `WAKE_TO_LISTENING` (`Phase4Bench`) | Live wake FGS → ASR handover (`n=3–4`) | 121–122 ms | 129–148 ms | `<= 1000 ms` | PASS |
| `PhaseSSpike#spike2` Wake-to-ASR Handover | `OnDeviceAsrProbe` (`en-IN`, `n=5`) | ~353 ms | ~503 ms | `<= 1000 ms` | PASS |
| `PhaseSSpike#spike3` AEC & Barge-In | `mode 0->3->0`, `speaker=true`, `AEC=true` | stop = 7 ms | — | `<= 250 ms` | PASS |
| `SpeechOutputEngine` PCM Barge-In Flush | Live 16 kHz `AudioTrack` flush (`Phase2BargeIn`) | 8 ms | — | `<= 250 ms` | PASS |
| 50x Consecutive Wake/Conv Handover | `Phase4WakeSystemInstrumentedTest` stress test | `p50=0ms` | `p95=0ms`, 0 leaks | Zero hang/leak | PASS |
| Process Memory (`Debug.MemoryInfo`) | Post-`Phase8Perf` in 35/35 combined run | `totalPss=206.2 MB` | `nativePss=53.2 MB`, `dalvikPss=13.3 MB` | Bounded | PASS |

## Pending Benchmarks (Phases 8, 10)
- SM8650 CPU/GPU/NPU local LLM TTFT, tok/s, peak RSS, thermal delta (`Phase 8`).
- 8h overnight battery & thermal soak (`Phase 10`).
