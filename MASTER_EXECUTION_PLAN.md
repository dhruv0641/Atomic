# Master Execution Plan — Continuation Roadmap

**Authoritative Spec:** [MASTER_IMPLEMENTATION.md](MASTER_IMPLEMENTATION.md)  
**Progress Tracker:** [IMPLEMENTATION_PROGRESS.md](IMPLEMENTATION_PROGRESS.md)  
**Handoff:** [AGENT_HANDOFF.md](AGENT_HANDOFF.md)

---

## Completed in This Session
- Full audit + root-cause diagnosis (`D-01`–`D-21`).
- Manifest visibility for Chrome & HTTP/HTTPS (`D-03`).
- BAL-safe `ActivityLaunchHelper` + `OpenAppTool`, `OpenWhatsAppChatTool`, `NavigationTool` (`D-02`, `D-05`, `D-20`).
- Flexible browser search routing (English + Hinglish) + shared `Atomic`/`Hey Atomic`/`Friday`/`Hey Friday` prefix stripping (`D-04`, `D-14`).
- Removed idle Bluetooth `MODE_IN_COMMUNICATION` lock (`D-07`), added wake handover race guard & exponential backoff (`D-12`, `D-13`).
- ASR error propagation, `preRollDroppedOnFallback` honesty, faster `finishListening()`, non-swallowed errors, local TTS barge-in monitor, decoupled `AudioTelemetryUi`, and cold-start `privateMode` fix (`D-08`, `D-09`, `D-10`, `D-11`, `D-17`, `D-19`).
- All 10 modules unit tests (`195/195`), lint (`:tools`, `:voice`, `:app`), debug + androidTest builds, in-place OnePlus 12 install, and 6/6 non-mic device tests verified.

## Next Dependency-Ready Milestones
1. **Finish BAL Migration:** Update remaining 10 tools (`SocialMessageTool`, `EmailTool`, `CallContactTool`, `SendSmsTool`, `AlarmTimerTool`, `CalendarTool`, `ConnectivityTool`, `ContactsTool`, `DisplayControlTool`, `FileManagerTool`, `ShareContentTool`) to `ActivityLaunchHelper`.
2. **UI Telemetry & Onboarding Polish:** Bind `HomeScreen` voice meter directly to `HomeViewModel.audioTelemetry`; add non-disruptive first-launch onboarding prompt (`D-16`).
3. **OnePlus 12 Permission-Granted Voice Validation:** After user grants `RECORD_AUDIO`, `POST_NOTIFICATIONS`, `BLUETOOTH_CONNECT`, `SYSTEM_ALERT_WINDOW`, and Unrestricted Battery, run `Phase2VoiceEngine`, `Phase2ProvidersVoice`, `Phase4WakeSystem`, `PhaseSSpike` + physical spoken wake/Chrome-search/BT/barge-in tests.
4. **Wire Local Streaming ASR:** Connect `SherpaStreamingAsrEngine` into `LiveAsrSession` for seamless pre-roll consumption and offline multilingual packs.
5. **Local LLM Benchmark (`P8-2`):** Once user provides a `.litertlm` model file, benchmark SM8650 CPU/GPU latency, RAM, and thermals.
6. **Release Refresh & Checkpoint:** Rebuild signed R8 release APK, verify with `apksigner verify`, and create clean Git checkpoint.
