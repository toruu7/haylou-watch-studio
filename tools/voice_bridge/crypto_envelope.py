"""Authenticated + AES-256-GCM encrypted command envelope for the Watch 4S Voice Bridge.

Wire format (bit-exact match with Android `VoiceBridgeCrypto.kt`):
  - Single 32-byte pre-shared key (`psk_b64` in `ntfy_cmd_config.json`)
  - Subkeys:
      enc_key = SHA256(psk || b"enc")   # 32 bytes for AES-256-GCM
      mac_key = SHA256(psk || b"mac")   # 32 bytes for HMAC-SHA256
  - JSON envelope:
      {
        "v": 1,
        "id": "<uuid>",
        "ts_ms": 1795880000000,
        "nonce": "<base64 12-byte GCM IV>",
        "enc": "aes-256-gcm",
        "ct": "<base64 ciphertext||16B-tag>",
        "sig": "<lowercase hex HMAC-SHA256>"
      }
  - Canonical MAC input:
      f"v1|{id}|{ts_ms}|{nonce}|{ct}".encode("utf-8")
"""

from __future__ import annotations

import base64
import hashlib
import hmac
import json
import os
import secrets
import time
import uuid

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

DEFAULT_HOOK_DIR = os.path.join(os.path.expanduser("~"), ".gemini", "config", "hooks")
DEFAULT_CMD_CONFIG_PATH = os.path.join(DEFAULT_HOOK_DIR, "ntfy_cmd_config.json")
DEFAULT_NONCE_STORE_PATH = os.path.join(DEFAULT_HOOK_DIR, "voice_bridge_nonces.json")
DEFAULT_MAX_SKEW_MS = 60_000


def derive_subkeys(psk: bytes) -> tuple[bytes, bytes]:
    if len(psk) != 32:
        raise ValueError(f"PSK must be exactly 32 bytes, got {len(psk)}")
    enc_key = hashlib.sha256(psk + b"enc").digest()
    mac_key = hashlib.sha256(psk + b"mac").digest()
    return enc_key, mac_key


def _canonical_mac_input(msg_id: str, ts_ms: int, nonce_b64: str, ct_b64: str) -> bytes:
    return f"v1|{msg_id}|{ts_ms}|{nonce_b64}|{ct_b64}".encode("utf-8")


def seal_command(
    text: str,
    psk: bytes,
    *,
    msg_id: str | None = None,
    ts_ms: int | None = None,
    nonce: bytes | None = None,
) -> dict:
    """Encrypt and HMAC-sign a voice command string into a JSON-serializable envelope."""
    enc_key, mac_key = derive_subkeys(psk)
    mid = msg_id or str(uuid.uuid4())
    now_ms = int(time.time() * 1000) if ts_ms is None else int(ts_ms)
    iv = secrets.token_bytes(12) if nonce is None else nonce
    if len(iv) != 12:
        raise ValueError("AES-GCM nonce must be 12 bytes")

    ct = AESGCM(enc_key).encrypt(iv, text.encode("utf-8"), None)
    nonce_b64 = base64.b64encode(iv).decode("ascii")
    ct_b64 = base64.b64encode(ct).decode("ascii")
    sig = hmac.new(mac_key, _canonical_mac_input(mid, now_ms, nonce_b64, ct_b64), hashlib.sha256).hexdigest()

    return {
        "v": 1,
        "id": mid,
        "ts_ms": now_ms,
        "nonce": nonce_b64,
        "enc": "aes-256-gcm",
        "ct": ct_b64,
        "sig": sig,
    }


class NonceStore:
    """Persistent seen-message/nonce replay cache."""

    def __init__(self, path: str = DEFAULT_NONCE_STORE_PATH):
        self.path = path
        self._seen: dict[str, int] = {}
        self._load()

    def _load(self) -> None:
        if os.path.isfile(self.path):
            try:
                with open(self.path, "r", encoding="utf-8") as f:
                    raw = json.load(f)
                if isinstance(raw, dict):
                    self._seen = {str(k): int(v) for k, v in raw.items()}
            except Exception:
                self._seen = {}

    def _save(self) -> None:
        os.makedirs(os.path.dirname(os.path.abspath(self.path)), exist_ok=True)
        tmp = f"{self.path}.tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(self._seen, f)
        os.replace(tmp, self.path)

    def check_and_record(self, key: str, ts_ms: int, now_ms: int, max_skew_ms: int = DEFAULT_MAX_SKEW_MS) -> bool:
        """Return True if key is fresh and recorded, False if already seen (replay)."""
        cutoff = now_ms - (max_skew_ms * 2)
        self._seen = {k: v for k, v in self._seen.items() if v >= cutoff}
        if key in self._seen:
            return False
        self._seen[key] = ts_ms
        self._save()
        return True


def open_command(
    envelope: dict,
    psk: bytes,
    *,
    nonce_store: NonceStore | None = None,
    now_ms: int | None = None,
    max_skew_ms: int = DEFAULT_MAX_SKEW_MS,
) -> dict:
    """Verify signature, timestamp window, replay protection, and decrypt a command envelope."""
    if not isinstance(envelope, dict) or envelope.get("v") != 1:
        raise ValueError("Unsupported or malformed envelope version")
    if envelope.get("enc") != "aes-256-gcm":
        raise ValueError("Unsupported encryption mode")

    msg_id = str(envelope.get("id", ""))
    nonce_b64 = str(envelope.get("nonce", ""))
    ct_b64 = str(envelope.get("ct", ""))
    sig_hex = str(envelope.get("sig", ""))
    try:
        ts_ms = int(envelope["ts_ms"])
    except Exception as exc:
        raise ValueError("Missing or invalid ts_ms") from exc

    if not msg_id or not nonce_b64 or not ct_b64 or not sig_hex:
        raise ValueError("Incomplete envelope fields")

    cur_ms = int(time.time() * 1000) if now_ms is None else int(now_ms)
    if abs(cur_ms - ts_ms) > max_skew_ms:
        raise ValueError(f"Command expired or clock skew too large ({abs(cur_ms - ts_ms)} ms > {max_skew_ms} ms)")

    enc_key, mac_key = derive_subkeys(psk)
    expected_sig = hmac.new(mac_key, _canonical_mac_input(msg_id, ts_ms, nonce_b64, ct_b64), hashlib.sha256).hexdigest()
    if not hmac.compare_digest(expected_sig, sig_hex.lower()):
        raise ValueError("Invalid HMAC-SHA256 signature")

    if nonce_store is not None:
        replay_key = f"{msg_id}:{nonce_b64}"
        if not nonce_store.check_and_record(replay_key, ts_ms, cur_ms, max_skew_ms=max_skew_ms):
            raise ValueError("Replay detected (duplicate command id/nonce)")

    iv = base64.b64decode(nonce_b64)
    ct = base64.b64decode(ct_b64)
    plaintext = AESGCM(enc_key).decrypt(iv, ct, None).decode("utf-8")
    return {"id": msg_id, "ts_ms": ts_ms, "text": plaintext}


def load_or_create_cmd_config(path: str = DEFAULT_CMD_CONFIG_PATH) -> dict:
    """Load or generate the dedicated inbound command topic and 256-bit PSK."""
    if os.path.isfile(path):
        with open(path, "r", encoding="utf-8") as f:
            cfg = json.load(f)
        if cfg.get("cmd_topic") and cfg.get("psk_b64"):
            return cfg

    cfg = {
        "server": "https://ntfy.sh",
        "cmd_topic": f"agy-w4s-cmd-{secrets.token_hex(16)}",
        "psk_b64": base64.b64encode(secrets.token_bytes(32)).decode("ascii"),
        "max_skew_ms": DEFAULT_MAX_SKEW_MS,
        "dispatch_mode": "hybrid",
    }
    os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        json.dump(cfg, f, indent=2)
    return cfg
