# Known Issues & Open Blockers

**Last Updated:** 2026-12-21

1. **Runtime Permissions & System Roles Unbound After Fresh Install (`D-01`)** — On OnePlus 12, `com.friday.assistant` was absent before this session and now has all 9 runtime permissions `granted=false`. User must grant needed permissions in the app's Permissions screen (and optionally Unrestricted Battery, Overlay, Default Assistant, Accessibility, Notification Access).
2. **Background Launch Live Verification Pending (`D-02`)** — All 14/14 activity-launching tools in `:tools` are now migrated to `ActivityLaunchHelper` (honest `DISPATCHED`/`BLOCKED_BY_OS`/`MISSING_APP` reporting + tap-to-open notification fallback); live background Chrome launch verification awaits user permission grants on OnePlus 12.
3. **System `SpeechRecognizer` Fallback Cannot Consume Raw Pre-Roll PCM (`D-08`)** — Now explicitly logged and flagged via `AsrRecognitionOutcome.preRollDroppedOnFallback`. Full seamless continuity requires an always-warm local streaming engine (`SherpaStreamingAsrEngine` wired into live capture).
4. **`SherpaStreamingAsrEngine` Not Yet Wired to Live Recognition (`D-11`)** — Supports discovering user-installed packs in `filesDir/models/asr/`, but `LiveAsrSession` does not yet dispatch to it during recognition turns.
5. **First-Launch Auto-Onboarding (`D-16`)** — `MainActivity` initializes `showOnboarding = false`; user currently opens Permissions via Home/Settings.
6. **`HomeScreen` Still Reads Throttled RMS From `ConversationUiState` (`D-19`)** — `audioTelemetry: StateFlow<AudioTelemetryUi>` is now exposed from `VoiceConversationController` and `HomeViewModel`, ready for `HomeScreen` to consume directly.
7. **On-Device LLM Model Missing (`P8-2`)** — Awaiting a user-supplied `.litertlm` model file for SM8650 CPU/GPU benchmarking.
8. **Offline Multilingual ASR Limitation (`D-17`)** — Private Mode forces `offlineOnly = true` in `LiveAsrSession`; locales without installed Android on-device speech packs (e.g., `gu-IN` / `hi-IN` depending on device downloads) return explicit unavailable-model errors.
9. **Android 15–17 Reboot FGS Restriction (`D-18`)** — `BOOT_COMPLETED` cannot auto-start a `microphone` foreground service; recovery relies on a user-tappable notification requiring `POST_NOTIFICATIONS`.
10. **Manual Verification Still Pending** — Physical spoken wake-word accuracy corpus, BT earbuds (`OnePlus Nord Buds 3 Pro`) hot-swap/barge-in, screen-off wake endurance, and 8-hour battery soak require human testing.
11. **Dirty Working Tree (`D-21`)** — Pre-existing uncommitted edits (~129 entries) remain safely preserved on `impl/master-transformation` without destructive git operations.
