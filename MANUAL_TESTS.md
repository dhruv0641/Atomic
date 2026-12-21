# Friday Assistant — Manual & Physical Verification Checklist

Tests below require physical human interaction (your voice, an incoming/outgoing phone call, or device UI/permissions outside automated instrumentation).

## Phase S — Hardware Spikes (Physical Checks)
- [ ] **S-M1 (Screen-off live voice wake):** With `SpikeForegroundService` active and the OnePlus 12 screen turned off on battery, speak `"Hey Friday"` from ~1 meter away and verify notification hit count increments without unlocking first.
- [ ] **S-M2 (Live voice barge-in on speaker):** During `CommunicationAudioProbe` speaker playback, speak over the playback and confirm Silero VAD detects speech without false triggers during silence/playback-only.
- [ ] **S-M3 (Incoming phone call preemption):** While Friday is listening/speaking, receive a real phone call and verify Friday immediately stops playback/capture and does not interfere with call audio.

## Phase 2 — Providers & Push-to-Talk (Physical Checks)
- [ ] **P2-M1 (Live Push-to-Talk turn):** Grant Microphone permission in-app, configure a provider in Settings, hold/tap Mic on Home screen, speak a question, and verify transcript + spoken answer and clean return to `Ready`.
- [ ] **P2-M2 (Live speaker barge-in & AEC):** During a long spoken reply on speaker (`16_000 Hz` `MODE_IN_COMMUNICATION`), stay quiet first to confirm zero false barge-in, then speak loudly to confirm immediate barge-in interruption.
- [ ] **P2-M3 (Multi-language PTT):** Test `en-IN`, `hi-IN`, and `gu-IN` in Settings -> Home PTT against Gemini Live / OpenAI Realtime / OpenAI-compatible Text API.

## Phase 3 — Fast-Path Router, Core Tools & Confirmation Gate (Physical Checks)
- [ ] **P3-M1 (Zero-cloud Fast Path via PTT):** With Airplane Mode or no configured providers, speak `"turn on flashlight"`, `"set a timer for 1 minute"`, `"pause music"`, `"volume down"`, `"open YouTube"`, and `"navigate to India Gate"` and verify instant local execution (`"Fast Path • 0 cloud calls"` badge).
- [ ] **P3-M2 (Contacts Disambiguation & Call/SMS Voice Confirmation):** Grant Contacts, Phone, and SMS permissions in Onboarding/Settings. Trigger `"call <contact>"` and `"text <contact> hello"`, verify read-back finishes first, test rejecting with `"no"` / **Cancel**, and test confirming with spoken `"yes"` or **Confirm** to a test contact.
- [ ] **P3-M3 (Calendar & Reminder):** Trigger `"what is on my calendar today"` and `"remind me in 2 minutes to stretch"` and verify the reminder notification fires.

## Phase 4 — Wake Word, Default Assistant, QS Tile, Widget, Stop Controls & OxygenOS Battery Guide (Physical Checks)
- [ ] **P4-M1 (Hands-free `"Hey Friday"` wake):** Enable **'Hey Friday' Wake Word** in Settings, lock/turn off screen or switch to another app, say `"Hey Friday"`, and verify the wake chimes/transitions to active listening (`Wake→Mic` badge visible on Home).
- [ ] **P4-M2 (Quick Settings Tile & Home Screen Widget):** Add the **Friday** QS tile via Settings -> **Add Quick Settings Tile** (or QS edit), tap it to start listening; add the **Friday** home screen widget and verify **Talk**, **Wake**, and **Stop** buttons work.
- [ ] **P4-M3 (Default Digital Assistant Role):** Set **Friday** as Default Digital Assistant in Settings, trigger power-button hold / corner swipe assistant gesture, and verify `FridayVoiceInteractionSession` overlay launches and listens.
- [ ] **P4-M4 (Floating Stop Overlay, In-App Stop FAB & Spoken `"stop"`):** Enable **Allow Display Over Apps**, trigger a multi-sentence reply, drag and tap the system-wide red **■ STOP Friday** pill from another app; also test the in-app red **Stop** FAB and saying `"Hey Friday, stop"` / `"stop"`.
- [ ] **P4-M5 (OxygenOS 17 Battery Guide):** Complete the **Unrestricted** battery + Auto-launch / lock-in-recents steps in Settings -> **System Integration & OxygenOS 17 Battery Guide** and verify wake FGS stays alive across screen-off idle.

## Phase 5 — Encrypted Long-Term Memory & Private Mode (Physical Checks)
- [ ] **P5-M1 (Remember, Recall & Forget Voice Flow):** Say `"remember I prefer filter coffee"`, verify `"coffee"` appears in the **Memory** tab, ask `"what do you remember about my coffee?"`, then say `"forget coffee"` and verify the HIGH-risk confirmation gate appears before deletion.
- [ ] **P5-M2 (PII & Credential Redaction):** Try saving `"remember my API key is sk-test1234567890abcd"` or `"my OTP is 482910"` and verify credentials are blocked/redacted from SQLCipher memory and export JSON.
- [ ] **P5-M3 (Private Mode Isolation):** Toggle **Private Mode: ON** from the Home chip (or Memory / Settings), run a voice or text turn and try saving a memory; verify **0** new entries appear in **Memory**, **History -> Conversations**, or `MEMORY`/`VOICE` audit logs, and saved memories are not recalled while Private Mode is on.
- [ ] **P5-M4 (Export & Full Wipe):** Export memories JSON from **Memory** -> **Export**, verify redacted JSON preview, then run **Wipe All Memories, History & Audit Log** from Settings and confirm all three stores empty cleanly.

## Phase 6 — Notifications, Screen Control Allowlist & Social Drafts (Physical Checks)
- [ ] **P6-M1 (Notification Listener Live Read & Direct Reply):** Grant **Notification Access** for Friday in Settings -> **System Integration**, receive a messaging notification (e.g. WhatsApp/SMS), ask Friday `"read my notifications"` (verifying redacted/untrusted summary) and `"reply to <sender> saying I am on my way"` (verifying explicit confirmation gate before sending `RemoteInput`).
- [ ] **P6-M2 (Accessibility Screen Control Allowlist & Hard Blocks):** Grant **Accessibility** service in Settings -> **System Integration**, add an allowed app package, test `"read screen"` / `"click <button>"`, verify sensitive targets (`send`, `pay`, `delete`, `confirm`) force confirmation, and verify banking/UPI/password/OxygenOS Security apps remain unconditionally hard-blocked.
- [ ] **P6-M3 (WhatsApp / Instagram / Facebook Draft & Send Confirmation):** Say `"send WhatsApp to <contact> saying hello"` or `"draft Instagram message to <user> hello"`, verify Friday requires confirmation (`WhatsApp`/`Instagram`/`Facebook` send) and opens the target composer/chat cleanly without auto-tapping send.

## Phase 7 — Built-in Plugins & Remote MCP (Physical Checks)
- [ ] **P7-M1 (Built-in Plugins Tab & Fast Path):** Open the **Plugins** tab, verify `Calculator & Unit Converter` and `Device & Battery Diagnostics` are active, ask `"calculate 15 * 24"` and `"check battery status"` offline, toggle `Clipboard Utility` ON, and test `"read clipboard"`.
- [ ] **P7-M2 (Live Remote MCP Server):** In **Plugins -> Add MCP**, add a live Streamable HTTP (`2026-07-28`) or Legacy HTTP+SSE server with a bearer token, tap **Sync / Test**, verify `CONNECTED` status and `HIGH` risk badges on discovered tools, and invoke a discovered tool via Friday voice/text to verify the confirmation gate triggers before execution.

## Phase 8 — Diagnostics, Release Build & 8h Soak (Physical Checks)
- [ ] **P8-M1 (Diagnostics & Crash Recovery UI):** Open **Settings -> Diagnostics & Crash Recovery** after running a voice turn and confirm `p50`/`p95` session latency rows update cleanly; verify `"No uncaught crashes recorded."` (and if testing a crash, confirm the report is redacted and **Clear Crash Report** works).
- [ ] **P8-M2 (Signed Release APK Sideload Smoke Check):** Sideload `app/build/outputs/apk/release/app-release.apk` (uninstall debug build first if switching signatures), verify app startup, Keystore provider save/test, `"Hey Friday"` wake word (`sherpa-onnx` JNI), and encrypted SQLCipher memory under R8 optimization.
- [ ] **P8-M3 (8h Overnight Screen-Off Wake Battery Soak):** With **Allow Unrestricted Battery** enabled and **Balanced** (`numThreads = 1`) wake mode active, leave OnePlus 12 screen-off on battery for ~8 hours and verify actual overnight `batterystats` drain and wake responsiveness in the morning.

## Phase 9 & 10 — Automations UI, Local Intelligence & Companion PC (Pending Hardware)
- [ ] **P7-M3 (Automations UI & End-to-End Device Run):** Reconnect OnePlus 12 and run `AutomationsUiInstrumentedTest` plus combined Phase 7 suite (`AutomationEventTriggersInstrumentedTest,AutomationSchedulingInstrumentedTest,AutomationStorageInstrumentedTest,AutomationsUiInstrumentedTest`).
- [ ] **P8-M4 (SM8650 Hardware Probe & Live `.litertlm` Benchmark):** Reconnect OnePlus 12, run `LocalIntelligenceInstrumentedTest`, push a `.litertlm` model file (e.g., `Qwen3-0.6B`) to app files storage, load in **Settings → Local Intelligence (LiteRT-LM)** on CPU and GPU, and record real TTFT, tok/s, PSS, thermal delta, and audio non-interference in `docs/engineering/LOCAL_INTELLIGENCE_EVAL.md`.
- [ ] **P9-M1 (Dell G15 Live TLS Pairing):** Generate a TLS cert/key and run `python scripts/companion/friday_companion.py --init-pairing --name "Dell G15" --host <lan-ip> --port 8443 --cert-sha256 <sha256>`, start the daemon with `--cert/--key`, import the JSON bundle in **Settings → Companion PC (Dell G15)**, grant `ACCESS_LOCAL_NETWORK` if prompted, verify `Check status`, test `Revoke`, and confirm disallowed/expired commands are rejected.
- [ ] **P10-M1 (Upgrade-in-Place & Full Device Regression):** Reconnect OnePlus 12, install updated debug + androidTest APKs via `:app:installDebug :app:installDebugAndroidTest` (never `connectedDebugAndroidTest` cleanup uninstall), run full combined instrumentation suite including `MemorySchemaMigrationInstrumentedTest`, and capture fresh `p50`/`p90`/`p95` latency and `meminfo`/`thermalservice` readings.


