#!/usr/bin/env python3
"""
Friday Companion Daemon for Dell G15 (Phase 9 / P9-4).

Security design:
- NO arbitrary remote shell execution (only explicit allowlisted apps & registered project tasks).
- Mutual HMAC-SHA256 authentication with per-device 256-bit secret.
- Sliding replay guard (timestamp skew <= 60s + unique nonce cache).
- Sandboxed relative paths only (canonical containment inside sandbox_dir).
- Explicit TLS certificate pinning (prints cert SHA-256 + pairing JSON for QR/import).
- Instant device revocation via --revoke <device_id>.

Usage:
  python friday_companion.py --init-pairing --name "Dell G15" --host 192.168.1.50 --port 8443
  python friday_companion.py --cert cert.pem --key key.pem --config companion_config.json
  python friday_companion.py --revoke <device_id>
"""

import argparse
import base64
import hashlib
import hmac
import http.server
import json
import os
import pathlib
import platform
import secrets
import ssl
import subprocess
import sys
import time
import uuid
from collections import OrderedDict
from typing import Dict, Any, Tuple

MAX_CLOCK_SKEW_MS = 60_000
MAX_FILE_BYTES = 10 * 1024 * 1024
DEFAULT_CONFIG = pathlib.Path(__file__).with_name("companion_config.json")


class ReplayGuard:
    def __init__(self, max_skew_ms: int = MAX_CLOCK_SKEW_MS, max_entries: int = 1024):
        self.max_skew_ms = max_skew_ms
        self.max_entries = max_entries
        self._seen: "OrderedDict[str, int]" = OrderedDict()

    def check_and_record(self, nonce: str, timestamp_ms: int, now_ms: int) -> bool:
        if not nonce or abs(now_ms - timestamp_ms) > self.max_skew_ms:
            return False
        cutoff = now_ms - (self.max_skew_ms * 2)
        while self._seen and next(iter(self._seen.values())) < cutoff:
            self._seen.popitem(last=False)
        if nonce in self._seen:
            return False
        self._seen[nonce] = now_ms
        while len(self._seen) > self.max_entries:
            self._seen.popitem(last=False)
        return True


def canonical_request(req: Dict[str, Any]) -> str:
    return (
        f"{req['requestId']}|{req['deviceId']}|{req['capability']}|"
        f"{req['timestampEpochMs']}|{req['nonce']}|{req.get('argumentsJson', '{}')}"
    )


def canonical_response(
    request_id: str,
    capability: str,
    ok: bool,
    timestamp_ms: int,
    file_sha256: str,
    message: str,
) -> str:
    return f"{request_id}|{capability}|{str(ok).lower()}|{timestamp_ms}|{file_sha256}|{message}"


def sign_hmac_hex(secret_bytes: bytes, payload: str) -> str:
    return hmac.new(secret_bytes, payload.encode("utf-8"), hashlib.sha256).hexdigest()


def verify_hmac_hex(secret_bytes: bytes, payload: str, expected_hex: str) -> bool:
    actual = sign_hmac_hex(secret_bytes, payload)
    return hmac.compare_digest(actual.lower(), str(expected_hex).lower())


def validate_relative_path(rel_path: str) -> Tuple[bool, str]:
    if not rel_path:
        return True, ""
    if any(ord(c) < 32 for c in rel_path) or "\\" in rel_path:
        return False, "Invalid characters in path."
    if rel_path.startswith("/") or (len(rel_path) >= 2 and rel_path[1] == ":"):
        return False, "Absolute paths are forbidden."
    parts = rel_path.split("/")
    if any(p in ("", ".", "..") for p in parts):
        return False, "Path traversal segments are forbidden."
    return True, ""


def resolve_sandbox_path(sandbox_root: pathlib.Path, rel_path: str) -> pathlib.Path:
    ok, err = validate_relative_path(rel_path)
    if not ok:
        raise ValueError(err)
    root = sandbox_root.resolve()
    target = (root / rel_path).resolve() if rel_path else root
    if target != root and root not in target.parents:
        raise ValueError("Path escapes sandbox directory.")
    return target


def load_config(path: pathlib.Path) -> Dict[str, Any]:
    if not path.exists():
        return {
            "sandboxDir": str(pathlib.Path.home() / "FridaySandbox"),
            "devices": {},
            "allowedApps": {
                "vscode": ["code"],
                "notepad": ["notepad.exe"],
            },
            "projectTasks": {},
        }
    return json.loads(path.read_text(encoding="utf-8"))


def save_config(path: pathlib.Path, cfg: Dict[str, Any]) -> None:
    path.write_text(json.dumps(cfg, indent=2), encoding="utf-8")


def handle_command(cfg: Dict[str, Any], capability: str, args: Dict[str, Any]) -> Tuple[bool, str, Dict[str, Any], str]:
    if capability == "STATUS":
        return True, f"{platform.node()} online ({platform.system()} {platform.release()}).", {
            "host": platform.node(),
            "system": platform.system(),
            "python": platform.python_version(),
        }, ""

    if capability == "FILE_LIST":
        rel = str(args.get("path", "")).strip()
        target = resolve_sandbox_path(pathlib.Path(cfg["sandboxDir"]), rel)
        if not target.exists():
            return False, "Sandbox folder does not exist.", {}, ""
        entries = sorted(p.name + ("/" if p.is_dir() else "") for p in target.iterdir())[:200]
        return True, f"{len(entries)} entries in sandbox.", {"entries": entries}, ""

    if capability == "FILE_DOWNLOAD":
        rel = str(args.get("path", "")).strip()
        if not rel:
            return False, "Missing path.", {}, ""
        target = resolve_sandbox_path(pathlib.Path(cfg["sandboxDir"]), rel)
        if not target.is_file():
            return False, "File not found in sandbox.", {}, ""
        data = target.read_bytes()
        if len(data) > MAX_FILE_BYTES:
            return False, "File exceeds 10 MB transfer cap.", {}, ""
        digest = hashlib.sha256(data).hexdigest()
        return True, f"Read {target.name} ({len(data)} bytes).", {
            "fileName": target.name,
            "contentBase64": base64.b64encode(data).decode("ascii"),
        }, digest

    if capability == "OPEN_APP":
        app_id = str(args.get("appId", "")).strip()
        cmd = cfg.get("allowedApps", {}).get(app_id)
        if not cmd or not isinstance(cmd, list):
            return False, f"App '{app_id}' is not allowlisted.", {}, ""
        subprocess.Popen(cmd, shell=False)
        return True, f"Launched allowlisted app '{app_id}'.", {"appId": app_id}, ""

    if capability == "RUN_PROJECT_TASK":
        task_id = str(args.get("taskId", "")).strip()
        cmd = cfg.get("projectTasks", {}).get(task_id)
        if not cmd or not isinstance(cmd, list):
            return False, f"Task '{task_id}' is not registered.", {}, ""
        proc = subprocess.run(cmd, shell=False, capture_output=True, text=True, timeout=30)
        return proc.returncode == 0, f"Task '{task_id}' exited with {proc.returncode}.", {
            "exitCode": proc.returncode,
            "stdout": proc.stdout[-1024:],
        }, ""

    if capability == "LOCK_SCREEN":
        if platform.system() == "Windows":
            subprocess.run(["rundll32.exe", "user32.dll,LockWorkStation"], shell=False, check=False)
            return True, "Workstation lock requested.", {}, ""
        return False, "Lock screen unsupported on this OS.", {}, ""

    if capability == "SHUTDOWN":
        if platform.system() == "Windows":
            subprocess.run(["shutdown", "/s", "/t", "30"], shell=False, check=False)
            return True, "Shutdown scheduled in 30 seconds (run 'shutdown /a' to cancel).", {}, ""
        return False, "Shutdown unsupported on this OS.", {}, ""

    return False, f"Unsupported capability: {capability}", {}, ""


def make_handler(cfg_path: pathlib.Path, replay: ReplayGuard):
    class Handler(http.server.BaseHTTPRequestHandler):
        def log_message(self, format: str, *args: Any) -> None:
            return

        def do_POST(self) -> None:
            if self.path != "/v1/command":
                self.send_response(404)
                self.end_headers()
                return
            length = int(self.headers.get("Content-Length", "0"))
            raw = self.rfile.read(min(length, MAX_FILE_BYTES))
            try:
                req = json.loads(raw.decode("utf-8"))
                cfg = load_config(cfg_path)
                device = cfg.get("devices", {}).get(req.get("deviceId", ""))
                if not device:
                    self._json(401, {"error": "Unknown or revoked device."})
                    return
                now_ms = int(time.time() * 1000)
                if now_ms >= int(device["expiresAtEpochMs"]):
                    self._json(401, {"error": "Device pairing expired."})
                    return
                cap = str(req.get("capability", ""))
                if cap not in device.get("allowedCapabilities", []):
                    self._json(403, {"error": "Capability not permitted."})
                    return
                secret = base64.b64decode(device["sharedSecretBase64"])
                if not verify_hmac_hex(secret, canonical_request(req), req.get("signatureHex", "")):
                    self._json(401, {"error": "Invalid signature."})
                    return
                if not replay.check_and_record(str(req.get("nonce", "")), int(req["timestampEpochMs"]), now_ms):
                    self._json(401, {"error": "Replay or stale timestamp rejected."})
                    return

                args = json.loads(req.get("argumentsJson", "{}"))
                ok, msg, payload, file_sha = handle_command(cfg, cap, args)
                resp_ts = int(time.time() * 1000)
                resp = {
                    "ok": ok,
                    "requestId": req["requestId"],
                    "capability": cap,
                    "message": msg,
                    "payloadJson": json.dumps(payload),
                    "fileSha256Hex": file_sha,
                    "timestampEpochMs": resp_ts,
                    "signatureHex": sign_hmac_hex(
                        secret,
                        canonical_response(req["requestId"], cap, ok, resp_ts, file_sha, msg),
                    ),
                }
                self._json(200, resp)
            except Exception as exc:
                self._json(400, {"error": str(exc)})

        def _json(self, code: int, body: Dict[str, Any]) -> None:
            data = json.dumps(body).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

    return Handler


def main() -> int:
    parser = argparse.ArgumentParser(description="Friday Companion Daemon (Dell G15)")
    parser.add_argument("--config", type=pathlib.Path, default=DEFAULT_CONFIG)
    parser.add_argument("--init-pairing", action="store_true")
    parser.add_argument("--name", default="Dell G15")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8443)
    parser.add_argument("--cert", type=pathlib.Path)
    parser.add_argument("--key", type=pathlib.Path)
    parser.add_argument("--cert-sha256", default="")
    parser.add_argument("--mac", default=None)
    parser.add_argument("--revoke", default=None)
    args = parser.parse_args()

    cfg = load_config(args.config)

    if args.revoke:
        removed = cfg.get("devices", {}).pop(args.revoke, None)
        save_config(args.config, cfg)
        print("Revoked" if removed else "Device not found", args.revoke)
        return 0

    if args.init_pairing:
        device_id = "pc-" + uuid.uuid4().hex[:12]
        secret_b64 = base64.b64encode(secrets.token_bytes(32)).decode("ascii")
        now_ms = int(time.time() * 1000)
        expires_ms = now_ms + 30 * 24 * 60 * 60 * 1000
        caps = ["STATUS", "FILE_LIST", "FILE_DOWNLOAD", "OPEN_APP", "RUN_PROJECT_TASK", "LOCK_SCREEN", "SHUTDOWN"]
        bundle = {
            "deviceId": device_id,
            "deviceName": args.name,
            "endpointUrl": f"https://{args.host}:{args.port}",
            "certSha256Hex": args.cert_sha256,
            "sharedSecretBase64": secret_b64,
            "allowedCapabilities": caps,
            "issuedAtEpochMs": now_ms,
            "expiresAtEpochMs": expires_ms,
            "macAddress": args.mac,
        }
        cfg.setdefault("devices", {})[device_id] = bundle
        save_config(args.config, cfg)
        print(json.dumps(bundle, indent=2))
        return 0

    if not args.cert or not args.key:
        print("Error: --cert and --key are required for TLS server mode.", file=sys.stderr)
        return 2

    pathlib.Path(cfg["sandboxDir"]).mkdir(parents=True, exist_ok=True)
    server = http.server.ThreadingHTTPServer((args.host, args.port), make_handler(args.config, ReplayGuard()))
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(certfile=str(args.cert), keyfile=str(args.key))
    server.socket = ctx.wrap_socket(server.socket, server_side=True)
    print(f"Friday companion daemon listening on https://{args.host}:{args.port}")
    server.serve_forever()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
