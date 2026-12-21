# Local Intelligence Evaluation & Benchmark Plan (Phase 8)

**Target Device:** OnePlus 12 (`CPH2573`, Snapdragon 8 Gen 3 / `SM8650`, 11.48 GB RAM, Android 17 / SDK 37)

## Architecture
- **Runtime Dependency:** `com.google.ai.edge.litertlm:litertlm-android:0.16.1` (pinned to `0.16.1` because `0.17.0+` pulls `kotlin-reflect:2.4.0` / Kotlin metadata `2.4.0`, whereas AGP `9.5.3` bundles Kotlin `2.2.10` which reads up to metadata `2.3.0`). Upgrading past `0.16.1` requires bumping KGP across the project to `2.3+` / `2.4+`.
- **Hardware Probe:** `DeviceCapabilityProbe` reads `Build.SOC_MODEL`, `ActivityManager.MemoryInfo`, `StatFs`, `PowerManager.currentThermalStatus`, battery state, `FEATURE_VULKAN_HARDWARE_COMPUTE`, `libOpenCL.so`, and QNN HTP libraries.
- **Resource Governor:** `ResourceGovernor` enforces `FULL`, `BALANCED`, `BATTERY_SAVER`, `THERMAL_THROTTLED`, `LOW_MEMORY`, and `IDLE_UNLOADED` operating modes, preventing model loads under low battery (`<=15%` unplugged), severe thermal pressure (`>=3`), or insufficient free RAM, and recommending auto-unload after 5 minutes idle.
- **ModelRouter Integration:** `ModelRouter` injects `LocalInferenceBackend`. When a `.litertlm` model is loaded, local/offline/private routes report `litert-lm:<cpu|gpu>` for `INTENT_CLASSIFICATION`, `DOCUMENT_PROCESSING`, `GENERAL_CONVERSATION`, `COMPLEX_REASONING`, and `TOOL_CALLING`. When unloaded, `GENERAL_CONVERSATION`/`COMPLEX_REASONING`/`TOOL_CALLING` remain fail-closed (`Blocked`) in Private Mode and offline mode.
- **Model Storage Policy:** Model files (`.litertlm`) are **never** bundled in APK assets or downloaded automatically during automated builds. Users supply/import an absolute filesystem path outside the APK.
- **Layer 3 Offline Semantic Routing:** `LocalSemanticRouter` is wired into `IntentRouter` Layer 3 for zero-network classification across English, Hindi/Hinglish, and Gujarati/Gujarati-English cues (`DEVICE_STATUS`, `CALENDAR_CONFLICT`, `MEMORY_RECALL` plus standalone classification for `BRIEFING`, `AUTOMATION`, `MEMORY_UPDATE`, `DOCUMENT_QA`, `PRIVACY_CONTROL`).
- **Settings UI:** `LocalIntelligenceCard` in `SettingsScreen` displays live SoC/RAM/compute/thermal telemetry, local-only privacy switch, external `.litertlm` path input, CPU/GPU backend selector, and Load/Unload controls.

## Candidate Models (`LocalModelCatalog`)
| ID | Format | Role | Approx. Size | Min Free RAM | Backends |
|---|---|---|---:|---:|---|
| `qwen3-0.6b-litert` | `.litertlm` | Fast Router | 620 MB | 1,500 MB | CPU, GPU |
| `gemma-4-e2b-litert` | `.litertlm` | Local Planner | 2,600 MB | 4,000 MB | CPU, GPU |

## Live OnePlus 12 Hardware Probe (Captured 2026-12-19)
- **SoC (`ro.soc.model`):** `SM8650` (Snapdragon 8 Gen 3)
- **OpenCL:** `/vendor/lib64/libOpenCL.so` **present** (63,632 bytes)
- **Vulkan Compute:** `feature:android.hardware.vulkan.compute` **present**
- **QNN / CDSP:** `/vendor/lib64/libcdsprpc.so` **present** (471,704 bytes); `/vendor/lib64/libQnnHtp.so` **absent** (requires bundled QNN runtime libs for HTP/NPU; LiteRT-LM CPU + OpenCL/GPU work natively)
- **Thermal / Battery at probe:** `Thermal Status: 0`, battery `33.4°C` (`51%`), post-test `Media Projection: null`, `Active Camera Clients: []`
- **`LocalIntelligenceInstrumentedTest`:** **3/3 PASS** on `CPH2573` (hardware snapshot, invalid-path refusal, thermal unload & offline semantic routing)
- **App Memory (no model loaded):** `Phase8Perf` reported `totalPss=154.7 MB`, `nativePss=25.9 MB`, `dalvikPss=11.3 MB`, `javaHeapUsed=13.9 MB`.

## Live Model Benchmark Status (`P8-2`)
- No `.litertlm` files were found on the OnePlus 12 (`/sdcard/Download`, app files directory).
- On-device TTFT, tok/s, model-loaded PSS, thermal delta, and live-model audio non-interference benchmarks require pushing a user-supplied `.litertlm` model file (e.g., `Qwen3-0.6B`).
- **No fabricated benchmark numbers are recorded.** Once measured, append `LocalModelBenchmarkResult` rows here.
