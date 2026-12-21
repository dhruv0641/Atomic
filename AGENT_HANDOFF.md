project: Atomic-Friday
current_branch: impl/master-transformation
last_verified_commit: 829c08d
current_phase: P0 Wake-Word Lifecycle Fix (Verified)
current_milestone: Permanent Wake-Standby Recovery After Stop/Cancel/Error/BT/Screen
status: DEVICE_VERIFIED

completed_work:
  - Fixed P0 wake-word lifecycle deadlock: interrupt() now ends live mic-holding sessions and emits wakeReconcileEvents; FridayAssistantService uses event-driven reconcileWakePolicy() without stale !isWakeListening or distinctUntilChanged() blind spots; wakeHandoverInProgress finally triggers immediate reconciliation; removed raw wakeCoordinator.stopSilently() desync; guarded startForeground(mic) against Android 14-17 ForegroundServiceStartNotAllowedException/SecurityException; hardened SherpaWakeWordEngine lease check and added [LIFECYCLE] logging
  - Added AudioSessionWakeStandbyCycleTest (60 wake->ASR->conv->stop->wake cycles + 20 concurrent stop/re-acquire cycles) and WakeLifecycleRecoveryInstrumentedTest (50 real hardware cycles + ACTION_STOP_TASK + screen-off policy matrix)
  - Verified :core (82/82), :voice (23/23), :wake (12/12) unit tests PASS; built and installed updated debug + androidTest APKs in-place on OnePlus 12; WakeLifecycleRecoveryInstrumentedTest OK (1 test) in 11.126s; live logcat confirmed [LIFECYCLE] reconcile(CAPTURE_EXITED) recovery
  - Full 10-module audit and root-cause diagnosis (D-01 through D-21)
  - Added com.android.chrome and http/https ACTION_VIEW <queries> in app/src/main/AndroidManifest.xml (D-03)
  - Added BAL-safe ActivityLaunchHelper with honest launch status and tap-to-open notification fallback and migrated ALL 14/14 activity-launching tools in :tools (only ActivityLaunchHelper.kt:137 calls context.startActivity) (D-02)
  - Upgraded OpenAppTool (app_name/package_name normalization, URL support, default browser fallback, honest verify) (D-02, D-05, D-20)
  - Broadened FastPathRouter browser search regex (English, comma-separated, Google, Hinglish, "<app> kholo") and shared stripLeadingWakePrefix supporting Atomic/Hey Atomic/Friday/Hey Friday across FastPathRouter and IntentRouter (D-04, D-14)
  - Removed idle Bluetooth MODE_IN_COMMUNICATION lock from FridayAssistantService.selectHeadsetInput() (D-07)
  - Added wakeHandoverInProgress guard, async wake audit logging, and exponential backoff (1s..30s) recovery loop in FridayAssistantService (D-12, D-13)
  - Propagated errorCode and preRollDroppedOnFallback and shortened finishListening() waits in LiveAsrSession (D-08, D-11)
  - Added local TTS barge-in monitor (SpeechInputEngine.monitorLocalTtsBargeIn), non-swallowed ASR error handling (isSilenceOnlyAsrOutcome), Atomic stop phrases, decoupled AudioTelemetryUi StateFlow (throttled 250ms), and fixed cold-start privateMode wipe in VoiceConversationController (D-09, D-10, D-17, D-19)
  - Rebuilt and verified all 10 modules unit tests (61 suites, 195/195 PASS) and lintDebug (:tools, :voice, :app PASS)
  - Reinstalled fresh app-debug.apk + app-debug-androidTest.apk in-place on OnePlus 12 (com.friday.assistant v1.0.0)
  - Verified Phase3ToolsAndConfirmation, Phase3Orchestrator (3/3 PASS, 6.019s) and Phase5MemoryPrivateMode, Phase8SecurityAndPerf (3/3 PASS, 15.925s) on OnePlus 12

work_in_progress:
  - None (ready for user runtime permission grants & physical voice validation)

pending_work:
  - Consume HomeViewModel.audioTelemetry directly in HomeScreen meter composable
  - Add first-launch onboarding prompt (D-16) and clear offline-language guidance in Private Mode
  - Wire SherpaStreamingAsrEngine into LiveAsrSession when local ASR packs are installed
  - Run permission-granted voice/wake/BT/barge-in instrumented tests + physical speech/screen-off tests after user grants permissions on OnePlus 12
  - Clean up remaining 5 KT-73255 @param:ApplicationContext warnings in tools
  - Build refreshed signed release APK after permission-granted validation

changed_files:
  - app/src/main/AndroidManifest.xml
  - app/src/main/java/com/friday/assistant/system/FridayAssistantService.kt
  - app/src/main/java/com/friday/assistant/ui/home/HomeViewModel.kt
  - tools/src/main/java/com/friday/assistant/tools/core/ActivityLaunchHelper.kt
  - tools/src/main/java/com/friday/assistant/tools/core/AlarmTimerTool.kt
  - tools/src/main/java/com/friday/assistant/tools/core/CalendarTool.kt
  - tools/src/main/java/com/friday/assistant/tools/core/CallContactTool.kt
  - tools/src/main/java/com/friday/assistant/tools/core/ConnectivityTool.kt
  - tools/src/main/java/com/friday/assistant/tools/core/ContactsTool.kt
  - tools/src/main/java/com/friday/assistant/tools/core/DisplayControlTool.kt
  - tools/src/main/java/com/friday/assistant/tools/core/EmailTool.kt
  - tools/src/main/java/com/friday/assistant/tools/core/FileManagerTool.kt
  - tools/src/main/java/com/friday/assistant/tools/core/NavigationTool.kt
  - tools/src/main/java/com/friday/assistant/tools/core/OpenAppTool.kt
  - tools/src/main/java/com/friday/assistant/tools/core/OpenWhatsAppChatTool.kt
  - tools/src/main/java/com/friday/assistant/tools/core/SendSmsTool.kt
  - tools/src/main/java/com/friday/assistant/tools/core/ShareContentTool.kt
  - tools/src/main/java/com/friday/assistant/tools/core/SocialMessageTool.kt
  - tools/src/main/java/com/friday/assistant/tools/router/FastPathRouter.kt
  - tools/src/main/java/com/friday/assistant/tools/router/IntentRouter.kt
  - tools/src/test/java/com/friday/assistant/tools/ActivityLaunchHelperTest.kt
  - tools/src/test/java/com/friday/assistant/tools/FastPathRouterTest.kt
  - voice/src/main/java/com/friday/assistant/voice/LiveAsrSession.kt
  - voice/src/main/java/com/friday/assistant/voice/SpeechInputEngine.kt
  - voice/src/main/java/com/friday/assistant/voice/VoiceConversationController.kt
  - voice/src/test/java/com/friday/assistant/voice/VoiceStopPhraseTest.kt

build_status: PASS (testDebugUnitTest + :app:assembleDebug + :app:assembleDebugAndroidTest + lintDebug on :tools/:voice/:app)
automated_test_status: PASS (61 suites, 195 tests, 0 failures, 0 errors, 0 skipped)
device_test_status: PASS (23/23 run tests PASS on OnePlus 12 across Phase 2/3/4/5/8/S; 1 opt-in acousticWake skipped; mMode=0 and BT SCO=false post-test)

known_blockers:
  - P8-2 awaits a user-supplied .litertlm model file for on-device LLM benchmark
  - 8h overnight battery soak and physical spoken wake/barge-in/Chrome-search corpus require human interaction

required_manual_actions:
  - Optionally switch Default Digital Assistant from Google to Friday for power-button launch
  - Test spoken "Hey Friday" / "Atomic" -> "Search Python tutorials in Chrome" and spoken barge-in with earbuds & speaker
  - Optionally switch Battery Mode to Low Latency (Always Ready) for 24/7 screen-off wake

next_action: Run manual spoken wake/Chrome-search/barge-in checks, wire HomeScreen to HomeViewModel.audioTelemetry, add first-launch onboarding check (D-16), and optionally wire SherpaStreamingAsrEngine for installed packs.
