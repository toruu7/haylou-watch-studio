"""Haylou Watch 4S (LS26) — Strictly Read-Only PC BLE Prober & Live Telemetry Viewer.

Sends ONLY read-only CRREPA `FE EA` query opcodes (extracted byte-for-byte from `com.crrepa.h.a`)
and reads/subscribes to standard Bluetooth SIG GATT services (`0x180D` HR, `0x180F` Battery,
`0x180A` Device Info, `0xFEE7` WeChat Live Steps). Never writes settings or flashes firmware.

Requires `bleak` for live BLE operations (`pip install bleak`). Packet encoders/decoders have
zero external dependencies and can be imported directly for offline testing.

Usage:
    python scripts/watch4s_ble_tool.py scan
    python scripts/watch4s_ble_tool.py probe --address 03:E2:DE:F0:49:CA
    python scripts/watch4s_ble_tool.py stream --address 03:E2:DE:F0:49:CA --seconds 30
"""

from __future__ import annotations

import argparse
import asyncio
import sys
import time

# Verified Watch 4S GATT UUIDs (from docs/firmware_teardown.md §5)
UUID_HR_MEASUREMENT = "00002a37-0000-1000-8000-00805f9b34fb"
UUID_BATTERY_LEVEL = "00002a19-0000-1000-8000-00805f9b34fb"
UUID_WECHAT_STEPS = "0000fea1-0000-1000-8000-00805f9b34fb"

UUID_DIS_SERIAL = "00002a25-0000-1000-8000-00805f9b34fb"
UUID_DIS_FW_REV = "00002a26-0000-1000-8000-00805f9b34fb"
UUID_DIS_SW_REV = "00002a28-0000-1000-8000-00805f9b34fb"
UUID_DIS_MFG = "00002a29-0000-1000-8000-00805f9b34fb"

UUID_FEEA_SERVICE = "0000feea-0000-1000-8000-00805f9b34fb"
UUID_FEEA_RX_NOTIFY = "0000fee1-0000-1000-8000-00805f9b34fb"
UUID_FEEA_TX_CMD = "0000fee2-0000-1000-8000-00805f9b34fb"
UUID_FEEA_RX_BULK = "0000fee3-0000-1000-8000-00805f9b34fb"

# Strictly read-only CRREPA queries verified from Lcom/crrepa/h/a; (classes3.dex)
READ_ONLY_QUERIES: tuple[dict, ...] = (
    {"key": "brightness", "label": "Screen Brightness", "cmd": 0x7F, "payload": b"", "unused_by_app": True},
    {"key": "display_time", "label": "Screen Timeout / AOD Flag", "cmd": 0x8D, "payload": b"", "unused_by_app": True},
    {"key": "dominant_hand", "label": "Dominant Hand (L/R Wrist)", "cmd": 0x24, "payload": b"", "unused_by_app": True},
    {"key": "vibration", "label": "Vibration Strength", "cmd": 0xB8, "payload": b"\x01", "unused_by_app": True},
    {"key": "display_funcs", "label": "Visible Watch Menu Cards", "cmd": 0x25, "payload": b"", "unused_by_app": True},
    {"key": "support_funcs", "label": "Supported Watch Menu Cards", "cmd": 0x25, "payload": b"\xFF", "unused_by_app": True},
    {"key": "quick_view", "label": "Raise-to-Wake State", "cmd": 0x28, "payload": b"", "unused_by_app": False},
    {"key": "quick_view_time", "label": "Raise-to-Wake Schedule", "cmd": 0x82, "payload": b"", "unused_by_app": False},
    {"key": "hr_alert", "label": "High/Low HR Alert State", "cmd": 0x87, "payload": b"\x02", "unused_by_app": False},
    {"key": "tap_to_wake", "label": "Tap-to-Wake State", "cmd": 0xAC, "payload": b"", "unused_by_app": True},
    {"key": "language", "label": "Device Language", "cmd": 0x2B, "payload": b"", "unused_by_app": False},
    {"key": "support_app_info", "label": "Supported App Info", "cmd": 0xBD, "payload": b"\x00", "unused_by_app": True},
)


def encode_feea_packet(cmd_id: int, payload: bytes = b"", mtu20: bool = False) -> bytes:
    """Encode a MoYoung/CRREPA `FE EA` command frame (matches `Lcom/crrepa/f/c2;->a(I[B)[B`)."""
    total_len = len(payload) + 5
    b2 = 0x10 if mtu20 else (0x20 + ((total_len >> 8) & 0x0F))
    b3 = total_len & 0xFF
    return bytes([0xFE, 0xEA, b2, b3, cmd_id & 0xFF]) + payload


def decode_feea_packet(raw: bytes) -> dict | None:
    """Decode an incoming `FE EA` notification packet from `0xFEE1`/`0xFEE3`."""
    if len(raw) < 5 or raw[0] != 0xFE or raw[1] != 0xEA:
        return None
    flags = raw[2]
    total_len = ((flags & 0x0F) << 8) | raw[3]
    cmd_id = raw[4]
    payload = bytes(raw[5:])
    return {
        "flags": flags,
        "total_len": total_len,
        "cmd_id": cmd_id,
        "payload": payload,
        "hex": raw.hex(" "),
    }


def decode_hr_measurement(raw: bytes) -> int | None:
    """Decode Bluetooth SIG `0x2A37` Heart Rate Measurement BPM."""
    if len(raw) < 2:
        return None
    flags = raw[0]
    if flags & 0x01:
        if len(raw) < 3:
            return None
        return int.from_bytes(raw[1:3], "little")
    return raw[1]


def decode_wechat_steps(raw: bytes) -> int | None:
    """Decode WeChat Sports `0xFEA1` step count (flags bit 0 -> uint24 LE at bytes 1..3)."""
    if len(raw) < 4 or not (raw[0] & 0x01):
        return None
    return raw[1] | (raw[2] << 8) | (raw[3] << 16)


def format_feea_reply(cmd_id: int, payload: bytes) -> str:
    """Human-readable interpretation of common CRREPA `FE EA` query responses."""
    hx = payload.hex(" ") if payload else "<empty>"
    if cmd_id == 0x7F and len(payload) >= 2:
        return f"current={payload[0]}, max={payload[1]} (raw: {hx})"
    if cmd_id == 0x8D and len(payload) >= 1:
        sec = payload[0]
        aod = " (always-on supported)" if sec == 0xFF else ""
        return f"timeout={sec}s{aod} (raw: {hx})"
    if cmd_id == 0x24 and len(payload) >= 1:
        hand = {0: "left", 1: "right"}.get(payload[0], f"unknown({payload[0]})")
        return f"hand={hand} (raw: {hx})"
    if cmd_id == 0x28 and len(payload) >= 1:
        return f"raise_to_wake={'ON' if payload[0] else 'OFF'} (raw: {hx})"
    if cmd_id == 0x82 and len(payload) >= 4:
        return f"window={payload[0]:02d}:{payload[1]:02d}-{payload[2]:02d}:{payload[3]:02d} (raw: {hx})"
    if cmd_id == 0x87 and len(payload) >= 3:
        return f"sub=0x{payload[0]:02x} on={bool(payload[1])} val={list(payload[2:])} (raw: {hx})"
    if cmd_id == 0xB8 and len(payload) >= 1:
        return f"vibration_raw={list(payload)} (raw: {hx})"
    if cmd_id == 0x25:
        return f"func_ids={list(payload)} (raw: {hx})"
    if cmd_id == 0xAC and len(payload) >= 1:
        return f"tap_to_wake={'ON' if payload[0] else 'OFF'} (raw: {hx})"
    return f"raw: {hx}"


def _require_bleak():
    try:
        import bleak  # type: ignore
        return bleak
    except ImportError:
        print("[!] Python package 'bleak' is not installed.", file=sys.stderr)
        print("    Install it with: pip install bleak", file=sys.stderr)
        raise SystemExit(2)


async def cmd_scan(timeout: float) -> int:
    bleak = _require_bleak()
    print(f"[*] Scanning BLE devices for {timeout:.1f}s (make sure phone Bluetooth is off/disconnected)...")
    devices = await bleak.BleakScanner.discover(timeout=timeout, return_adv=True)
    rows = []
    for addr, (dev, adv) in devices.items():
        name = dev.name or adv.local_name or ""
        uuids = [u.lower() for u in (adv.service_uuids or [])]
        is_watch4s = ("haylou" in name.lower()) or ("ls26" in name.lower()) or (UUID_FEEA_SERVICE in uuids)
        rows.append((is_watch4s, adv.rssi, addr, name, uuids))
    rows.sort(key=lambda r: (not r[0], -(r[1] if r[1] is not None else -999)))
    for is_w4s, rssi, addr, name, uuids in rows:
        tag = "[WATCH 4S / FEEA]" if is_w4s else "                 "
        print(f"  {tag} {addr:20s} RSSI={str(rssi):>4s}  name={name!r}  uuids={uuids}")
    return 0


async def cmd_probe(address: str, wait_sec: float) -> int:
    bleak = _require_bleak()
    print(f"[*] Connecting read-only to {address}...")
    async with bleak.BleakClient(address, timeout=15.0) as client:
        print(f"[+] Connected (MTU={getattr(client, 'mtu_size', '?')})")

        # 1. Read standard GATT Device Info, Battery, and WeChat Steps
        print("\n=== Standard GATT Read-Only Info ===")
        for label, uuid, kind in (
            ("Manufacturer", UUID_DIS_MFG, "str"),
            ("Serial Number", UUID_DIS_SERIAL, "str"),
            ("Firmware Rev", UUID_DIS_FW_REV, "str"),
            ("Software Rev", UUID_DIS_SW_REV, "str"),
            ("Battery Level", UUID_BATTERY_LEVEL, "batt"),
            ("WeChat Steps", UUID_WECHAT_STEPS, "steps"),
        ):
            try:
                raw = bytes(await client.read_gatt_char(uuid))
                if kind == "str":
                    val = raw.decode("utf-8", errors="replace").strip("\x00")
                elif kind == "batt":
                    val = f"{raw[0]}%" if raw else "<empty>"
                elif kind == "steps":
                    st = decode_wechat_steps(raw)
                    val = f"{st:,} steps (raw: {raw.hex(' ')})" if st is not None else raw.hex(" ")
                print(f"  {label:16s}: {val}")
            except Exception as exc:
                print(f"  {label:16s}: [unreadable: {exc}]")

        # 2. Subscribe to 0xFEE1 and 0xFEE3 notifications
        inbox: list[dict] = []

        def _on_notify(sender, data: bytearray) -> None:
            pkt = decode_feea_packet(bytes(data))
            if pkt is not None:
                pkt["ts"] = time.monotonic()
                inbox.append(pkt)

        for rx_uuid in (UUID_FEEA_RX_NOTIFY, UUID_FEEA_RX_BULK):
            try:
                await client.start_notify(rx_uuid, _on_notify)
            except Exception as exc:
                print(f"  [warn] Could not subscribe to {rx_uuid}: {exc}")

        # 3. Probe each strictly read-only CRREPA query
        print("\n=== Read-Only CRREPA Query Probe (0xFEE2 -> 0xFEE1/0xFEE3) ===")
        for q in READ_ONLY_QUERIES:
            inbox.clear()
            pkt = encode_feea_packet(q["cmd"], q["payload"])
            await client.write_gatt_char(UUID_FEEA_TX_CMD, pkt, response=False)
            await asyncio.sleep(wait_sec)
            matched = [m for m in inbox if m["cmd_id"] == q["cmd"]]
            others = [m for m in inbox if m["cmd_id"] != q["cmd"]]
            tag = "[UNUSED]" if q["unused_by_app"] else "[APP]   "
            if matched:
                rep = matched[-1]
                desc = format_feea_reply(rep["cmd_id"], rep["payload"])
                print(f"  [REPLY]   {tag} 0x{q['cmd']:02X} {q['label']:28s} -> {desc}")
            elif others:
                desc = "; ".join(f"0x{o['cmd_id']:02X}:{o['payload'].hex()}" for o in others)
                print(f"  [OTHER]   {tag} 0x{q['cmd']:02X} {q['label']:28s} -> {desc}")
            else:
                print(f"  [NO RESP] {tag} 0x{q['cmd']:02X} {q['label']:28s}")

        for rx_uuid in (UUID_FEEA_RX_NOTIFY, UUID_FEEA_RX_BULK):
            try:
                await client.stop_notify(rx_uuid)
            except Exception:
                pass
    return 0


async def cmd_stream(address: str, seconds: float) -> int:
    bleak = _require_bleak()
    print(f"[*] Streaming live HR (0x2A37), Battery (0x2A19), Steps (0xFEA1) from {address} for {seconds:.0f}s...")
    async with bleak.BleakClient(address, timeout=15.0) as client:
        def _on_hr(_s, data: bytearray) -> None:
            bpm = decode_hr_measurement(bytes(data))
            print(f"  [{time.strftime('%H:%M:%S')}] HR: {bpm} bpm")

        def _on_batt(_s, data: bytearray) -> None:
            if data:
                print(f"  [{time.strftime('%H:%M:%S')}] Battery: {data[0]}%")

        def _on_steps(_s, data: bytearray) -> None:
            st = decode_wechat_steps(bytes(data))
            print(f"  [{time.strftime('%H:%M:%S')}] Steps: {st}")

        for uuid, cb in (
            (UUID_HR_MEASUREMENT, _on_hr),
            (UUID_BATTERY_LEVEL, _on_batt),
            (UUID_WECHAT_STEPS, _on_steps),
        ):
            try:
                await client.start_notify(uuid, cb)
            except Exception as exc:
                print(f"  [warn] Subscribe {uuid} failed: {exc}")

        await asyncio.sleep(seconds)
    return 0


def main() -> int:
    ap = argparse.ArgumentParser(description="Haylou Watch 4S Strictly Read-Only PC BLE Prober & Telemetry Viewer")
    sub = ap.add_subparsers(dest="cmd", required=True)

    p_scan = sub.add_parser("scan", help="Scan nearby BLE devices for Haylou Watch 4S")
    p_scan.add_argument("--timeout", type=float, default=6.0)

    p_probe = sub.add_parser("probe", help="Run read-only CRREPA query probe on Watch 4S")
    p_probe.add_argument("--address", "-a", required=True, help="Watch BLE MAC/address (e.g. 03:E2:DE:F0:49:CA)")
    p_probe.add_argument("--wait", type=float, default=1.0, help="Seconds to wait per query (default 1.0)")

    p_stream = sub.add_parser("stream", help="Stream live standard BLE HR, Battery, and Steps")
    p_stream.add_argument("--address", "-a", required=True, help="Watch BLE MAC/address")
    p_stream.add_argument("--seconds", type=float, default=30.0)

    args = ap.parse_args()
    if args.cmd == "scan":
        return asyncio.run(cmd_scan(args.timeout))
    if args.cmd == "probe":
        return asyncio.run(cmd_probe(args.address, args.wait))
    if args.cmd == "stream":
        return asyncio.run(cmd_stream(args.address, args.seconds))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
