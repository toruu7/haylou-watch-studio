"""Offline read-only BLE protocol & firmware capability cross-referencer for Haylou Watch 4S.

Combines static analysis of:
  1. A decrypted Watch 4S `app.bin` (from `jieli_fw_unpacker.py`) — extracts `App*` handler
     strings, exact file offsets, XIP VAs (`+0x06000120`), direct `pi32v2` literal code xrefs,
     and non-UI firmware capability evidence.
  2. An optional local Haylou Fun `v4.0.8` APK (`--apk`) — extracts all MoYoung/CRREPA `FE EA`
     (`0xFEE2`) command opcodes and `pData[5]` sub-commands from `Lcom/crrepa/f/c2;->a(I[B)[B`,
     maps them to public `CRPBleConnection` SDK methods, and flags which ones Haylou Fun's
     `CrpWatchControl` actually invokes vs. SDK-hidden commands.

Strictly read-only: never modifies any firmware binary, APK, or physical device.

Usage:
    python scripts/fw_ble_catalog.py firmware_work/unpacked/app.bin
    python scripts/fw_ble_catalog.py firmware_work/unpacked/app.bin --apk haylou-fun-v4-0-8.apk --json out.json
"""

from __future__ import annotations

import argparse
import json
import re
import struct
import sys
import zipfile
from pathlib import Path

APP_BASE_VA = 0x06000120
UI_DICT_START = 0x0A5000
UI_DICT_END = 0x0D2600

# Non-UI string probes for Watch 4S firmware capabilities
CAPABILITY_PROBES: dict[str, str] = {
    "watchface_udt (0xB4)": r"UdtMultity|faceList|DiyLogo|MOYOUNG-DIY",
    "health_measure (0x68/6B/6D)": r"AppStartHealthMeasure|vc30fx_sc|xVc30FsErrorCnt",
    "gomore_sleep_nap (0xBC)": r"\[GOMORE (LOG|PPG|SLEEP|KEY)\]|CheckGomoreKey",
    "gnss_epo (0xB3)": r"AppGnssSetRecord|gnssBle|CC1165|AG3352|xTimerEpoData",
    "sos_emergency (0xB0)": r"SosFunctionSwitchState|pSosContact|prvLSSos",
    "alarms (0x11/0xB9)": r"sAlarmList|AppCmdDelAlarm|ALARM_STOP",
    "ecard_postcard (0xB9)": r"AppAddPostcard",
    "calendar (0xB9)": r"g_curCalendarCount",
    "contacts (0xF2)": r"prvContactBleCmd|AppContactDelete|vcard_get_contact",
    "music_control (0x44/0x7B)": r"AppSetMusicPlaying|music_status|bt_set_music_device_volume",
    "motor_vibration (0xB8)": r"AppMotorBeginRock|xMotorSleep|usRockTime",
    "siri_voice (BT/HID)": r"AppBtCmdOpenSiri|AppBtCmdCloseSiri|AppGetBtSiriState",
    "camera_hid (HID)": r"KEY_HID_TAKE_PICTURE|\[Video Camera\]",
    "view_switcher (UI)": r"AppGoToView|AppDisplayViewImp",
    "bt_rename (0xBA)": r"AppBtBleGetBtName",
    "stress_relax (0xB9)": r"xRelaxStressTimeList",
    "drainage_tones (res/tone)": r"res/tone/(drainage|wooden_fish|Azan_Alarm|find)\.",
    "tap_to_wake (0x9C)": r"tap.?to.?wake|double.?tap|TapWake|ScreenTap",
    "breathing_light (0x78)": r"breath_light|BreathingLight",
    "native_hrv (0x95)": r"\bHRV\b|MeasureHrv|hrv_data",
    "local_music_video (0xB7)": r"LocalVideo|MusicAvailableSize|MusicName",
}


def build_feea_packet(cmd_id: int, payload: bytes = b"", mtu: int = 247) -> bytes:
    """Build a MoYoung/CRREPA `FE EA` BLE packet matching `Lcom/crrepa/f/c2;->a(I[B)[B`."""
    if not (0 <= cmd_id <= 0xFF):
        raise ValueError(f"cmd_id out of range: {cmd_id}")
    total_len = len(payload) + 5
    if total_len > 0xFFF:
        raise ValueError(f"payload too large ({len(payload)} B)")
    if mtu == 20 and total_len <= 20:
        b2 = 0x10
    else:
        b2 = 0x20 + ((total_len >> 8) & 0x0F)
    return bytes([0xFE, 0xEA, b2, total_len & 0xFF, cmd_id]) + payload


def parse_feea_packet(raw: bytes) -> tuple[int, bytes]:
    """Decode a MoYoung/CRREPA `FE EA` packet into `(cmd_id, payload)`."""
    if len(raw) < 5 or raw[0] != 0xFE or raw[1] != 0xEA:
        raise ValueError("Not a valid FE EA packet header")
    b2, b3, cmd_id = raw[2], raw[3], raw[4]
    high = 0 if b2 == 0x10 else (b2 & 0x0F)
    total_len = (high << 8) | b3
    if total_len < 5 or total_len > len(raw):
        raise ValueError(f"Invalid FE EA packet length {total_len} for buffer size {len(raw)}")
    return cmd_id, raw[5:total_len]


def _read_cstr_start(app: bytes, off: int) -> int:
    s = off
    while s > 0 and app[s - 1] != 0:
        s -= 1
    return s


def scan_app_bin_handlers(app: bytes) -> dict:
    """Extract `App*` symbols, direct 32-bit pi32v2 xrefs, and capability evidence from `app.bin`."""
    ascii_strings = [
        (m.start(), m.group(0)[:-1].decode("ascii"))
        for m in re.finditer(rb"[\x20-\x7e]{4,200}\x00", app)
    ]
    non_ui = [(o, s) for o, s in ascii_strings if not (UI_DICT_START <= o <= UI_DICT_END)]

    # Index 2-byte-aligned 32-bit VAs inside app.bin code pointing into the string pool
    va_xrefs: dict[int, list[int]] = {}
    va_min = APP_BASE_VA + 0x0A3000
    va_max = APP_BASE_VA + 0x106000
    for i in range(0, len(app) - 4, 2):
        w = struct.unpack_from("<I", app, i)[0]
        if va_min <= w < va_max:
            va_xrefs.setdefault(w - APP_BASE_VA, []).append(i)

    # Deduplicated App* symbols
    app_handlers = []
    seen: set[str] = set()
    for off, s in non_ui:
        if not re.match(r"^App[A-Z][A-Za-z0-9_]+", s):
            continue
        sym = re.split(r"[\s:(=\-]", s, maxsplit=1)[0]
        if sym in seen:
            continue
        seen.add(sym)
        str_start = _read_cstr_start(app, off)
        xrefs = sorted(set(va_xrefs.get(str_start, []) + va_xrefs.get(off, [])))
        app_handlers.append({
            "symbol": sym,
            "string_off": str_start,
            "string_va": APP_BASE_VA + str_start,
            "text": s[:120],
            "code_xrefs": [hex(x) for x in xrefs[:6]],
        })

    # Key BLE parser anchors
    anchors = {}
    for needle in (
        "AppDataProc usLen",
        "usCmd = %d",
        "moy_vendor_ble_cmd_parser",
        "prvAttReadHandler",
        "AppDeleteUdtMultityFlag",
        "AppGoToView",
        "AppStartHealthMeasure",
        "AppGetDiyLogoInfo",
        "AppSetMusicPlaying",
        "AppMotorBeginRock",
    ):
        for off, s in non_ui:
            if needle in s:
                str_start = _read_cstr_start(app, off)
                xrefs = sorted(set(va_xrefs.get(str_start, []) + va_xrefs.get(off, [])))
                anchors[needle] = {
                    "string_off": hex(str_start),
                    "text": s[:110],
                    "code_xrefs": [hex(x) for x in xrefs[:6]],
                }
                break

    # Capability probe matrix
    capabilities = {}
    for name, rx in CAPABILITY_PROBES.items():
        pat = re.compile(rx, re.I)
        hits = [(o, s) for o, s in non_ui if pat.search(s)]
        capabilities[name] = {
            "present": len(hits) > 0,
            "hit_count": len(hits),
            "samples": [{"off": hex(o), "text": s[:80]} for o, s in hits[:3]],
        }

    return {
        "app_size_bytes": len(app),
        "total_printable_strings": len(ascii_strings),
        "app_handler_count": len(app_handlers),
        "app_handlers": app_handlers,
        "ble_anchors": anchors,
        "capabilities": capabilities,
    }


def _dalvik_step(op: int) -> int:
    if (
        op in (0x00, 0x01, 0x04, 0x07, 0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10, 0x11, 0x1D, 0x1E, 0x21, 0x27, 0x28)
        or (0x7B <= op <= 0x8F)
        or (0xB0 <= op <= 0xCF)
    ):
        return 1
    if (
        op in (0x02, 0x05, 0x08, 0x13, 0x15, 0x16, 0x19, 0x1A, 0x1C, 0x1F, 0x20, 0x22, 0x23, 0x29)
        or (0x2D <= op <= 0x6D)
        or (0x90 <= op <= 0xAF)
        or (0xD0 <= op <= 0xE2)
    ):
        return 2
    if op in (0x03, 0x06, 0x09, 0x14, 0x17, 0x1B, 0x24, 0x25, 0x26, 0x2A, 0x2B, 0x2C) or (0x6E <= op <= 0x78):
        return 3
    if op == 0x18:
        return 5
    return 1


def extract_apk_feea_opcodes(apk_path: str) -> dict:
    """Extract all CRREPA `FE EA` opcodes & `CrpWatchControl` calls from a local Haylou Fun APK."""
    script_dir = str(Path(__file__).resolve().parent)
    if script_dir not in sys.path:
        sys.path.insert(0, script_dir)
    from dex_patcher_lib import DexFile  # local pure-Python DEX reader

    with zipfile.ZipFile(apk_path) as z:
        raw1 = z.read("classes.dex")
        d1 = DexFile(raw1)
        c2_mid = d1.find_idx("method", "Lcom/crrepa/f/c2;->a(I[B)[B")

        f_method_to_cmds: dict[str, list[tuple[int | None, int | None]]] = {}
        all_raw_opcodes: set[int] = set()
        for cid in range(d1.class_defs_size):
            cname = d1.get_type(struct.unpack_from("<I", raw1, d1.class_defs_off + cid * 32)[0])
            if not cname.startswith("Lcom/crrepa/f/"):
                continue
            cd_off = struct.unpack_from("<I", raw1, d1.class_defs_off + cid * 32 + 24)[0]
            if cd_off == 0:
                continue
            p = cd_off
            sf, p = d1.read_uleb128(p)
            if_, p = d1.read_uleb128(p)
            dm, p = d1.read_uleb128(p)
            vm, p = d1.read_uleb128(p)
            for _ in range(sf + if_):
                _, p = d1.read_uleb128(p)
                _, p = d1.read_uleb128(p)
            for cnt in (dm, vm):
                mid = 0
                for _ in range(cnt):
                    delta, p = d1.read_uleb128(p)
                    mid += delta
                    _, p = d1.read_uleb128(p)
                    co, p = d1.read_uleb128(p)
                    if co == 0:
                        continue
                    mname = d1.get_method(mid)
                    _, _, _, _, _, insns_sz = struct.unpack_from("<4H2I", raw1, co)
                    insns = struct.unpack_from(f"<{insns_sz}H", raw1, co + 16)
                    reg_const: dict[int, int] = {}
                    sub_bytes: list[int] = []
                    pc = 0
                    while pc < insns_sz:
                        w0 = insns[pc]
                        if w0 in (0x0100, 0x0200, 0x0300):
                            break
                        op = w0 & 0xFF
                        if op == 0x12:
                            v = (w0 >> 12) & 0xF
                            reg_const[(w0 >> 8) & 0xF] = v - 16 if v >= 8 else v
                            pc += 1
                        elif op == 0x13 and pc + 1 < insns_sz:
                            v = insns[pc + 1]
                            reg_const[(w0 >> 8) & 0xF] = v - 0x10000 if v >= 0x8000 else v
                            pc += 2
                        elif op == 0x14 and pc + 2 < insns_sz:
                            reg_const[(w0 >> 8) & 0xF] = insns[pc + 1] | (insns[pc + 2] << 16)
                            pc += 3
                        elif op == 0x4F and pc + 1 < insns_sz:
                            v_val = (w0 >> 8) & 0xFF
                            v_idx = (insns[pc + 1] >> 8) & 0xFF
                            if reg_const.get(v_idx) == 0 and isinstance(reg_const.get(v_val), int):
                                sub_bytes.append(reg_const[v_val] & 0xFF)
                            pc += 2
                        elif op == 0x71 and pc + 2 < insns_sz and insns[pc + 1] == c2_mid:
                            cmd = reg_const.get(insns[pc + 2] & 0xF)
                            if isinstance(cmd, int):
                                all_raw_opcodes.add(cmd & 0xFF)
                            f_method_to_cmds.setdefault(mname, []).append(
                                (cmd & 0xFF if isinstance(cmd, int) else None, sub_bytes[0] if sub_bytes else None)
                            )
                            pc += 3
                        else:
                            pc += _dalvik_step(op)

        # Collect Haylou Fun CrpWatchControl calls in classes6.dex
        crp_used_methods: set[str] = set()
        if "classes6.dex" in z.namelist():
            raw6 = z.read("classes6.dex")
            d6 = DexFile(raw6)
            for cid in range(d6.class_defs_size):
                cname = d6.get_type(struct.unpack_from("<I", raw6, d6.class_defs_off + cid * 32)[0])
                if "CrpWatchControl" not in cname:
                    continue
                cd_off = struct.unpack_from("<I", raw6, d6.class_defs_off + cid * 32 + 24)[0]
                if cd_off == 0:
                    continue
                p = cd_off
                sf, p = d6.read_uleb128(p)
                if_, p = d6.read_uleb128(p)
                dm, p = d6.read_uleb128(p)
                vm, p = d6.read_uleb128(p)
                for _ in range(sf + if_):
                    _, p = d6.read_uleb128(p)
                    _, p = d6.read_uleb128(p)
                for cnt in (dm, vm):
                    mid = 0
                    for _ in range(cnt):
                        delta, p = d6.read_uleb128(p)
                        mid += delta
                        _, p = d6.read_uleb128(p)
                        co, p = d6.read_uleb128(p)
                        if co == 0:
                            continue
                        _, _, _, _, _, insns_sz = struct.unpack_from("<4H2I", raw6, co)
                        insns = struct.unpack_from(f"<{insns_sz}H", raw6, co + 16)
                        pc = 0
                        while pc < insns_sz:
                            w0 = insns[pc]
                            if w0 in (0x0100, 0x0200, 0x0300):
                                break
                            op = w0 & 0xFF
                            if op in (0x6E, 0x6F, 0x70, 0x71, 0x72) and pc + 2 < insns_sz:
                                callee = d6.get_method(insns[pc + 1])
                                if "CRPBleConnection;->" in callee:
                                    crp_used_methods.add(callee.split("->")[1].split("(")[0])
                                pc += 3
                            else:
                                pc += _dalvik_step(op)

        # Map public CRPBleConnection methods across DEX files -> opcodes
        opcodes_map: dict[str, list[dict]] = {}
        for dn in sorted(n for n in z.namelist() if n.endswith(".dex")):
            raw = z.read(dn)
            d = DexFile(raw)
            m_calls: dict[str, set[str]] = {}
            for cid in range(d.class_defs_size):
                cname = d.get_type(struct.unpack_from("<I", raw, d.class_defs_off + cid * 32)[0])
                if not cname.startswith("Lcom/crrepa/") or cname.startswith("Lcom/crrepa/f/"):
                    continue
                cd_off = struct.unpack_from("<I", raw, d.class_defs_off + cid * 32 + 24)[0]
                if cd_off == 0:
                    continue
                p = cd_off
                sf, p = d.read_uleb128(p)
                if_, p = d.read_uleb128(p)
                dm, p = d.read_uleb128(p)
                vm, p = d.read_uleb128(p)
                for _ in range(sf + if_):
                    _, p = d.read_uleb128(p)
                    _, p = d.read_uleb128(p)
                for cnt in (dm, vm):
                    mid = 0
                    for _ in range(cnt):
                        delta, p = d.read_uleb128(p)
                        mid += delta
                        _, p = d.read_uleb128(p)
                        co, p = d.read_uleb128(p)
                        if co == 0:
                            continue
                        mname = d.get_method(mid)
                        _, _, _, _, _, insns_sz = struct.unpack_from("<4H2I", raw, co)
                        insns = struct.unpack_from(f"<{insns_sz}H", raw, co + 16)
                        callees: set[str] = set()
                        pc = 0
                        while pc < insns_sz:
                            w0 = insns[pc]
                            if w0 in (0x0100, 0x0200, 0x0300):
                                break
                            op = w0 & 0xFF
                            if op in (0x6E, 0x6F, 0x70, 0x71, 0x72) and pc + 2 < insns_sz:
                                callees.add(d.get_method(insns[pc + 1]))
                                pc += 3
                            else:
                                pc += _dalvik_step(op)
                        if callees:
                            m_calls[mname] = callees

            for mname, callees in m_calls.items():
                short_m = mname.split("->", 1)[1].split("(")[0]
                if len(short_m) <= 2 or short_m.startswith("<"):
                    continue
                all_c = set(callees)
                for c in list(callees):
                    all_c.update(m_calls.get(c, ()))
                for c in all_c:
                    for cmd, sub in f_method_to_cmds.get(c, ()):
                        if cmd is None:
                            continue
                        key = f"0x{cmd:02X}"
                        entry = {
                            "method": short_m,
                            "sub": f"0x{sub:02X}" if sub is not None else None,
                            "used_by_haylou_fun": short_m in crp_used_methods,
                        }
                        bucket = opcodes_map.setdefault(key, [])
                        if entry not in bucket:
                            bucket.append(entry)

    for key in opcodes_map:
        opcodes_map[key].sort(key=lambda e: (e["sub"] or "", e["method"]))

    return {
        "total_raw_opcodes": len(all_raw_opcodes),
        "raw_opcodes": [f"0x{x:02X}" for x in sorted(all_raw_opcodes)],
        "crp_watch_control_methods": len(crp_used_methods),
        "mapped_opcodes": dict(sorted(opcodes_map.items())),
    }


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("app_bin", help="Decrypted app.bin from jieli_fw_unpacker.py")
    ap.add_argument("--apk", help="Optional local Haylou Fun v4.0.8 APK for FE EA opcode cross-reference")
    ap.add_argument("--json", dest="json_out", help="Write full structured report to JSON")
    args = ap.parse_args()

    app = Path(args.app_bin).read_bytes()
    report: dict = {"firmware": scan_app_bin_handlers(app)}
    fw = report["firmware"]
    print(f"[*] app.bin ({fw['app_size_bytes']:,} B): {fw['app_handler_count']} App* handlers, {len(fw['ble_anchors'])} BLE anchors")
    print("[*] Watch 4S firmware capability probes:")
    for name, info in fw["capabilities"].items():
        mark = "PRESENT" if info["present"] else "ABSENT "
        print(f"    [{mark}] {name:30s} ({info['hit_count']:3d} hits)")

    if args.apk:
        apk_info = extract_apk_feea_opcodes(args.apk)
        report["apk_feea"] = apk_info
        print(
            f"[*] Haylou Fun APK: {apk_info['total_raw_opcodes']} raw FE EA opcodes, "
            f"{len(apk_info['mapped_opcodes'])} mapped to CRPBleConnection "
            f"({apk_info['crp_watch_control_methods']} invoked by CrpWatchControl)"
        )

    if args.json_out:
        Path(args.json_out).write_text(json.dumps(report, indent=2), encoding="utf-8")
        print(f"[+] Wrote {args.json_out}")
    return 0


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    sys.exit(main())
