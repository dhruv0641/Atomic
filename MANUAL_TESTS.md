# Friday Assistant — Manual & Physical Verification Checklist

Tests below require physical human interaction (your voice, an incoming/outgoing phone call, or device UI/permissions outside automated instrumentation).

## Phase S — Hardware Spikes (Physical Checks)
- [ ] **S-M1 (Screen-off live voice wake):** With `SpikeForegroundService` active and the OnePlus 12 screen turned off on battery, speak `"Hey Friday"` from ~1 meter away and verify notification hit count increments without unlocking first.
- [ ] **S-M2 (Live voice barge-in on speaker):** During `CommunicationAudioProbe` speaker playback, speak over the playback and confirm Silero VAD detects speech without false triggers during silence/playback-only.
- [ ] **S-M3 (Incoming phone call preemption):** While Friday is listening/speaking, receive a real phone call and verify Friday immediately stops playback/capture and does not interfere with call audio.
