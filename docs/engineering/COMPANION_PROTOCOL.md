# Companion Computer Protocol — OnePlus 12 ↔ Dell G15 (Phase 9)

## 1. Android 17 Local Network Permission Audit (P9-1)
- Friday targets **Android 17 (`targetSdk = 37`)**, where local network protections are enforced by default.
- Outbound/inbound LAN TCP connections, UDP unicast/multicast/broadcast (including Wake-on-LAN magic packets), and `.local`/mDNS resolution require **`android.permission.ACCESS_LOCAL_NETWORK`**.
- `ACCESS_LOCAL_NETWORK` belongs to the `NEARBY_DEVICES` runtime permission group (shared with `BLUETOOTH_CONNECT`, already declared by Friday).
- **Manifest & Runtime Strategy:**
  - Declare `<uses-permission android:name="android.permission.ACCESS_LOCAL_NETWORK" />` in `app/src/main/AndroidManifest.xml`.
  - Check runtime grant before LAN requests and degrade gracefully to an offline status message if denied or revoked (handling TCP timeout and UDP `EPERM`).
  - Support privacy-preserving discovery via `NsdManager` `DiscoveryRequest.FLAG_SHOW_PICKER` when browsing `_friday._tcp.` services without scanning the entire LAN.
- **Transport Security:**
  - `network_security_config.xml` forbids cleartext globally (only `localhost` / `127.0.0.1` allow cleartext for loopback tests).
  - Companion LAN traffic requires **HTTPS/TLS** with explicit SHA-256 certificate pinning exchanged during QR/PIN pairing.

## 2. Threat Model & Non-Goals
- **Explicitly forbidden:** Unrestricted remote shell execution (`cmd.exe`, `powershell`, `bash`, arbitrary executables).
- Only strictly allowlisted `CompanionCapability` verbs are accepted:
  - Read-only / safe: `STATUS`, `FILE_LIST`, `FILE_DOWNLOAD`, `SCREENSHOT`
  - Confirmed / medium: `OPEN_APP`, `FILE_UPLOAD`, `WAKE_ON_LAN`, `LOCK_SCREEN`
  - Critical / biometric + explicit confirmation bound to target & digest: `RUN_PROJECT_TASK`, `SHUTDOWN`

## 3. Pairing & Mutual Authentication (P9-2)
- User initiates pairing on Dell G15 daemon (`scripts/companion/friday_companion.py`), which generates:
  - Random 256-bit per-device secret (`sharedSecretBase64`)
  - Device ID (`deviceId`), display name (`Dell G15`), HTTPS LAN endpoint (`https://<ip>:<port>`), TLS cert SHA-256 pin (`certSha256Hex`), optional MAC for WOL, capability allowlist, and expiry (`expiresAtEpochMs`).
- Displayed as a one-time pairing JSON/QR payload & short PIN for explicit import on OnePlus 12 (Settings → Companion PC).
- Every request envelope is signed with **HMAC-SHA256** over:
  `requestId|deviceId|capability|timestampEpochMs|nonce|canonicalArgsJson`
- Daemon verifies:
  1. Device ID is paired and not revoked/expired.
  2. Capability is present in the device's allowlist.
  3. Signature matches in constant time (`hmac.compare_digest` / `MessageDigest.isEqual`).
  4. Timestamp is within `±60 s` skew.
  5. Nonce has not been seen in the sliding replay window.
- Every response envelope is mutually signed with the same per-device secret over:
  `requestId|capability|ok|timestampEpochMs|fileSha256Hex|message`
- Client verifies response signature, matching `requestId`, timestamp freshness, and `fileSha256Hex` on downloads.

## 4. File Transfer & Path Safety
- Relative paths only; rejects `..`, leading `/`, `\`, drive prefixes (`C:`), null bytes, and control characters.
- Daemon resolves against its configured sandbox root directory and enforces canonical containment (`resolved.is_relative_to(root)`).
- File downloads/uploads include SHA-256 integrity verification and bounded size limits (`10 MB` default).

## 5. Revocation & Recovery
- User can revoke a paired PC from Settings (deletes encrypted pairing bundle and key from `EncryptedKeyVault` immediately).
- Daemon supports instant revocation via `--revoke <deviceId>`.
- Offline/unreachable PC produces structured `CompanionResult.Offline` with actionable fallback guidance (no hang, bounded 5 s connect / 15 s read timeout).

## 6. Live Hardware Verification (`P9-7` — 2026-12-19)
- Verified live OnePlus 12 (`192.168.1.3`, Android 17 / SDK 37, `ACCESS_LOCAL_NETWORK=granted`) ↔ Dell G15 (`https://192.168.1.6:8443`) over Wi-Fi TLS with self-signed RSA-2048 leaf cert pinning and mutual HMAC-SHA256.
- `CompanionLivePairingInstrumentedTest`: **1/1 PASS (1.458 s)** (encrypted store round-trip, `STATUS`, sandboxed `FILE_LIST`, path-traversal rejection, wrong-pin fail-closed rejection, Private Mode block, `revoke()`).
- Settings UI **Check status** verified live: `"Dhruv online (Windows 10)."`.
- Pairing certs/keys/config are stored outside Git (`%USERPROFILE%\.friday-companion`).
