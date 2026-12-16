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
