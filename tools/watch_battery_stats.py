"""Haylou Watch 4S (LS26) — Battery History, Charge Log & Performance Diagnostics.

Decrypts Haylou Fun's local Meituan Logan daily logs (`logan_v1/*`, AES-128-CBC + gzip)
and combines them with live Android Bluetooth telemetry (`dumpsys bluetooth_manager` &
`logcat` BLE Battery Service `0x180F`) over ADB to compute:
  - Current battery %, BLE/Classic BT connection status, firmware & serial number
  - Detected charge sessions and last-charged window
  - Overall and day-by-day battery drain rate (%/day, %/hr) and estimated runtime left
  - Daily watchface upload counts (`[CRPSDK]sendPlate`) and BLE reconnect counts
  - Active watch settings & battery drivers from `WatchData_JSON`

Strictly read-only: never modifies the watch, phone, or Haylou Fun app data.

Usage:
    python tools/watch_battery_stats.py
    python tools/watch_battery_stats.py --json
    python tools/watch_battery_stats.py --logs-dir path/to/logan_v1
"""

from __future__ import annotations

import argparse
import collections
import datetime
import glob
import json
import os
import re
import struct
import subprocess
import sys
import tempfile
import zlib

from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes

LOGAN_KEY = b"0123456789054321"
LOGAN_IV = b"0123456789054321"
HAYLOU_LOGAN_REMOTE_DIR = "/sdcard/Android/data/com.yingsheng.hayloufun/files/logan_v1"

_RX_EQ_BATT = re.compile(r"(?:batteryValue|battery|onDeviceBattery|electric)\s*[=:]\s*(\d{1,3})\b", re.I)
_RX_LIVE_BS_BATT = re.compile(r"getBatteryLevel\s*:\s*(\d{1,3})\s+from\s+(BS|HFP)", re.I)


def decrypt_logan_bytes(raw: bytes, key: bytes = LOGAN_KEY, iv: bytes = LOGAN_IV) -> list[str]:
    """Decrypt a Meituan Logan v1 binary log file (0x01 + u32 BE len + AES-128-CBC + gzip)."""
    lines: list[str] = []
    i = 0
    n = len(raw)
    while i < n:
        if raw[i] == 0x01 and i + 5 <= n:
            blen = struct.unpack_from(">I", raw, i + 1)[0]
            if 0 < blen <= n - (i + 5) and blen % 16 == 0:
                ct = raw[i + 5 : i + 5 + blen]
                dec = Cipher(algorithms.AES(key), modes.CBC(iv)).decryptor()
                pt = dec.update(ct) + dec.finalize()
                pad = pt[-1]
                if 1 <= pad <= 16 and pt[-pad:] == bytes([pad]) * pad:
                    pt = pt[:-pad]
                try:
                    text = zlib.decompress(pt, 16 + zlib.MAX_WBITS).decode("utf-8", errors="replace")
                except Exception:
                    try:
                        text = zlib.decompress(pt).decode("utf-8", errors="replace")
                    except Exception:
                        text = pt.decode("utf-8", errors="replace")
                lines.extend(text.splitlines())
                i += 5 + blen
                if i < n and raw[i] == 0x00:
                    i += 1
                continue
        i += 1
    return lines


def _fmt_ts(ts_ms: int, fmt: str = "%Y-%m-%d %H:%M") -> str:
    return datetime.datetime.fromtimestamp(ts_ms / 1000.0).strftime(fmt)


def parse_logan_lines(
    lines: list[str],
    live_info: dict | None = None,
) -> dict:
    """Parse decrypted Logan JSON lines + optional live ADB BT snapshot into a diagnostics report."""
    entries: list[tuple[int, str]] = []
    for ln in lines:
        ln = ln.strip()
        if not ln:
            continue
        try:
            obj = json.loads(ln)
            ts = int(obj.get("l") or 0)
            msg = str(obj.get("c") or "")
            if ts > 1_700_000_000_000:
                entries.append((ts, msg))
        except Exception:
            continue

    entries.sort(key=lambda x: x[0])

    batt_pts: list[tuple[int, int, str]] = []
    latest_watch_json: tuple[int, dict] | None = None
    ble_connects: collections.Counter[str] = collections.Counter()
    ble_disconnects: collections.Counter[str] = collections.Counter()
    dial_pushes: collections.Counter[str] = collections.Counter()
    err_counts: collections.Counter[str] = collections.Counter()
    device_mac = ""
    device_name = "Haylou Watch 4S"

    rx_bound = re.compile(r"address=([0-9A-Fa-f:]{17}),\s*name=([^,]+)")

    for ts, msg in entries:
        day = _fmt_ts(ts, "%Y-%m-%d")
        if not device_mac and "AddBoundDeviceEvent" in msg:
            mb = rx_bound.search(msg)
            if mb:
                device_mac = mb.group(1)
                device_name = mb.group(2).strip()

        if "WatchData_JSON >" in msg:
            jpart = msg.split("WatchData_JSON >", 1)[1].strip()
            try:
                d = json.loads(jpart)
                latest_watch_json = (ts, d)
                bv = d.get("batteryValue")
                if isinstance(bv, int) and 0 <= bv <= 100:
                    batt_pts.append((ts, bv, "WatchData_JSON"))
            except Exception:
                pass
        else:
            m = _RX_EQ_BATT.search(msg)
            if m:
                bv = int(m.group(1))
                if 1 <= bv <= 100:
                    batt_pts.append((ts, bv, "log"))

        ml = msg.lower()
        if "ondeviceready" in ml or "connect_state_connected" in ml or "state_connected" in ml:
            ble_connects[day] += 1
        if "disconnect" in ml and ("state_disconnected" in ml or "onconnectionstatechange" in ml or "disconn" in ml):
            ble_disconnects[day] += 1
        if "[crpsdk]sendplate" in ml:
            dial_pushes[day] += 1
        if "error" in ml or "exception" in ml or "fail" in ml or "timeout" in ml:
            err_counts[day] += 1

    live = live_info or {}
    live_pct = live.get("battery_pct")
    live_ts = live.get("ts_ms")
    if isinstance(live_pct, int) and 0 <= live_pct <= 100 and isinstance(live_ts, int):
        batt_pts.append((live_ts, live_pct, live.get("battery_source") or "Android_BLE_LIVE"))

    batt_pts.sort(key=lambda x: x[0])

    # Deduplicate consecutive identical readings within 1 hour
    timeline: list[dict] = []
    for ts, pct, src in batt_pts:
        if not timeline or timeline[-1]["pct"] != pct or (ts - timeline[-1]["ts_ms"]) > 3_600_000:
            timeline.append({
                "ts_ms": ts,
                "label": _fmt_ts(ts, "%Y-%m-%d %H:%M"),
                "short_label": _fmt_ts(ts, "%b %d %H:%M"),
                "pct": pct,
                "source": src,
            })

    # Detect charge events (battery rose >= 2%)
    charge_events: list[dict] = []
    for i in range(1, len(timeline)):
        p0 = timeline[i - 1]
        p1 = timeline[i]
        if p1["pct"] - p0["pct"] >= 2:
            charge_events.append({
                "start_ts_ms": p0["ts_ms"],
                "start_label": p0["label"],
                "from_pct": p0["pct"],
                "end_ts_ms": p1["ts_ms"],
                "end_label": p1["label"],
                "to_pct": p1["pct"],
                "delta_pct": p1["pct"] - p0["pct"],
            })

    # Current discharge cycle (from end of last charge event -> latest reading)
    current_pct = timeline[-1]["pct"] if timeline else None
    latest_ts = timeline[-1]["ts_ms"] if timeline else None
    cycle_start = None
    if charge_events:
        last_ch = charge_events[-1]
        cycle_start = {"ts_ms": last_ch["end_ts_ms"], "pct": last_ch["to_pct"], "label": last_ch["end_label"]}
    elif timeline:
        cycle_start = {"ts_ms": timeline[0]["ts_ms"], "pct": timeline[0]["pct"], "label": timeline[0]["label"]}

    hours_since_charge = None
    drain_per_hr = None
    drain_per_day = None
    est_full_days = None
    est_hours_to_0 = None
    est_hours_to_10 = None

    if cycle_start and latest_ts and current_pct is not None and latest_ts > cycle_start["ts_ms"]:
        hours_since_charge = round((latest_ts - cycle_start["ts_ms"]) / 3_600_000.0, 1)
        drop = cycle_start["pct"] - current_pct
        if drop > 0 and hours_since_charge > 0.5:
            drain_per_hr = round(drop / hours_since_charge, 3)
            drain_per_day = round(drain_per_hr * 24.0, 1)
            est_full_days = round(100.0 / drain_per_day, 1) if drain_per_day > 0 else None
            est_hours_to_0 = round(current_pct / drain_per_hr, 1)
            est_hours_to_10 = round(max(0, current_pct - 10) / drain_per_hr, 1)

    # Per-day breakdown
    by_day: dict[str, list[tuple[int, int]]] = collections.defaultdict(list)
    for ts, pct, _ in batt_pts:
        by_day[_fmt_ts(ts, "%Y-%m-%d")].append((ts, pct))
    all_days = sorted(set(by_day.keys()) | set(dial_pushes.keys()) | set(ble_connects.keys()))

    daily: list[dict] = []
    prev_end: tuple[int, int] | None = None
    for day in all_days:
        pts = by_day.get(day, [])
        first_pct = pts[0][1] if pts else None
        last_pct = pts[-1][1] if pts else None
        min_pct = min((p for _, p in pts), default=None)
        max_pct = max((p for _, p in pts), default=None)
        drop_pct = None
        d_rate_hr = None
        if pts:
            # Prefer continuous drop from previous day's last reading unless a charge happened in between
            ref_t, ref_p = pts[0]
            if prev_end is not None and prev_end[1] >= pts[0][1]:
                ref_t, ref_p = prev_end
            if pts[-1][0] > ref_t and ref_p >= pts[-1][1]:
                drop_pct = ref_p - pts[-1][1]
                hrs = (pts[-1][0] - ref_t) / 3_600_000.0
                if hrs >= 0.5:
                    d_rate_hr = round(drop_pct / hrs, 2)
            prev_end = pts[-1]
        daily.append({
            "date": day,
            "short_date": day[5:],
            "first_pct": first_pct,
            "last_pct": last_pct,
            "min_pct": min_pct,
            "max_pct": max_pct,
            "drop_pct": drop_pct,
            "drain_per_hr": d_rate_hr,
            "dial_pushes": int(dial_pushes.get(day, 0)),
            "ble_connects": int(ble_connects.get(day, 0)),
            "ble_disconnects": int(ble_disconnects.get(day, 0)),
            "errors": int(err_counts.get(day, 0)),
        })

    # Watch settings snapshot
    settings: dict = {}
    fw_version = ""
    serial_number = ""
    if latest_watch_json:
        wd = latest_watch_json[1]
        fw_info = wd.get("watchFwInfo") or {}
        wcfg = wd.get("watchConfig") or {}
        fw_version = str(fw_info.get("fwVersion") or "")
        serial_number = str(fw_info.get("serialNumber") or "")
        nd = wd.get("noDisturb") or {}
        ls = wd.get("longSitRemind") or {}
        settings = {
            "snapshot_time": _fmt_ts(latest_watch_json[0], "%Y-%m-%d %H:%M"),
            "hr_auto": bool((wd.get("hrAutoMonitor") or {}).get("enable")),
            "sport_hr_auto": bool((wd.get("sportHrAutoMonitor") or {}).get("enable")),
            "sport_hr_high": (wd.get("sportHrAutoMonitor") or {}).get("hrHighReminder", 0),
            "stress_all_day": bool((wd.get("allDayPressureMonitor") or {}).get("enable")),
            "spo2_all_day": bool((wd.get("allDaySpo2Monitor") or {}).get("enable")),
            "night_spo2": bool((wd.get("nightBOMonitor") or {}).get("enable")),
            "sleep_rem": bool((wd.get("sleepRemMonitor") or {}).get("enable")),
            "sleep_rem_supported": bool(wcfg.get("isSupportSleepRemSetting")),
            "raise_to_wake": bool(wd.get("raiseWristScreenEnable")),
            "screen_timeout_s": int(wd.get("screenBrightDur") or 0),
            "dnd_enabled": bool(nd.get("isEnable")),
            "dnd_window": f"{nd.get('startTime', '--')}-{nd.get('endTime', '--')}",
            "sedentary_enabled": bool(ls.get("isEnable")),
            "sedentary_window": f"{ls.get('startTime', '--')}-{ls.get('endTime', '--')}",
            "flash_notifications": bool(wd.get("isEnableFlashNotification")),
            "call_reminder": bool(wd.get("callReminder")),
        }

    return {
        "ok": True,
        "device": {
            "name": live.get("device_name") or device_name,
            "mac": device_mac,
            "serial": serial_number,
            "fw_version": fw_version,
            "connected_le": live.get("connected_le"),
            "connected_bredr": live.get("connected_bredr"),
            "live_battery_pct": live_pct,
            "live_battery_source": live.get("battery_source"),
            "live_battery_time": _fmt_ts(live_ts, "%Y-%m-%d %H:%M:%S") if live_ts else None,
        },
        "summary": {
            "current_pct": current_pct,
            "last_charge": charge_events[-1] if charge_events else None,
            "hours_since_last_charge": hours_since_charge,
            "drain_per_hr": drain_per_hr,
            "drain_per_day": drain_per_day,
            "est_full_days": est_full_days,
            "est_hours_to_0": est_hours_to_0,
            "est_hours_to_10": est_hours_to_10,
            "total_dial_pushes": sum(dial_pushes.values()),
            "log_entries_count": len(entries),
            "span_start": _fmt_ts(entries[0][0]) if entries else None,
            "span_end": _fmt_ts(entries[-1][0]) if entries else None,
        },
        "timeline": timeline,
        "charge_events": charge_events,
        "daily": daily,
        "settings": settings,
    }


def load_from_logs_dir(logs_dir: str, live_info: dict | None = None) -> dict:
    """Decrypt all Logan v1 files in `logs_dir` and return the diagnostics report."""
    lines: list[str] = []
    if os.path.isdir(logs_dir):
        for fpath in sorted(glob.glob(os.path.join(logs_dir, "*"))):
            if os.path.isfile(fpath):
                try:
                    with open(fpath, "rb") as f:
                        lines.extend(decrypt_logan_bytes(f.read()))
                except Exception:
                    continue
    return parse_logan_lines(lines, live_info=live_info)


def _run_adb(args: list[str], adb_bin: str = "adb", timeout: float = 15.0) -> tuple[int, str]:
    try:
        r = subprocess.run(
            [adb_bin, *args],
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=timeout,
        )
        return r.returncode, (r.stdout or "") + (r.stderr or "")
    except Exception as exc:
        return 1, str(exc)


def probe_live_bt_via_adb(adb_bin: str = "adb") -> dict:
    """Read live Watch 4S BLE battery % and ACL link state from Android dumpsys/logcat."""
    info: dict = {
        "connected_le": None,
        "connected_bredr": None,
        "battery_pct": None,
        "battery_source": None,
        "ts_ms": None,
    }
    rc, bt_out = _run_adb(["shell", "dumpsys", "bluetooth_manager"], adb_bin=adb_bin, timeout=10.0)
    if rc == 0 and bt_out:
        for ln in bt_out.splitlines():
            if "HAYLOU Watch 4S" in ln and "ACL BR/EDR:" in ln:
                info["connected_le"] = "LE:Y" in ln
                info["connected_bredr"] = "BR/EDR:Y" in ln
                break

    rc2, log_out = _run_adb(["shell", "logcat", "-d", "-t", "600"], adb_bin=adb_bin, timeout=10.0)
    if rc2 == 0 and log_out:
        matches = list(_RX_LIVE_BS_BATT.finditer(log_out))
        for m in reversed(matches):
            pct = int(m.group(1))
            src = m.group(2).upper()
            if 0 <= pct <= 100:
                info["battery_pct"] = pct
                info["battery_source"] = f"Android_{src}_LIVE"
                info["ts_ms"] = int(datetime.datetime.now().timestamp() * 1000)
                break
    return info


def collect_from_adb(adb_bin: str = "adb") -> dict:
    """Pull Haylou Fun `logan_v1` logs + live BT telemetry via ADB into a temp dir and analyze."""
    rc, dev_out = _run_adb(["devices"], adb_bin=adb_bin, timeout=6.0)
    if rc != 0:
        return {"ok": False, "error": f"ADB not available: {dev_out.strip()}"}
    online = [ln for ln in dev_out.splitlines()[1:] if "\tdevice" in ln]
    if not online:
        return {"ok": False, "error": "No Android phone connected over ADB (enable USB Debugging and plug in phone)."}

    live = probe_live_bt_via_adb(adb_bin=adb_bin)
    with tempfile.TemporaryDirectory(prefix="w4s_diag_") as td:
        rc_pull, pull_out = _run_adb(["pull", HAYLOU_LOGAN_REMOTE_DIR, td], adb_bin=adb_bin, timeout=25.0)
        logan_dir = os.path.join(td, "logan_v1")
        if rc_pull != 0 or not os.path.isdir(logan_dir):
            if live.get("battery_pct") is not None:
                res = parse_logan_lines([], live_info=live)
                res["warning"] = f"Could not pull Haylou Fun logs ({pull_out.strip()}); showing live Bluetooth battery only."
                return res
            return {"ok": False, "error": f"Could not pull Haylou Fun logs from phone: {pull_out.strip()}"}
        return load_from_logs_dir(logan_dir, live_info=live)


def format_text_report(report: dict) -> str:
    if not report.get("ok"):
        return f"[!] Diagnostics error: {report.get('error', 'unknown')}"
    dev = report["device"]
    s = report["summary"]
    lines = [
        f"=== {dev['name']} Diagnostics ===",
        f"Serial: {dev['serial'] or '?'} | FW: {dev['fw_version'] or '?'} | MAC: {dev['mac'] or '?'}",
        f"Battery Now: {s['current_pct']}% | BLE: {dev['connected_le']} | Classic BT: {dev['connected_bredr']}",
    ]
    if s.get("last_charge"):
        lc = s["last_charge"]
        lines.append(
            f"Last Charged: {lc['start_label']} ({lc['from_pct']}%) -> {lc['end_label']} ({lc['to_pct']}%) "
            f"[+{lc['delta_pct']}%, {s['hours_since_last_charge']}h ago]"
        )
    if s.get("drain_per_day") is not None:
        lines.append(
            f"Drain Rate: ~{s['drain_per_day']}%/day (~{s['drain_per_hr']}%/hr) | "
            f"Full Cycle: ~{s['est_full_days']}d | Est. Left: ~{s['est_hours_to_0']}h to 0%"
        )
    lines.append(f"Watchface Pushes (logged): {s['total_dial_pushes']} | Log Entries: {s['log_entries_count']:,}")
    lines.append("\nDaily Summary:")
    for d in report["daily"]:
        lines.append(
            f"  {d['date']}  {str(d['first_pct']):>3}% -> {str(d['last_pct']):>3}%  "
            f"drop={str(d['drop_pct']):>3}%  dials={d['dial_pushes']:>2}  ble_conn={d['ble_connects']:>2}"
        )
    return "\n".join(lines)


def main() -> int:
    ap = argparse.ArgumentParser(description="Haylou Watch 4S Battery, Charge History & Performance Diagnostics")
    ap.add_argument("--logs-dir", help="Analyze an offline directory of Haylou Fun logan_v1 files instead of ADB")
    ap.add_argument("--json", action="store_true", help="Output machine-readable JSON")
    args = ap.parse_args()

    report = load_from_logs_dir(args.logs_dir) if args.logs_dir else collect_from_adb()
    if args.json:
        print(json.dumps(report, indent=2, ensure_ascii=False))
    else:
        print(format_text_report(report))
    return 0 if report.get("ok") else 1


if __name__ == "__main__":
    raise SystemExit(main())
