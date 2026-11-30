"""Haylou Watch 4S (LS26) — Zero-Dependency PC Wrist Macro & Slide Deck Controller.

Zero firmware flash / zero brick risk. Pairs with Watch 4S over standard Windows
Bluetooth Classic (AVRCP / HID) to intercept media & camera shutter keys from the watch:
  - Music screen: Next (`VK_MEDIA_NEXT_TRACK`), Prev (`VK_MEDIA_PREV_TRACK`),
                  Play/Pause (`VK_MEDIA_PLAY_PAUSE`), Vol+ (`VK_VOLUME_UP`), Vol- (`VK_VOLUME_DOWN`)
  - Camera shutter screen (`KEY_HID_TAKE_PICTURE`): typically `VK_VOLUME_UP` (use `--learn` to verify)

Dynamically remaps each key based on the currently focused Windows application/title:
  - PowerPoint / Impress : Next->Right, Prev->Left, Play->F5, Vol+/-->Ctrl+= / Ctrl+-
  - Browser Slides / PDF : Next->Right, Prev->Left, Play->Space, Vol+/-->Ctrl+= / Ctrl+-
  - OBS Studio           : Next->F13, Prev->F14, Play->F15, Vol+/-->F16 / F17
  - VS Code / Antigravity / Terminal : Next->Ctrl+Tab, Prev->Ctrl+Shift+Tab
  - Media / Default      : Passes normal media/volume keys through untouched

Hotkey `Ctrl+Alt+M` toggles macro interception ON/OFF on the fly.

Usage:
    python tools/wrist_macro_controller.py --learn
    python tools/wrist_macro_controller.py --run
    python tools/wrist_macro_controller.py --init-config tools/wrist_macro_profiles.json
    python tools/wrist_macro_controller.py --run --config tools/wrist_macro_profiles.json
"""

from __future__ import annotations

import argparse
import ctypes
from ctypes import wintypes
import json
import os
import re
import subprocess
import sys
import time

# Windows Virtual-Key constants
VK_MAP: dict[str, int] = {
    "backspace": 0x08,
    "tab": 0x09,
    "enter": 0x0D,
    "return": 0x0D,
    "shift": 0x10,
    "ctrl": 0x11,
    "alt": 0x12,
    "pause": 0x13,
    "esc": 0x1B,
    "space": 0x20,
    "pageup": 0x21,
    "pagedown": 0x22,
    "end": 0x23,
    "home": 0x24,
    "left": 0x25,
    "up": 0x26,
    "right": 0x27,
    "down": 0x28,
    "snapshot": 0x2C,
    "vol_mute": 0xAD,
    "vol_down": 0xAE,
    "vol_up": 0xAF,
    "next": 0xB0,
    "prev": 0xB1,
    "stop": 0xB2,
    "play_pause": 0xB3,
    "equal": 0xBB,
    "=": 0xBB,
    "minus": 0xBD,
    "-": 0xBD,
    **{f"f{i}": 0x6F + i for i in range(1, 25)},
    **{chr(c): c for c in range(ord("A"), ord("Z") + 1)},
    **{chr(c): c for c in range(ord("0"), ord("9") + 1)},
}

WATCH_VK_NAMES: dict[int, str] = {
    0xB0: "next",
    0xB1: "prev",
    0xB2: "stop",
    0xB3: "play_pause",
    0xAF: "vol_up",
    0xAE: "vol_down",
    0xAD: "vol_mute",
}

DEFAULT_PROFILES: list[dict] = [
    {
        "name": "PowerPoint / Impress",
        "exe": ["powerpnt.exe", "soffice.bin", "wpp.exe"],
        "title_regex": "",
        "actions": {
            "next": {"keys": ["right"]},
            "prev": {"keys": ["left"]},
            "play_pause": {"keys": ["f5"]},
            "vol_up": {"keys": ["ctrl", "="]},
            "vol_down": {"keys": ["ctrl", "-"]},
        },
    },
    {
        "name": "Browser Slides & PDFs",
        "exe": ["chrome.exe", "msedge.exe", "firefox.exe", "brave.exe", "acrord32.exe", "acrobat.exe", "sumatrapdf.exe"],
        "title_regex": r"(?:google slides|powerpoint|pitch|canva|presentation|\.pdf|adobe acrobat|sumatrapdf)",
        "actions": {
            "next": {"keys": ["right"]},
            "prev": {"keys": ["left"]},
            "play_pause": {"keys": ["space"]},
            "vol_up": {"keys": ["ctrl", "="]},
            "vol_down": {"keys": ["ctrl", "-"]},
        },
    },
    {
        "name": "OBS Studio",
        "exe": ["obs64.exe", "obs32.exe"],
        "title_regex": "",
        "actions": {
            "next": {"keys": ["f13"]},
            "prev": {"keys": ["f14"]},
            "play_pause": {"keys": ["f15"]},
            "vol_up": {"keys": ["f16"]},
            "vol_down": {"keys": ["f17"]},
        },
    },
    {
        "name": "Coding / Terminal / Antigravity",
        "exe": ["code.exe", "cursor.exe", "antigravity.exe", "windowsterminal.exe", "pycharm64.exe"],
        "title_regex": "",
        "actions": {
            "next": {"keys": ["ctrl", "tab"]},
            "prev": {"keys": ["ctrl", "shift", "tab"]},
            "play_pause": "pass_through",
            "vol_up": "pass_through",
            "vol_down": "pass_through",
        },
    },
    {
        "name": "YouTube / Web Video",
        "exe": ["chrome.exe", "msedge.exe", "firefox.exe", "brave.exe"],
        "title_regex": r"(?:youtube|vimeo|twitch)",
        "actions": {
            "next": {"keys": ["right"]},
            "prev": {"keys": ["left"]},
            "play_pause": {"keys": ["k"]},
            "vol_up": "pass_through",
            "vol_down": "pass_through",
        },
    },
]


def parse_vk(name: str) -> int:
    key = name.strip().lower()
    if key in VK_MAP:
        return VK_MAP[key]
    if len(key) == 1 and key.upper() in VK_MAP:
        return VK_MAP[key.upper()]
    if key.startswith("0x"):
        return int(key, 16)
    raise ValueError(f"Unknown key name: {name!r}")


def match_profile(win_info: dict, profiles: list[dict] = DEFAULT_PROFILES) -> dict | None:
    """Return the first profile matching active window `exe` and optional `title_regex`."""
    exe = (win_info.get("exe") or "").strip().lower()
    title = win_info.get("title") or ""
    for prof in profiles:
        exes = [e.strip().lower() for e in (prof.get("exe") or [])]
        if exes and exe not in exes:
            continue
        rx = (prof.get("title_regex") or "").strip()
        if rx and not re.search(rx, title, re.IGNORECASE):
            continue
        return prof
    return None


def resolve_action(win_info: dict, key_name: str, profiles: list[dict] = DEFAULT_PROFILES) -> tuple[str | None, dict | str]:
    """Resolve `(profile_name, action)` for a Watch 4S trigger name (`next`, `prev`, `play_pause`, `vol_up`, `vol_down`)."""
    prof = match_profile(win_info, profiles)
    if not prof:
        return None, "pass_through"
    action = (prof.get("actions") or {}).get(key_name, "pass_through")
    return prof.get("name", "Matched"), action


# --------------------------------------------------------------------------- #
# Windows Win32 ctypes integration (only invoked when running on Windows)
# --------------------------------------------------------------------------- #

if os.name == "nt":
    user32 = ctypes.WinDLL("user32", use_last_error=True)
    kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)

    WH_KEYBOARD_LL = 13
    WM_KEYDOWN = 0x0100
    WM_KEYUP = 0x0101
    WM_SYSKEYDOWN = 0x0104
    WM_SYSKEYUP = 0x0105
    WM_QUIT = 0x0012
    LLKHF_INJECTED = 0x10
    INPUT_KEYBOARD = 1
    KEYEVENTF_KEYUP = 0x0002
    KEYEVENTF_EXTENDEDKEY = 0x0001
    PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
    ULONG_PTR = ctypes.c_size_t
    LRESULT = ctypes.c_ssize_t

    class KBDLLHOOKSTRUCT(ctypes.Structure):
        _fields_ = [
            ("vkCode", wintypes.DWORD),
            ("scanCode", wintypes.DWORD),
            ("flags", wintypes.DWORD),
            ("time", wintypes.DWORD),
            ("dwExtraInfo", ULONG_PTR),
        ]

    class KEYBDINPUT(ctypes.Structure):
        _fields_ = [
            ("wVk", wintypes.WORD),
            ("wScan", wintypes.WORD),
            ("dwFlags", wintypes.DWORD),
            ("time", wintypes.DWORD),
            ("dwExtraInfo", ULONG_PTR),
        ]

    class _INPUT_UNION(ctypes.Union):
        _fields_ = [("ki", KEYBDINPUT), ("pad", ctypes.c_byte * 32)]

    class INPUT(ctypes.Structure):
        _fields_ = [("type", wintypes.DWORD), ("u", _INPUT_UNION)]

    HOOKPROC = ctypes.WINFUNCTYPE(LRESULT, ctypes.c_int, wintypes.WPARAM, wintypes.LPARAM)

    user32.SetWindowsHookExW.argtypes = [ctypes.c_int, HOOKPROC, wintypes.HINSTANCE, wintypes.DWORD]
    user32.SetWindowsHookExW.restype = wintypes.HHOOK
    user32.CallNextHookEx.argtypes = [wintypes.HHOOK, ctypes.c_int, wintypes.WPARAM, wintypes.LPARAM]
    user32.CallNextHookEx.restype = LRESULT
    user32.UnhookWindowsHookEx.argtypes = [wintypes.HHOOK]
    user32.UnhookWindowsHookEx.restype = wintypes.BOOL
    user32.GetMessageW.argtypes = [ctypes.POINTER(wintypes.MSG), wintypes.HWND, wintypes.UINT, wintypes.UINT]
    user32.GetMessageW.restype = wintypes.BOOL
    user32.SendInput.argtypes = [wintypes.UINT, ctypes.POINTER(INPUT), ctypes.c_int]
    user32.SendInput.restype = wintypes.UINT
    user32.GetForegroundWindow.restype = wintypes.HWND
    user32.GetWindowTextW.argtypes = [wintypes.HWND, wintypes.LPWSTR, ctypes.c_int]
    user32.GetWindowTextLengthW.argtypes = [wintypes.HWND]
    user32.GetWindowThreadProcessId.argtypes = [wintypes.HWND, ctypes.POINTER(wintypes.DWORD)]
    user32.GetAsyncKeyState.argtypes = [ctypes.c_int]
    user32.GetAsyncKeyState.restype = wintypes.SHORT
    kernel32.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
    kernel32.OpenProcess.restype = wintypes.HANDLE
    kernel32.QueryFullProcessImageNameW.argtypes = [wintypes.HANDLE, wintypes.DWORD, wintypes.LPWSTR, ctypes.POINTER(wintypes.DWORD)]
    kernel32.QueryFullProcessImageNameW.restype = wintypes.BOOL
    kernel32.CloseHandle.argtypes = [wintypes.HANDLE]


def get_active_window_info() -> dict:
    """Return `{'exe': ..., 'title': ...}` for the current Windows foreground window."""
    if os.name != "nt":
        return {"exe": "", "title": ""}
    hwnd = user32.GetForegroundWindow()
    if not hwnd:
        return {"exe": "", "title": ""}
    tlen = user32.GetWindowTextLengthW(hwnd)
    buf = ctypes.create_unicode_buffer(tlen + 2)
    user32.GetWindowTextW(hwnd, buf, tlen + 2)
    title = buf.value

    pid = wintypes.DWORD(0)
    user32.GetWindowThreadProcessId(hwnd, ctypes.byref(pid))
    exe = ""
    if pid.value:
        hproc = kernel32.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, False, pid.value)
        if hproc:
            try:
                nbuf = ctypes.create_unicode_buffer(1024)
                sz = wintypes.DWORD(1024)
                if kernel32.QueryFullProcessImageNameW(hproc, 0, nbuf, ctypes.byref(sz)):
                    exe = os.path.basename(nbuf.value).lower()
            finally:
                kernel32.CloseHandle(hproc)
    return {"exe": exe, "title": title}


EXTENDED_VKS = {0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27, 0x28, 0x2C}


def send_key_combo(keys: list[str]) -> None:
    """Synthesize a key press/release sequence via Win32 `SendInput`."""
    if os.name != "nt" or not keys:
        return
    vks = [parse_vk(k) for k in keys]
    events = []
    for vk in vks:
        flags = KEYEVENTF_EXTENDEDKEY if vk in EXTENDED_VKS else 0
        events.append(INPUT(type=INPUT_KEYBOARD, u=_INPUT_UNION(ki=KEYBDINPUT(wVk=vk, wScan=0, dwFlags=flags, time=0, dwExtraInfo=0))))
    for vk in reversed(vks):
        flags = KEYEVENTF_KEYUP | (KEYEVENTF_EXTENDEDKEY if vk in EXTENDED_VKS else 0)
        events.append(INPUT(type=INPUT_KEYBOARD, u=_INPUT_UNION(ki=KEYBDINPUT(wVk=vk, wScan=0, dwFlags=flags, time=0, dwExtraInfo=0))))
    arr = (INPUT * len(events))(*events)
    user32.SendInput(len(events), arr, ctypes.sizeof(INPUT))


def execute_action(action: dict | str) -> str:
    if not action or action == "pass_through":
        return "pass_through"
    if isinstance(action, dict):
        if "keys" in action and action["keys"]:
            send_key_combo(action["keys"])
            return f"keys:{'+'.join(action['keys'])}"
        if "command" in action and action["command"]:
            subprocess.Popen(action["command"])
            return f"cmd:{action['command']}"
    return "noop"


def run_hook_loop(profiles: list[dict], *, learn: bool = False) -> int:
    if os.name != "nt":
        print("[!] Windows Win32 hook only runs on Windows.", file=sys.stderr)
        return 1

    state = {"enabled": True}
    swallowed_ups: set[int] = set()
    last_trigger: dict[int, float] = {}

    def _callback(nCode: int, wParam: int, lParam: int) -> int:
        if nCode >= 0:
            kb = ctypes.cast(lParam, ctypes.POINTER(KBDLLHOOKSTRUCT)).contents
            if kb.flags & LLKHF_INJECTED:
                return user32.CallNextHookEx(None, nCode, wParam, lParam)

            vk = int(kb.vkCode)
            is_down = wParam in (WM_KEYDOWN, WM_SYSKEYDOWN)
            is_up = wParam in (WM_KEYUP, WM_SYSKEYUP)

            # Toggle Ctrl+Alt+M
            if is_down and vk == ord("M"):
                ctrl_down = bool(user32.GetAsyncKeyState(0x11) & 0x8000)
                alt_down = bool(user32.GetAsyncKeyState(0x12) & 0x8000)
                if ctrl_down and alt_down:
                    state["enabled"] = not state["enabled"]
                    print(f"[*] Watch 4S Wrist Macros: {'ENABLED' if state['enabled'] else 'PAUSED (Pass-Through)'}")
                    swallowed_ups.add(vk)
                    return 1

            if learn and is_down:
                win = get_active_window_info()
                wname = WATCH_VK_NAMES.get(vk, "")
                print(
                    f"[LEARN] vk=0x{vk:02X} ({wname or 'key'}) scan=0x{kb.scanCode:02X} flags=0x{kb.flags:02X} "
                    f"| exe={win['exe']!r} title={win['title'][:45]!r}"
                )
                return user32.CallNextHookEx(None, nCode, wParam, lParam)

            if is_up and vk in swallowed_ups:
                swallowed_ups.discard(vk)
                return 1

            if is_down and state["enabled"] and vk in WATCH_VK_NAMES:
                now = time.monotonic()
                if now - last_trigger.get(vk, 0.0) < 0.08:
                    swallowed_ups.add(vk)
                    return 1
                last_trigger[vk] = now

                key_name = WATCH_VK_NAMES[vk]
                win = get_active_window_info()
                prof_name, action = resolve_action(win, key_name, profiles)
                if action != "pass_through":
                    desc = execute_action(action)
                    print(f"[MACRO] {key_name} -> {desc}  [{prof_name}: {win['exe']}]")
                    swallowed_ups.add(vk)
                    return 1

        return user32.CallNextHookEx(None, nCode, wParam, lParam)

    proc = HOOKPROC(_callback)
    hhook = user32.SetWindowsHookExW(WH_KEYBOARD_LL, proc, None, 0)
    if not hhook:
        err = ctypes.get_last_error()
        print(f"[!] SetWindowsHookExW failed (win32 err={err})", file=sys.stderr)
        return 1

    mode_str = "LEARN MODE (tap Music/Vol/Camera on watch; Ctrl+C to quit)" if learn else "ACTIVE (Ctrl+Alt+M pauses; Ctrl+C quits)"
    print(f"[+] Watch 4S Wrist Macro Controller {mode_str}")
    if not learn:
        for p in profiles:
            print(f"    Profile: {p['name']} ({', '.join(p['exe'])})")

    msg = wintypes.MSG()
    try:
        while user32.GetMessageW(ctypes.byref(msg), None, 0, 0) > 0:
            user32.TranslateMessage(ctypes.byref(msg))
            user32.DispatchMessageW(ctypes.byref(msg))
    except KeyboardInterrupt:
        print("\n[*] Stopped Watch 4S Wrist Macro Controller.")
    finally:
        user32.UnhookWindowsHookEx(hhook)
    return 0


def load_profiles(config_path: str) -> list[dict]:
    if not config_path or not os.path.isfile(config_path):
        return DEFAULT_PROFILES
    with open(config_path, "r", encoding="utf-8") as f:
        data = json.load(f)
    if isinstance(data, dict) and "profiles" in data:
        return list(data["profiles"])
    if isinstance(data, list):
        return data
    raise ValueError("Invalid macro profile config format")


def main() -> int:
    ap = argparse.ArgumentParser(description="Haylou Watch 4S PC Wrist Macro & Slide Deck Controller")
    ap.add_argument("--run", action="store_true", help="Start global foreground-aware wrist macro controller")
    ap.add_argument("--learn", action="store_true", help="Log raw VK codes and active window as you tap watch buttons")
    ap.add_argument("--config", default="", help="Optional JSON profile config path")
    ap.add_argument("--init-config", default="", help="Write default JSON profiles to path and exit")
    args = ap.parse_args()

    if args.init_config:
        os.makedirs(os.path.dirname(os.path.abspath(args.init_config)), exist_ok=True)
        with open(args.init_config, "w", encoding="utf-8") as f:
            json.dump({"profiles": DEFAULT_PROFILES}, f, indent=2)
        print(f"[+] Wrote default wrist macro profiles -> {args.init_config}")
        return 0

    profiles = load_profiles(args.config)
    if args.learn:
        return run_hook_loop(profiles, learn=True)
    if args.run:
        return run_hook_loop(profiles, learn=False)

    ap.print_help()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
