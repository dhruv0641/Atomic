# Capability Matrix (Evidence-Based)

**Last Updated:** 2026-12-21  
Legend: `DEVICE_VERIFIED` · `AUTOMATED_TEST_VERIFIED` · `IMPLEMENTED` · `PARTIAL` · `MANUAL_CONFIG` · `BLOCKED` · `NOT_IMPLEMENTED`

| Capability | Status | Evidence / Notes |
|---|---|---|
| Local Fast-Path Routing (Torch, Volume, Media, Alarms, Chrome/Browser Search, Hinglish) | `AUTOMATED_TEST_VERIFIED` | `61` unit test suites, `195/195 PASS`; fresh device `p50=16ms`, `p95=24ms` |
| BAL-Safe App/Browser/Communication/System Launch (14/14 tools) | `AUTOMATED_TEST_VERIFIED` | All 14 tools routed exclusively through `ActivityLaunchHelper` (`ActivityLaunchHelper.kt:137` is the sole `startActivity` call in `:tools`) |
| Confirmation Gate & Risk Authorization | `DEVICE_VERIFIED` | `Phase3ToolsAndConfirmationInstrumentedTest` & `Phase3OrchestratorInstrumentedTest` **3/3 PASS** on OnePlus 12 |
| Encrypted Memory & SQLCipher Migrations (v1→v4) | `DEVICE_VERIFIED` | `Phase5MemoryPrivateModeInstrumentedTest` **PASS** on OnePlus 12 |
| Prompt-Injection Defense & Secret Redaction | `DEVICE_VERIFIED` | `Phase8SecurityAndPerfInstrumentedTest` **PASS** on OnePlus 12 |
| Offline Wake Word (Sherpa-ONNX `Hey Friday` / `Atomic`) | `MANUAL_CONFIG` | Code hardened (`wakeHandoverInProgress`, exponential backoff, no idle BT SCO lock); requires `RECORD_AUDIO` grant + physical spoken verification |
| Local TTS Barge-In (No Cloud Session) | `IMPLEMENTED` | `SpeechInputEngine.monitorLocalTtsBargeIn()` wired; requires `RECORD_AUDIO` grant + physical spoken verification |
| Cloud Failover & Streaming Providers | `AUTOMATED_TEST_VERIFIED` | Loopback `p50=63ms`/`p95=235ms` verified on OnePlus 12; live keys configured per user in Settings |
| On-Device Streaming Sherpa ASR (Custom Packs) | `PARTIAL` | Pack loader & inference exist (`SherpaStreamingAsrEngine`); not yet wired into `LiveAsrSession` |
| On-Device LLM (`LiteRT-LM`) | `BLOCKED` | Backend implemented (`LiteRtLmBackend`); awaiting user `.litertlm` model file (`P8-2`) |
| Proactive Automations (WorkManager/Alarms/Events) | `AUTOMATED_TEST_VERIFIED` | Previously verified `7/7` on OnePlus 12; requires runtime permissions after fresh install |
| Vision / OCR (Latin/Devanagari/Gujarati) & Isolated PDF | `AUTOMATED_TEST_VERIFIED` | Existing suites intact; Camera requires `CAMERA` permission grant |
| Companion PC (OnePlus 12 ↔ Dell G15 TLS) | `AUTOMATED_TEST_VERIFIED` | Previously live-verified; requires `ACCESS_LOCAL_NETWORK` grant after fresh install |
| Background Activity Launch Without Overlay/VIS | `BLOCKED` | Enforced by Android 15–17 OS; Friday posts an actionable tap-to-open notification instead of falsely claiming success |
| Auto-Start Microphone FGS on Reboot | `BLOCKED` | Prohibited by Android 15–17 OS; posts recovery notification when `POST_NOTIFICATIONS` granted |
