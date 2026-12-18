# Friday Assistant — Benchmarks & Telemetry

## Phase 1 Verified Measurements (OnePlus 12 `CPH2573`, `SM8650`, 2026-12-18)

| Benchmark | Conditions | p50 | p95 | Target (§21) | Status |
|---|---|---:|---:|---:|---|
| `LOCAL_FAST_PATH` (`n=10`) | Full 31/31 combined run offline FastPath | 7 ms | 14 ms | `<= 1000 ms` | PASS |
| `CLOUD_FIRST_AUDIO_LOOPBACK` (`n=5`) | Gemini Live loopback WS + 24→16 kHz resampler + `AudioTrack` | 18 ms | 158 ms | `<= 1500 ms` | PASS |
| `PhaseSSpike#spike2` Wake-to-ASR Handover | `OnDeviceAsrProbe` (`en-IN`, `n=5`) | 353 ms | 503 ms | `<= 1000 ms` | PASS |
| `PhaseSSpike#spike3` AEC & Barge-In | `mode 0->3->0`, `speaker=true`, `AEC=true` | stop = 7 ms | — | `<= 250 ms` | PASS |
| 50x Consecutive Wake/Conv Handover | `Phase4WakeSystemInstrumentedTest` stress test | 0 deadlocks | 0 leaks | Zero hang/leak | PASS |
| Process Memory (`Debug.MemoryInfo`) | Post-`Phase8Perf` in 31/31 combined run | `totalPss=209.8 MB` | — | Bounded | PASS |

## Pending Benchmarks (Phases 2, 8, 10)
- Live spoken barge-in `AudioTrack` + provider cancellation latency (`Phase 2`).
- Multilingual ASR accuracy & latency (`en-IN`, `hi-IN`, `gu-IN`, Hinglish, Gujarati-English) (`Phase 2`).
- SM8650 CPU/GPU/NPU local LLM TTFT, tok/s, peak RSS, thermal delta (`Phase 8`).
- 8h overnight battery & thermal soak (`Phase 10`).
