# Performance Baseline — OnePlus 12 (`CPH2573` / `SM8650`)

**Measured:** 2026-12-21 (`Phase8SecurityAndPerfInstrumentedTest`)  
**Conditions:** Android 17 / SDK 37, `battery=79%`, `temp=32.4°C`, `Thermal Status: 0`, `MemAvailable=3.5 GB`

| Metric | Target | Fresh Measured (2026-12-21) | Prior Ref (2026-12-19) |
|---|---:|---:|---:|
| Local fast-path routing + execution (`n=10`) | `p95 ≤ 100–150ms` | **`p50=16ms`, `p95=24ms`** | `p50=13ms`, `p95=31ms` |
| Cloud first-audio loopback (`n=5`) | `< 1500ms` | **`p50=63ms`, `p95=235ms`** | `p50=42ms`, `p95=187ms` |
| Process memory (`totalPss`) | Keep lean | **`133.3 MB`** | `154.7 MB` |
| Native PSS / Dalvik PSS / Java Heap | — | `16.2 MB` / `7.5 MB` / `10.7 MB` | `25.9 MB` / `11.3 MB` / `13.9 MB` |
| Wake detection latency | `p95 ≤ 500ms` | Pending `RECORD_AUDIO` grant | Prior speaker test passed |
| Barge-in stop (local TTS) | `p95 ≤ 250ms` | Pending `RECORD_AUDIO` grant | Newly implemented (`D-10`) |
| 8h standby battery drain | `< 1%/hr` | Manual soak pending | Manual soak pending |
