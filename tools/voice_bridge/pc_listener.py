"""Windows PC SSE Listener & Hybrid Antigravity Dispatcher for Watch 4S Voice Bridge.

Subscribes over outbound HTTPS SSE to the dedicated inbound `ntfy.sh` command topic
(`ntfy_cmd_config.json`), verifies HMAC-SHA256 + AES-256-GCM + 60s replay window,
queues commands if Antigravity is mid-turn, and dispatches via:
  1) Windows UI Automation into the open Antigravity thread (when unlocked & idle), OR
  2) Context-linked `ConversationService/CreateConversation` fallback (when locked/headless).

Usage:
    python tools/voice_bridge/pc_listener.py --setup
    python tools/voice_bridge/pc_listener.py --provision-adb
    python tools/voice_bridge/pc_listener.py --send-test "Run unit tests and summarize results"
    python tools/voice_bridge/pc_listener.py --run
    python tools/voice_bridge/pc_listener.py --install-startup
"""

from __future__ import annotations

import argparse
import base64
import ctypes
import json
import logging
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.request
from logging.handlers import RotatingFileHandler

BRIDGE_DIR = os.path.dirname(os.path.abspath(__file__))
if BRIDGE_DIR not in sys.path:
    sys.path.insert(0, BRIDGE_DIR)

from crypto_envelope import (
    DEFAULT_CMD_CONFIG_PATH,
    DEFAULT_HOOK_DIR,
    DEFAULT_NONCE_STORE_PATH,
    NonceStore,
    load_or_create_cmd_config,
    open_command,
    seal_command,
)

SESSION_STATE_PATH = os.path.join(DEFAULT_HOOK_DIR, "agy_session_state.json")
OUTBOUND_HOOK_SCRIPT = os.path.join(DEFAULT_HOOK_DIR, "agy_watch_ntfy.py")
LOCKFILE_PATH = os.path.join(DEFAULT_HOOK_DIR, "voice_bridge_listener.lock")
LOG_PATH = os.path.join(DEFAULT_HOOK_DIR, "voice_bridge_listener.log")
ANDROID_PKG = "com.watch4s.voicebridge"


def setup_logging() -> logging.Logger:
    os.makedirs(DEFAULT_HOOK_DIR, exist_ok=True)
    log = logging.getLogger("voice_bridge")
    log.setLevel(logging.INFO)
    if not log.handlers:
        fmt = logging.Formatter("%(asctime)s [%(levelname)s] %(message)s")
        fh = RotatingFileHandler(LOG_PATH, maxBytes=512 * 1024, backupCount=3, encoding="utf-8")
        fh.setFormatter(fmt)
        sh = logging.StreamHandler(sys.stdout)
        sh.setFormatter(fmt)
        log.addHandler(fh)
        log.addHandler(sh)
    return log


def notify_wrist(title: str, message: str, priority: str = "default", tags: str = "microphone") -> None:
    """Send an outbound wrist alert via the existing global `agy_watch_ntfy.py` hook script."""
    if not os.path.isfile(OUTBOUND_HOOK_SCRIPT):
        return
    try:
        subprocess.run(
            [
                sys.executable,
                OUTBOUND_HOOK_SCRIPT,
                "--title",
                title,
                "--message",
                message,
                "--priority",
                priority,
                "--tags",
                tags,
            ],
            timeout=8,
            check=False,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
    except Exception:
        pass


def load_session_state(path: str = SESSION_STATE_PATH) -> dict:
    if not os.path.isfile(path):
        return {}
    try:
        with open(path, "r", encoding="utf-8") as f:
            data = json.load(f)
        return data if isinstance(data, dict) else {}
    except Exception:
        return {}


def is_workstation_unlocked() -> bool:
    """Return True if Windows has an active interactive desktop (not locked / screensaver)."""
    if os.name != "nt":
        return False
    try:
        user32 = ctypes.windll.user32
        hwnd = user32.GetForegroundWindow()
        if not hwnd:
            return False
        hdesk = user32.OpenInputDesktop(0, False, 0x0100)  # DESKTOP_SWITCHDESKTOP
        if not hdesk:
            return False
        user32.CloseDesktop(hdesk)
        return True
    except Exception:
        return False


def get_conversation_run_state(session: dict) -> str:
    """Query Antigravity ConversationService/GetConversation for current runState."""
    addr = session.get("ls_address", "")
    csrf = session.get("csrf_token", "")
    cid = session.get("conversation_id", "")
    if not addr or not csrf or not cid:
        return session.get("state", "RUN_STATE_IDLE")
    url = f"http://{addr}/product.v1.ConversationService/GetConversation"
    body = json.dumps({"conversationId": cid}).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=body,
        headers={
            "Content-Type": "application/json",
            "Connect-Protocol-Version": "1",
            "x-antigravity-csrf-token": csrf,
        },
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=4) as resp:
            data = json.loads(resp.read().decode("utf-8"))
        return str(((data.get("conversation") or {}).get("state") or {}).get("runState", "RUN_STATE_IDLE"))
    except Exception:
        return session.get("state", "RUN_STATE_IDLE")


def try_ui_same_thread_inject(text: str) -> tuple[bool, str]:
    """Attempt Windows UI Automation paste+Enter into an open Antigravity window when unlocked."""
    if not is_workstation_unlocked():
        return False, "workstation locked"
    ps_script = r"""
param([string]$Msg)
Add-Type -AssemblyName System.Windows.Forms
$wshell = New-Object -ComObject WScript.Shell
$procs = Get-Process | Where-Object { $_.MainWindowHandle -ne 0 -and ($_.MainWindowTitle -match 'Antigravity' -or $_.ProcessName -match 'antigravity') } | Select-Object -First 1
if (-not $procs) { exit 2 }
if (-not $wshell.AppActivate($procs.Id)) { exit 3 }
Start-Sleep -Milliseconds 180
[System.Windows.Forms.Clipboard]::SetText($Msg)
Start-Sleep -Milliseconds 60
$wshell.SendKeys('^v')
Start-Sleep -Milliseconds 80
$wshell.SendKeys('{ENTER}')
exit 0
"""
    try:
        r = subprocess.run(
            ["powershell", "-NoProfile", "-STA", "-Command", ps_script, "-Msg", text],
            timeout=6,
            capture_output=True,
            text=True,
            check=False,
        )
        if r.returncode == 0:
            return True, "same-thread"
        return False, f"ui_rc={r.returncode}"
    except Exception as exc:
        return False, str(exc)


NEW_CHAT_PREFIX_RE = re.compile(
    r"^\s*(?:start\s+(?:a\s+)?)?(?:new|fresh)\s+(?:chat|conversation|thread)\b[\s,.:;-]*",
    re.IGNORECASE,
)


def parse_voice_intent(text: str) -> tuple[bool, str]:
    """Detect spoken 'new chat / new conversation' prefix and return (force_fresh, cleaned_text)."""
    m = NEW_CHAT_PREFIX_RE.match(text or "")
    if not m:
        return False, (text or "").strip()
    cleaned = (text[m.end() :]).strip()
    return True, cleaned or (text or "").strip()


def create_linked_conversation(text: str, session: dict, *, fresh: bool = False) -> tuple[bool, str]:
    """Dispatch via documented Antigravity ConversationService/CreateConversation (fresh or linked)."""
    addr = session.get("ls_address", "")
    csrf = session.get("csrf_token", "")
    if not addr or not csrf:
        return False, "no active Antigravity session metadata (run any Antigravity turn first)"

    context_lines = [f"[Voice Command from Watch 4S]: {text}"]
    if not fresh:
        prev_id = session.get("conversation_id", "")
        prev_tx = session.get("transcript_path", "")
        prev_input = session.get("last_user_input", "")
        if prev_id:
            context_lines.append(f"[Previous Conversation ID]: {prev_id}")
        if prev_tx:
            context_lines.append(f"[Previous Transcript]: {prev_tx}")
        if prev_input:
            context_lines.append(f"[Previous Request]: {prev_input}")

    payload: dict = {
        "title": f"Voice: {text[:48]}",
        "tags": ["voice-bridge", "fresh"] if fresh else ["voice-bridge"],
        "prompt": [{"text": "\n".join(context_lines)}],
    }
    if session.get("project_id") and session["project_id"] != "outside-of-project":
        payload["projectId"] = session["project_id"]

    url = f"http://{addr}/product.v1.ConversationService/CreateConversation"
    req = urllib.request.Request(
        url,
        data=json.dumps(payload).encode("utf-8"),
        headers={
            "Content-Type": "application/json",
            "Connect-Protocol-Version": "1",
            "x-antigravity-csrf-token": csrf,
        },
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=8) as resp:
            data = json.loads(resp.read().decode("utf-8"))
        new_id = (data.get("conversation") or {}).get("id", "unknown")
        mode_tag = "new-chat" if fresh else "linked-thread"
        return True, f"{mode_tag} ({new_id[:8]})"
    except Exception as exc:
        return False, f"CreateConversation failed: {exc}"


class VoiceBridgeDispatcher:
    """Hybrid dispatcher with busy-agent queue."""

    def __init__(self, mode: str = "hybrid", state_path: str = SESSION_STATE_PATH):
        self.mode = mode
        self.state_path = state_path
        self.queue: list[str] = []

    def is_busy(self, session: dict) -> bool:
        return get_conversation_run_state(session) == "RUN_STATE_RUNNING"

    def dispatch_or_queue(self, text: str) -> tuple[str, str]:
        session = load_session_state(self.state_path)
        if self.is_busy(session):
            self.queue.append(text)
            notify_wrist("Voice Queued", f"Agent busy; queued: {text[:100]}", priority="default", tags="hourglass")
            return "queued", f"queue_len={len(self.queue)}"
        return self._dispatch_now(text, session)

    def flush_queue_if_idle(self) -> list[tuple[str, str]]:
        results = []
        while self.queue:
            session = load_session_state(self.state_path)
            if self.is_busy(session):
                break
            nxt = self.queue.pop(0)
            results.append(self._dispatch_now(nxt, session))
        return results

    def _dispatch_now(self, text: str, session: dict) -> tuple[str, str]:
        force_fresh, clean_text = parse_voice_intent(text)
        if not force_fresh and self.mode in ("hybrid", "ui"):
            ok, detail = try_ui_same_thread_inject(clean_text)
            if ok:
                notify_wrist("Voice Dispatched", f"Sent ({detail}): {clean_text[:100]}", priority="default", tags="white_check_mark")
                return "dispatched", detail
            if self.mode == "ui":
                notify_wrist("Voice Failed", f"UI inject failed ({detail})", priority="high", tags="warning")
                return "failed", detail

        ok, detail = create_linked_conversation(clean_text, session, fresh=force_fresh)
        if ok:
            notify_wrist("Voice Dispatched", f"Sent ({detail}): {clean_text[:100]}", priority="default", tags="white_check_mark")
            return "dispatched", detail
        notify_wrist("Voice Failed", detail[:120], priority="high", tags="warning")
        return "failed", detail


def send_signed_command(cfg: dict, text: str) -> bool:
    """Encrypt, sign, and POST a voice command to the private `ntfy.sh` command topic (`Cache: no`)."""
    psk = base64.b64decode(cfg["psk_b64"])
    env = seal_command(text, psk)
    url = f"{cfg['server'].rstrip('/')}/{cfg['cmd_topic']}"
    req = urllib.request.Request(
        url,
        data=json.dumps(env).encode("utf-8"),
        headers={
            "Content-Type": "application/json",
            "Cache": "no",
        },
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=8) as resp:
        return 200 <= resp.status < 300


def provision_android_adb(cfg_path: str) -> int:
    """Push `ntfy_cmd_config.json` to the connected Galaxy S24 app-specific external files dir via ADB."""
    dest = f"/sdcard/Android/data/{ANDROID_PKG}/files/ntfy_cmd_config.json"
    print(f"[*] Provisioning {cfg_path} -> {dest} via ADB...")
    subprocess.run(["adb", "shell", "mkdir", "-p", f"/sdcard/Android/data/{ANDROID_PKG}/files"], check=True)
    subprocess.run(["adb", "push", cfg_path, dest], check=True)
    print("[+] Provisioned 256-bit PSK & command topic onto Galaxy S24.")
    return 0


def install_windows_startup() -> int:
    """Register a silent ONLOGON launcher via user Startup folder (no admin needed)."""
    pyw = os.path.join(os.path.dirname(sys.executable), "pythonw.exe")
    if not os.path.isfile(pyw):
        pyw = sys.executable
    script = os.path.abspath(__file__)
    startup_dir = os.path.join(
        os.environ.get("APPDATA", os.path.expanduser("~")),
        "Microsoft",
        "Windows",
        "Start Menu",
        "Programs",
        "Startup",
    )
    os.makedirs(startup_dir, exist_ok=True)
    vbs_path = os.path.join(startup_dir, "AntigravityWatch4SVoiceBridge.vbs")
    vbs = (
        'Set WshShell = CreateObject("WScript.Shell")\n'
        f'WshShell.Run """{pyw}"" ""{script}"" --run", 0, False\n'
    )
    with open(vbs_path, "w", encoding="utf-8") as f:
        f.write(vbs)
    print(f"[+] Installed silent Windows login launcher -> {vbs_path}")
    return 0


def acquire_single_instance_lock(lock_path: str = LOCKFILE_PATH) -> bool:
    if os.path.isfile(lock_path):
        try:
            with open(lock_path, "r", encoding="utf-8") as f:
                old_pid = int(f.read().strip())
            if old_pid != os.getpid():
                # Check if PID is still running on Windows
                r = subprocess.run(["tasklist", "/FI", f"PID eq {old_pid}"], capture_output=True, text=True, check=False)
                if str(old_pid) in r.stdout:
                    return False
        except Exception:
            pass
    os.makedirs(os.path.dirname(os.path.abspath(lock_path)), exist_ok=True)
    with open(lock_path, "w", encoding="utf-8") as f:
        f.write(str(os.getpid()))
    return True


def run_sse_loop(cfg: dict, log: logging.Logger) -> int:
    if not acquire_single_instance_lock():
        log.error("Another voice_bridge listener instance is already running.")
        return 1

    psk = base64.b64decode(cfg["psk_b64"])
    max_skew_ms = int(cfg.get("max_skew_ms", 60_000))
    nonce_store = NonceStore(DEFAULT_NONCE_STORE_PATH)
    dispatcher = VoiceBridgeDispatcher(mode=cfg.get("dispatch_mode", "hybrid"))

    url = f"{cfg['server'].rstrip('/')}/{cfg['cmd_topic']}/sse"
    backoff = 2.0
    log.info("Listening on inbound command SSE stream (mode=%s)...", dispatcher.mode)

    try:
        while True:
            try:
                req = urllib.request.Request(url, headers={"Accept": "text/event-stream", "Cache-Control": "no-cache"})
                with urllib.request.urlopen(req, timeout=75) as resp:
                    backoff = 2.0
                    log.info("SSE connected.")
                    for raw_line in resp:
                        dispatcher.flush_queue_if_idle()
                        line = raw_line.decode("utf-8", errors="replace").strip()
                        if not line.startswith("data:"):
                            continue
                        data_str = line[5:].strip()
                        if not data_str:
                            continue
                        try:
                            event = json.loads(data_str)
                        except json.JSONDecodeError:
                            continue
                        if event.get("event") != "message":
                            continue
                        msg_body = event.get("message", "")
                        try:
                            env = json.loads(msg_body)
                            cmd = open_command(env, psk, nonce_store=nonce_store, max_skew_ms=max_skew_ms)
                        except Exception as exc:
                            log.warning("Rejected inbound message: %s", exc)
                            continue
                        log.info("Verified voice command [%s]: %s", cmd["id"][:8], cmd["text"])
                        status, detail = dispatcher.dispatch_or_queue(cmd["text"])
                        log.info("Dispatch result: %s (%s)", status, detail)
            except KeyboardInterrupt:
                log.info("Listener stopped by user.")
                return 0
            except Exception as exc:
                dispatcher.flush_queue_if_idle()
                log.warning("SSE disconnected (%s); reconnecting in %.1fs...", exc, backoff)
                time.sleep(backoff)
                backoff = min(backoff * 1.8, 30.0)
    finally:
        try:
            os.remove(LOCKFILE_PATH)
        except OSError:
            pass


def main() -> int:
    ap = argparse.ArgumentParser(description="Watch 4S Voice Bridge — Windows PC SSE Listener & Antigravity Dispatcher")
    ap.add_argument("--config", default=DEFAULT_CMD_CONFIG_PATH, help="Path to ntfy_cmd_config.json")
    ap.add_argument("--setup", action="store_true", help="Initialize ntfy_cmd_config.json with random 128-bit topic & 256-bit PSK")
    ap.add_argument("--provision-adb", action="store_true", help="Push ntfy_cmd_config.json to connected Galaxy S24 via ADB")
    ap.add_argument("--send-test", default="", help="Send an encrypted+signed test command to the inbound topic")
    ap.add_argument("--install-startup", action="store_true", help="Register Windows Task Scheduler ONLOGON startup task")
    ap.add_argument("--sync-session", action="store_true", help="Persist current ANTIGRAVITY_LS_ADDRESS & CSRF token into agy_session_state.json")
    ap.add_argument("--run", action="store_true", help="Run the persistent SSE listener loop")
    args = ap.parse_args()

    cfg = load_or_create_cmd_config(args.config)

    if args.sync_session:
        prev = load_session_state(SESSION_STATE_PATH)
        prev["ls_address"] = os.environ.get("ANTIGRAVITY_LS_ADDRESS") or prev.get("ls_address", "")
        prev["csrf_token"] = os.environ.get("ANTIGRAVITY_CSRF_TOKEN") or prev.get("csrf_token", "")
        prev["conversation_id"] = os.environ.get("ANTIGRAVITY_CONVERSATION_ID") or prev.get("conversation_id", "")
        prev["project_id"] = os.environ.get("ANTIGRAVITY_PROJECT_ID") or prev.get("project_id", "")
        prev["updated_at"] = int(time.time())
        os.makedirs(os.path.dirname(os.path.abspath(SESSION_STATE_PATH)), exist_ok=True)
        with open(SESSION_STATE_PATH, "w", encoding="utf-8") as f:
            json.dump(prev, f, indent=2)
        print(f"[+] Synced live Antigravity LS session ({prev['ls_address']}) -> {SESSION_STATE_PATH}")
        return 0

    if args.setup:
        print(f"[+] Command config ready at: {args.config}")
        print(f"    Server        : {cfg['server']}")
        print(f"    Command topic : {cfg['cmd_topic'][:16]}... (redacted)")
        print(f"    Dispatch mode : {cfg.get('dispatch_mode', 'hybrid')}")
        return 0

    if args.provision_adb:
        return provision_android_adb(args.config)

    if args.send_test:
        ok = send_signed_command(cfg, args.send_test)
        print(f"[+] Encrypted+signed test command sent: {'OK' if ok else 'FAILED'}")
        return 0 if ok else 1

    if args.install_startup:
        return install_windows_startup()

    if args.run:
        log = setup_logging()
        return run_sse_loop(cfg, log)

    ap.print_help()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
