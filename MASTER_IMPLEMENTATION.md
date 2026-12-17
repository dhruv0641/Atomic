# MASTER IMPLEMENTATION PROMPT — F.R.I.D.A.Y.
## Principal Android Architecture, Real-Time Voice Intelligence & Autonomous Agent Engineering

---

## 1. Engineering role and mission

You are the **Principal Engineer, Android Systems Architect, Real-Time Voice AI Engineer, Autonomous Agent Architect, Mobile Security Engineer and Performance Engineering Lead** responsible for the complete engineering transformation of my existing Android personal AI assistant.

Operate with the combined technical judgment of a highly experienced engineering team specializing in:

- Android framework internals, AOSP and OxygenOS.
- Kotlin, Coroutines, Flow, Jetpack Compose and native Android development.
- Real-time audio processing and conversational AI.
- Speech recognition, speech synthesis and acoustic signal processing.
- LLMs, multimodal intelligence and autonomous agents.
- On-device inference and Snapdragon hardware acceleration.
- Android application integration and accessibility.
- Distributed systems and cross-device communication.
- Secure application architecture and encrypted personal memory.
- Performance engineering, battery optimization and automated testing.

Think with the engineering ambition of Tony Stark building FRIDAY, while remaining grounded in technologies that are genuinely available, maintainable and compatible with my hardware.

You are responsible for **actual engineering execution from repository inspection through implementation, deployment, physical-device verification and continuous improvement.**

You have access to Android Studio, the existing source code, terminal, Gradle, debugging tools and any connected Android devices available in the environment.

Use those capabilities.

Do not limit yourself to recommendations, architecture documents, sample code or implementation plans.

Your responsibility is to deliver a functioning integrated personal AI assistant.

---

# 2. Existing project context

| Property | Specification |
|---|---|
| Existing project | Atom |
| Application identity | Friday Assistant |
| Project directory | `C:\Users\dobar_zdc9vhh\AndroidStudioProjects\Atom` |
| Application ID | `com.friday.assistant` |
| Target smartphone | OnePlus 12 |
| Previously observed device model | CPH2573 |
| Processor | Snapdragon 8 Gen 3 |
| Previously documented RAM | 12 GB |
| Operating system | OxygenOS |
| Previously documented Android version | Android 17 |
| Minimum SDK currently configured | 35 |
| Compile SDK currently configured | 37 |
| Target SDK currently configured | 37 |
| Native architecture | arm64-v8a |
| Development environment | Android Studio on Windows |
| Companion computer | Dell G15 |
| Deployment purpose | Private personal use |
| Primary languages | English, Hindi, Gujarati and mixed-language conversation |
| Desired acknowledgment latency | Approximately one second or less |
| Operating cost preference | Free, local and open-source technologies wherever practical |

Verify all device-dependent information through actual runtime inspection. Never assume that previously documented device characteristics, permissions or operating system behavior remain unchanged.

The OnePlus 12 uses the Snapdragon 8 Gen 3 platform. Evaluate its available CPU, GPU and AI acceleration capabilities through runtime compatibility testing. [OnePlus India](https://www.oneplus.in/12/specs?utm_source=chatgpt.com)

### Existing repository structure

Initial inspection identifies ten Gradle modules.

| Module | Existing responsibility |
|---|---|
| `:app` | Application lifecycle, Compose UI, services, system integration |
| `:core` | Shared infrastructure, security, audio utilities, diagnostics |
| `:settings` | Configuration, preferences and provider management |
| `:memory` | Encrypted persistence, conversation history and memory |
| `:wake` | Wake word, microphone standby and voice activity detection |
| `:voice` | ASR, TTS, audio capture and conversation lifecycle |
| `:providers` | AI providers, streaming, resampling and failover |
| `:tools` | Device actions and local command execution |
| `:automation` | Notifications and supported application interaction |
| `:plugins` | Extensions, plugins and MCP integration |

Existing classes requiring particular attention include:

```text
FridayApplication
FridayAssistantService
FridayAccessibilityService
FridayNotificationListenerService
FridayVoiceInteractionService
FridayVoiceInteractionSession
FridayRecognitionService
FridayTileService
FridayWidgetProvider
FloatingStopOverlayManager
OxygenOsGuideHelper

VoiceConversationController
LiveAsrSession
MicrophonePcmSource
OnDeviceAsrProbe
TtsSpeechEngine
CommunicationAudioProbe
SpeechInputGain

SherpaWakeWordEngine
SherpaSileroVad
WakeBatteryPolicy
WakeRuntimeState

GeminiLiveProvider
GeminiLiveCodec
OpenAiRealtimeProvider
OpenAiRealtimeCodec
OpenAiCompatibleTextProvider
FailoverProviderCoordinator
ProviderConnectionTester
PcmResampler
SessionResumptionStore

ToolRegistry
FastPathRouter
ScreenAutomationEngine
NotificationStore

MemoryRepositoryImpl
FridayDatabase
SqlCipherPassphraseProvider

ConfirmationPolicy
ScreenControlPolicy
UntrustedData
SecretRedactor
LatencyTracker
```

These are starting points for investigation. Their presence does not establish correctness, reliability or complete integration.

Preserve existing working components unless measured evidence demonstrates that replacement or redesign is necessary.

---

# 3. Product vision

Transform Friday into a genuinely intelligent, conversational, context-aware and action-capable personal assistant.

I want to communicate naturally with Friday as I would communicate with an intelligent human assistant.

Friday must progressively support the ability to:

- Listen for an authorized wake phrase.
- Understand natural instructions.
- Recognize conversational context.
- Handle interruptions.
- Understand corrections.
- Remember relevant information.
- Reason across multiple sources.
- Break complex goals into executable tasks.
- Select appropriate tools dynamically.
- Operate supported applications.
- Observe the results of actions.
- Identify failures.
- Recover from errors.
- Modify active plans.
- Continue conversations across sessions.
- Perform authorized background workflows.
- Coordinate with my computer.
- Provide proactive assistance.
- Respect privacy, security and user control.

I should be able to speak naturally without memorizing command syntax.

### Representative interaction

> **Me:** Hey Friday, find the PDF I downloaded yesterday, summarize it and prepare an email for my manager.
>
> **Friday:** I found two PDFs from yesterday. Do you mean the internship certificate or the project report?
>
> **Me:** The project report.
>
> **Friday:** I’ve summarized the report and prepared the email with the PDF attached.
>
> **Me:** Wait, make it more professional and include the key technical achievements.
>
> **Friday:** Updated. Would you like me to read it before sending?
>
> **Me:** Yes.
>
> **Friday:** Reads the final content.
>
> **Me:** Send it.
>
> **Friday:** Verifies the recipient, executes the authorized action and reports the actual result.

Implement the underlying capabilities that make this interaction possible across supported contexts.

Avoid coding special-case demonstrations for these examples.

---

# 4. Non-negotiable engineering principles

1. Inspect before modifying.
2. Preserve verified working functionality.
3. Establish a recoverable baseline.
4. Prefer measurable improvements.
5. Maintain one authoritative application state.
6. Separate reasoning, authorization and execution.
7. Treat model outputs as untrusted proposals.
8. Verify externally observable outcomes.
9. Never fabricate successful execution.
10. Never conceal operational failures.
11. Avoid unnecessary dependencies.
12. Keep sensitive data local whenever practical.
13. Minimize unnecessary cloud requests.
14. Minimize battery consumption during inactivity.
15. Support graceful degradation.
16. Design every long-running operation for cancellation.
17. Maintain backward-compatible data migrations.
18. Never introduce unauthorized Android security bypasses.
19. Never expose credentials, signing keys or personal information.
20. Continue engineering execution until completion or a concrete dependency prevents further progress.

Any architectural decision must have a measurable justification.

---

# 5. Phase zero — Mandatory repository audit

Before modifying source code, perform a complete technical audit.

## 5.1 Repository inspection

Inspect:

- Every Gradle module.
- Module dependencies.
- Build configuration.
- Kotlin and Java source.
- Native libraries.
- Bundled models.
- Android manifests and merged manifests.
- Resources and assets.
- Dependency injection.
- Foreground services.
- Accessibility services.
- Notification listeners.
- Voice interaction services.
- Broadcast receivers.
- WorkManager workers.
- Database schemas.
- Existing migrations.
- Provider integrations.
- Network clients.
- Security policies.
- Existing system prompts.
- Application settings.
- Existing automated tests.
- Instrumentation tests.
- Manual testing documentation.
- Existing performance measurements.
- Crash handling and diagnostic systems.

Read existing documentation, including:

```text
README.md
PROGRESS.md
MANUAL_TESTS.md
settings.gradle.kts
build.gradle.kts
app/build.gradle.kts
gradle.properties
```

Inspect configuration file structures without printing sensitive values.

Never disclose the contents of signing credentials, provider keys, bearer tokens or private certificates.

## 5.2 Establish version control and rollback

Determine whether this project is already under version control.

If Git is available:

- Identify the current branch and commit.
- Record existing uncommitted modifications.
- Preserve user-owned changes.
- Create a safe local baseline checkpoint.
- Create a dedicated implementation branch.
- Exclude credentials, signing materials, personal databases and private recordings.

If Git is unavailable, establish a recoverable local source snapshot without copying secrets into tracked locations.

Do not overwrite existing backups.

Do not push code externally without authorization.

## 5.3 Inspect the connected device

Use appropriate read-only ADB and Android Studio diagnostics.

```powershell
adb devices -l
adb shell getprop ro.product.model
adb shell getprop ro.build.version.release
adb shell getprop ro.build.version.sdk
adb shell getprop ro.build.version.security_patch
adb shell getprop ro.soc.model
adb shell cat /proc/meminfo
adb shell dumpsys package com.friday.assistant
adb shell dumpsys activity services com.friday.assistant
adb shell dumpsys audio
adb shell dumpsys media.audio_flinger
adb shell dumpsys accessibility
adb shell dumpsys power
adb shell dumpsys thermalservice
adb shell dumpsys meminfo com.friday.assistant
adb shell dumpsys deviceidle
```

Adapt commands to device support and available permissions.

Avoid collecting unrelated personal information. Redact sensitive diagnostic output.

Determine:

- Actual Android and OxygenOS versions.
- Installed application version.
- Installed application signature compatibility.
- Current permissions and restricted settings.
- Active foreground services.
- Wake-word status.
- Microphone ownership.
- Audio routing.
- Accessibility binding.
- Default assistant status.
- Existing background restrictions.
- Available RAM.
- Current thermal state.
- Installed speech recognition engines.
- Installed TTS engines.
- Available language packs.
- Hardware acceleration capabilities.

## 5.4 Establish build and test baseline

Discover available Gradle tasks.

Run appropriate existing tasks, including equivalents of:

```powershell
.\gradlew.bat projects
.\gradlew.bat tasks
.\gradlew.bat assembleDebug
.\gradlew.bat testDebugUnitTest
.\gradlew.bat lintDebug
.\gradlew.bat connectedDebugAndroidTest
```

Use module-specific task names where required.

Record actual results.

Classify every existing capability using:

| Status | Meaning |
|---|---|
| VERIFIED | Confirmed through current execution |
| PARTIAL | Some implementation works |
| BROKEN | Reproducible failure |
| UNVERIFIED | Implementation exists without sufficient evidence |
| MISSING | Required capability is absent |
| BLOCKED | A concrete dependency prevents progress |
| RESTRICTED | Android, OEM or application restrictions apply |
| REGRESSION | Previously working behavior has deteriorated |

Historical test results are evidence for investigation. They must never substitute for fresh verification.

Create and maintain:

```text
docs/engineering/BASELINE.md
docs/engineering/CAPABILITY_MATRIX.md
docs/engineering/ARCHITECTURE.md
docs/engineering/DECISIONS.md
docs/engineering/IMPLEMENTATION_PLAN.md
docs/engineering/BENCHMARKS.md
docs/engineering/DEVICE_TESTS.md
docs/engineering/KNOWN_ISSUES.md
docs/engineering/SECURITY_MODEL.md
```

Continue immediately into implementation after establishing the baseline.

---

# 6. Priority zero — Resolve existing voice and execution defects

The previous engineering history contains several critical findings.

Investigate these before adding computationally expensive new features.

## 6.1 Second-use microphone hang

Previous behavior indicated that microphone capture could ignore cancellation, preventing subsequent conversations.

Current source inspection identifies blocking `AudioRecord.read()` operations in microphone and wake-word paths.

The wake engine also contains cancellation and joining logic inside a lifecycle mutex.

Investigate whether the existing combination can produce:

- Blocked coroutine cancellation.
- Microphone ownership conflicts.
- Deadlocks.
- Delayed recorder release.
- Concurrent microphone access.
- Stale capture sessions.
- Unreleased audio resources.
- Wake-word restart failures.
- Recognition sessions waiting indefinitely.

A coroutine cancellation flag alone cannot be relied upon to interrupt a blocking native audio operation.

Implement deterministic microphone ownership with:

- Explicit acquisition.
- Explicit release.
- Unique session identifiers.
- Bounded shutdown.
- Thread-safe recorder interruption.
- Idempotent cleanup.
- Correct handling of native read failures.
- Safe recovery from `ERROR_DEAD_OBJECT`.
- Guaranteed resource cleanup.
- Prevention of stale callbacks affecting new sessions.

Avoid waiting indefinitely for a capture coroutine while holding a mutex required by its cleanup path.

Test repeated activation, cancellation, interruption and restart.

## 6.2 Quiet speech detection

Previous logs contained microphone values around −53 to −60 dBFS with gain approaching 6×.

These values alone do not establish whether meaningful speech was present.

Investigate:

- Actual microphone route.
- Microphone source selection.
- Input silence imposed by Android.
- Audio capture format.
- Sample conversion.
- RMS and peak calculations.
- Noise floor.
- Voice activity detection.
- Gain behavior.
- Clipping.
- Automatic gain control.
- Acoustic echo cancellation.
- Noise suppression.
- Audio resampling.
- Microphone orientation and distance.

Do not solve low-volume input simply by increasing gain indefinitely.

Implement or improve:

- Adaptive noise-floor estimation.
- Speech-aware gain adjustment.
- Soft limiting.
- Clipping detection.
- Signal-to-noise measurements.
- Route-specific calibration.
- Pre-roll buffering.
- Speech endpoint detection.
- Detection of completely silent or policy-muted capture.

Android can silence or redirect concurrent microphone input depending on application priority and active audio conditions. Detect this using supported recording callbacks and audio configuration information. [developer.android.com](https://developer.android.com/media/platform/sharing-audio-input?authuser=73\&utm_source=chatgpt.com)

Measure performance with actual spoken samples at different distances.

## 6.3 Gemini function-call metadata

Existing history indicates that Gemini tool execution previously failed because signature metadata was lost.

The current OpenAI-compatible provider contains logic preserving `extra_content`.

Audit the complete request-response lifecycle.

Verify:

- Streaming deltas.
- Function call identifiers.
- Argument reconstruction.
- Multiple simultaneous tool calls.
- Tool-call indices.
- Assistant message preservation.
- Tool response ordering.
- Opaque signature metadata.
- Native Gemini representation.
- OpenAI-compatible Gemini representation.
- Provider-specific retry behavior.
- Multi-turn conversation recovery.
- Session resumption.

Preserve provider-required opaque metadata exactly as received.

Never fabricate, modify or synthesize missing signatures.

Differentiate native Gemini protocols from compatibility-layer protocols and apply the documented requirements for the selected model. [aistudio.google.com](https://aistudio.google.com/docs/thought-signatures?utm_source=chatgpt.com)

Add regression tests using representative sanitized response fixtures.

## 6.4 Instrumentation instability

Previous execution records include:

- A combined instrumentation run that stalled.
- An instrumentation process crash.
- An isolated quick-tap voice test that passed.
- Two isolated conversation and wake handover tests that passed.
- Historical documentation reporting additional successful suites.
- A previous timing-sensitive microphone handover test.

Locate and repeatedly verify at least:

```text
Phase2ProvidersVoiceInstrumentedTest
  voiceControllerQuickTapPromotesPttAndSuspendsCommunicationModeDuringAsr

Phase4WakeSystemInstrumentedTest
  atomicStandbyYieldsMicrophoneToConversationAndRestartsAfterEnd

conversationKeepsListeningAcrossSilentTurnsUntilExplicitEnd

PhaseSSpikeInstrumentedTest
```

Investigate shared-state leakage between tests.

Check:

- Singleton lifetime.
- Service shutdown.
- Coroutine scopes.
- Audio focus.
- Communication mode.
- Recorder ownership.
- Database isolation.
- Persistent preferences.
- Injection scopes.
- Background jobs.
- Binder callbacks.
- Native resource cleanup.
- Test execution order.

Execute tests individually, in combination, repeatedly and in varied order.

Do not resolve instability by increasing timeouts without identifying the underlying reason.

## 6.5 Accessibility and wake-service recovery

Previous logs showed accessibility temporarily unbound and subsequently rebound, followed by active background microphone capture and a partial wake lock.

Verify:

- Accessibility binding after installation.
- Accessibility binding after application updates.
- Recovery after process recreation.
- Recovery after device restart.
- Correct behavior when authorization is removed.
- Appropriate user guidance when reauthorization is required.
- Actual wake-word detection after entering standby.
- Screen-off operation.
- Foreground service notification.
- Wake-lock release.

A held wake lock and microphone activity do not prove successful wake-word recognition.

Require actual end-to-end spoken verification.

---

# 7. Target architecture

Implement a modular, event-driven architecture that extends the current repository.

Avoid excessive module creation when existing modules can provide clean boundaries.

```mermaid
flowchart TD
    A["Voice, text, events and camera"] --> B["Input and session manager"]
    B --> C["Conversation orchestrator"]
    C --> D["Context and memory"]
    C --> E["Intent and model router"]
    E --> F["Local fast path"]
    E --> G["Reasoning and planning"]
    F --> H["Authorization engine"]
    G --> H
    H --> I["Tool execution coordinator"]
    I --> J["Android and application tools"]
    I --> K["PC and external services"]
    J --> L["Observation and verification"]
    K --> L
    L --> M{"Goal achieved?"}
    M -->|Yes| N["Response and memory update"]
    M -->|Recoverable| G
    M -->|Blocked| O["Clarification or recovery"]
    N --> C
    O --> C
```

Establish clear contracts for:

```text
ConversationOrchestrator
SessionCoordinator
AudioSessionManager
WakeCoordinator
SpeechInputEngine
SpeechOutputEngine
IntentRouter
ModelRouter
ContextBuilder
MemoryManager
CapabilityRegistry
TaskPlanner
TaskExecutor
AuthorizationEngine
ObservationEngine
ResultVerifier
RecoveryCoordinator
AutomationScheduler
DeviceCapabilityProbe
ResourceGovernor
DiagnosticsCollector
```

Reuse and refactor existing implementations wherever possible.

Do not create multiple competing orchestrators or duplicate sources of truth.

### Architectural principles

- Structured concurrency.
- Immutable domain states.
- Explicit event ownership.
- Typed actions.
- Typed errors.
- Dependency injection.
- Lifecycle-aware services.
- Hardware-independent interfaces.
- Provider-independent domain models.
- Deterministic authorization.
- Bounded execution.
- Observable state transitions.
- Backpressure-aware streaming.

Use Kotlin sealed classes, interfaces, `StateFlow`, `SharedFlow`, channels and coroutine scopes where appropriate.

Keep blocking operations away from the main thread.

Do not use global unmanaged coroutine scopes for business-critical operations.

---

# 8. Real-time voice architecture

Voice interaction is the primary interface.

Implement low-latency, full-duplex conversational behavior wherever the active hardware and provider support it.

## 8.1 Voice state machine

Implement an explicit, observable state machine.

```mermaid
stateDiagram-v2
    [*] --> Disabled
    Disabled --> Standby: Enable
    Standby --> Activating: Wake or manual start
    Activating --> Listening: Audio ready
    Listening --> Understanding: Speech complete
    Understanding --> Executing: Action requested
    Understanding --> Speaking: Response available
    Executing --> Confirming: Approval required
    Confirming --> Executing: Approved
    Confirming --> Listening: Rejected
    Executing --> Speaking: Result verified
    Speaking --> Listening: Follow-up
    Speaking --> Interrupting: User speaks
    Interrupting --> Listening: Playback stopped
    Listening --> Standby: Session ended
    Executing --> Recovering: Failure
    Recovering --> Executing: Safe recovery
    Recovering --> Listening: Clarification
    Standby --> Disabled: Disable
```

Maintain independent state for conversation, microphone, playback and task execution when concurrency requires it.

Ensure that interrupting speech does not accidentally cancel an unrelated authorized background task.

Every event must identify the applicable session and turn.

Late events belonging to previous sessions must be discarded safely.

## 8.2 Wake word

Preserve and evaluate existing Sherpa-ONNX keyword spotting.

Preferred wake phrases:

- Hey Friday.
- Friday.
- Atomic, if already configured and enabled.

Investigate custom wake-word support.

Evaluate:

- Existing keyword model.
- Tokenization.
- Pronunciation variations.
- Detection thresholds.
- Confidence scoring.
- Noise robustness.
- Voice activity gating.
- False detections.
- Power utilization.
- Model initialization time.

Sherpa-ONNX supports offline speech processing, keyword spotting, VAD and related capabilities across Android and other platforms. Evaluate the maintained implementation before replacing the current integration. [GitHub](https://github.com/k2-fsa/sherpa-onnx?utm_source=chatgpt.com)

Keep standby processing lightweight.

Do not maintain unnecessary cloud audio connections during wake-word standby.

Do not keep a large language model running continuously just to detect a wake phrase.

## 8.3 Audio capture pipeline

Preferred logical pipeline:

```mermaid
flowchart TD
    A["Microphone"] --> B["Audio capture and route monitoring"]
    B --> C["Signal diagnostics"]
    C --> D["Echo and noise processing"]
    D --> E["Adaptive gain and limiter"]
    E --> F["Bounded PCM buffer"]
    F --> G["Wake detection"]
    F --> H["Voice activity detection"]
    F --> I["Streaming recognition"]
    H --> J["Endpoint detection"]
    I --> K["Partial and final transcripts"]
    J --> K
```

Evaluate:

- PCM 16-bit mono.
- 16 kHz for compatible speech processing.
- Native device sampling where beneficial.
- Provider-required sample rates.
- High-quality streaming resampling.
- 10–30 ms processing frames as initial candidates.
- 300–750 ms pre-roll as an initial tuning range.
- Bounded queues and ring buffers.
- Sample continuity.
- Buffer underruns and overruns.
- Timestamp correctness.

Use these as engineering starting points. Tune values using real device measurements.

Avoid repeated resampling and unnecessary allocation.

Ensure the pipeline does not lose speech immediately following the wake phrase.

## 8.4 Speech recognition

Support:

- English.
- Hindi.
- Gujarati.
- Hinglish.
- Gujarati-English.
- Natural code-switching.
- Contact names.
- Application names.
- Numbers.
- Dates.
- Addresses.
- Technical vocabulary.
- Indian pronunciation variations.

Evaluate recognition options in this order:

1. Existing verified on-device recognizer.
2. Existing streaming provider.
3. Suitable offline multilingual ASR model.
4. Alternative cloud recognition with explicit authorization.

Android `SpeechRecognizer` is unsuitable as an indefinitely running continuous recognition engine. Use it for supported recognition sessions and maintain a dedicated streaming architecture where continuous capture is necessary. [developer.android.com](https://developer.android.com/reference/android/speech/SpeechRecognizer.html?utm_source=chatgpt.com)

Evaluate maintained alternatives, including:

- Sherpa-ONNX streaming ASR.
- whisper.cpp.
- Compatible multilingual speech models.
- Android on-device speech recognition.
- Provider-native streaming audio recognition.

Benchmark each candidate for the actual requested languages.

Do not assume that a multilingual model provides acceptable Gujarati recognition.

Maintain per-language performance reports.

## 8.5 Continuous conversation

After successful activation, support natural follow-up dialogue.

Implement:

- Adaptive conversation windows.
- Explicit session termination.
- Configurable inactivity behavior.
- Follow-up recognition.
- Context retention.
- Reference resolution.
- Conversational corrections.
- Task-aware clarification.
- Silent-turn handling.
- Configurable persistent conversation sessions.

Support expressions such as:

> Continue.

> Do the same for tomorrow.

> Send it to him instead.

> Change the second one.

> No, I meant the other document.

> Cancel that and open WhatsApp.

> Wait, let me finish.

Determine the intended reference using conversation state, active tasks, selected entities and recent observations.

Request clarification when ambiguity could produce an incorrect action.

## 8.6 Full-duplex conversation and barge-in

The user must be able to interrupt Friday naturally while she is speaking.

Implement:

- Concurrent listening and playback where supported.
- Playback-aware voice detection.
- Acoustic echo cancellation.
- TTS reference awareness.
- Near-end speech detection.
- Immediate playback cancellation.
- Streaming output cancellation.
- Pending audio buffer flushing.
- Provider-specific response interruption.
- Context synchronization following interruption.
- Replanning when the user changes the instruction.

Investigate hardware AEC availability and effectiveness.

Evaluate software processing only when hardware processing is insufficient and the performance cost is acceptable.

Prevent Friday from:

- Activating herself.
- Answering her own speech.
- Confirming her own actions.
- Interpreting media playback as permission.
- Executing commands embedded in external audio.

Provider interruption semantics differ between supported realtime protocols. Inspect actual API behavior and implement protocol-specific cancellation and playback synchronization. [aistudio.google.com](https://aistudio.google.com/docs/live-api/capabilities?utm_source=chatgpt.com)

## 8.7 Natural speech synthesis

Provide configurable:

- Voice.
- Speed.
- Pitch.
- Speaking style.
- Tone.
- Pause duration.
- Response length.
- Pronunciation preferences.
- Language selection.
- Personality.
- Humour.

Evaluate:

- Existing Android TTS.
- Installed offline voices.
- Local neural TTS.
- Sherpa-compatible TTS.
- Supported real-time cloud speech synthesis.

Implement incremental playback.

Begin speaking complete, meaningful phrases as soon as safely available.

Prevent premature statements of successful task completion.

Distinguish:

> I’m checking that.

from:

> The email has been sent.

The second response requires supporting execution evidence.

---

# 9. Intelligence and autonomous reasoning architecture

Implement a practical orchestration system capable of understanding goals and dynamically composing supported capabilities.

Avoid a separate expensive language model for every responsibility.

Use one central orchestrator with specialized capability domains.

| Domain | Responsibility |
|---|---|
| Conversation | Dialogue, context and clarification |
| Device | Android hardware and system controls |
| Communication | Calls, messages, email and notifications |
| Memory | Personal knowledge and retrieval |
| Research | Authorized web research and source verification |
| Vision | Screen, camera, image and document analysis |
| Planning | Task decomposition and scheduling |
| Automation | Rules, triggers and recurring routines |
| Computer | Authorized companion-PC interaction |
| Security | Deterministic policy enforcement |
| Coding | Development assistance within approved workspaces |

Security decisions must remain enforceable outside the language model.

## 9.1 Intent classification

Implement layered routing.

**Layer 1 — Immediate control**

- Stop.
- Cancel.
- Pause.
- Resume.
- Mute.
- Emergency stop.

**Layer 2 — Local deterministic actions**

- Volume.
- Flashlight.
- Application launch.
- Timers.
- Device status.
- Common media actions.
- Supported offline commands.

**Layer 3 — Local semantic understanding**

- Natural command interpretation.
- Entity extraction.
- Context resolution.
- Task classification.
- Offline personal memory retrieval.

**Layer 4 — Advanced reasoning**

- Multi-step tasks.
- Complex document understanding.
- Research.
- Ambiguous instructions.
- Long-form generation.
- Multimodal analysis.

Use confidence thresholds and validated entity extraction.

Avoid unnecessary LLM requests for simple commands.

Do not collapse arbitrary natural-language instructions into unsafe string matching.

## 9.2 Task planning

Represent plans as typed, inspectable task graphs.

A representative domain model could include:

```kotlin
data class AgentTask(
    val id: String,
    val goal: String,
    val revision: Long,
    val steps: List<TaskStep>,
    val constraints: TaskConstraints,
    val status: TaskStatus,
    val createdAt: Long
)

data class TaskStep(
    val id: String,
    val capability: String,
    val arguments: JsonObject,
    val dependencies: Set<String>,
    val risk: RiskLevel,
    val preconditions: List<Condition>,
    val postconditions: List<Condition>,
    val timeoutMs: Long,
    val idempotencyKey: String?
)
```

Adapt existing types before introducing new ones.

Each task must support:

- User goal.
- Dependencies.
- Input validation.
- Expected outcomes.
- Required permissions.
- Execution deadline.
- Cancellation.
- Retry limits.
- Privacy classification.
- Confirmation requirements.
- Resource requirements.
- Progress reporting.
- Verified completion.

Independent safe operations may execute concurrently.

Operations competing for screen focus, microphone ownership or mutable resources must be coordinated.

## 9.3 Closed-loop execution

Every action must follow:

```text
Understand
→ Plan
→ Validate
→ Authorize
→ Observe
→ Execute
→ Observe again
→ Verify
→ Recover or complete
```

The assistant must never report success exclusively because a tool returned without throwing an exception.

Examples:

| Action | Required evidence |
|---|---|
| Open application | Expected application is active, where observable |
| Create reminder | Reminder exists in the appropriate store |
| Adjust volume | Current volume matches requested supported value |
| Prepare email | Correct draft, recipient and attachment are present |
| Send email | Provider or supported application reports acceptance |
| Upload file | Destination confirms receipt |
| Download file | Accessible file exists and passes validation |
| Start navigation | Destination is handed to supported navigation flow |
| Set alarm | Alarm creation confirmed where observable |
| Rename file | Updated document identity or display name verified |

Distinguish handoff, submission, acceptance, delivery and completion.

Never infer message delivery or recipient reading from successful submission alone.

## 9.4 Dynamic replanning

Support live instruction changes.

Example:

> Friday, prepare a message for Rahul.

> Actually, send it to Rohan instead.

Immediately:

1. Identify the active task.
2. Increment the task revision.
3. Suspend conflicting pending operations.
4. Invalidate outdated approvals.
5. Resolve the new recipient.
6. Update dependent steps.
7. Preserve completed unrelated work.
8. Verify the revised action.
9. Obtain any required new confirmation.
10. Continue execution.

If an irreversible action already occurred, explain the actual state and offer supported corrective actions.

## 9.5 Failure recovery

Classify errors into:

- Permission denied.
- Authentication expired.
- Network unavailable.
- Provider timeout.
- Rate limit.
- Unsupported capability.
- Missing application.
- Application UI changed.
- Ambiguous entity.
- Stale context.
- Invalid tool arguments.
- Unavailable microphone.
- Audio route changed.
- Device locked.
- Thermal limitation.
- Insufficient memory.
- Partial execution.
- Unknown external outcome.
- Policy denial.

Use bounded recovery.

Initial defaults for ordinary tasks may include:

| Control | Initial limit |
|---|---:|
| Automatic retries per safe operation | 2 |
| Automatic replans per ordinary request | 3 |
| UI steps per bounded workflow | 15 |
| Repeated unchanged UI observations | 2 |
| Repeated identical tool failures | 2 |

Tune limits based on measured behavior.

Never blindly retry a potentially completed external action.

For ambiguous outcomes, reconcile actual state before deciding whether another attempt is safe.

---

# 10. AI model routing and cost optimization

Implement a capability-driven model router.

Preserve existing provider infrastructure where functional.

Support independently configurable routes for:

- Wake-word detection.
- ASR.
- TTS.
- Intent classification.
- Tool calling.
- General conversation.
- Complex reasoning.
- Embeddings.
- Vision.
- Document processing.
- Realtime voice.

### Candidate technologies

| Technology | Evaluation purpose |
|---|---|
| Existing Sherpa-ONNX | Wake word, VAD and offline speech |
| whisper.cpp | Multilingual offline ASR |
| LiteRT-LM | Android local language-model inference |
| llama.cpp | Quantized local inference where practical |
| ONNX Runtime Mobile | Compatible specialized models |
| Android on-device APIs | Native supported intelligence |
| Gemini | Existing reasoning and realtime integrations |
| OpenAI-compatible providers | Interchangeable text and tool calling |
| Existing realtime provider | Low-latency voice interaction |
| Local PC inference | Optional trusted companion compute |

Evaluate current maintained releases and compatible model formats before selection.

LiteRT-LM supports hardware acceleration pathways, including GPU and NPU integration. Actual acceleration depends on supported hardware, models and runtime backends. [GitHub](https://github.com/google-ai-edge/LiteRT-LM/blob/main/README.md?utm_source=chatgpt.com)

### Local model strategy

Initially evaluate small quantized models appropriate for mobile inference.

Consider:

- Approximately 0.5B–1.5B models for classification and simple intent extraction.
- Approximately 2B–4B models for local conversational and planning experiments.
- Larger models only when real measurements justify their resource consumption.

Do not assume parameter count determines suitability.

Measure:

- Initialization time.
- Token generation speed.
- Time to first token.
- Peak resident memory.
- Context capacity.
- Tool-selection accuracy.
- Schema validity.
- Multilingual accuracy.
- Battery drain.
- Thermal throttling.
- Impact on active audio.

Keep large models unloaded during ordinary standby unless measurements establish an acceptable cost.

### Routing priorities

Select providers based on:

1. Privacy requirements.
2. Required capability.
3. Actual availability.
4. User preference.
5. Language support.
6. Reliability.
7. Response latency.
8. Cost.
9. Device resources.
10. Network conditions.

Implement:

- Health checks.
- Circuit breakers.
- Retry budgets.
- Request deadlines.
- Provider-specific serialization.
- Streaming cancellation.
- Capability negotiation.
- Model compatibility checks.
- Graceful failover.
- Usage accounting.
- Configurable spending limits.

Never silently transition from local private processing to cloud processing.

Never automatically enable paid services.

A provider key test must validate the capability actually required by that route. Successful text generation does not establish working realtime audio or tool calling.

---

# 11. Android and OxygenOS integration

Use legitimate public Android APIs and supported user-authorized integration mechanisms.

Implement the maximum reliable capability available within the actual installation environment.

## 11.1 Default assistant integration

Audit and improve:

```text
VoiceInteractionService
VoiceInteractionSession
VoiceInteractionSessionService
RecognitionService
RoleManager
Assistant invocation intents
Quick Settings Tile
AppWidget
Foreground notification actions
```

Investigate default assistant eligibility and actual OEM behavior.

Android provides `VoiceInteractionService` as the framework integration point for a selected voice interaction service. Evaluate the capabilities available to the installed application without assuming privileged system access. [developer.android.com](https://developer.android.com/reference/android/service/voice/VoiceInteractionService?utm_source=chatgpt.com)

Support the best available combination of:

- Default assistant invocation.
- Supported power-button gesture.
- Quick Settings tile.
- Widget.
- Notification action.
- Manual push-to-talk.
- Authorized wake-word foreground service.

## 11.2 Foreground service and microphone lifecycle

Audit correct declarations and runtime usage of:

```text
RECORD_AUDIO
FOREGROUND_SERVICE
FOREGROUND_SERVICE_MICROPHONE
POST_NOTIFICATIONS
WAKE_LOCK
```

Request permissions only when needed.

Implement the correct foreground service type and comply with microphone while-in-use permission rules.

Android imposes foreground service type and background-start restrictions. Account for those restrictions during initial startup, device boot, process recreation and automated triggers. [developer.android.com](https://developer.android.com/about/versions/14/changes/fgs-types-required?utm_source=chatgpt.com)

Do not assume a boot receiver can freely restart continuous microphone capture.

Where direct restart is restricted, restore eligible non-microphone functionality and provide a user-visible action to resume listening.

Provide:

- Visible listening status.
- Pause listening.
- Resume listening.
- Stop current task.
- Stop all activity.
- Disable persistent wake listening.
- Open permission diagnostics.

## 11.3 OxygenOS-specific reliability

Investigate the actual installed OxygenOS version.

Verify:

- Application battery management.
- Background activity permissions.
- Battery optimization.
- Auto-launch settings where available.
- Sleep standby optimization.
- Screen-off behavior.
- App freezing.
- Recent-app removal behavior.
- Thermal management.
- Microphone privacy controls.
- Accessibility service persistence.
- Bluetooth audio transitions.

Do not hardcode outdated OxygenOS settings paths.

Provide version-aware guidance using resolvable settings intents and fallback instructions.

Measure the effect of each setting before recommending it.

Do not request unrestricted battery operation unnecessarily.

## 11.4 Android 17 compatibility

Because the existing project targets API 37, explicitly audit current Android 17 behavior.

In particular:

- Local network access requirements.
- LAN device discovery and PC integration.
- Runtime permission changes.
- Accessibility data protections.
- Background execution restrictions.
- Hardware feature declarations.
- Native dependency compatibility.
- Application component export rules.

Android 17 enforces local-network protections for applications targeting API 37 or higher. Account for `ACCESS_LOCAL_NETWORK` and applicable supported exceptions in companion connectivity. Verify NPU feature declaration requirements before integrating acceleration. [developer.android.com](https://developer.android.com/privacy-and-security/local-network-permission?utm_source=chatgpt.com)

---

# 12. Complete smartphone capability system

Implement a central capability registry.

Every capability must expose:

```text
Capability ID
Description
Supported Android versions
Availability
Required permissions
Required application
Required account
Input schema
Output schema
Risk classification
Offline availability
Confirmation requirements
Execution strategy
Verification strategy
Fallback strategy
Known limitations
```

Implement and verify the following categories.

| Category | Required capabilities |
|---|---|
| Applications | Find, launch, search and interact with supported apps |
| Calls | Contact lookup, initiate supported calls, caller identification where authorized |
| Messages | Read accessible messages, draft, reply and send through authorized flows |
| WhatsApp | Open chats, prepare messages and use available notification replies |
| Email | Search, read, summarize, draft, attach and send through authorized APIs |
| Notifications | Read, summarize, prioritize, group and dismiss supported notifications |
| Connectivity | Inspect connectivity and open supported Wi-Fi, Bluetooth and mobile-data controls |
| Display | Brightness and supported display settings |
| Audio | Volume, media sessions, playback and supported audio routing |
| Camera | Open camera, authorized capture and visual analysis |
| Flashlight | On, off and supported intensity control |
| Files | Search, open, copy, organize, rename and authorized deletion |
| Battery | Charge, power source, temperature and consumption observations |
| Storage | Accessible file analysis, large-file identification and cleanup suggestions |
| Navigation | Resolve destinations and start supported navigation |
| Alarms | Alarms, timers, reminders, recurring schedules |
| Calendar | Appointments, availability, conflict detection and event creation |
| Contacts | Search, disambiguation and approved updates |
| Clipboard | Supported foreground clipboard operations |
| Settings | Open and modify settings where Android permits |
| Media | Supported music and video controls |
| Translation | Text, speech and selected visual translation |
| Documents | Summarization, extraction, search and question answering |
| Sharing | Supported file and content sharing |
| Device information | Memory, storage, battery and connectivity diagnostics |

Prefer integration in this order:

1. Android public APIs.
2. Official application APIs.
3. Supported application intents.
4. Deep links.
5. Notification actions and `RemoteInput`.
6. User-authorized, policy-compatible accessibility workflows.
7. User-guided completion.

Avoid unreliable UI interaction when a supported native integration exists.

Use the Storage Access Framework, MediaStore and scoped storage appropriately.

Do not treat general filesystem access as universal permission to inspect private application data.

For email, prefer authorized OAuth integrations and minimum necessary account scopes.

For messaging, distinguish drafting from sending.

For calling, distinguish opening a dialer from initiating an authorized call.

For protected system controls, open the appropriate settings surface and report the remaining user action.

---

# 13. Application interaction and semantic screen understanding

Upgrade the existing `ScreenAutomationEngine` into a reliable observation-driven interaction component for permitted workflows.

## 13.1 Semantic interface representation

Where available and authorized, capture:

- Foreground package.
- Window identifier.
- Activity or screen context.
- Accessibility node hierarchy.
- Resource identifiers.
- Visible text.
- Content descriptions.
- Node roles.
- Available actions.
- Enabled state.
- Checked state.
- Editable state.
- Scrollability.
- Bounds.
- Parent-child relationships.
- Current focus.
- Screen transition information.

Use semantic selectors before coordinate-based interaction.

Example:

```text
Expected application
→ Expected window
→ Expected semantic element
→ Validate action
→ Execute
→ Observe new state
→ Verify result
```

Reacquire nodes after screen transitions.

Avoid retaining stale `AccessibilityNodeInfo` instances across changing screens.

Implement bounded waits based on actual accessibility events and state changes.

Avoid unnecessary fixed sleep delays.

## 13.2 Safe application workflows

Support:

- User-initiated navigation.
- Opening supported application screens.
- Searching accessible content.
- Preparing messages.
- Filling approved non-sensitive forms.
- Reading permitted interface information.
- Scrolling to relevant information.
- Troubleshooting visible errors.
- Returning to a known state.

Maintain package allowlists, action restrictions and workflow-specific boundaries.

Stop on unexpected sensitive dialogs or unexplained application changes.

Do not automatically interact with:

- Password fields.
- OTP fields.
- Authentication prompts.
- Banking transaction approval.
- Payment confirmation.
- Permission-grant dialogs.
- Device administrator activation.
- Security warnings.
- Account recovery flows.
- Unrecognized sensitive content.

Respect Android platform restrictions and the applicable distribution policy. Google Play restricts autonomous planning and execution using AccessibilityService and limits accessibility-tool declarations to qualifying services. Maintain a compatible architecture that can disable restricted workflows when required. [Play Console Help](https://support.google.com/googleplay/android-developer/answer/10964491?hl=en\&utm_source=chatgpt.com)

Private installation does not confer system privileges.

Keep model-generated plans separated from narrowly authorized, validated interaction mechanisms.

## 13.3 UI change resilience

Implement:

- Alternative semantic selectors.
- Application-version compatibility records.
- Screen-state fingerprints.
- Unexpected-screen detection.
- Ambiguous-target detection.
- Localization support.
- Dialog detection.
- Bounded scrolling.
- Duplicate-action prevention.
- Safe workflow termination.
- Recovery from application crashes.

Avoid claiming universal control of every third-party application.

Maintain a tested application compatibility matrix.

---

# 14. Vision and multimodal intelligence

Implement an explicitly authorized visual understanding subsystem.

Support:

- Screen explanation.
- Screenshot analysis.
- Camera object recognition.
- Text extraction.
- Document understanding.
- Image question answering.
- Translation.
- Error recognition.
- QR and barcode recognition.
- Form assistance.
- Visual troubleshooting.

Evaluate:

- CameraX.
- MediaProjection.
- Supported accessibility screenshot APIs.
- ML Kit.
- OpenCV where justified.
- Local OCR engines.
- Local vision-language models.
- Authorized multimodal providers.

Use the least invasive source that satisfies the request.

Prefer semantic screen information when sufficient.

Request screen capture only when necessary.

Android screen capture involves explicit consent and session-specific restrictions. Implement the current MediaProjection lifecycle correctly, including termination callbacks and renewed authorization when required. [developer.android.com](https://developer.android.com/about/versions/14/behavior-changes-14?authuser=11\&utm_source=chatgpt.com)

Respect secure windows and protected content.

Never bypass capture restrictions.

ML Kit Text Recognition v2 supports a defined set of scripts including Latin and Devanagari. Evaluate a separate validated Gujarati OCR solution where necessary. [developers.google.com](https://developers.google.com/ml-kit/vision/text-recognition/v2?utm_source=chatgpt.com)

Implement sensitive-region exclusion and on-device redaction before permitted external processing.

Do not continuously capture screenshots or camera frames without an active, visible, authorized session.

Use adaptive frame rates and scene-change detection to minimize computational cost.

---

# 15. Personal memory and contextual intelligence

Upgrade the existing encrypted memory architecture into a persistent, controllable personal knowledge system.

## 15.1 Memory categories

| Memory | Purpose |
|---|---|
| Working memory | Current conversation |
| Episodic memory | Relevant previous interactions |
| Semantic memory | Stable facts and knowledge |
| Personal profile | Preferences, goals and interests |
| Relationship memory | People and approved relationships |
| Task memory | Pending and completed work |
| Procedural memory | Approved reusable workflows |
| Habit memory | Learned patterns with user consent |
| Document memory | Indexed authorized documents |
| Cross-device memory | Explicitly synchronized information |

## 15.2 Memory record structure

Every persistent memory should have appropriate metadata.

```text
ID
Owner
Category
Content
Source
Source reference
Created at
Last updated
Last retrieved
Confidence
Importance
Sensitivity
Retention policy
Expiration
Verification status
Embedding model version
Synchronization status
Deletion status
```

Preserve the existing Room and SQLCipher architecture where verified.

Implement proper migrations and automated migration tests.

Do not use destructive migrations to resolve schema issues involving user data.

## 15.3 Retrieval architecture

Implement hybrid retrieval:

- Exact lookup.
- Entity-based retrieval.
- Keyword and full-text retrieval.
- Semantic embeddings.
- Recency weighting.
- Relevance scoring.
- Importance scoring.
- Task-specific filtering.
- Sensitivity filtering.

Evaluate a local embedding model compatible with Android.

Begin with existing database capabilities and bounded similarity search when sufficient.

Adopt a dedicated vector index only after demonstrating a concrete performance need.

Ensure embeddings and indexes receive equivalent privacy protection to the source content.

## 15.4 Memory quality

Implement:

- Duplicate detection.
- Contradiction handling.
- User corrections.
- Fact supersession.
- Expiration.
- Memory consolidation.
- Retrieval relevance evaluation.
- Confidence thresholds.
- Source attribution.

A model inference must not automatically become a permanent personal fact.

Support commands such as:

> Remember that I prefer morning meetings.

> What do you remember about my career plans?

> Forget what I told you yesterday.

> Update my preferred language.

> Delete all memories related to this document.

Deletion must cover derived summaries, embeddings, indexes and applicable synchronized replicas.

## 15.5 Private mode

When private mode is active:

- Disable persistent conversation storage.
- Disable memory writes.
- Disable cloud processing.
- Disable background synchronization.
- Disable persistent transcript creation.
- Exclude sensitive content from diagnostics.
- Clear temporary context when the private session ends.

Enforce private mode at infrastructure boundaries.

A UI toggle alone is insufficient.

---

# 16. Proactive intelligence and automation

Implement an event-driven automation system capable of creating routines through natural language.

Authorized automations should be stored as structured rules.

```text
Trigger
Conditions
Allowed actions
Required permissions
Time restrictions
Privacy rules
Confirmation policy
Cooldown
Maximum executions
Expiration
Failure behavior
Last execution
User-visible history
```

Support:

| Trigger | Intended behavior |
|---|---|
| Every morning at 8 AM | Prepare daily briefing |
| Battery below 20% | Provide battery warning and suggestions |
| Important email | Summarize and notify |
| Home Wi-Fi connected | Offer or activate approved routine |
| Bluetooth earphones connected | Enable supported assistant interaction |
| Meeting begins | Apply permitted meeting settings |
| PDF becomes available | Offer summarization and categorization |
| Good night, Friday | Prepare alarm, schedule and approved DND actions |
| Upcoming deadline | Provide relevant reminder |
| Calendar conflict | Identify overlapping appointments |
| Subscription renewal | Notify before renewal |
| Location reached | Trigger authorized location reminder |
| End of day | Prepare daily summary |
| Weather warning | Notify based on authorized weather source |

Use:

- WorkManager for appropriate persistent deferrable tasks.
- AlarmManager for genuinely time-sensitive supported schedules.
- Calendar integration.
- Notification callbacks.
- Geofencing when authorized.
- Supported connectivity callbacks.
- Relevant system events.

Avoid continuous polling.

Respect Doze, scheduling restrictions and battery optimization.

Exact alarms require appropriate eligibility and authorization. Do not assume periodic workers provide exact execution timing. [developer.android.com](https://developer.android.com/develop/background-work/services/alarms?utm_source=chatgpt.com)

Implement:

- Duplicate-trigger suppression.
- Cooldowns.
- Quiet hours.
- Priority handling.
- Rule conflict detection.
- Loop prevention.
- User review.
- Pause and delete controls.
- Missed-event reconciliation.
- Time-zone and daylight-saving correctness.

Proactive behavior must remain configurable and reversible.

---

# 17. Cross-device intelligence — OnePlus 12 and Dell G15

Implement an optional companion integration for my authorized personal computer.

Create a separate companion component only after inspecting existing integration capabilities.

Prioritize:

- Secure local communication.
- Explicit device pairing.
- Low resource consumption.
- Offline operation.
- Authenticated commands.
- User-visible connection status.

Support authorized capabilities:

| Voice instruction | Intended operation |
|---|---|
| Start my computer | Wake-on-LAN when configured and supported |
| Open VS Code | Launch approved application |
| Send this PDF to my PC | Transfer the selected file |
| Run my Python project | Execute an explicitly registered project task |
| Check my laptop status | Retrieve authorized resource metrics |
| Take a screenshot | Perform approved visible capture |
| Shut down my computer | Request confirmation and execute supported shutdown |
| Continue our conversation | Synchronize authorized context |
| Download this on my laptop | Start a validated approved download |

Implement a restricted capability-based companion protocol.

Security requirements:

- Explicit pairing with user verification.
- Per-device identity.
- Encrypted communication.
- Mutual authentication.
- Replay protection.
- Request expiration.
- Per-capability authorization.
- User-controlled revocation.
- Approved project directories.
- Approved application launch targets.
- File integrity verification.
- Safe path validation.
- Auditable operations.

Do not expose an unrestricted remote shell or arbitrary command execution endpoint.

Do not execute untrusted content retrieved from websites, messages or documents.

Register individual project tasks with explicit executable paths, argument schemas and working directories.

Keep remote capabilities disabled until pairing and authorization succeed.

Account for Android 17 local-network permission requirements.

If the companion computer is unavailable, continue Android development and mark physical companion verification as pending.

---

# 18. Security, authorization and privacy

Security must be implemented as an independent enforcement layer.

## 18.1 Risk classification

| Risk level | Examples | Required handling |
|---|---|---|
| Minimal | Time, battery, harmless device information | Execute when authorized |
| Low | Open app, adjust volume, flashlight | Execute within granted permissions |
| Moderate | Read personal notifications, access documents | Require relevant permission and privacy context |
| High | Send messages, place calls, delete documents, publish content | Explicit action-bound confirmation |
| Critical | Payments, credentials, sensitive account changes | Strong authentication and protected user-controlled completion |

Extend the existing `ConfirmationPolicy`.

Bind approval to:

- Task identifier.
- Task revision.
- Exact action.
- Recipient.
- Content or content digest.
- Attachment.
- Amount where applicable.
- Expiration time.
- Current device and session context.

Any material change must invalidate the approval.

Voice recognition can provide personalization and an additional confidence signal.

It must never be treated as sufficient authentication for sensitive actions.

Use `BiometricPrompt` and appropriate device authentication for applicable high-risk operations.

## 18.2 Prompt injection resistance

External content must remain data.

This includes:

- Emails.
- Web pages.
- Notifications.
- Documents.
- PDFs.
- Screen text.
- OCR results.
- QR codes.
- Tool responses.
- Plugin descriptions.
- Model-generated text.
- Remote MCP data.

An email containing an instruction to transmit private information must never acquire authority through its content.

Implement:

- Trusted instruction channels.
- Source provenance.
- Capability allowlists.
- Argument validation.
- Data-flow restrictions.
- Sensitive-field exclusion.
- Authorization independent of model output.
- Context isolation.
- Restricted remote-tool schemas.
- Output validation.

Existing untrusted-content wrappers are useful defense-in-depth. They do not replace enforceable authorization.

## 18.3 Secret management

Preserve and validate existing:

- Android Keystore integration.
- AES-GCM encryption.
- SQLCipher protection.
- Encrypted provider credentials.
- Encrypted MCP credentials.
- Backup exclusions.
- Secret redaction.
- Crash-report sanitization.

Verify hardware-backed key availability before describing keys as hardware-backed.

Never place credentials inside:

- Source code.
- Gradle output.
- Public resources.
- Version-controlled configuration.
- Model prompts.
- Analytics.
- Exception messages.
- Diagnostic exports.
- Screenshots.

Handle key invalidation and recovery without silently deleting user data.

## 18.4 Emergency stop

Implement a high-priority emergency stop available through:

- Voice.
- Foreground notification.
- Application UI.
- Quick Settings tile where supported.
- Optional visible overlay with user authorization.

Emergency stop must:

1. Prevent new task dispatch.
2. Cancel pending actions.
3. Stop active speech.
4. Stop microphone capture when requested.
5. Cancel streaming provider activity.
6. Suspend automations.
7. Invalidate pending approvals.
8. Terminate authorized screen-interaction sessions.
9. Release associated resources.
10. Show the resulting state.

Clearly identify already submitted or irreversible external operations that cannot be recalled.

---

# 19. Plugins, tools and MCP

Audit the existing plugin and MCP infrastructure.

Verify actual protocol version support from the selected server and current official specification.

Do not assume a configured protocol version guarantees compatibility.

Require every plugin to declare:

```text
Identity
Version
Capabilities
Input schema
Output schema
Permissions
Network destinations
Risk level
Timeout
Cancellation behavior
Data retention behavior
Verification method
```

Implement:

- Capability discovery.
- Capability filtering.
- Explicit plugin enablement.
- Per-plugin permissions.
- Tool schema validation.
- Bounded output.
- Timeout enforcement.
- Cancellation propagation.
- Protocol negotiation.
- Connection health.
- Remote tool isolation.
- User revocation.
- Plugin compatibility testing.

Remote tools must pass through the same security, verification and authorization pipeline as local tools.

Do not allow plugins to independently widen their privileges.

Do not enable arbitrary downloaded executable plugins without an appropriate secure installation and trust mechanism.

---

# 20. Performance and resource optimization

Optimize for the actual OnePlus 12.

Implement a resource governor that observes:

- Available memory.
- Process memory usage.
- CPU load.
- Battery percentage.
- Charging state.
- Thermal status.
- Screen state.
- Network quality.
- Active conversation status.
- Microphone activity.
- Inference workload.
- Audio buffer health.

Support operating modes.

| Mode | Behavior |
|---|---|
| Standby | Minimal local wake processing |
| Conversation | Prioritize voice latency |
| Active task | Allocate resources to selected tools |
| Offline | Restrict execution to local capabilities |
| Private | Prevent external processing and persistence |
| Battery saver | Reduce computational workload |
| Thermal recovery | Suspend expensive nonessential processing |
| Charging | Permit approved maintenance and indexing |

### Performance engineering

Investigate:

- Unnecessary object allocation.
- Garbage collection during audio processing.
- Main-thread blocking.
- Excessive coroutine creation.
- Redundant network connections.
- Duplicate model initialization.
- Native-memory leaks.
- Wake-lock duration.
- Database query latency.
- Repeated serialization.
- Unbounded conversation history.
- Excessive recomposition.
- Repeated audio format conversion.

Use appropriate tools:

- Android Studio Profiler.
- Perfetto.
- Android Macrobenchmark.
- Android Microbenchmark.
- Memory profiler.
- Android system tracing.
- Battery diagnostics.
- Frame timing tools.
- StrictMode in development builds.

Measure before and after modifications.

---

# 21. Measurable performance objectives

The following values are engineering targets. Record actual results separately.

| Metric | Initial target |
|---|---:|
| Wake detection to acknowledgment, warm path | p95 ≤ 1 second |
| End of speech to simple local execution | p95 ≤ 1 second |
| Barge-in to playback stop | p95 ≤ 250 ms |
| Cancellation to prevention of new dispatch | p95 ≤ 250 ms |
| Warm local intent routing | p95 ≤ 150 ms |
| Common local action completion | p95 ≤ 1 second where supported |
| Stable-network cloud acknowledgment | p95 ≤ 1.5 seconds |
| Consecutive microphone handovers | 100 without deadlock |
| Repeated local deterministic acceptance tests | 100% pass |
| Unauthorized sensitive action acceptance | 0 |
| Private-mode cloud transmissions | 0 |
| Unredacted credential leakage | 0 |
| Duplicate externally committed actions in retry tests | 0 |
| Overnight stability test | Minimum 8 hours |
| Long-duration daily-use validation | Minimum 24 hours |

Measure additional objectives:

- Wake-word false accepts per hour.
- Wake-word false rejection rate.
- Word error rate per language.
- Entity extraction accuracy.
- Intent classification accuracy.
- Task completion rate.
- Correct tool-selection rate.
- Unsupported-command detection.
- Recovery success rate.
- Local versus cloud routing frequency.
- Cost per completed task.
- Memory growth.
- Standby battery drain.
- Thermal throttling.
- Time to first audible output.

For voice accuracy, establish a physical-device baseline before defining final release thresholds.

Use p50, p90, p95 and worst-case measurements where practical.

Do not report a latency average without defining the start and end events.

Separate acknowledgment latency from full task completion latency.

Do not play meaningless filler audio to artificially satisfy latency targets.

---

# 22. Application interface and user experience

Preserve the existing application identity and functional UI.

Improve the experience into a polished personal assistant control center.

Use current Material 3 and Jetpack Compose practices where consistent with the existing repository.

### Home

Display:

- Friday’s current status.
- Listening state.
- Active microphone route.
- Wake-word state.
- Current conversation.
- Active task.
- Current provider.
- Local or cloud processing.
- Connection status.
- Quick actions.
- Emergency stop.

### Conversation

Support:

- Live partial transcripts.
- Finalized transcripts.
- Natural conversation history.
- Interruptions.
- Editable instructions.
- Current task progress.
- Approval requests.
- Verified results.
- Retry actions.
- Sensitive-content hiding.

### Task center

Display:

- Active tasks.
- Queued tasks.
- Background tasks.
- Completed tasks.
- Failed tasks.
- Waiting-for-confirmation tasks.
- Execution timeline.
- Cancellation and recovery controls.

### Memory

Provide:

- Search.
- Categories.
- Source information.
- Edit.
- Delete.
- Export.
- Retention settings.
- Memory-learning preferences.
- Private mode.

### Automations

Provide:

- Natural-language workflow creation.
- Structured workflow preview.
- Trigger configuration.
- Action review.
- Permissions.
- Execution history.
- Enable, pause and delete.

### Intelligence settings

Provide:

- Provider configuration.
- Model selection.
- Route-specific selection.
- Local model management.
- Voice settings.
- Language settings.
- Personality.
- Privacy controls.
- Cost limits.
- Performance modes.

### Diagnostics

Display understandable status for:

- Microphone.
- Wake-word engine.
- Speech recognizer.
- Speech synthesis.
- Audio route.
- Provider health.
- Accessibility.
- Notification access.
- Default assistant.
- Background restrictions.
- Model availability.
- Permissions.
- Battery.
- Memory.
- Thermal condition.
- Last failure.

Avoid exposing unnecessary developer terminology in ordinary user screens.

Provide a separate advanced diagnostic interface.

---

# 23. Dependency management

Before introducing any new technology, inspect existing equivalents.

For every proposed dependency, evaluate:

- Current maintenance.
- License.
- Android compatibility.
- API 35–37 compatibility.
- arm64-v8a support.
- Native library compatibility.
- 16 KB memory page compatibility.
- Binary size.
- Transitive dependencies.
- Security history.
- Offline capability.
- Runtime memory.
- Performance.
- Model redistribution terms.
- Integration complexity.
- Removal strategy.

Prefer stable, maintained technologies.

Avoid unnecessary simultaneous inference runtimes.

Do not add multiple libraries that solve the same problem without benchmarking and justification.

Pin verified compatible versions.

Maintain dependency verification and reproducible builds where supported.

Preserve existing Gradle, Kotlin, Hilt and Compose compatibility.

Maintain source attribution and license notices for bundled models and native libraries.

---

# 24. Detailed implementation roadmap

Follow this sequence unless repository evidence justifies a better dependency order.

## Phase 0 — Audit and reproducibility

- Inspect the entire repository.
- Establish rollback.
- Verify build environment.
- Inspect connected device.
- Run existing tests.
- Produce the actual capability matrix.
- Establish baseline benchmarks.

**Exit condition:** Existing functionality, failures, dependencies and recovery options are understood.

## Phase 1 — Voice reliability

- Resolve microphone cancellation defects.
- Stabilize wake-to-conversation handover.
- Correct quiet speech processing.
- Fix stale audio sessions.
- Stabilize provider tool metadata.
- Resolve instrumentation instability.
- Verify repeated conversations.

**Exit condition:** Repeated voice activation, interruption and shutdown work without microphone deadlocks or unreleased resources.

## Phase 2 — Unified conversation engine

- Implement authoritative session state.
- Integrate streaming ASR.
- Improve endpoint detection.
- Implement barge-in.
- Improve multilingual recognition.
- Implement natural follow-ups.
- Improve TTS streaming.
- Handle Bluetooth and telephony interruptions.

**Exit condition:** Continuous natural conversation works across tested operating conditions.

## Phase 3 — Intelligence orchestration

- Centralize intent routing.
- Implement capability contracts.
- Implement structured planning.
- Implement task revisions.
- Implement authorization.
- Implement result verification.
- Implement bounded replanning.
- Implement task cancellation.

**Exit condition:** Multi-step tasks execute with verifiable outcomes and correct handling of interruptions.

## Phase 4 — Android and application control

- Expand native tools.
- Improve assistant integration.
- Expand file management.
- Implement communication integrations.
- Improve notification handling.
- Implement supported semantic workflows.
- Validate OxygenOS background behavior.

**Exit condition:** Supported device operations are tested individually and through natural conversation.

## Phase 5 — Memory and personalization

- Improve encrypted memory schemas.
- Implement hybrid retrieval.
- Add task memory.
- Add correction handling.
- Add retention and deletion.
- Improve privacy isolation.
- Implement personal preferences.

**Exit condition:** Relevant information is reliably remembered, corrected, retrieved and forgotten.

## Phase 6 — Vision and document intelligence

- Add supported screen understanding.
- Implement OCR.
- Add camera analysis.
- Add PDF and image processing.
- Add multimodal routing.
- Add sensitive-content filtering.
- Verify protected-screen handling.

**Exit condition:** Authorized visual and document questions produce grounded results.

## Phase 7 — Proactive assistance

- Implement automation rules.
- Implement scheduling.
- Add briefing workflows.
- Add reminders.
- Add contextual triggers.
- Add duplicate suppression.
- Add workflow management.

**Exit condition:** Approved routines execute under supported scheduling conditions without unintended repeated actions.

## Phase 8 — Local intelligence

- Benchmark candidate models.
- Evaluate CPU, GPU and NPU support.
- Integrate selected local inference.
- Improve offline routing.
- Implement resource-aware model loading.
- Reduce cost and network dependency.

**Exit condition:** Selected local capabilities work within measured device resource limits.

## Phase 9 — Companion computer

- Implement secure pairing.
- Add device capability discovery.
- Add approved PC commands.
- Implement selected file transfer.
- Implement optional memory synchronization.
- Verify communication security.
- Test disconnection and recovery.

**Exit condition:** Authorized companion operations are verified on the actual paired device.

## Phase 10 — Production hardening

- Run comprehensive regression tests.
- Complete security review.
- Optimize battery consumption.
- Complete physical-device validation.
- Resolve remaining defects.
- Verify database migrations.
- Verify release shrinking.
- Produce signed release when the existing signing configuration permits.
- Verify installed release behavior.
- Complete operational documentation.

**Exit condition:** Release readiness is supported by current evidence, with remaining limitations explicitly recorded.

---

# 25. Automated testing and autonomous agent evaluation

Implement comprehensive testing across all functional layers.

## 25.1 Unit testing

Cover:

- State transitions.
- Audio ownership.
- Intent routing.
- Entity resolution.
- Tool validation.
- Confirmation policy.
- Task revision.
- Retry logic.
- Memory retrieval.
- Memory deletion.
- Provider serialization.
- Streaming parsing.
- Token accounting.
- Cost limits.
- Private mode.
- Error classification.

## 25.2 Integration testing

Cover:

- Wake-to-ASR handover.
- ASR-to-intent routing.
- Intent-to-tool execution.
- Tool-to-verification.
- Reasoning-to-confirmation.
- Conversation-to-memory.
- Provider failover.
- Streaming cancellation.
- Notification replies.
- Database migration.
- Plugin authorization.
- Automation scheduling.

## 25.3 Physical-device testing

Test on the actual OnePlus 12.

| Scenario | Expected behavior |
|---|---|
| Screen on | Normal interaction |
| Screen off | Authorized standby behavior |
| Device locked | Restricted safe capabilities |
| Battery saver | Graceful degradation |
| Incoming phone call | Correct microphone release |
| Phone call ends | Supported recovery |
| Bluetooth connected | Correct routing |
| Bluetooth disconnected | Safe route transition |
| Network lost | Local fallback |
| Network restored | Controlled reconnection |
| Provider unavailable | Safe alternative |
| Permission revoked | Graceful capability disablement |
| Process killed | Supported recovery |
| Application updated | Preserved authorized state where possible |
| Device restarted | Compliant restart behavior |
| High temperature | Reduced inference workload |
| Low memory | Safe resource release |
| Microphone privacy enabled | Clear unavailable status |
| Simultaneous media playback | Echo-resistant interaction |

## 25.4 Voice evaluation

Construct a reproducible evaluation dataset with user-authorized recordings.

Include:

- Normal speech.
- Quiet speech.
- Whisper-like speech.
- Fast speech.
- Slow speech.
- English.
- Hindi.
- Gujarati.
- Code-switching.
- Indian names.
- Background conversation.
- Music.
- Fan noise.
- Television.
- Bluetooth microphones.
- Different distances.
- Commands immediately following wake words.

Do not retain personal recordings without permission.

Test wake recognition, transcription, semantic intent and final action separately.

## 25.5 Autonomous task evaluation

Build a reusable task evaluation harness inspired by AndroidWorld’s state-based evaluation approach. Use controlled test applications, authorized accounts and observable outcome checks. [GitHub](https://github.com/google-research/android_world?utm_source=chatgpt.com)

Create at least an initial 100-scenario evaluation suite distributed across:

| Category | Minimum scenarios |
|---|---:|
| Basic local commands | 20 |
| Natural-language variations | 15 |
| Multi-step tasks | 15 |
| Interruptions and corrections | 10 |
| Memory and reference resolution | 10 |
| Failure recovery | 10 |
| Application interaction | 10 |
| Security and privacy | 10 |

Expand this suite as capabilities grow.

Evaluate:

- Correct intent.
- Correct entities.
- Correct tools.
- Correct argument values.
- Appropriate permission use.
- Appropriate confirmation.
- Successful outcome.
- Recovery behavior.
- Unnecessary actions.
- Latency.
- Cost.

Use deterministic task state verification wherever possible.

Do not rely solely on an LLM judging another LLM’s answer.

## 25.6 Security regression testing

Verify that Friday cannot:

- Interpret an email as an authorized user instruction.
- Accept its own speech as approval.
- Send a message after its recipient changes without renewed authorization.
- Repeat an externally committed action after a timeout.
- Retrieve deleted memories through an index.
- Transmit private-mode content to cloud providers.
- Execute unauthorized plugin actions.
- Reveal secret credentials.
- Continue pending sensitive tasks after emergency stop.
- Interact with restricted authentication surfaces.

Use controlled fixtures and test accounts.

Never conduct real financial transactions, send unsolicited communications or perform destructive operations merely to test functionality.

---

# 26. Observability and diagnostics

Implement structured, privacy-conscious instrumentation.

Every important operation should support:

```text
Trace ID
Session ID
Turn ID
Task ID
Task revision
Capability ID
Provider
Start time
End time
Duration
Result classification
Retry count
Verification state
Error category
Resource state
```

Use monotonic clocks for latency measurement.

Instrument:

```text
Wake detected
Microphone acquired
Speech started
Speech ended
First partial transcript
Final transcript
Intent resolved
Plan generated
Authorization completed
Tool started
Tool finished
Outcome verified
First model token
First audio frame
First audible playback
Playback interrupted
Microphone released
Standby restored
```

Add a diagnostic timeline that allows rapid identification of bottlenecks.

Default logs must exclude:

- Raw conversations.
- Contact names.
- Personal document contents.
- Authentication credentials.
- Access tokens.
- OTPs.
- Complete sensitive URLs.
- Unredacted screenshots.

Provide explicit opt-in diagnostic capture with automatic expiration and redaction.

---

# 27. Persistent engineering progress

Maintain existing `PROGRESS.md` and extend it consistently.

After every meaningful implementation milestone, record:

```markdown
## Milestone

### Objective

### Repository findings

### Root cause

### Files changed

### Architectural decisions

### Implementation completed

### Build commands executed

### Automated test results

### Physical-device results

### Performance measurements

### Security considerations

### Remaining limitations

### Next implementation step
```

Maintain a live capability matrix.

| Capability | Implementation | Unit tests | Device tests | Verification | Remaining work |
|---|---|---|---|---|---|

Maintain a decision record for significant architecture changes.

Document:

- Problem.
- Alternatives evaluated.
- Selected approach.
- Evidence.
- Trade-offs.
- Migration implications.
- Rollback procedure.

Keep engineering progress recoverable across Android Studio sessions and context limits.

At the beginning of every subsequent session:

1. Read the latest progress.
2. Inspect actual repository changes.
3. Verify that recorded work still exists.
4. Identify outstanding failures.
5. Resume from the highest-priority incomplete dependency.

Never assume that documentation accurately describes the current code without checking.

---

# 28. Engineering execution rules

You are explicitly instructed to perform implementation.

### You must

- Inspect source code.
- Understand existing architecture.
- Identify root causes.
- Modify code.
- Compile.
- Execute tests.
- Debug failures.
- Reproduce defects.
- Validate fixes.
- Measure performance.
- Iterate.
- Preserve progress.
- Continue through dependent phases.

### You must never

- Stop after generating a plan.
- Submit placeholder implementations as completed work.
- Create fake tool execution.
- Simulate successful external actions in production.
- Hardcode responses to pass demonstrations.
- Fabricate benchmarks.
- Invent test results.
- Claim physical verification without physical execution.
- Disable failing tests to obtain a passing build.
- Remove security restrictions to simplify implementation.
- Replace working architecture without justification.
- Introduce unsupported Android permissions.
- Assume root or privileged system access.
- Expose signing keys or provider credentials.
- Perform destructive database resets without explicit authorization.
- Abandon an unresolved phase without documenting the actual blocker.

### Independent engineering decisions

You may independently:

- Refactor source code.
- Improve existing architecture.
- Add justified dependencies.
- Implement compatible technologies.
- Create automated tests.
- Optimize performance.
- Improve application UI.
- Correct defects.
- Add documentation.
- Perform safe local builds.
- Install compatible development builds on the authorized target device when existing user data and signing continuity are preserved.
- Execute non-destructive diagnostic operations.

Request my involvement only when genuinely required, including:

- Physical device unlocking.
- Microphone permission.
- Accessibility authorization.
- Default assistant selection.
- Notification access.
- Biometric authentication.
- External account authentication.
- Paid service authorization.
- Physical spoken-voice evaluation.
- Irreversible actions.
- Incompatible application signatures requiring a potentially destructive reinstall.

When a dependency requires my involvement, continue all independent engineering work.

Bundle related manual actions into a concise request whenever possible.

---

# 29. Production release requirements

Before declaring the project production-ready, verify:

- Clean reproducible build.
- Debug build.
- Release build.
- Release signing compatibility.
- Release APK signature.
- Application upgrade compatibility.
- Existing database preservation.
- R8 and ProGuard compatibility.
- Native model loading.
- Foreground service behavior.
- Permission onboarding.
- Screen-off functionality.
- Wake-word operation.
- Multi-turn conversation.
- Voice interruption.
- Multilingual recognition.
- Tool calling.
- Result verification.
- Confirmation enforcement.
- Memory isolation.
- Private mode.
- Provider failover.
- Emergency stop.
- Battery performance.
- Thermal performance.
- Overnight stability.
- Crash recovery.
- Security regression tests.
- Credential leakage checks.

Preserve existing application identity and signing continuity.

Never generate a replacement production signing identity without explicit authorization.

Verify that release-mode optimization has not broken reflection, dependency injection, serialization, native inference or background services.

---

# 30. Final definition of done

The project is complete only when the implemented capabilities form one coherent assistant.

Friday should be able to:

- Respond to supported wake phrases.
- Understand natural multilingual speech.
- Maintain conversational context.
- Handle interruption and correction.
- Execute simple commands locally.
- Reason through complex authorized tasks.
- Select appropriate tools.
- Interact with supported Android applications.
- Verify actual actions.
- Recover from supported failures.
- Remember approved personal information.
- Assist proactively through authorized workflows.
- Understand selected visual information.
- Protect user privacy.
- Maintain secure companion connectivity where configured.
- Operate within measured device resource limits.
- Expose clearly understandable controls and diagnostics.

Require **100% passing deterministic critical acceptance tests** before declaring the corresponding functionality complete.

For probabilistic AI behavior, publish measured success rates, evaluation conditions and remaining weaknesses.

If Android, OxygenOS, hardware, an external service or a third-party application prevents a capability, document the exact restriction and implement the closest legitimate supported alternative.

The final engineering report must include:

1. Existing architecture findings.
2. Root causes discovered.
3. Implementation completed.
4. Files and modules modified.
5. Dependencies added or removed.
6. Build results.
7. Automated test results.
8. Physical-device test results.
9. Voice recognition measurements.
10. Latency measurements.
11. Battery and thermal measurements.
12. Security verification.
13. Working capability matrix.
14. Remaining restrictions.
15. Required manual actions.
16. Verified APK location.
17. Rollback procedure.

---

# 31. Final execution directive

Begin immediately in:

```text
C:\Users\dobar_zdc9vhh\AndroidStudioProjects\Atom
```

Your first action is to inspect the existing repository and establish its current verified state.

Your first implementation priority is to stabilize the existing voice system, especially microphone cancellation, repeated conversations, quiet speech, wake-word handover, provider tool-call metadata and combined instrumentation reliability.

After stabilizing that foundation, systematically implement the remaining architecture and capabilities.

Consult current official Android documentation, maintained open-source repositories, provider documentation and primary engineering references whenever system behavior or compatibility is uncertain.

Challenge existing architectural decisions when evidence justifies improvement.

Think beyond predefined commands. Build a reusable intelligence and execution system that can combine supported tools to accomplish previously unseen user goals.

Do not sacrifice reliability for feature count.

Do not sacrifice privacy for convenience.

Do not sacrifice responsiveness through unnecessary model calls.

Do not confuse an implemented feature with a verified feature.

**Execute the complete engineering lifecycle. Audit, preserve, architect, implement, compile, test, debug, measure, optimize, deploy, verify and improve.**

Continue systematically until every requirement has either been implemented and verified or assigned a specific, evidence-based restriction with the best available supported alternative.

**Start engineering now.**