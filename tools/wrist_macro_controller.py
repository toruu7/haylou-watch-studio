"""Haylou Watch 4S (LS26) — Zero-Dependency PC Wrist Macro & Multi-Layer Stream Deck Controller.

Zero firmware flash / zero brick risk. Pairs with Watch 4S over standard Windows
Bluetooth Classic (AVRCP / HID) to intercept media & camera shutter keys from the watch:
  - Music screen: Next (`VK_MEDIA_NEXT_TRACK`), Prev (`VK_MEDIA_PREV_TRACK`),
                  Play/Pause (`VK_MEDIA_PLAY_PAUSE`), Vol+ (`VK_VOLUME_UP`), Vol- (`VK_VOLUME_DOWN`)
  - Camera shutter screen (`KEY_HID_TAKE_PICTURE`): typically `VK_VOLUME_UP` (use `--learn` to verify)

Multiplies the 5 watch buttons into 15-25+ commands via a deterministic gesture engine:
  1. Multi-tap detection: single (`next`), double (`next*2`), triple (`play_pause*3`) within ~380 ms.
  2. 2-button ordered sequences / chords: e.g. `vol_down>play_pause` (within ~500 ms) for safe
     confirmation combos like Lock PC or Monitor Off that never fire accidentally.
  3. Switchable Macro Layers (cycle from your wrist with `play_pause*3`):
       - `auto`         : Dynamic foreground app/title profiles (PowerPoint, Slides/PDF, Discord,
                          Zoom, Meet/Teams, OBS Studio, VS Code/Antigravity, YouTube/Video)
       - `presentation` : Dedicated slide-deck controls regardless of active window
       - `meeting`      : Global call controls (mute mic, toggle camera, app switch)
       - `system`       : Virtual desktops, show desktop, screenshot snip, display off, mute
       - `media`        : Pure media/volume pass-through (only layer-cycle & safety chords active)

Smart zero-lag & zero-lost-key design:
  - Keys with no active binding or multi-tap/chord prefix in the current layer pass straight through
    at 0 ms latency.
  - Sequences and terminal multi-taps fire immediately (0 ms wait) once unambiguous.
  - If a buffered key resolves to `pass_through` after timeout, the original watch key(s) are
    cleanly replayed via `SendInput` (`LLKHF_INJECTED`) so no tap is ever lost.

Hotkey `Ctrl+Alt+M` toggles macro interception ON/OFF on the fly.

Usage:
    python tools/wrist_macro_controller.py --learn
    python tools/wrist_macro_controller.py --run
    python tools/wrist_macro_controller.py --run --ble 03:E2:DE:F0:49:CA --beep
    python tools/wrist_macro_controller.py --learn --ble 03:E2:DE:F0:49:CA
    python tools/wrist_macro_controller.py --run --layer presentation --beep
    python tools/wrist_macro_controller.py --init-config tools/wrist_macro_profiles.json
    python tools/wrist_macro_controller.py --run --config tools/wrist_macro_profiles.json
"""

from __future__ import annotations

import argparse
import asyncio
import ctypes
from ctypes import wintypes
import json
import os
import re
import subprocess
import sys
import threading
import time

# Default gesture timing windows
DEFAULT_TAP_WINDOW_MS = 380
DEFAULT_CHORD_WINDOW_MS = 500
DEFAULT_DEBOUNCE_MS = 65

# Watch 4S BLE GATT UUIDs & CRREPA FE EA button opcodes (verified from Haylou Fun DEX)
UUID_FEEA_SERVICE = "0000feea-0000-1000-8000-00805f9b34fb"
UUID_FEEA_RX_NOTIFY = "0000fee1-0000-1000-8000-00805f9b34fb"
UUID_FEEA_RX_BULK = "0000fee3-0000-1000-8000-00805f9b34fb"
UUID_BATTERY_LEVEL = "00002a19-0000-1000-8000-00805f9b34fb"

BLE_PHONE_OP_MAP: dict[int, str] = {
    0x00: "play_pause",  # CRPPhoneOperationType.MUSIC_PLAY_OR_PAUSE
    0x01: "prev",        # CRPPhoneOperationType.MUSIC_PREVIOUS
    0x02: "next",        # CRPPhoneOperationType.MUSIC_NEXT
    0x03: "reject",      # CRPPhoneOperationType.REJECT_INCOMING
    0x04: "vol_up",      # CRPPhoneOperationType.VOLUME_UP
    0x05: "vol_down",    # CRPPhoneOperationType.VOLUME_DOWN
    0x06: "play_pause",  # CRPPhoneOperationType.MUSIC_PLAY
    0x07: "play_pause",  # CRPPhoneOperationType.MUSIC_PAUSE
}


def decode_ble_watch_button(raw: bytes) -> tuple[str | None, dict | None]:
    """Decode a Watch 4S CRREPA `FE EA` BLE notification into a logical button name.

    Verified byte-for-byte from `Lcom/crrepa/m/a;` & `CRPPhoneOperationType`:
      - `cmd_id == 0x67`, `payload[0]` -> Music / Volume (`play_pause`, `prev`, `next`, `vol_up`, `vol_down`, `reject`)
      - `cmd_id == 0x66`               -> Remote Camera Shutter (`camera`)
      - `cmd_id == 0x62`, `payload[0]==0` -> Quick-Settings Find Phone (`find_phone`)
    """
    if len(raw) < 5 or raw[0] != 0xFE or raw[1] != 0xEA:
        return None, None
    cmd_id = raw[4]
    payload = bytes(raw[5:])
    meta = {"cmd_id": cmd_id, "payload": payload, "hex": raw.hex(" ")}
    if cmd_id == 0x67 and len(payload) >= 1:
        return BLE_PHONE_OP_MAP.get(payload[0]), meta
    if cmd_id == 0x66:
        return "camera", meta
    if cmd_id == 0x62 and len(payload) >= 1 and payload[0] == 0x00:
        return "find_phone", meta
    return None, meta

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
    "insert": 0x2D,
    "delete": 0x2E,
    "del": 0x2E,
    "win": 0x5B,
    "lwin": 0x5B,
    "rwin": 0x5C,
    "vol_mute": 0xAD,
    "vol_down": 0xAE,
    "vol_up": 0xAF,
    "next": 0xB0,
    "prev": 0xB1,
    "stop": 0xB2,
    "play_pause": 0xB3,
    "equal": 0xBB,
    "=": 0xBB,
    "comma": 0xBC,
    ",": 0xBC,
    "minus": 0xBD,
    "-": 0xBD,
    "period": 0xBE,
    ".": 0xBE,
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
            "next*2": {"keys": ["end"]},
            "prev*2": {"keys": ["home"]},
            "play_pause": {"keys": ["f5"]},
            "play_pause*2": {"keys": ["esc"]},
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
            "next*2": {"keys": ["pagedown"]},
            "prev*2": {"keys": ["pageup"]},
            "play_pause": {"keys": ["space"]},
            "play_pause*2": {"keys": ["esc"]},
            "vol_up": {"keys": ["ctrl", "="]},
            "vol_down": {"keys": ["ctrl", "-"]},
        },
    },
    {
        "name": "Discord",
        "exe": ["discord.exe", "discordptb.exe", "discordcanary.exe"],
        "title_regex": "",
        "actions": {
            "play_pause": {"keys": ["ctrl", "shift", "m"]},
            "play_pause*2": {"keys": ["ctrl", "shift", "d"]},
            "next": "pass_through",
            "prev": "pass_through",
            "vol_up": "pass_through",
            "vol_down": "pass_through",
        },
    },
    {
        "name": "Zoom",
        "exe": ["zoom.exe"],
        "title_regex": "",
        "actions": {
            "play_pause": {"keys": ["alt", "a"]},
            "play_pause*2": {"keys": ["alt", "v"]},
            "next": {"keys": ["alt", "y"]},
            "prev": "pass_through",
            "vol_up": "pass_through",
            "vol_down": "pass_through",
        },
    },
    {
        "name": "Browser Meetings (Meet / Teams)",
        "exe": ["chrome.exe", "msedge.exe", "firefox.exe", "brave.exe"],
        "title_regex": r"(?:meet\.google|google meet|microsoft teams|zoom\.us)",
        "actions": {
            "play_pause": {"keys": ["ctrl", "d"]},
            "play_pause*2": {"keys": ["ctrl", "e"]},
            "next": "pass_through",
            "prev": "pass_through",
            "vol_up": "pass_through",
            "vol_down": "pass_through",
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
            "vol_down>vol_up": {"keys": ["f18"]},
        },
    },
    {
        "name": "Coding / Terminal / Antigravity",
        "exe": ["code.exe", "cursor.exe", "antigravity.exe", "windowsterminal.exe", "pycharm64.exe"],
        "title_regex": "",
        "actions": {
            "next": {"keys": ["ctrl", "tab"]},
            "prev": {"keys": ["ctrl", "shift", "tab"]},
            "next*2": {"keys": ["ctrl", "pagedown"]},
            "prev*2": {"keys": ["ctrl", "pageup"]},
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
            "next*2": {"keys": ["shift", "."]},
            "prev*2": {"keys": ["shift", ","]},
            "play_pause": {"keys": ["k"]},
            "play_pause*2": {"keys": ["f"]},
            "vol_up": "pass_through",
            "vol_down": "pass_through",
        },
    },
]

# Global multi-tap & 2-button confirmation chords active across layers (unless overridden)
DEFAULT_GLOBAL_ACTIONS: dict[str, dict | str] = {
    "play_pause*3": {"builtin": "cycle_layer"},
    "find_phone": {"builtin": "cycle_layer"},
    "camera": {"keys": ["win", "shift", "s"]},
    "vol_up>prev": {"builtin": "prev_layer"},
    "vol_up>play_pause": {"builtin": "set_layer", "layer": "auto"},
    "vol_down>play_pause": {"builtin": "lock_pc"},
    "vol_down>next": {"keys": ["win", "shift", "s"]},
    "vol_down>prev": {"builtin": "display_off"},
}

# Switchable Macro Layers (cycled from the wrist via triple-tap Play/Pause)
DEFAULT_LAYERS: list[dict] = [
    {
        "id": "auto",
        "name": "Auto (App-Aware)",
        "mode": "app_aware",
        "beep_hz": 880,
        "actions": {},
    },
    {
        "id": "presentation",
        "name": "Presentation",
        "mode": "fixed",
        "beep_hz": 1046,
        "actions": {
            "next": {"keys": ["right"]},
            "prev": {"keys": ["left"]},
            "next*2": {"keys": ["pagedown"]},
            "prev*2": {"keys": ["pageup"]},
            "play_pause": {"keys": ["f5"]},
            "play_pause*2": {"keys": ["esc"]},
            "vol_up": {"keys": ["ctrl", "="]},
            "vol_down": {"keys": ["ctrl", "-"]},
        },
    },
    {
        "id": "meeting",
        "name": "Meeting",
        "mode": "fixed",
        "beep_hz": 1175,
        "actions": {
            "play_pause": {"keys": ["ctrl", "shift", "m"]},
            "play_pause*2": {"keys": ["ctrl", "shift", "o"]},
            "next": {"keys": ["alt", "tab"]},
            "prev": {"keys": ["alt", "shift", "tab"]},
            "vol_up": "pass_through",
            "vol_down": "pass_through",
        },
    },
    {
        "id": "system",
        "name": "System / Desk",
        "mode": "fixed",
        "beep_hz": 1318,
        "actions": {
            "next": {"keys": ["win", "ctrl", "right"]},
            "prev": {"keys": ["win", "ctrl", "left"]},
            "next*2": {"keys": ["alt", "tab"]},
            "prev*2": {"keys": ["alt", "shift", "tab"]},
            "play_pause": {"keys": ["win", "d"]},
            "play_pause*2": {"keys": ["win", "shift", "s"]},
            "vol_up": "pass_through",
            "vol_down": "pass_through",
            "vol_up*2": {"builtin": "display_off"},
            "vol_down*2": {"keys": ["vol_mute"]},
        },
    },
    {
        "id": "media",
        "name": "Media Pass-Through",
        "mode": "pass_through",
        "beep_hz": 660,
        "actions": {},
    },
]


def normalize_trigger(trigger: str) -> str:
    """Normalize trigger strings into canonical form: `key`, `key*N`, or `key1>key2`.

    Accepts friendly aliases such as `double_next` -> `next*2`, `triple_play_pause` -> `play_pause*3`,
    and `vol_down+play_pause` -> `vol_down>play_pause`.
    """
    t = (trigger or "").strip().lower().replace(" ", "")
    if not t:
        return ""
    if t.startswith("double_"):
        return f"{t[len('double_'):]}*2"
    if t.startswith("triple_"):
        return f"{t[len('triple_'):]}*3"
    if "+" in t and ">" not in t and "*" not in t:
        parts = [p for p in t.split("+") if p]
        if len(parts) == 2:
            return f"{parts[0]}>{parts[1]}"
    if "*" in t:
        base, _, count_s = t.partition("*")
        try:
            count = int(count_s)
            if count <= 1:
                return base
            return f"{base}*{count}"
        except ValueError:
            return t
    return t


def _normalize_actions_map(actions: dict | None) -> dict[str, dict | str]:
    out: dict[str, dict | str] = {}
    for k, v in (actions or {}).items():
        nk = normalize_trigger(k)
        if nk:
            out[nk] = v
    return out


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


def resolve_action(
    win_info: dict,
    key_name: str,
    profiles: list[dict] = DEFAULT_PROFILES,
    *,
    layer: dict | None = None,
    global_actions: dict[str, dict | str] | None = None,
) -> tuple[str | None, dict | str]:
    """Resolve `(source_label, action)` for a canonical Watch 4S trigger (`next`, `next*2`, `vol_down>play_pause`, ...).

    Backward-compatible: calling `resolve_action(win_info, key_name, profiles)` without `layer`/`global_actions`
    preserves exact app-aware single-profile resolution.
    """
    trig = normalize_trigger(key_name)
    g_map = _normalize_actions_map(global_actions) if global_actions is not None else {}

    if layer is not None:
        l_mode = (layer.get("mode") or "app_aware").lower()
        l_name = layer.get("name") or layer.get("id") or "Layer"
        l_actions = _normalize_actions_map(layer.get("actions"))

        if l_mode == "pass_through":
            if trig in l_actions and l_actions[trig] != "pass_through":
                return l_name, l_actions[trig]
            # In Media Pass-Through, keep layer-control & safety chords active while single media taps pass through
            if ("*" in trig or ">" in trig) and trig in g_map and g_map[trig] != "pass_through":
                return f"{l_name} / Global", g_map[trig]
            return None, "pass_through"

        if l_mode == "fixed":
            if trig in l_actions:
                act = l_actions[trig]
                if act != "pass_through":
                    return l_name, act
                return l_name, "pass_through"
            if trig in g_map and g_map[trig] != "pass_through":
                return f"{l_name} / Global", g_map[trig]
            return None, "pass_through"

        # app_aware mode: matched profile -> layer override -> global fallback
        prof = match_profile(win_info, profiles)
        if prof:
            p_actions = _normalize_actions_map(prof.get("actions"))
            if trig in p_actions:
                act = p_actions[trig]
                if act != "pass_through":
                    return prof.get("name", "Matched"), act
                return prof.get("name", "Matched"), "pass_through"
        if trig in l_actions and l_actions[trig] != "pass_through":
            return l_name, l_actions[trig]
        if trig in g_map and g_map[trig] != "pass_through":
            return "Global", g_map[trig]
        return (prof.get("name", "Matched") if prof else None), "pass_through"

    # Legacy direct mode (no layer specified)
    prof = match_profile(win_info, profiles)
    if prof:
        p_actions = _normalize_actions_map(prof.get("actions"))
        if trig in p_actions:
            return prof.get("name", "Matched"), p_actions[trig]
    if trig in g_map and g_map[trig] != "pass_through":
        return "Global", g_map[trig]
    return (prof.get("name", "Matched") if prof else None), "pass_through"


class GestureStateMachine:
    """Deterministic multi-tap (1x/2x/3x) + 2-button sequence/chord engine with switchable macro layers.

    Pure Python (no Win32 calls inside) so timing, disambiguation, early-fire, and layer switching
    are 100% unit-testable with synthetic clocks.
    """

    def __init__(
        self,
        profiles: list[dict] | None = None,
        layers: list[dict] | None = None,
        global_actions: dict[str, dict | str] | None = None,
        *,
        initial_layer: str = "auto",
        tap_window_ms: int = DEFAULT_TAP_WINDOW_MS,
        chord_window_ms: int = DEFAULT_CHORD_WINDOW_MS,
        debounce_ms: int = DEFAULT_DEBOUNCE_MS,
    ):
        self.profiles = list(profiles) if profiles is not None else list(DEFAULT_PROFILES)
        self.layers = list(layers) if layers is not None else list(DEFAULT_LAYERS)
        if not self.layers:
            self.layers = list(DEFAULT_LAYERS)
        self.global_actions = (
            _normalize_actions_map(global_actions)
            if global_actions is not None
            else _normalize_actions_map(DEFAULT_GLOBAL_ACTIONS)
        )
        self.tap_window_s = max(0.05, float(tap_window_ms) / 1000.0)
        self.chord_window_s = max(0.05, float(chord_window_ms) / 1000.0)
        self.debounce_s = max(0.0, float(debounce_ms) / 1000.0)

        self._layer_idx = 0
        self.set_layer(initial_layer)

        self._buf: list[str] = []
        self._buf_win: dict = {"exe": "", "title": ""}
        self._tap_deadline: float | None = None
        self._chord_deadline: float | None = None
        self._deadline: float | None = None
        self._last_key_time: dict[str, float] = {}

    @property
    def active_layer(self) -> dict:
        return self.layers[self._layer_idx]

    @property
    def active_layer_id(self) -> str:
        return str(self.active_layer.get("id", "auto"))

    @property
    def pending_deadline(self) -> float | None:
        return self._deadline

    def set_layer(self, layer_id: str) -> dict:
        target = (layer_id or "").strip().lower()
        for i, lay in enumerate(self.layers):
            if str(lay.get("id", "")).lower() == target or str(lay.get("name", "")).lower() == target:
                self._layer_idx = i
                self.reset_buffer()
                return self.active_layer
        return self.active_layer

    def cycle_layer(self, step: int = 1) -> dict:
        self._layer_idx = (self._layer_idx + step) % len(self.layers)
        self.reset_buffer()
        return self.active_layer

    def reset_buffer(self) -> None:
        self._buf = []
        self._tap_deadline = None
        self._chord_deadline = None
        self._deadline = None

    def active_triggers(self, win_info: dict) -> set[str]:
        """Return every non-pass_through canonical trigger reachable in the current layer + window."""
        layer = self.active_layer
        l_mode = (layer.get("mode") or "app_aware").lower()
        trigs: set[str] = set()

        def _add_map(m: dict | None, only_compound: bool = False) -> None:
            for k, v in _normalize_actions_map(m).items():
                if v == "pass_through":
                    continue
                if only_compound and ("*" not in k and ">" not in k):
                    continue
                trigs.add(k)

        if l_mode == "pass_through":
            _add_map(layer.get("actions"))
            _add_map(self.global_actions, only_compound=True)
            return trigs

        if l_mode == "fixed":
            _add_map(self.global_actions)
            _add_map(layer.get("actions"))
            # Explicit pass_through in fixed layer removes global single-tap override if any
            for k, v in _normalize_actions_map(layer.get("actions")).items():
                if v == "pass_through":
                    trigs.discard(k)
            return trigs

        # app_aware
        _add_map(self.global_actions)
        _add_map(layer.get("actions"))
        prof = match_profile(win_info, self.profiles)
        if prof:
            for k, v in _normalize_actions_map(prof.get("actions")).items():
                if v == "pass_through":
                    trigs.discard(k)
                else:
                    trigs.add(k)
        return trigs

    def _possible_extensions(self, buf: list[str], trigs: set[str]) -> tuple[bool, bool]:
        """Return `(can_multitap_extend, can_chord_extend)` for the current tap buffer."""
        if not buf:
            return False, False
        base = buf[0]
        count = len(buf)
        can_tap = any(t.startswith(f"{base}*") and self._tap_count(t) > count for t in trigs)
        can_chord = (count == 1) and any(t.startswith(f"{base}>") for t in trigs)
        return can_tap, can_chord

    @staticmethod
    def _tap_count(trig: str) -> int:
        if "*" not in trig:
            return 1
        try:
            return int(trig.split("*", 1)[1])
        except ValueError:
            return 1

    def should_intercept_key(self, key_name: str, win_info: dict) -> bool:
        """Return False when key has no active trigger or prefix -> caller can pass through at 0 ms lag."""
        key = normalize_trigger(key_name)
        if self._buf:
            return True
        trigs = self.active_triggers(win_info)
        if key in trigs:
            return True
        can_tap, can_chord = self._possible_extensions([key], trigs)
        return can_tap or can_chord

    def _make_event(self, trigger: str, fallback_keys: list[str], win_info: dict) -> dict:
        source, action = resolve_action(
            win_info,
            trigger,
            self.profiles,
            layer=self.active_layer,
            global_actions=self.global_actions,
        )
        return {
            "trigger": trigger,
            "source": source,
            "action": action,
            "fallback_keys": list(fallback_keys),
            "layer_id": self.active_layer_id,
            "layer_name": self.active_layer.get("name", self.active_layer_id),
            "win": dict(win_info),
        }

    def _emit_buffer(self) -> dict:
        buf = list(self._buf)
        win = dict(self._buf_win)
        self.reset_buffer()
        trig = buf[0] if len(buf) == 1 else f"{buf[0]}*{len(buf)}"
        return self._make_event(trig, buf, win)

    def flush(self, now: float, *, force: bool = False) -> list[dict]:
        """Emit the buffered gesture if its disambiguation window has elapsed (or `force=True`)."""
        if not self._buf:
            return []
        if force or (self._deadline is not None and now >= self._deadline):
            return [self._emit_buffer()]
        return []

    def feed(self, key_name: str, win_info: dict, now: float) -> tuple[list[dict], float | None]:
        """Process one incoming Watch 4S button tap at timestamp `now`.

        Returns `(events_to_dispatch_immediately, next_flush_deadline_or_None)`.
        """
        key = normalize_trigger(key_name)
        last_t = self._last_key_time.get(key)
        if last_t is not None and (now - last_t) < self.debounce_s:
            return [], self._deadline
        self._last_key_time[key] = now

        events: list[dict] = []

        # Flush any already-expired buffer before handling the new key
        if self._buf and self._deadline is not None and now >= self._deadline:
            events.append(self._emit_buffer())

        # Case 1: Extending an active buffer
        if self._buf:
            base = self._buf[0]
            trigs = self.active_triggers(self._buf_win)

            # 1a. Same key within tap window -> multi-tap (2x, 3x, ...)
            if key == base and self._tap_deadline is not None and now <= self._tap_deadline:
                self._buf.append(key)
                can_tap, _ = self._possible_extensions(self._buf, trigs)
                if not can_tap:
                    events.append(self._emit_buffer())
                    return events, None
                self._tap_deadline = now + self.tap_window_s
                self._chord_deadline = None
                self._deadline = self._tap_deadline
                return events, self._deadline

            # 1b. Different key within chord window -> check 2-button ordered sequence `base>key`
            if len(self._buf) == 1 and key != base and self._chord_deadline is not None and now <= self._chord_deadline:
                seq_trig = f"{base}>{key}"
                if seq_trig in trigs:
                    win = dict(self._buf_win)
                    fb = [base, key]
                    self.reset_buffer()
                    events.append(self._make_event(seq_trig, fb, win))
                    return events, None

            # 1c. Mismatch: flush the buffered gesture first, then process `key` cleanly as a fresh press
            events.append(self._emit_buffer())

        # Case 2: Fresh buffer starting with `key`
        trigs = self.active_triggers(win_info)
        can_tap, can_chord = self._possible_extensions([key], trigs)
        if not can_tap and not can_chord:
            events.append(self._make_event(key, [key], win_info))
            return events, None

        self._buf = [key]
        self._buf_win = dict(win_info)
        self._tap_deadline = (now + self.tap_window_s) if can_tap else None
        self._chord_deadline = (now + self.chord_window_s) if can_chord else None
        deadlines = [d for d in (self._tap_deadline, self._chord_deadline) if d is not None]
        self._deadline = max(deadlines) if deadlines else None
        return events, self._deadline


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
    WM_SYSCOMMAND = 0x0112
    SC_MONITORPOWER = 0xF170
    HWND_BROADCAST = 0xFFFF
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
    user32.LockWorkStation.restype = wintypes.BOOL
    user32.PostMessageW.argtypes = [wintypes.HWND, wintypes.UINT, wintypes.WPARAM, wintypes.LPARAM]
    user32.PostMessageW.restype = wintypes.BOOL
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


EXTENDED_VKS = {0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27, 0x28, 0x2C, 0x2D, 0x2E, 0x5B, 0x5C}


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


def _play_feedback_beep(freq_hz: int = 880, duration_ms: int = 65) -> None:
    if os.name != "nt":
        return
    def _worker() -> None:
        try:
            import winsound
            winsound.Beep(max(37, min(32767, int(freq_hz))), max(20, int(duration_ms)))
        except Exception:
            pass
    threading.Thread(target=_worker, daemon=True).start()


def execute_action(
    action: dict | str,
    *,
    machine: GestureStateMachine | None = None,
    state: dict | None = None,
    beep: bool = False,
) -> str:
    if not action or action == "pass_through":
        return "pass_through"
    if isinstance(action, dict):
        builtin = action.get("builtin")
        if builtin:
            if builtin == "cycle_layer" and machine is not None:
                lay = machine.cycle_layer(1)
                if beep:
                    _play_feedback_beep(int(lay.get("beep_hz", 960)), 70)
                return f"layer->{lay.get('name', lay.get('id'))}"
            if builtin == "prev_layer" and machine is not None:
                lay = machine.cycle_layer(-1)
                if beep:
                    _play_feedback_beep(int(lay.get("beep_hz", 780)), 70)
                return f"layer->{lay.get('name', lay.get('id'))}"
            if builtin == "set_layer" and machine is not None:
                lay = machine.set_layer(str(action.get("layer", "auto")))
                if beep:
                    _play_feedback_beep(int(lay.get("beep_hz", 880)), 70)
                return f"layer->{lay.get('name', lay.get('id'))}"
            if builtin == "toggle_pause" and state is not None:
                state["enabled"] = not state.get("enabled", True)
                if beep:
                    _play_feedback_beep(600 if not state["enabled"] else 1000, 80)
                return f"enabled={state['enabled']}"
            if builtin == "lock_pc":
                if os.name == "nt":
                    user32.LockWorkStation()
                return "builtin:lock_pc"
            if builtin == "display_off":
                if os.name == "nt":
                    user32.PostMessageW(HWND_BROADCAST, WM_SYSCOMMAND, SC_MONITORPOWER, 2)
                return "builtin:display_off"
            return f"builtin:{builtin}"
        if "keys" in action and action["keys"]:
            send_key_combo(action["keys"])
            return f"keys:{'+'.join(action['keys'])}"
        if "command" in action and action["command"]:
            subprocess.Popen(action["command"])
            return f"cmd:{action['command']}"
    return "noop"


def run_hook_loop(
    profiles: list[dict],
    *,
    layers: list[dict] | None = None,
    global_actions: dict[str, dict | str] | None = None,
    initial_layer: str = "auto",
    tap_window_ms: int = DEFAULT_TAP_WINDOW_MS,
    chord_window_ms: int = DEFAULT_CHORD_WINDOW_MS,
    beep: bool = False,
    learn: bool = False,
) -> int:
    if os.name != "nt":
        print("[!] Windows Win32 hook only runs on Windows.", file=sys.stderr)
        return 1

    state = {"enabled": True}
    swallowed_ups: set[int] = set()
    lock = threading.Lock()
    timer_box: dict[str, threading.Timer | None] = {"timer": None}

    machine = GestureStateMachine(
        profiles=profiles,
        layers=layers,
        global_actions=global_actions,
        initial_layer=initial_layer,
        tap_window_ms=tap_window_ms,
        chord_window_ms=chord_window_ms,
    )

    def _cancel_timer_locked() -> None:
        t = timer_box["timer"]
        if t is not None:
            t.cancel()
            timer_box["timer"] = None

    def _dispatch_events(events: list[dict]) -> None:
        for ev in events:
            act = ev["action"]
            if act == "pass_through":
                # Replay swallowed original keys so no watch press is ever lost
                for fk in ev.get("fallback_keys", []):
                    send_key_combo([fk])
                continue
            is_layer_op = isinstance(act, dict) and act.get("builtin") in ("cycle_layer", "prev_layer", "set_layer")
            if is_layer_op:
                with lock:
                    _cancel_timer_locked()
                    desc = execute_action(act, machine=machine, state=state, beep=beep)
            else:
                desc = execute_action(act, machine=machine, state=state, beep=beep)
            src = ev.get("source") or ev.get("layer_name") or "Macro"
            exe = (ev.get("win") or {}).get("exe") or ""
            print(f"[MACRO] {ev['trigger']:20s} -> {desc:24s} [{src}{': ' + exe if exe else ''}]")

    def _on_timer_fire() -> None:
        with lock:
            timer_box["timer"] = None
            evs = machine.flush(time.monotonic(), force=True)
        if evs:
            _dispatch_events(evs)

    def _schedule_deadline_locked(deadline: float | None) -> None:
        _cancel_timer_locked()
        if deadline is None:
            return
        delay = max(0.005, deadline - time.monotonic())
        t = threading.Timer(delay, _on_timer_fire)
        t.daemon = True
        timer_box["timer"] = t
        t.start()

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
                    with lock:
                        _cancel_timer_locked()
                        machine.reset_buffer()
                    state["enabled"] = not state["enabled"]
                    print(f"[*] Watch 4S Wrist Macros: {'ENABLED' if state['enabled'] else 'PAUSED (Pass-Through)'}")
                    if beep:
                        _play_feedback_beep(1000 if state["enabled"] else 520, 75)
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
                key_name = WATCH_VK_NAMES[vk]
                win = get_active_window_info()
                with lock:
                    if not machine.should_intercept_key(key_name, win):
                        return user32.CallNextHookEx(None, nCode, wParam, lParam)
                    evs, deadline = machine.feed(key_name, win, time.monotonic())
                    _schedule_deadline_locked(deadline)
                swallowed_ups.add(vk)
                if evs:
                    # Dispatch off the hook callback thread so WH_KEYBOARD_LL always returns in <50us
                    threading.Thread(target=_dispatch_events, args=(evs,), daemon=True).start()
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
        layer_names = " -> ".join(f"[{l['name']}]" if l["id"] == machine.active_layer_id else l["name"] for l in machine.layers)
        print(f"    Layers ({tap_window_ms}ms tap / {chord_window_ms}ms chord): {layer_names}")
        print("    Global Chords : play_pause*3 = Cycle Layer | vol_up>prev = Prev Layer | vol_up>play_pause = Auto")
        print("                    vol_down>play_pause = Lock PC | vol_down>next = Snip | vol_down>prev = Display Off")
        for p in profiles:
            print(f"    Auto Profile  : {p['name']} ({', '.join(p['exe'])})")

    msg = wintypes.MSG()
    try:
        while user32.GetMessageW(ctypes.byref(msg), None, 0, 0) > 0:
            user32.TranslateMessage(ctypes.byref(msg))
            user32.DispatchMessageW(ctypes.byref(msg))
    except KeyboardInterrupt:
        print("\n[*] Stopped Watch 4S Wrist Macro Controller.")
    finally:
        with lock:
            _cancel_timer_locked()
        user32.UnhookWindowsHookEx(hhook)
    return 0


def run_ble_loop(
    address: str,
    profiles: list[dict],
    *,
    layers: list[dict] | None = None,
    global_actions: dict[str, dict | str] | None = None,
    initial_layer: str = "auto",
    tap_window_ms: int = DEFAULT_TAP_WINDOW_MS,
    chord_window_ms: int = DEFAULT_CHORD_WINDOW_MS,
    beep: bool = False,
    learn: bool = False,
) -> int:
    """Connect directly to Watch 4S over BLE `0xFEEA` (`0xFEE1`/`0xFEE3`) — zero Media Audio (A2DP) needed!

    Intercepts native Watch 4S Music (`0x67`), Camera (`0x66`), and Find-Phone (`0x62`) BLE packets
    and feeds them into the exact same multi-tap, 2-button chord, and multi-layer `GestureStateMachine`.
    """
    try:
        import bleak  # type: ignore
    except ImportError:
        print("[!] Direct BLE mode requires 'bleak'. Install it with: pip install bleak", file=sys.stderr)
        return 2

    state = {"enabled": True}
    lock = threading.Lock()
    timer_box: dict[str, threading.Timer | None] = {"timer": None}

    machine = GestureStateMachine(
        profiles=profiles,
        layers=layers,
        global_actions=global_actions,
        initial_layer=initial_layer,
        tap_window_ms=tap_window_ms,
        chord_window_ms=chord_window_ms,
    )

    def _cancel_timer_locked() -> None:
        t = timer_box["timer"]
        if t is not None:
            t.cancel()
            timer_box["timer"] = None

    def _dispatch_events(events: list[dict]) -> None:
        for ev in events:
            act = ev["action"]
            if act == "pass_through":
                # In BLE mode, synthesize native OS media/volume keys for pass-through buttons
                for fk in ev.get("fallback_keys", []):
                    if fk in VK_MAP:
                        send_key_combo([fk])
                        print(f"[BLE->OS] {fk:18s} -> pass_through (native media key)")
                continue
            is_layer_op = isinstance(act, dict) and act.get("builtin") in ("cycle_layer", "prev_layer", "set_layer")
            if is_layer_op:
                with lock:
                    _cancel_timer_locked()
                    desc = execute_action(act, machine=machine, state=state, beep=beep)
            else:
                desc = execute_action(act, machine=machine, state=state, beep=beep)
            src = ev.get("source") or ev.get("layer_name") or "Macro"
            exe = (ev.get("win") or {}).get("exe") or ""
            print(f"[BLE-MACRO] {ev['trigger']:18s} -> {desc:24s} [{src}{': ' + exe if exe else ''}]")

    def _on_timer_fire() -> None:
        with lock:
            timer_box["timer"] = None
            evs = machine.flush(time.monotonic(), force=True)
        if evs:
            _dispatch_events(evs)

    def _schedule_deadline_locked(deadline: float | None) -> None:
        _cancel_timer_locked()
        if deadline is None:
            return
        delay = max(0.005, deadline - time.monotonic())
        t = threading.Timer(delay, _on_timer_fire)
        t.daemon = True
        timer_box["timer"] = t
        t.start()

    async def _resolve_address() -> str | None:
        if address.strip().lower() != "auto":
            return address.strip()
        print("[*] Scanning BLE for HAYLOU Watch 4S (0xFEEA)...")
        devices = await bleak.BleakScanner.discover(timeout=6.0, return_adv=True)
        for addr, (dev, adv) in devices.items():
            name = (dev.name or adv.local_name or "").lower()
            uuids = [u.lower() for u in (adv.service_uuids or [])]
            if "haylou" in name or "ls26" in name or UUID_FEEA_SERVICE in uuids:
                print(f"[+] Found Watch 4S: {addr} ({dev.name or adv.local_name})")
                return addr
        return None

    async def _ble_main() -> int:
        mode_str = "BLE LEARN MODE (tap Music/Vol/Camera/Find-Phone on watch; Ctrl+C to quit)" if learn else "BLE ACTIVE (no Media Audio needed; Ctrl+C quits)"
        print(f"[+] Watch 4S Wrist Macro Controller — {mode_str}")
        if not learn:
            layer_names = " -> ".join(f"[{l['name']}]" if l["id"] == machine.active_layer_id else l["name"] for l in machine.layers)
            print(f"    Layers ({tap_window_ms}ms tap / {chord_window_ms}ms chord): {layer_names}")
            print("    Global Chords : play_pause*3 / find_phone = Cycle Layer | camera = Snip | vol_up>prev = Prev Layer")
            print("                    vol_up>play_pause = Auto | vol_down>play_pause = Lock PC | vol_down>prev = Display Off")

        while True:
            target = await _resolve_address()
            if not target:
                print("[!] Watch 4S not found in BLE scan. Retrying in 4s (make sure phone BT is disconnected)...")
                await asyncio.sleep(4.0)
                continue

            disconnected = asyncio.Event()
            loop = asyncio.get_running_loop()

            def _on_disc(_client) -> None:
                loop.call_soon_threadsafe(disconnected.set)

            def _on_notify(_sender, data: bytearray) -> None:
                raw = bytes(data)
                btn, meta = decode_ble_watch_button(raw)
                if learn:
                    win = get_active_window_info()
                    cmd_s = f"cmd=0x{meta['cmd_id']:02X}" if meta else "non-FEEA"
                    print(f"[BLE-LEARN] {cmd_s:8s} btn={str(btn or '-'):11s} raw={raw.hex(' ')} | exe={win['exe']!r}")
                    return
                if not btn or not state["enabled"]:
                    return
                win = get_active_window_info()
                with lock:
                    evs, deadline = machine.feed(btn, win, time.monotonic())
                    _schedule_deadline_locked(deadline)
                if evs:
                    threading.Thread(target=_dispatch_events, args=(evs,), daemon=True).start()

            try:
                print(f"[*] Connecting BLE to {target}...")
                async with bleak.BleakClient(target, timeout=15.0, disconnected_callback=_on_disc) as client:
                    batt_str = ""
                    try:
                        b = await client.read_gatt_char(UUID_BATTERY_LEVEL)
                        if b:
                            batt_str = f" (Battery: {b[0]}%)"
                    except Exception:
                        pass
                    print(f"[+] BLE Connected to {target}{batt_str}")
                    for rx_uuid in (UUID_FEEA_RX_NOTIFY, UUID_FEEA_RX_BULK):
                        try:
                            await client.start_notify(rx_uuid, _on_notify)
                        except Exception as exc:
                            print(f"    [warn] Could not subscribe to {rx_uuid}: {exc}")
                    print("[+] Listening for Watch 4S Music / Volume / Camera / Find-Phone buttons...")
                    await disconnected.wait()
                    print("[!] Watch 4S BLE disconnected; reconnecting in 3s...")
            except asyncio.CancelledError:
                raise
            except Exception as exc:
                print(f"[!] BLE connection error: {exc}; retrying in 3s...")
            await asyncio.sleep(3.0)

    try:
        return asyncio.run(_ble_main())
    except KeyboardInterrupt:
        print("\n[*] Stopped Watch 4S BLE Wrist Macro Controller.")
        return 0
    finally:
        with lock:
            _cancel_timer_locked()


def load_config(config_path: str) -> dict:
    """Load full macro config (profiles, layers, global_actions, settings), supporting legacy formats."""
    base = {
        "settings": {
            "initial_layer": "auto",
            "tap_window_ms": DEFAULT_TAP_WINDOW_MS,
            "chord_window_ms": DEFAULT_CHORD_WINDOW_MS,
            "beep_on_layer_change": False,
        },
        "global_actions": dict(DEFAULT_GLOBAL_ACTIONS),
        "layers": list(DEFAULT_LAYERS),
        "profiles": list(DEFAULT_PROFILES),
    }
    if not config_path or not os.path.isfile(config_path):
        return base
    with open(config_path, "r", encoding="utf-8") as f:
        data = json.load(f)
    if isinstance(data, list):
        base["profiles"] = data
        return base
    if isinstance(data, dict):
        if "profiles" in data:
            base["profiles"] = list(data["profiles"])
        if "layers" in data and isinstance(data["layers"], list) and data["layers"]:
            base["layers"] = list(data["layers"])
        if "global_actions" in data and isinstance(data["global_actions"], dict):
            base["global_actions"] = dict(data["global_actions"])
        if "settings" in data and isinstance(data["settings"], dict):
            base["settings"].update(data["settings"])
        return base
    raise ValueError("Invalid macro profile config format")


def load_profiles(config_path: str) -> list[dict]:
    """Load just the app profiles list (backward-compatible helper)."""
    return load_config(config_path)["profiles"]


def main() -> int:
    ap = argparse.ArgumentParser(description="Haylou Watch 4S Multi-Tap & Multi-Layer PC Wrist Macro Controller")
    ap.add_argument("--run", action="store_true", help="Start global wrist macro controller")
    ap.add_argument("--learn", action="store_true", help="Log raw VK codes and active window as you tap watch buttons")
    ap.add_argument("--config", default="", help="Optional JSON profile/layer config path")
    ap.add_argument("--init-config", default="", help="Write full default JSON profiles, layers & chords to path and exit")
    ap.add_argument("--layer", default="", help="Starting layer id (auto, presentation, meeting, system, media)")
    ap.add_argument("--ble", default="", help="Use direct Watch 4S BLE 0xFEEA mode (pass MAC like 03:E2:DE:F0:49:CA or 'auto'; zero Media Audio needed)")
    ap.add_argument("--tap-ms", type=int, default=0, help=f"Multi-tap window in ms (default {DEFAULT_TAP_WINDOW_MS})")
    ap.add_argument("--chord-ms", type=int, default=0, help=f"2-button sequence/chord window in ms (default {DEFAULT_CHORD_WINDOW_MS})")
    ap.add_argument("--beep", action="store_true", help="Play a subtle confirmation chime on layer switches / pause")
    args = ap.parse_args()

    if args.init_config:
        os.makedirs(os.path.dirname(os.path.abspath(args.init_config)), exist_ok=True)
        cfg_out = load_config("")
        with open(args.init_config, "w", encoding="utf-8") as f:
            json.dump(cfg_out, f, indent=2)
        print(f"[+] Wrote full wrist macro config (profiles, layers & chords) -> {args.init_config}")
        return 0

    cfg = load_config(args.config)
    settings = cfg["settings"]
    initial_layer = args.layer or settings.get("initial_layer", "auto")
    tap_ms = args.tap_ms or int(settings.get("tap_window_ms", DEFAULT_TAP_WINDOW_MS))
    chord_ms = args.chord_ms or int(settings.get("chord_window_ms", DEFAULT_CHORD_WINDOW_MS))
    beep = bool(args.beep or settings.get("beep_on_layer_change", False))

    if args.ble:
        if args.learn:
            return run_ble_loop(args.ble, cfg["profiles"], layers=cfg["layers"], global_actions=cfg["global_actions"], learn=True)
        if args.run:
            return run_ble_loop(
                args.ble,
                cfg["profiles"],
                layers=cfg["layers"],
                global_actions=cfg["global_actions"],
                initial_layer=initial_layer,
                tap_window_ms=tap_ms,
                chord_window_ms=chord_ms,
                beep=beep,
                learn=False,
            )

    if args.learn:
        return run_hook_loop(cfg["profiles"], layers=cfg["layers"], global_actions=cfg["global_actions"], learn=True)
    if args.run:
        return run_hook_loop(
            cfg["profiles"],
            layers=cfg["layers"],
            global_actions=cfg["global_actions"],
            initial_layer=initial_layer,
            tap_window_ms=tap_ms,
            chord_window_ms=chord_ms,
            beep=beep,
            learn=False,
        )

    ap.print_help()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
