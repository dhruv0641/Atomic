# Friday Assistant — Live Capability Matrix

Status legend per `MASTER_IMPLEMENTATION.md` §5.4:
`VERIFIED` | `PARTIAL` | `BROKEN` | `UNVERIFIED` | `MISSING` | `BLOCKED` | `RESTRICTED` | `REGRESSION`

| Capability | Status | Unit Tests | Device Tests | Notes / Remaining Work |
|---|---|---|---|---|
| **Keystore AES-256-GCM Vault & SQLCipher DB** | VERIFIED | Yes | `FridayPersistenceInstrumentedTest` (3/3) | Hardware keystore + v1→v2 migration verified; v3 planned for Phase 5 |
| **SecretRedactor / SafeLog / CrashReportStore** | VERIFIED | Yes | `Phase8SecurityAndPerfInstrumentedTest` | 0 secret leaks observed in logcat |
| **Sherpa-ONNX `"Hey Friday"` & `"Atomic"` Wake + Silero VAD** | VERIFIED | `WakeKeywordsTest`, `WakeBatteryPolicyTest`, `PcmAudioMathTest` | `PhaseSSpike` (4/4), `Phase4` (incl. 50x handover) | Zero wakelock leak; `0.25s` left-context priming + ARPAbet variants |
| **Deterministic Mic Ownership (`AudioSessionManager`)** | VERIFIED | `AudioSessionManagerTest` | `31/31` combined + `19/19` varied-order | Monotonic session IDs, bounded shutdown, `ERROR_DEAD_OBJECT` recovery |
| **Quiet Speech, Adaptive Gain & Pre-Roll** | VERIFIED | `SpeechInputGainTest`, `PcmPreRollRingBufferTest` | `Phase2VoiceEngineInstrumentedTest` (`wakePreRollContinuityAndPrefixStrippingOnDevice`) | Pre-roll + prefix stripping verified (`hey Friday turn on the flashlight` -> `turn on the flashlight`) |
| **Gemini Function-Call Metadata (`thought_signature`)** | VERIFIED | `OpenAiCompatibleTextProviderTest` (3/3) | Loopback verified | Preserved across streaming deltas & multi-tool turns |
| **Unified Conversation Engine & `VoiceStateMachine`** | VERIFIED | `VoiceStateMachineTest`, `ConversationContextTrackerTest`, `LiveAsrSessionPolicyTest` | `Phase2ProvidersVoice` (8/8), `Phase2VoiceEngine` (4/4) | Decomposed into `SessionCoordinator`, `SpeechInputEngine`, `SpeechOutputEngine`, `WakeCoordinator`, `AudioRoutingMonitor`, `ConversationContextTracker` |
| **Multi-Provider Failover & Session Resumption** | VERIFIED | `FailoverAndTesterTest`, `GeminiLiveCodecTest`, `OpenAiRealtimeCodecTest` | `Phase2` loopback + live Gemini tested | — |
| **Barge-In, Incremental TTS & BT/Telephony Routing** | VERIFIED | `SpeechPipelineUnitTests` | `Phase2VoiceEngine` (`flush=8ms`), `PhaseSSpike#spike3` (`stopMs=7`, `AEC=true`) | Full-duplex `BargeInDetector` + `SpeechClauseSplitter` + `AudioRoutingMonitor` (`MODE_IN_CALL`/BT recovery) |
| **Multilingual ASR Routing (`en-IN`/`hi-IN`/`gu-IN`/Hinglish)** | VERIFIED | `SpeechPipelineUnitTests` | `Phase2VoiceEngine#multilingualAsrProbeAndRoutingOnOnePlus12` | See `docs/engineering/ASR_LANGUAGE_REPORT.md` (`en-IN` INSTALLED, `hi-IN` downloadable, `gu-IN` -> provider/system) |
| **Fast-Path Router & Core Device Tools** | PARTIAL | `FastPathRouterTest`, `ConfirmationAndRegistryTest` | `Phase3ToolsAndConfirmationInstrumentedTest` (2/2) | Phase 3/4 adds layered router, DAG planner, verifier, SAF files, OAuth email |
| **Confirmation Policy & High-Risk Gate** | VERIFIED | `ConfirmationPolicyTest`, `PromptInjectionRedTeamTest` | `Phase3`, `Phase6`, `Phase7`, `Phase8` | Phase 3 adds task ID/revision/digest/expiry binding + `BiometricPrompt` |
| **Encrypted Memory & Private Mode** | VERIFIED | `MemoryRepositoryTest`, `MemorySanitizerTest` | `Phase5MemoryPrivateModeInstrumentedTest` (1/1) | Phase 5 upgrades to v3 schema, hybrid FTS+embeddings, corrections, task memory |
| **Notifications Read / Direct Reply (`RemoteInput`)** | PARTIAL | `NotificationAndScreenPolicyTest` | `Phase6AutomationAndSocialInstrumentedTest` (1/1) | Phase 4 adds grouping, priority & verified delivery |
| **Accessibility Semantic Screen Control & Recovery** | PARTIAL | `ScreenControlPolicyTest` | `Phase6` + `FridayBootAndPackageReceiver` / `AccessibilityBridgeState` | Phase 4 upgrades to semantic selector observation loop |
| **Built-In Plugins & Remote MCP (`2026-07-28`)** | VERIFIED | `McpAndPluginsUnitTest` | `Phase7PluginsMcpInstrumentedTest` (1/1) | Phase 3 unifies under `CapabilityRegistry` |
| **Layered Orchestrator (`AgentTask` / DAG / Verifier)** | MISSING | — | — | Phase 3 implementation |
| **Vision, OCR (Devanagari/Gujarati), PDF & CameraX** | MISSING | — | — | Phase 6 implementation |
| **Proactive Automations (`WorkManager` / `AlarmManager`)** | MISSING | — | — | Phase 7 implementation |
| **On-Device Local LLM Inference (SM8650 CPU/GPU/NPU)** | MISSING | — | — | Phase 8 compatibility probe & benchmarks |
| **Dell G15 Companion Integration (`ACCESS_LOCAL_NETWORK`)** | MISSING | — | — | Phase 9 implementation |
| **Lint Cleanliness (All 10 Modules)** | VERIFIED | — | `lintDebug` | **0 errors** across all 10 modules |
