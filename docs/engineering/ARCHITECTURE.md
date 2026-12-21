# Friday Assistant — Architecture

## 1. Current Modular Structure (10 Modules)
```text
:app ──► :voice, :wake, :providers, :tools, :automation, :plugins, :memory, :settings, :core
:voice ──► :core, :settings, :memory, :providers, :tools, :wake
:wake ──► :core
:providers ──► :core, :settings
:tools ──► :core, :settings, :memory, :automation
:automation ──► :core
:plugins ──► :core, :settings, :tools
:memory ──► :core, :settings
:settings ──► :core
:core ──► (Kotlin / AndroidX / Security / Coroutines / Serialization)
```

## 2. Baseline Architectural Strengths
- Clear Gradle module separation preventing circular dependencies.
- Security primitives (`ConfirmationPolicy`, `ScreenControlPolicy`, `UntrustedData`, `SecretRedactor`, `KeystoreCryptoManager`, `MemorySanitizer`) live in `:core` and cannot be bypassed by UI or model layers.
- `sherpa-onnx` keyword spotter (`kws-zh-en`) and `silero_vad.onnx` run locally in `:wake` with bundled assets.
- Encrypted storage via Room + SQLCipher (`:memory`) and Android Keystore AES-256-GCM vaults (`:settings`).

## 3. Baseline Architectural Gaps (Targeted by Phases 1–10)
1. **Monolithic `VoiceConversationController` (2,126 lines):** Mixes UI state, WebSocket/REST session lifecycle, `AudioRecord`/`AudioTrack` management, audio focus, barge-in, fast-path routing, confirmation prompts, and memory persistence.
2. **Non-Deterministic Audio Ownership:** `SherpaWakeWordEngine` and `MicrophonePcmSource` perform blocking `AudioRecord.read(..., READ_BLOCKING)` calls while mutexes/coroutines cancel+join, creating deadlock/hang hazards (`§6.1`) and wake/ASR contention (`Friday:AtomicWake`).
3. **No Central `ConversationOrchestrator` or `TaskPlanner`:** Multi-step tasks rely purely on stateless LLM tool loops without typed `AgentTask`/`TaskStep` graphs, dependencies, dynamic revision, or mandatory post-execution `ResultVerifier`.
4. **No Capability-Driven `ModelRouter` or `ResourceGovernor`:** Failover orders providers by priority slot rather than capability/privacy/latency/thermal state.

## 4. Target Architecture
Introduce single-owner interfaces aligned with `MASTER_IMPLEMENTATION.md` §7:
- **Voice & Audio:** `AudioSessionManager`, `WakeCoordinator`, `SpeechInputEngine`, `SpeechOutputEngine`, explicit `VoiceState` machine.
- **Intelligence & Execution:** `ConversationOrchestrator`, `SessionCoordinator`, `IntentRouter` (Layers 1–4), `ModelRouter`, `ContextBuilder`, `MemoryManager`, `CapabilityRegistry`, `TaskPlanner`, `TaskExecutor`, `AuthorizationEngine`, `ObservationEngine`, `ResultVerifier`, `RecoveryCoordinator`.
- **Platform & Governance:** `AutomationScheduler`, `DeviceCapabilityProbe`, `ResourceGovernor`, `DiagnosticsCollector`.
