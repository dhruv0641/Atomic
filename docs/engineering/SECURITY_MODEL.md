# Friday Assistant — Security & Privacy Model

## 1. Enforced Boundaries (Preserved & Extended)
- **Secret Storage:** Android Keystore AES-256-GCM (`noBackupFilesDir/friday_vault/`) for provider API keys (`provider_keys.enc`) and Remote MCP tokens (`mcp_keys.enc`). `android:allowBackup="false"`.
- **Database Encryption:** Room + SQLCipher (`friday_memory.db`) encrypted via Keystore-wrapped 256-bit passphrase. Non-destructive migrations only.
- **Zero Secret Exposure:** `SecretRedactor` + `SafeLog` scrub `AIza*`, `sk-*`, `nvapi-*`, `Bearer *`, `?key=*`, `?access_token=*`, and full WS URLs across logcat, `AuditEvent`, `BackupExporter`, and `last_crash.json`.
- **Prompt-Injection Defense:** External payloads across `NOTIFICATION`, `SCREEN_UI_TREE`, `PLUGIN_OUTPUT`, `INCOMING_MESSAGE`, and `WEB_PAGE` are wrapped with `UntrustedData` (`instruction_execution=DISABLED`).
- **Code-Enforced Authorization (`ConfirmationPolicy`):**
  - Rejects confirmations sourced from `NOTIFICATION_TEXT`, `SCREEN_TEXT`, or `ASSISTANT_TTS_AUDIO`.
  - Rejects spoken confirmation before read-back completes or while TTS is active.
  - Unconditionally gates `HIGH` / `CRITICAL` risk actions (`CALL`, `SEND_MESSAGE`, `POST_SOCIAL`, `DELETE`, `INSTALL`, `CHANGE_ACCOUNT`, non-readonly MCP/plugin actions, sensitive UI targets).
  - Planned Phase 3 extension: bind approvals to `taskId + revision + recipient + contentDigest + expiry` and `BiometricPrompt`.
- **Accessibility Hard-Blocks (`ScreenControlPolicy`):** Permanently denies banking, UPI (`GPay`, `PhonePe`, `Paytm`, `BHIM`), wallets, authenticators, password managers, `com.android.settings`, `com.oplus.safecenter`, `com.coloros.safecenter`, password/OTP fields.
- **Private Mode:** Disables memory writes, conversation persistence, recall, and cloud forwarding (enforced at infrastructure boundaries, not UI alone).

## 2. Signing & App Data Rules
- Debug builds use debug certificate (`SHA-256: 365df7b8...`). Release builds read gitignored `keystore.properties` (`SHA-256: cd03ae...`).
- Never wipe `com.friday.assistant` user data (`pm clear` / `adb uninstall`) during autonomous testing; never commit or print secrets.
