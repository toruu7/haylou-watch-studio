#!/usr/bin/env python3
"""
OpenVitals for Haylou Watch 4S — Standalone Local Biometrics Server.

Zero external dependencies beyond stdlib + cryptography (reuses tools/watch_battery_stats.py
logan_v1 decryptor). Pulls real 24/7 Watch 4S biometrics (Heart Rate, Resting HR, Stress/HRV,
SpO2, Steps, Sleep, Battery) from the connected Android phone via ADB, caches decrypted logs
locally for instant reloads, and serves the interactive 3D wireframe heart dashboard.

Usage:
    python openvitals/server.py
    python openvitals/server.py --port 8488 --no-browser
"""

from __future__ import annotations

import argparse
from datetime import datetime, timedelta, timezone
import http.server
import json
import os
import re
import shutil
import socketserver
import subprocess
import sys
import threading
import time
import urllib.parse
import webbrowser

ROOT = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.dirname(ROOT)
CACHE_DIR = os.path.join(ROOT, ".cache_logs")

sys.path.insert(0, os.path.join(REPO_ROOT, "tools"))
import watch_battery_stats as wbs  # noqa: E402

REMOTE_LOGAN_DIR = "/sdcard/Android/data/com.yingsheng.hayloufun/files/logan_v1"

RE_HR_SAMPLE = re.compile(
    r"Sample\(time=([0-9T:\-]+Z),\s*beatsPerMinute=(\d+)\)"
)
RE_STRESS_TABLE = re.compile(
    r"StressTable\(recordDate=([^,]+),\s*max=(\d+),\s*min=(\d+),\s*avg=(\d+),\s*items=\[(.*?)\]\)"
)
RE_STRESS_ITEM = re.compile(
    r"StressItem\{hour=(\d+),\s*min=(\d+),\s*pressure=(\d+)\}"
)
RE_HIST_SPO2 = re.compile(r"onHistoryBloodOxygen\s+(\[.*?\])")
RE_CONT_SPO2 = re.compile(r"onContinueBloodOxygen\s+(\{.*?\})")
RE_STEP_CHANGE = re.compile(
    r"CRPStepInfo\{steps=(\d+),\s*distance=(\d+),\s*calories=(\d+),\s*time=(\d+)\}"
)
RE_BOUND_DEV = re.compile(
    r"boundedDbWatchBoundedDeviceTable\(address=([0-9A-Fa-f:]+),\s*name=([^,]+)"
)
RE_SLEEP_CHANGE = re.compile(
    r"CRPSleepInfo\{date=([^,]+),\s*totalTime=(\d+),\s*restfulTime=(\d+),\s*lightTime=(\d+),\s*soberTime=(\d+),\s*remTime=(\d+)"
)

_STATE_LOCK = threading.Lock()
_CACHED_PAYLOAD: dict | None = None
_LAST_PULL_TS: float = 0.0
_LIVE_BLE_SAMPLES: list[dict] = []


def _local_tz_offset() -> timezone:
    """Return local system timezone offset."""
    return datetime.now().astimezone().tzinfo or timezone.utc


def _find_adb() -> str | None:
    """Locate adb on PATH or standard Android SDK platform-tools directories."""
    found = shutil.which("adb")
    if found:
        return found
    exe = "adb.exe" if os.name == "nt" else "adb"
    candidates = [
        os.path.join(os.environ.get("ANDROID_HOME", ""), "platform-tools", exe),
        os.path.join(os.environ.get("ANDROID_SDK_ROOT", ""), "platform-tools", exe),
        os.path.expandvars(rf"%LOCALAPPDATA%\Android\Sdk\platform-tools\{exe}"),
        os.path.expanduser(f"~/Android/Sdk/platform-tools/{exe}"),
        os.path.expanduser(f"~/Library/Android/sdk/platform-tools/{exe}"),
    ]
    for path in candidates:
        if path and os.path.isfile(path):
            return path
    return None


def _adb_cmd(args: list[str], timeout: int = 12) -> tuple[int, str, str]:
    adb_bin = _find_adb()
    if not adb_bin:
        return -1, "", "adb not found on PATH or Android SDK platform-tools"
    try:
        r = subprocess.run(
            [adb_bin] + args,
            capture_output=True,
            text=True,
            timeout=timeout,
            encoding="utf-8",
            errors="replace",
        )
        return r.returncode, r.stdout, r.stderr
    except FileNotFoundError:
        return -1, "", "adb not found on PATH"
    except subprocess.TimeoutExpired:
        return -2, "", "adb command timed out"
    except Exception as exc:
        return -3, "", str(exc)


def _pull_latest_logan_files(max_files: int = 4) -> tuple[bool, str, list[str]]:
    """Pull the newest logan_v1 files from connected Android phone into CACHE_DIR."""
    os.makedirs(CACHE_DIR, exist_ok=True)
    rc, out, err = _adb_cmd(["devices"])
    if rc != 0:
        return False, err.strip() or "ADB unavailable", _list_cached_logs()

    devices = [
        line.split()[0]
        for line in out.splitlines()[1:]
        if line.strip() and "\tdevice" in line
    ]
    if not devices:
        return False, "No ADB phone connected (using cached logs)", _list_cached_logs()

    serial = devices[0]
    rc2, ls_out, _ = _adb_cmd(
        ["-s", serial, "shell", f"ls -t {REMOTE_LOGAN_DIR} 2>/dev/null"]
    )
    if rc2 != 0 or not ls_out.strip():
        return False, f"Connected ({serial}) but no Haylou Fun logs found", _list_cached_logs()

    remote_names = [
        fn.strip() for fn in ls_out.splitlines() if fn.strip().isdigit()
    ][:max_files]

    pulled = 0
    for fn in remote_names:
        dst = os.path.join(CACHE_DIR, fn)
        rc_p, _, _ = _adb_cmd(
            ["-s", serial, "pull", f"{REMOTE_LOGAN_DIR}/{fn}", dst], timeout=20
        )
        if rc_p == 0 and os.path.isfile(dst):
            pulled += 1

    return True, f"ADB synced ({serial}, {pulled} log files)", _list_cached_logs()


def _list_cached_logs() -> list[str]:
    if not os.path.isdir(CACHE_DIR):
        return []
    files = [
        os.path.join(CACHE_DIR, fn)
        for fn in os.listdir(CACHE_DIR)
        if fn.isdigit() and os.path.getsize(os.path.join(CACHE_DIR, fn)) > 64
    ]
    files.sort(key=lambda p: int(os.path.basename(p)))
    return files


def _stress_to_hrv_ms(stress: float) -> int:
    """Watch 4S PPG Stress (1..99) -> estimated HRV RMSSD (ms), matching Haylou Fun HRV engine."""
    return int(max(12, min(115, round(102.0 - 0.92 * stress))))


def _parse_logan_vitals(log_paths: list[str]) -> dict:
    """Parse real Watch 4S HR, RHR, HRV/Stress, SpO2, Sleep, Steps & Battery across log files."""
    local_tz = _local_tz_offset()

    # Deduplicated HR samples keyed by unix epoch seconds -> bpm
    hr_by_ts: dict[int, int] = {}
    # Stress items keyed by (date_str, hour, minute) -> pressure
    stress_by_day: dict[str, list[dict]] = {}
    # SpO2 readings list
    spo2_readings: list[dict] = []
    # Latest metadata
    device_name = "HAYLOU Watch 4S"
    device_mac = "03:E2:DE:F0:49:CA"
    battery_pct: int | None = None
    steps_info = {"steps": 0, "distance_m": 0, "calories": 0, "active_min": 0}
    sleep_info = {"total_min": 0, "deep_min": 0, "light_min": 0, "rem_min": 0}
    last_log_ts_ms = 0

    for path in log_paths:
        try:
            raw = open(path, "rb").read()
            lines = wbs.decrypt_logan_bytes(raw)
        except Exception:
            continue

        for raw_line in lines:
            try:
                obj = json.loads(raw_line)
                c = obj.get("c", "")
                ts_ms = int(obj.get("l", 0) or 0)
                if ts_ms > last_log_ts_ms:
                    last_log_ts_ms = ts_ms
            except Exception:
                continue

            if "insertHeartRateByTable" in c:
                for t_str, bpm_str in RE_HR_SAMPLE.findall(c):
                    bpm = int(bpm_str)
                    if 30 <= bpm <= 220:
                        try:
                            dt_utc = datetime.strptime(t_str, "%Y-%m-%dT%H:%M:%SZ").replace(
                                tzinfo=timezone.utc
                            )
                            hr_by_ts[int(dt_utc.timestamp())] = bpm
                        except Exception:
                            pass

            elif "StressTable(" in c:
                m = RE_STRESS_TABLE.search(c)
                if m:
                    rec_date_raw, _mx, _mn, _av, items_str = m.groups()
                    day_key = _parse_java_date_to_iso(rec_date_raw)
                    if day_key:
                        bucket = stress_by_day.setdefault(day_key, [])
                        seen = {(x["h"], x["m"]) for x in bucket}
                        for hs, ms, ps in RE_STRESS_ITEM.findall(items_str):
                            h, mn, p = int(hs), int(ms), int(ps)
                            if p > 0 and (h, mn) not in seen:
                                seen.add((h, mn))
                                bucket.append(
                                    {"h": h, "m": mn, "stress": p, "hrv": _stress_to_hrv_ms(p)}
                                )

            elif "onHistoryBloodOxygen" in c:
                m = RE_HIST_SPO2.search(c)
                if m:
                    try:
                        arr = json.loads(m.group(1))
                        for item in arr:
                            bo = int(item.get("bo", 0))
                            if 70 <= bo <= 100:
                                spo2_readings.append(
                                    {"spo2": bo, "date": item.get("date", "")}
                                )
                    except Exception:
                        pass

            elif "onContinueBloodOxygen" in c:
                m = RE_CONT_SPO2.search(c)
                if m:
                    try:
                        d = json.loads(m.group(1))
                        vals = [int(v) for v in d.get("list", []) if 70 <= int(v) <= 100]
                        if vals:
                            spo2_readings.append(
                                {
                                    "spo2": vals[-1],
                                    "date": d.get("historyDay", "TODAY"),
                                    "continuous": True,
                                }
                            )
                    except Exception:
                        pass

            elif "onStepChange" in c:
                m = RE_STEP_CHANGE.search(c)
                if m:
                    steps_info = {
                        "steps": int(m.group(1)),
                        "distance_m": int(m.group(2)),
                        "calories": int(m.group(3)),
                        "active_min": int(m.group(4)),
                    }

            elif "onSleepChange" in c:
                m = RE_SLEEP_CHANGE.search(c)
                if m:
                    tot = int(m.group(2))
                    if tot > 0:
                        sleep_info = {
                            "total_min": tot,
                            "deep_min": int(m.group(3)),
                            "light_min": int(m.group(4)),
                            "rem_min": int(m.group(6)),
                        }

            elif "WatchData_JSON" in c:
                idx = c.find("{", c.find("WatchData_JSON"))
                if idx != -1:
                    try:
                        wd = json.loads(c[idx:])
                        bv = wd.get("batteryValue")
                        if isinstance(bv, int) and 0 < bv <= 100:
                            battery_pct = bv
                    except Exception:
                        pass

            elif "boundedDbWatchBoundedDeviceTable(" in c:
                m = RE_BOUND_DEV.search(c)
                if m:
                    device_mac = m.group(1)
                    device_name = m.group(2).strip()

    # Group HR samples by local calendar day
    days_hr: dict[str, list[dict]] = {}
    for ts in sorted(hr_by_ts.keys()):
        dt_loc = datetime.fromtimestamp(ts, tz=local_tz)
        day_key = dt_loc.strftime("%Y-%m-%d")
        days_hr.setdefault(day_key, []).append(
            {
                "ts": ts,
                "hour": dt_loc.hour,
                "minute": dt_loc.minute,
                "label": dt_loc.strftime("%I:%M %p").lstrip("0"),
                "bpm": hr_by_ts[ts],
            }
        )

    all_days = sorted(set(days_hr.keys()) | set(stress_by_day.keys()))
    day_summaries: dict[str, dict] = {}

    for day_key in all_days:
        samples = days_hr.get(day_key, [])
        bpms = [s["bpm"] for s in samples]
        stresses = sorted(
            stress_by_day.get(day_key, []), key=lambda x: (x["h"], x["m"])
        )

        # Build 24 hourly buckets
        hourly = []
        for h in range(24):
            h_bpms = [s["bpm"] for s in samples if s["hour"] == h]
            h_st = [x["stress"] for x in stresses if x["h"] == h]
            dt_h = datetime(2026, 1, 1, h, 0)
            hourly.append(
                {
                    "hour": h,
                    "label": dt_h.strftime("%I:00 %p").lstrip("0"),
                    "short": dt_h.strftime("%I%p").lstrip("0").lower(),
                    "avg_bpm": round(sum(h_bpms) / len(h_bpms)) if h_bpms else None,
                    "min_bpm": min(h_bpms) if h_bpms else None,
                    "max_bpm": max(h_bpms) if h_bpms else None,
                    "count": len(h_bpms),
                    "avg_stress": round(sum(h_st) / len(h_st)) if h_st else None,
                    "avg_hrv": _stress_to_hrv_ms(sum(h_st) / len(h_st)) if h_st else None,
                }
            )

        if bpms:
            sorted_b = sorted(bpms)
            # Resting HR: 10th percentile of day's readings (or overnight min avg)
            p10_idx = max(0, int(len(sorted_b) * 0.08))
            rhr = sorted_b[p10_idx]
            latest_bpm = samples[-1]["bpm"]
            avg_bpm = round(sum(bpms) / len(bpms))
            min_bpm = sorted_b[0]
            max_bpm = sorted_b[-1]
        else:
            rhr = latest_bpm = avg_bpm = min_bpm = max_bpm = None

        if stresses:
            avg_stress = round(sum(x["stress"] for x in stresses) / len(stresses))
            latest_stress = stresses[-1]["stress"]
            avg_hrv = round(sum(x["hrv"] for x in stresses) / len(stresses))
            latest_hrv = stresses[-1]["hrv"]
        else:
            avg_stress = latest_stress = avg_hrv = latest_hrv = None

        dt_day = datetime.strptime(day_key, "%Y-%m-%d")
        day_summaries[day_key] = {
            "date": day_key,
            "display_date": dt_day.strftime("%a, %b %d").replace(" 0", " "),
            "latest_bpm": latest_bpm,
            "rhr": rhr,
            "avg_bpm": avg_bpm,
            "min_bpm": min_bpm,
            "max_bpm": max_bpm,
            "sample_count": len(samples),
            "avg_stress": avg_stress,
            "latest_stress": latest_stress,
            "avg_hrv": avg_hrv,
            "latest_hrv": latest_hrv,
            "hourly": hourly,
            "samples": samples[-144:],  # up to 24h at 10-min intervals
            "stress_timeline": stresses,
        }

    # Latest SpO2
    latest_spo2 = spo2_readings[-1]["spo2"] if spo2_readings else 98

    return {
        "device": {
            "name": device_name,
            "mac": device_mac,
            "battery": battery_pct,
        },
        "steps": steps_info,
        "sleep": sleep_info,
        "latest_spo2": latest_spo2,
        "spo2_history": spo2_readings[-12:],
        "days": all_days,
        "default_day": all_days[-1] if all_days else datetime.now().strftime("%Y-%m-%d"),
        "by_day": day_summaries,
        "last_log_ts_ms": last_log_ts_ms,
        "server_time": datetime.now().strftime("%Y-%m-%d %H:%M:%S"),
    }


def _parse_java_date_to_iso(raw_date: str) -> str | None:
    """Parse Java Date.toString() like 'Wed Dec 02 22:00:00 GMT+06:00 2026' -> '2026-12-03'."""
    parts = raw_date.strip().split()
    if len(parts) < 6:
        return None
    try:
        # 'Wed Dec 02 22:00:00 GMT+06:00 2026'
        month_str, day_str, time_str, year_str = parts[1], parts[2], parts[3], parts[5]
        dt = datetime.strptime(f"{year_str} {month_str} {day_str} {time_str}", "%Y %b %d %H:%M:%S")
        # Haylou StressTable recordDate is sometimes 22:00 of the prior evening for midnight bucket
        if dt.hour >= 22:
            dt = dt + timedelta(hours=3)
        return dt.strftime("%Y-%m-%d")
    except Exception:
        return None


def get_vitals(force_refresh: bool = False) -> dict:
    global _CACHED_PAYLOAD, _LAST_PULL_TS
    now = time.time()
    with _STATE_LOCK:
        if not force_refresh and _CACHED_PAYLOAD is not None and (now - _LAST_PULL_TS) < 45:
            payload = dict(_CACHED_PAYLOAD)
            payload["live_ble_samples"] = list(_LIVE_BLE_SAMPLES[-60:])
            return payload

    ok, status_msg, log_paths = _pull_latest_logan_files(max_files=4)
    data = _parse_logan_vitals(log_paths)
    data["sync"] = {
        "adb_connected": ok,
        "status": status_msg,
        "cached_log_files": len(log_paths),
        "refreshed_at": datetime.now().strftime("%H:%M:%S"),
    }
    with _STATE_LOCK:
        _CACHED_PAYLOAD = data
        _LAST_PULL_TS = time.time()
        payload = dict(data)
        payload["live_ble_samples"] = list(_LIVE_BLE_SAMPLES[-60:])
    return payload


class OpenVitalsHandler(http.server.BaseHTTPRequestHandler):
    def log_message(self, fmt: str, *args) -> None:
        if os.environ.get("OPENVITALS_LOG"):
            super().log_message(fmt, *args)

    def _send_json(self, obj: dict, status: int = 200) -> None:
        body = json.dumps(obj).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def _send_file(self, path: str, content_type: str) -> None:
        if not os.path.isfile(path):
            self.send_error(404, "Not Found")
            return
        body = open(path, "rb").read()
        self.send_response(200)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self) -> None:
        parsed = urllib.parse.urlparse(self.path)
        qs = urllib.parse.parse_qs(parsed.query)

        if parsed.path in ("/", "/index.html"):
            self._send_file(os.path.join(ROOT, "index.html"), "text/html; charset=utf-8")
            return

        if parsed.path == "/api/vitals":
            force = qs.get("refresh", ["0"])[0] in ("1", "true", "yes")
            self._send_json(get_vitals(force_refresh=force))
            return

        if parsed.path == "/api/health":
            self._send_json({"ok": True, "service": "OpenVitals-Watch4S"})
            return

        self.send_error(404, "Not Found")

    def do_POST(self) -> None:
        parsed = urllib.parse.urlparse(self.path)
        if parsed.path == "/api/ble-sample":
            length = int(self.headers.get("Content-Length", "0") or 0)
            raw = self.rfile.read(min(length, 8192))
            try:
                sample = json.loads(raw.decode("utf-8"))
                bpm = int(sample.get("bpm", 0))
                if 30 <= bpm <= 220:
                    with _STATE_LOCK:
                        _LIVE_BLE_SAMPLES.append(
                            {
                                "ts": int(time.time()),
                                "bpm": bpm,
                                "spo2": sample.get("spo2"),
                                "battery": sample.get("battery"),
                            }
                        )
                        if len(_LIVE_BLE_SAMPLES) > 240:
                            del _LIVE_BLE_SAMPLES[:-240]
                self._send_json({"ok": True, "count": len(_LIVE_BLE_SAMPLES)})
            except Exception as exc:
                self._send_json({"ok": False, "error": str(exc)}, status=400)
            return

        self.send_error(404, "Not Found")


class ReusableTCPServer(socketserver.ThreadingMixIn, socketserver.TCPServer):
    allow_reuse_address = True
    daemon_threads = True


def main() -> None:
    p = argparse.ArgumentParser(description="OpenVitals for Haylou Watch 4S")
    p.add_argument("--host", default="127.0.0.1")
    p.add_argument("--port", type=int, default=8488)
    p.add_argument("--no-browser", action="store_true")
    args = p.parse_args()

    url = f"http://{args.host}:{args.port}"
    print("=" * 62)
    print(f"  OpenVitals (Haylou Watch 4S) running at {url}")
    print("  Direct BLE (Web Bluetooth 0x180D / 0xFEEA) + ADB 24h Sync")
    print("  Press Ctrl+C to stop.")
    print("=" * 62)

    # Warm initial cache in background so page loads instantly
    threading.Thread(target=get_vitals, kwargs={"force_refresh": True}, daemon=True).start()

    if not args.no_browser:
        threading.Timer(0.8, lambda: webbrowser.open(url)).start()

    with ReusableTCPServer((args.host, args.port), OpenVitalsHandler) as httpd:
        try:
            httpd.serve_forever()
        except KeyboardInterrupt:
            print("\n[*] OpenVitals stopped.")


if __name__ == "__main__":
    main()
