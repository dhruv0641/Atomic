# Friday Assistant — Live Capability Matrix

Status legend per `MASTER_IMPLEMENTATION.md` §5.4:
`VERIFIED` | `PARTIAL` | `BROKEN` | `UNVERIFIED` | `MISSING` | `BLOCKED` | `RESTRICTED` | `REGRESSION`

| Capability | Status | Unit Tests | Device Tests | Notes / Remaining Work |
|---|---|---|---|---|
| **Keystore AES-256-GCM Vault & SQLCipher DB** | VERIFIED | Yes | `FridayPersistenceInstrumentedTest` (3/3) | Hardware keystore + v1→v2 migration verified; v3 planned for Phase 5 |
| **SecretRedactor / SafeLog / CrashReportStore** | VERIFIED | Yes | `Phase8SecurityAndPerfInstrumentedTest` | 0 secret leaks observed in logcat baseline |
| **Sherpa-ONNX `"Hey Friday"` Wake + Silero VAD** | PARTIAL | Yes (`WakeBatteryPolicyTest`, `PcmAudioMathTest`) | `PhaseSSpikeInstrumentedTest` (3/3); `Phase4WakeSystemInstrumentedTest` (3/5, 2 failed due to `"Atomic"` pref) | Fix `SherpaWakeWordEngine` mutex+join & test DataStore isolation |
| **`"Atomic"` Speech-Wake Loop (`Friday:AtomicWake`)** | BROKEN | Partial (`WakeKeywordsTest`) | Pre-upgrade `dumpsys power` (`ACQ=-1h11m8s`) | Untimed wakelock + infinite `SpeechRecognizer` loop; violates §8.4 |
| **Push-to-Talk & `LiveAsrSession`** | PARTIAL | `LiveAsrSessionPolicyTest` | `Phase2` 4/5 passed in combined; `diagnoseLiveMic` passed isolated | Needs deterministic mic ownership (`AudioSessionManager`) & combined-run isolation |
| **Quiet Speech & Adaptive Gain (`SpeechInputGain`)** | PARTIAL | `SpeechInputGainTest` | Raw dBFS `-53` to `-90` observed | Needs adaptive noise floor, SNR gate, soft limiter, clipping detection, pre-roll |
| **Multi-Provider Failover & Session Resumption** | VERIFIED | `FailoverAndTesterTest`, `GeminiLiveCodecTest`, `OpenAiRealtimeCodecTest` | `Phase2` loopback + live Gemini tested | Audit `thought_signature` / `extra_content` end-to-end |
| **Barge-In & `AudioTrack` 16kHz AEC** | PARTIAL | No unit coverage for controller state | `PhaseSSpike#spike3` + `Phase2` loopback passed | Live speaker barge-in physical re-test pending; needs `AudioTrack` ref suppression |
| **Fast-Path Router & Core Device Tools** | PARTIAL | `FastPathRouterTest`, `ConfirmationAndRegistryTest` | `Phase3ToolsAndConfirmationInstrumentedTest` (2/2) | Missing full SAF file manager, OAuth email, calendar conflicts, strict outcome verification |
| **Confirmation Policy & High-Risk Gate** | VERIFIED | `ConfirmationPolicyTest`, `PromptInjectionRedTeamTest` | `Phase3`, `Phase6`, `Phase7`, `Phase8` | Needs task ID/revision/digest/expiry binding + `BiometricPrompt` (§18.1) |
| **Encrypted Memory & Private Mode** | VERIFIED | `MemoryRepositoryTest`, `MemorySanitizerTest` | `Phase5MemoryPrivateModeInstrumentedTest` (1/1) | Upgrade to typed categories, hybrid FTS+embeddings, corrections, task/procedural memory |
| **Notifications Read / Direct Reply (`RemoteInput`)** | PARTIAL | `NotificationAndScreenPolicyTest` | `Phase6AutomationAndSocialInstrumentedTest` (1/1) | `POST_NOTIFICATIONS` / Listener live physical grant optional; add grouping & priority |
| **Accessibility Semantic Screen Control** | PARTIAL | `ScreenControlPolicyTest` | `Phase6` (2/2); `FridayAccessibilityService` bound on device | Upgrade to semantic selectors, screen fingerprints, no fixed sleeps |
| **Built-In Plugins & Remote MCP (`2026-07-28`)** | VERIFIED | `McpAndPluginsUnitTest` | `Phase7PluginsMcpInstrumentedTest` (1/1) | Add schema validation, protocol negotiation matrix, diagnostics |
| **Layered Orchestrator (`AgentTask` / DAG / Verifier)** | MISSING | — | — | Phase 3 monolithic `VoiceConversationController` refactor needed |
| **Multilingual Streaming ASR (`hi-IN` / `gu-IN` / Hinglish)** | PARTIAL | — | `gu-IN` unsupported on `AiAi`; `hi-IN` downloadable | Phase 2 benchmark & offline model evaluation |
| **Vision, OCR (Devanagari/Gujarati), PDF & CameraX** | MISSING | — | — | Phase 6 implementation |
| **Proactive Automations (`WorkManager` / `AlarmManager`)** | MISSING | — | — | Phase 7 implementation |
| **On-Device Local LLM Inference (SM8650 CPU/GPU/NPU)** | MISSING | — | — | Phase 8 compatibility probe & benchmarks |
| **Dell G15 Companion Integration (`ACCESS_LOCAL_NETWORK`)** | MISSING | — | — | Phase 9 implementation |
| **Signed Release APK (`v1.0.0`) & R8 Shrinking** | UNVERIFIED | — | Historical release verified; current baseline untested for release | Phase 10 / post-fixes release rebuild + sideload check |
| **Lint Cleanliness (All 10 Modules)** | BROKEN | — | `lintDebug --continue` | 6 lint errors (`:tools`, `:plugins`, `:app`) open |
