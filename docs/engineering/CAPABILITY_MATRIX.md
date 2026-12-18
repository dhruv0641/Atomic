# Friday Assistant — Live Capability Matrix

Status legend per `MASTER_IMPLEMENTATION.md` §5.4:
`VERIFIED` | `PARTIAL` | `BROKEN` | `UNVERIFIED` | `MISSING` | `BLOCKED` | `RESTRICTED` | `REGRESSION`

| Capability | Status | Unit Tests | Device Tests | Notes / Remaining Work |
|---|---|---|---|---|
| **Keystore AES-256-GCM Vault & SQLCipher DB** | VERIFIED | Yes | `FridayPersistenceInstrumentedTest` (3/3) | Hardware keystore + v1→v2 migration verified; v3 planned for Phase 5 |
| **SecretRedactor / SafeLog / CrashReportStore** | VERIFIED | Yes | `Phase8SecurityAndPerfInstrumentedTest` | 0 secret leaks observed in logcat |
| **Sherpa-ONNX `"Hey Friday"` & `"Atomic"` Wake + Silero VAD** | VERIFIED | `WakeKeywordsTest`, `WakeBatteryPolicyTest`, `PcmAudioMathTest` | `PhaseSSpike` (4/4), `Phase4` (incl. 50x handover) | Zero wakelock leak; `0.25s` left-context priming + ARPAbet variants |
| **Deterministic Mic Ownership (`AudioSessionManager`)** | VERIFIED | `AudioSessionManagerTest` | `31/31` combined + `19/19` varied-order | Monotonic session IDs, bounded shutdown, `ERROR_DEAD_OBJECT` recovery |
| **Quiet Speech, Adaptive Gain & Pre-Roll** | VERIFIED | `SpeechInputGainTest`, `PcmPreRollRingBufferTest` | Verified in capture diagnostics + `isClientSilenced` UI surfacing | Wire pre-roll into post-wake ASR/provider stream in Phase 2 (`P2-4`) |
| **Gemini Function-Call Metadata (`thought_signature`)** | VERIFIED | `OpenAiCompatibleTextProviderTest` (3/3) | Loopback verified | Preserved across streaming deltas & multi-tool turns |
| **Push-to-Talk & `LiveAsrSession`** | PARTIAL | `LiveAsrSessionPolicyTest` | `Phase2` (all passing in combined & varied-order) | Phase 2 decomposes `VoiceConversationController` & adds streaming ASR |
| **Multi-Provider Failover & Session Resumption** | VERIFIED | `FailoverAndTesterTest`, `GeminiLiveCodecTest`, `OpenAiRealtimeCodecTest` | `Phase2` loopback + live Gemini tested | — |
| **Barge-In & `AudioTrack` 16kHz AEC** | PARTIAL | Pending unit state machine tests | `PhaseSSpike#spike3` (`stopMs=7`, `AEC=true`) + `Phase2` loopback | Phase 2 adds protocol-specific stream cancel & TTS reference suppression (`P2-5`) |
| **Fast-Path Router & Core Device Tools** | PARTIAL | `FastPathRouterTest`, `ConfirmationAndRegistryTest` | `Phase3ToolsAndConfirmationInstrumentedTest` (2/2) | Phase 3/4 adds layered router, DAG planner, verifier, SAF files, OAuth email |
| **Confirmation Policy & High-Risk Gate** | VERIFIED | `ConfirmationPolicyTest`, `PromptInjectionRedTeamTest` | `Phase3`, `Phase6`, `Phase7`, `Phase8` | Phase 3 adds task ID/revision/digest/expiry binding + `BiometricPrompt` |
| **Encrypted Memory & Private Mode** | VERIFIED | `MemoryRepositoryTest`, `MemorySanitizerTest` | `Phase5MemoryPrivateModeInstrumentedTest` (1/1) | Phase 5 upgrades to v3 schema, hybrid FTS+embeddings, corrections, task memory |
| **Notifications Read / Direct Reply (`RemoteInput`)** | PARTIAL | `NotificationAndScreenPolicyTest` | `Phase6AutomationAndSocialInstrumentedTest` (1/1) | Phase 4 adds grouping, priority & verified delivery |
| **Accessibility Semantic Screen Control & Recovery** | PARTIAL | `ScreenControlPolicyTest` | `Phase6` + `FridayBootAndPackageReceiver` / `AccessibilityBridgeState` | Phase 4 upgrades to semantic selector observation loop |
| **Built-In Plugins & Remote MCP (`2026-07-28`)** | VERIFIED | `McpAndPluginsUnitTest` | `Phase7PluginsMcpInstrumentedTest` (1/1) | Phase 3 unifies under `CapabilityRegistry` |
| **Layered Orchestrator (`AgentTask` / DAG / Verifier)** | MISSING | — | — | Phase 3 implementation |
| **Multilingual Streaming ASR (`hi-IN` / `gu-IN` / Hinglish)** | PARTIAL | — | `gu-IN` unsupported on `AiAi`; `hi-IN` downloadable | Phase 2 benchmark & offline model evaluation (`P2-3`) |
| **Vision, OCR (Devanagari/Gujarati), PDF & CameraX** | MISSING | — | — | Phase 6 implementation |
| **Proactive Automations (`WorkManager` / `AlarmManager`)** | MISSING | — | — | Phase 7 implementation |
| **On-Device Local LLM Inference (SM8650 CPU/GPU/NPU)** | MISSING | — | — | Phase 8 compatibility probe & benchmarks |
| **Dell G15 Companion Integration (`ACCESS_LOCAL_NETWORK`)** | MISSING | — | — | Phase 9 implementation |
| **Lint Cleanliness (All 10 Modules)** | VERIFIED | — | `lintDebug` | **0 errors** across all 10 modules |
