# Friday Assistant — Benchmarks & Telemetry

## Phase 0 Baseline Measurements (OnePlus 12 `CPH2573`, `SM8650`, 2026-12-18)

| Benchmark | Conditions | p50 | p95 | Target (§21) | Status |
|---|---|---:|---:|---:|---|
| `LOCAL_FAST_PATH` (`n=10`) | `Phase8SecurityAndPerfInstrumentedTest` offline FastPath | 8 ms | 10 ms | `<= 1000 ms` | PASS |
| `CLOUD_FIRST_AUDIO_LOOPBACK` (`n=5`) | Gemini Live loopback WS + 24→16 kHz resampler + `AudioTrack` | 12 ms | 124 ms | `<= 1500 ms` | PASS |
| `PhaseSSpike` Wake-to-ASR Handover | `OnDeviceAsrProbe` (`en-IN`, `n=5`) | Measured in Phase S (367–685 ms) | 420–856 ms | `<= 1000 ms` | RE-TEST PENDING (isolated Phase S pass `9s`) |
| Process Memory (`Debug.MemoryInfo`) | Post-`Phase8Perf` | `totalPss=147.0 MB` (`native=24.3 MB`, `dalvik=4.1 MB`, `javaHeapUsed=7.2 MB`) | — | Bounded | BASELINE |

## Pending Benchmarks (Phases 1, 2, 8, 10)
- 100x consecutive mic/wake handover latency & zero-deadlock check (`Phase 1`).
- Barge-in `AudioTrack.pause()+flush()` + provider cancellation latency (`Phase 2`).
- Multilingual ASR accuracy & latency (`en-IN`, `hi-IN`, `gu-IN`, Hinglish) (`Phase 2`).
- SM8650 CPU/GPU/NPU local LLM TTFT, tok/s, peak RSS, thermal delta (`Phase 8`).
- 8h overnight battery & thermal soak (`Phase 10`).
