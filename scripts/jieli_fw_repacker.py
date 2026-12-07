"""Pure-Python JieLi JL701N / AC701N (Haylou Watch 4S / LS26) UFW / JLFS / SFC Repacker & Security Auditor.

Zero external dependencies. Companion to `jieli_fw_unpacker.py`:
  - Re-encrypts modified `app.bin` / `cfg_tool.bin` with the 32-byte SFC XOR-LFSR cipher (`0x1607`).
  - Recomputes JLFS directory `data_crc` + `hdr_crc`, UFW 80-byte part `data_crc`, and 64-byte UFW `hdr_crc`.
  - Auto-detects the original `.ufw` header CRC16 span so repacking matches the exact Watch 4S bootloader format.
  - Audits `uboot.boot`, `ota.bin`, `v_ota.bin`, `blimit.bin`, and `isd_config.ini` for RSA/ECDSA/SHA256
    signature checks before you ever consider flashing.

SAFETY WARNING:
  Flashing a modified `.ufw` to a JL7012A7 watch carries a real brick risk if `app.bin` crashes before
  Bluetooth/OTA initializes or if the bootloader enforces cryptographic signatures. Always run `audit`
  first and never flash without verifying bootloader checks.

Usage:
    python scripts/jieli_fw_repacker.py audit path/to/V24.28.001.1.1.1.1.38.ufw
    python scripts/jieli_fw_repacker.py repack in.ufw --app patched_app.bin --out out.ufw
    python scripts/jieli_fw_repacker.py patch-string in.ufw --find "OLD" --replace "NEW" --out out.ufw
"""

from __future__ import annotations

import argparse
import os
import re
import struct
import sys

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
if SCRIPT_DIR not in sys.path:
    sys.path.insert(0, SCRIPT_DIR)

from jieli_fw_unpacker import (
    APP_ENTRY_VA,
    DEFAULT_SFC_KEY,
    jl_crc16,
    jl_enc_stream,
    parse_flash_image,
    parse_ufw_container,
    sfc_xor_decrypt,
)

# SFC XOR-LFSR is symmetric: encryption and decryption are the exact same operation.
sfc_xor_encrypt = sfc_xor_decrypt


def detect_ufw_header_crc_mode(ufw_raw: bytes) -> str:
    """Detect which byte span of the 64-byte UFW header + part table produces `hdr_crc`."""
    hdr = jl_enc_stream(ufw_raw[:0x40], 0xFFFF)
    hdr_crc, _ver, _total_size, part_count = struct.unpack_from("<HHIH", hdr, 0)
    part_table_end = 0x40 + part_count * 0x50

    candidates = [
        ("hdr_2_64", jl_crc16(hdr[2:0x40])),
        ("hdr_2_32", jl_crc16(hdr[2:0x20])),
    ]
    if part_table_end <= len(ufw_raw):
        dec_parts = b"".join(
            jl_enc_stream(ufw_raw[0x40 + i * 0x50 : 0x40 + (i + 1) * 0x50], 0xFFFF)
            for i in range(part_count)
        )
        candidates.append(("hdr_2_64_plus_dec_parts", jl_crc16(hdr[2:0x40] + dec_parts)))
        candidates.append(("hdr_2_64_plus_enc_parts", jl_crc16(hdr[2:0x40] + ufw_raw[0x40:part_table_end])))

    for mode, val in candidates:
        if val == hdr_crc:
            return mode
    return "hdr_2_64"


def _compute_ufw_header_crc(hdr: bytes, dec_parts: bytes, enc_parts: bytes, mode: str) -> int:
    if mode == "hdr_2_32":
        return jl_crc16(hdr[2:0x20])
    if mode == "hdr_2_64_plus_dec_parts":
        return jl_crc16(hdr[2:0x40] + dec_parts)
    if mode == "hdr_2_64_plus_enc_parts":
        return jl_crc16(hdr[2:0x40] + enc_parts)
    return jl_crc16(hdr[2:0x40])


def build_jlfs_entry(
    orig_dec32: bytes | None,
    *,
    name: str,
    addr: int,
    length: int,
    data_crc: int,
    attr: int = 0x82,
    res: int = 0xFF,
    idx: int = 0,
    key: int = 0xFFFF,
) -> bytes:
    """Build and LFSR-encrypt a 32-byte JieLi JLFS directory entry with verified `hdr_crc`."""
    if orig_dec32 is not None and len(orig_dec32) == 32:
        buf = bytearray(orig_dec32)
        struct.pack_into("<HII", buf, 2, data_crc & 0xFFFF, addr & 0xFFFFFFFF, length & 0xFFFFFFFF)
    else:
        name_raw = name.encode("ascii")[:15]
        name_field = name_raw + b"\x00" + b"\xff" * (16 - len(name_raw) - 1)
        payload = struct.pack("<HIIBBH", data_crc & 0xFFFF, addr & 0xFFFFFFFF, length & 0xFFFFFFFF, attr, res, idx) + name_field
        buf = bytearray(b"\x00\x00" + payload)

    hdr_crc = jl_crc16(bytes(buf[2:]))
    struct.pack_into("<H", buf, 0, hdr_crc)
    return jl_enc_stream(bytes(buf), key)


def repack_flash_image(
    flash_raw: bytes,
    replacements: dict[str, bytes],
    sfc_key: int | None = None,
) -> tuple[bytes, dict]:
    """Replace SFC-encrypted file(s) (`app.bin`, `cfg_tool.bin`, ...) inside `flash.bin`.

    Preserves exact offsets, re-encrypts with the 32-byte SFC XOR cipher, updates JLFS `data_crc`,
    `length`, and `hdr_crc`, and self-verifies the repacked image before returning.
    """
    parsed = parse_flash_image(flash_raw, sfc_key=sfc_key)
    app_dir_off = parsed["app_dir_off"]
    key = parsed["sfc_key"]
    app_entries = parsed["app_entries"]

    by_name = {e["name"]: e for e in app_entries if e["name"] != "app_area_head"}
    missing = [n for n in replacements if n not in by_name]
    if missing:
        raise KeyError(f"File(s) not found in app_dir_head: {missing}. Available: {sorted(by_name)}")

    # Compute safe upper bound for each file (next file's start offset or end of flash_raw)
    sorted_by_addr = sorted(by_name.values(), key=lambda e: e["addr"])
    max_slot_for = {}
    for i, ent in enumerate(sorted_by_addr):
        f_start = app_dir_off + ent["addr"]
        if i + 1 < len(sorted_by_addr):
            f_end = app_dir_off + sorted_by_addr[i + 1]["addr"]
        else:
            f_end = len(flash_raw)
        max_slot_for[ent["name"]] = max(0, f_end - f_start)

    out = bytearray(flash_raw)
    summary = {"sfc_key": key, "app_dir_off": app_dir_off, "patched": {}}

    for name, new_bytes in replacements.items():
        ent = by_name[name]
        slot_max = max_slot_for[name]
        if len(new_bytes) > slot_max:
            raise ValueError(
                f"{name} replacement ({len(new_bytes):,} B) exceeds available slot ({slot_max:,} B) "
                f"before next partition/file."
            )

        f_off = app_dir_off + ent["addr"]
        orig_len = ent["len"]
        enc_new = sfc_xor_encrypt(new_bytes, ent["addr"], key)
        out[f_off : f_off + len(enc_new)] = enc_new

        # If replacement is shorter than original, fill trailing old bytes with 0xFF (erased NOR)
        if len(new_bytes) < orig_len:
            out[f_off + len(enc_new) : f_off + orig_len] = b"\xff" * (orig_len - len(new_bytes))

        # Rebuild the 32-byte JLFS entry in app_dir_head
        rel = ent["rel_dir_off"]
        entry_key = (key ^ (rel >> 2)) & 0xFFFF
        orig_dec32 = jl_enc_stream(bytes(flash_raw[app_dir_off + rel : app_dir_off + rel + 32]), entry_key)
        new_crc = jl_crc16(new_bytes)
        new_ent_enc = build_jlfs_entry(
            orig_dec32,
            name=name,
            addr=ent["addr"],
            length=len(new_bytes),
            data_crc=new_crc,
            key=entry_key,
        )
        out[app_dir_off + rel : app_dir_off + rel + 32] = new_ent_enc

        summary["patched"][name] = {
            "orig_len": orig_len,
            "new_len": len(new_bytes),
            "orig_crc": ent["data_crc"],
            "new_crc": new_crc,
            "flash_off": f_off,
        }

    # Strict round-trip verification
    repacked = bytes(out)
    verify = parse_flash_image(repacked, sfc_key=key)
    for name, expected in replacements.items():
        vf = verify["files"].get(name)
        if not vf or not vf["crc_ok"] or vf["bytes"] != expected:
            raise RuntimeError(f"Round-trip verification failed for {name} inside flash.bin!")

    return repacked, summary


def repack_ufw_container(
    ufw_raw: bytes,
    part_replacements: dict[str, bytes] | None = None,
    app_replacements: dict[str, bytes] | None = None,
    sfc_key: int | None = None,
) -> tuple[bytes, dict]:
    """Repack a JieLi `.ufw` OTA archive with modified part(s) and/or modified `app.bin` / `cfg_tool.bin`.

    Recomputes every modified part's CRC16, updates lengths/offsets if sizes change, and updates the
    64-byte UFW main header CRC16 using the exact CRC mode detected from the original `.ufw`.
    """
    part_replacements = dict(part_replacements or {})
    ufw = parse_ufw_container(ufw_raw)
    crc_mode = detect_ufw_header_crc_mode(ufw_raw)
    parts = ufw["parts"]
    part_names = {p["name"] for p in parts}

    flash_summary = None
    if app_replacements:
        flash_part = next((p for p in parts if p["name"] == "flash.bin"), None)
        if flash_part is None:
            raise KeyError("UFW container has no 'flash.bin' part to patch app files in.")
        orig_flash = ufw_raw[flash_part["offset"] : flash_part["offset"] + flash_part["length"]]
        new_flash, flash_summary = repack_flash_image(orig_flash, app_replacements, sfc_key=sfc_key)
        part_replacements["flash.bin"] = new_flash

    unknown = [n for n in part_replacements if n not in part_names]
    if unknown:
        raise KeyError(f"Part(s) not found in UFW: {unknown}. Available: {sorted(part_names)}")

    same_sizes = all(
        len(part_replacements[p["name"]]) == p["length"]
        for p in parts
        if p["name"] in part_replacements
    )

    out = bytearray(ufw_raw)
    new_offsets = {p["name"]: p["offset"] for p in parts}
    new_lengths = {p["name"]: p["length"] for p in parts}
    new_crcs = {p["name"]: p["data_crc"] for p in parts}

    if same_sizes:
        for p in parts:
            if p["name"] in part_replacements:
                blob = part_replacements[p["name"]]
                out[p["offset"] : p["offset"] + p["length"]] = blob
                new_crcs[p["name"]] = jl_crc16(blob)
    else:
        # Rebuild payload sequentially after part table, preserving original inter-part alignment
        part_table_end = 0x40 + ufw["part_count"] * 0x50
        first_off = min(p["offset"] for p in parts) if parts else part_table_end
        out = bytearray(ufw_raw[:first_off])
        for p in sorted(parts, key=lambda x: x["offset"]):
            blob = part_replacements.get(p["name"], ufw_raw[p["offset"] : p["offset"] + p["length"]])
            # Keep 16-byte alignment when shifting
            while len(out) % 16 != 0:
                out.append(0xFF)
            new_offsets[p["name"]] = len(out)
            new_lengths[p["name"]] = len(blob)
            new_crcs[p["name"]] = jl_crc16(blob)
            out.extend(blob)

    # Update all 80-byte part directory entries
    dec_parts_all = bytearray()
    enc_parts_all = bytearray()
    for idx, p in enumerate(parts):
        e_off = 0x40 + idx * 0x50
        ent = bytearray(jl_enc_stream(ufw_raw[e_off : e_off + 0x50], 0xFFFF))
        struct.pack_into("<H", ent, 4, new_crcs[p["name"]] & 0xFFFF)
        struct.pack_into("<II", ent, 8, new_offsets[p["name"]], new_lengths[p["name"]])
        dec_parts_all.extend(ent)
        enc_ent = jl_enc_stream(bytes(ent), 0xFFFF)
        enc_parts_all.extend(enc_ent)
        out[e_off : e_off + 0x50] = enc_ent

    # Update 64-byte UFW main header
    hdr = bytearray(jl_enc_stream(ufw_raw[:0x40], 0xFFFF))
    struct.pack_into("<I", hdr, 4, len(out))
    new_hdr_crc = _compute_ufw_header_crc(bytes(hdr), bytes(dec_parts_all), bytes(enc_parts_all), crc_mode)
    struct.pack_into("<H", hdr, 0, new_hdr_crc)
    out[:0x40] = jl_enc_stream(bytes(hdr), 0xFFFF)

    repacked = bytes(out)

    # Strict round-trip verification of UFW + every replaced part
    v_ufw = parse_ufw_container(repacked)
    if v_ufw["total_size"] != len(repacked):
        raise RuntimeError(f"UFW total_size mismatch: header={v_ufw['total_size']} actual={len(repacked)}")
    for vp in v_ufw["parts"]:
        if vp["name"] in part_replacements:
            blob = repacked[vp["offset"] : vp["offset"] + vp["length"]]
            if blob != part_replacements[vp["name"]] or jl_crc16(blob) != vp["data_crc"]:
                raise RuntimeError(f"UFW round-trip CRC mismatch on part {vp['name']}")

    return repacked, {
        "crc_mode": crc_mode,
        "total_size": len(repacked),
        "hdr_crc": new_hdr_crc,
        "parts_patched": sorted(part_replacements.keys()),
        "flash": flash_summary,
    }


def audit_ufw_security(ufw_raw: bytes, sfc_key: int | None = None) -> dict:
    """Inspect a `.ufw` archive for cryptographic signature checks vs CRC16-only verification."""
    ufw = parse_ufw_container(ufw_raw)
    crc_mode = detect_ufw_header_crc_mode(ufw_raw)

    sig_patterns = {
        "rsa_ecdsa_strings": re.compile(rb"RSA|ECDSA|ED25519|SHA256|SHA-256|PUBKEY|SIGNATURE|VERIFY_SIGN|SECURE_BOOT|AUTH_KEY", re.I),
        "asn1_der_seq": re.compile(rb"\x30\x82[\x01-\x05].\x02\x82\x01"),
        "write_protect": re.compile(rb"FLASH_WRITE_PROTECT\s*=\s*(YES|1|TRUE)", re.I),
    }

    findings = {}
    signature_hits = 0

    # Resolve SFC key from flash.bin first so SFC-encrypted UFW metadata parts
    # (uboot.version, isd_config.ini, v_ota.bin, farg.cfg, blimit.bin) can be
    # decrypted cleanly before CRC16 and signature checks.
    flash_part = next((p for p in ufw["parts"] if p["name"] == "flash.bin"), None)
    flash_info = None
    fp = None
    f_blob = b""
    if flash_part is not None:
        f_blob = ufw_raw[flash_part["offset"] : flash_part["offset"] + flash_part["length"]]
        try:
            fp = parse_flash_image(f_blob, sfc_key=sfc_key)
        except Exception as exc:
            flash_info = {"error": str(exc)}

    active_sfc_key = (
        fp["sfc_key"] if fp is not None else (sfc_key if sfc_key is not None else DEFAULT_SFC_KEY)
    )

    for p in ufw["parts"]:
        blob = ufw_raw[p["offset"] : p["offset"] + p["length"]]
        enc_len = p.get("encrypt_len", 0)
        is_sfc = enc_len > 0 and len(blob) > 0
        scan_blob = sfc_xor_decrypt(blob, p["offset"], active_sfc_key) if is_sfc else blob
        crc_ok = jl_crc16(scan_blob) == p["data_crc"]
        hits = {}
        for label, pat in sig_patterns.items():
            m = pat.findall(scan_blob)
            if m:
                hits[label] = sorted(set(x.decode("ascii", "replace") if isinstance(x, bytes) else str(x) for x in m[:8]))
                if label != "write_protect":
                    signature_hits += len(m)
        findings[p["name"]] = {
            "offset": p["offset"],
            "length": p["length"],
            "crc_ok": crc_ok,
            "sfc_encrypted": is_sfc,
            "flags": hits,
        }

    # Inspect decrypted flash.bin contents (uboot.boot, isd_config.ini, app.bin)
    if fp is not None:
        flash_info = {
            "sfc_key": f"0x{fp['sfc_key']:04x}",
            "root_files": [e["name"] for e in fp["root_entries"]],
            "app_files": {
                k: {"len": len(v["bytes"]), "crc_ok": v["crc_ok"]}
                for k, v in fp["files"].items()
            },
        }
        for e in fp["root_entries"]:
            if e["name"] in ("uboot.boot", "isd_config.ini") and e["addr"] + e["len"] <= len(f_blob):
                sub = f_blob[e["addr"] : e["addr"] + e["len"]]
                scan_sub = sub
                if e["name"] == "uboot.boot" and len(sub) > 16:
                    ub_hdr = jl_enc_stream(sub[:16], 0xFFFF)
                    ub_body = jl_enc_stream(sub[16:], 0xFFFF)
                    ub_len, ub_body_crc = struct.unpack_from("<H", ub_hdr, 2)[0], struct.unpack_from("<H", ub_hdr, 12)[0]
                    if ub_len == len(ub_body) and ub_body_crc == jl_crc16(ub_body):
                        scan_sub = ub_body
                        flash_info["uboot_crc_ok"] = True
                for label, pat in sig_patterns.items():
                    m = pat.findall(scan_sub)
                    if m:
                        findings[f"flash.bin/{e['name']}"] = {
                            "length": len(scan_sub),
                            "flags": {label: [x.decode("ascii", "replace") for x in m[:8]]},
                        }
                        if label != "write_protect":
                            signature_hits += len(m)

    verdict = "SIGNATURE_INDICATORS_FOUND" if signature_hits > 0 else "CRC16_ONLY_LIKELY"
    return {
        "chip": ufw["chip"],
        "version": f"0x{ufw['version']:04x}",
        "total_size": ufw["total_size"],
        "part_count": ufw["part_count"],
        "header_crc_mode": crc_mode,
        "verdict": verdict,
        "signature_hits": signature_hits,
        "parts": findings,
        "flash": flash_info,
    }


def _extract_app_from_ufw(ufw_raw: bytes, sfc_key: int | None = None) -> bytes:
    ufw = parse_ufw_container(ufw_raw)
    flash_part = next((p for p in ufw["parts"] if p["name"] == "flash.bin"), None)
    if not flash_part:
        raise RuntimeError("No flash.bin in UFW")
    f_blob = ufw_raw[flash_part["offset"] : flash_part["offset"] + flash_part["length"]]
    fp = parse_flash_image(f_blob, sfc_key=sfc_key)
    return fp["files"]["app.bin"]["bytes"]


def parse_app_tone_table(app_bytes: bytes, base_va: int = APP_ENTRY_VA) -> dict:
    """Locate `mnt/sdfile/res/tone/*` string pointers and mirrored tone tables inside `app.bin`."""
    prefix = b"mnt/sdfile/res/tone/"
    tones: dict[str, dict] = {}
    pos = 0
    while True:
        idx = app_bytes.find(prefix, pos)
        if idx < 0:
            break
        end = app_bytes.find(b"\x00", idx)
        if end < 0:
            break
        full = app_bytes[idx:end].decode("ascii", errors="replace")
        short = full[len(prefix) :].removesuffix(".*")
        va = base_va + idx
        va_bytes = struct.pack("<I", va)
        slots = []
        sp = 0
        while True:
            hit = app_bytes.find(va_bytes, sp)
            if hit < 0:
                break
            slots.append(hit)
            sp = hit + 4
        tones[short] = {"name": short, "path": full, "str_off": idx, "va": va, "slots": slots}
        pos = end + 1
    return tones


def swap_app_tone(app_bytes: bytes, source_name: str, target_name: str, base_va: int = APP_ENTRY_VA) -> tuple[bytes, int]:
    """Re-route every tone pointer slot pointing to `source_name` to point at `target_name` instead."""
    tones = parse_app_tone_table(app_bytes, base_va=base_va)
    src_key = source_name.removesuffix(".*")
    tgt_key = target_name.removesuffix(".*")
    if src_key not in tones:
        raise KeyError(f"Source tone {src_key!r} not found in app.bin. Available: {sorted(tones)}")
    if tgt_key not in tones:
        raise KeyError(f"Target tone {tgt_key!r} not found in app.bin. Available: {sorted(tones)}")

    src_slots = tones[src_key]["slots"]
    if not src_slots:
        raise RuntimeError(f"Tone {src_key!r} has no pointer-table slots to re-route")

    buf = bytearray(app_bytes)
    tgt_bytes = struct.pack("<I", tones[tgt_key]["va"])
    for off in src_slots:
        buf[off : off + 4] = tgt_bytes
    return bytes(buf), len(src_slots)


def main() -> int:
    ap = argparse.ArgumentParser(description="Haylou Watch 4S (JL701N) UFW / JLFS / SFC Repacker & Security Auditor")
    sub = ap.add_subparsers(dest="cmd", required=True)

    p_audit = sub.add_parser("audit", help="Audit .ufw bootloader/OTA parts for signature checks & CRC16 integrity")
    p_audit.add_argument("ufw", help="Path to stock .ufw file")
    p_audit.add_argument("--sfc-key", type=lambda x: int(x, 0), default=None)

    p_repack = sub.add_parser("repack", help="Repack .ufw with modified app.bin and/or cfg_tool.bin")
    p_repack.add_argument("ufw", help="Path to stock .ufw file")
    p_repack.add_argument("--app", default="", help="Path to modified decrypted app.bin")
    p_repack.add_argument("--cfg", default="", help="Path to modified decrypted cfg_tool.bin")
    p_repack.add_argument("--out", "-o", required=True, help="Output repacked .ufw path")
    p_repack.add_argument("--sfc-key", type=lambda x: int(x, 0), default=None)

    p_str = sub.add_parser("patch-string", help="Safely patch an equal-length ASCII string inside app.bin and repack .ufw")
    p_str.add_argument("ufw", help="Path to stock .ufw file")
    p_str.add_argument("--find", required=True, help="Exact ASCII string to find in decrypted app.bin")
    p_str.add_argument("--replace", required=True, help="Replacement ASCII string (must be <= find length, null-padded)")
    p_str.add_argument("--out", "-o", required=True, help="Output repacked .ufw path")
    p_str.add_argument("--sfc-key", type=lambda x: int(x, 0), default=None)

    p_tones = sub.add_parser("list-tones", help="List built-in tone table entries & pointer slots inside app.bin")
    p_tones.add_argument("ufw", help="Path to stock .ufw file")
    p_tones.add_argument("--sfc-key", type=lambda x: int(x, 0), default=None)

    p_swap_tone = sub.add_parser("swap-tone", help="Re-route a watch tone slot (e.g. alarm -> Beep_Alarm) in app.bin and repack .ufw")
    p_swap_tone.add_argument("ufw", help="Path to stock .ufw file")
    p_swap_tone.add_argument("--from", dest="src_tone", required=True, help="Tone name to replace (e.g. alarm, msg, ring, find)")
    p_swap_tone.add_argument("--to", dest="tgt_tone", required=True, help="Target built-in tone (e.g. Beep_Alarm, Azan_Alarm, wooden_fish, beads)")
    p_swap_tone.add_argument("--out", "-o", required=True, help="Output repacked .ufw path")
    p_swap_tone.add_argument("--sfc-key", type=lambda x: int(x, 0), default=None)

    args = ap.parse_args()
    with open(args.ufw, "rb") as f:
        raw = f.read()

    if args.cmd == "audit":
        res = audit_ufw_security(raw, sfc_key=args.sfc_key)
        print(f"UFW Chip={res['chip']} ver={res['version']} size={res['total_size']:,} B parts={res['part_count']}")
        print(f"Header CRC16 mode : {res['header_crc_mode']}")
        print(f"Security verdict  : {res['verdict']} (signature_hits={res['signature_hits']})")
        for pname, pinfo in res["parts"].items():
            flags = pinfo.get("flags") or {}
            sfc_tag = " sfc=True" if pinfo.get("sfc_encrypted") else ""
            print(f"  - {pname:22s} len={pinfo['length']:>9,d} crc_ok={pinfo.get('crc_ok', '-')}{sfc_tag} flags={flags or 'none'}")
        if res["flash"]:
            print(f"Flash.bin         : {res['flash']}")
        return 0

    if args.cmd == "repack":
        app_reps = {}
        if args.app:
            with open(args.app, "rb") as f:
                app_reps["app.bin"] = f.read()
        if args.cfg:
            with open(args.cfg, "rb") as f:
                app_reps["cfg_tool.bin"] = f.read()
        if not app_reps:
            ap.error("Provide at least --app or --cfg")
        repacked, info = repack_ufw_container(raw, app_replacements=app_reps, sfc_key=args.sfc_key)
        with open(args.out, "wb") as f:
            f.write(repacked)
        print(f"[+] Wrote verified repacked UFW -> {args.out} ({len(repacked):,} B, hdr_crc=0x{info['hdr_crc']:04x})")
        print(f"    Details: {info}")
        return 0

    if args.cmd == "patch-string":
        find_b = args.find.encode("ascii")
        rep_b = args.replace.encode("ascii")
        if len(rep_b) > len(find_b):
            ap.error(f"Replacement ({len(rep_b)} B) cannot be longer than target ({len(find_b)} B)")
        rep_padded = rep_b + b"\x00" * (len(find_b) - len(rep_b))
        app_bytes = _extract_app_from_ufw(raw, sfc_key=args.sfc_key)
        # Match whole NUL-terminated strings only. A raw substring replace would also rewrite
        # longer labels containing the text and any matching bytes inside code or tables.
        hits = []
        pos = app_bytes.find(b"\x00" + find_b + b"\x00")
        while pos >= 0:
            hits.append(pos + 1)
            pos = app_bytes.find(b"\x00" + find_b + b"\x00", pos + 1)
        count = len(hits)
        if count == 0:
            raise RuntimeError(
                f"No whole string {args.find!r} in decrypted app.bin (it may only exist inside a longer "
                "string; check with scripts/fw_string_table.py --find)"
            )
        patched_app = bytearray(app_bytes)
        for start in hits:
            patched_app[start : start + len(find_b)] = rep_padded
        patched_app = bytes(patched_app)
        repacked, info = repack_ufw_container(raw, app_replacements={"app.bin": patched_app}, sfc_key=args.sfc_key)
        with open(args.out, "wb") as f:
            f.write(repacked)
        print(f"[+] Patched {count} occurrence(s) of {args.find!r} -> {args.replace!r} in app.bin")
        print(f"[+] Wrote verified repacked UFW -> {args.out} ({len(repacked):,} B, hdr_crc=0x{info['hdr_crc']:04x})")
        return 0

    if args.cmd == "list-tones":
        app_bytes = _extract_app_from_ufw(raw, sfc_key=args.sfc_key)
        tones = parse_app_tone_table(app_bytes)
        print(f"Found {len(tones)} built-in tone entries in app.bin:")
        for name, tinfo in sorted(tones.items()):
            slots = [f"0x{s:06x}" for s in tinfo["slots"]]
            print(f"  {name:14s} va=0x{tinfo['va']:08x} slots={slots} ({tinfo['path']})")
        return 0

    if args.cmd == "swap-tone":
        app_bytes = _extract_app_from_ufw(raw, sfc_key=args.sfc_key)
        patched_app, count = swap_app_tone(app_bytes, args.src_tone, args.tgt_tone)
        repacked, info = repack_ufw_container(raw, app_replacements={"app.bin": patched_app}, sfc_key=args.sfc_key)
        with open(args.out, "wb") as f:
            f.write(repacked)
        print(f"[+] Re-routed {count} tone pointer slot(s) from {args.src_tone!r} -> {args.tgt_tone!r}")
        print(f"[+] Wrote verified offline UFW -> {args.out} ({len(repacked):,} B, hdr_crc=0x{info['hdr_crc']:04x})")
        return 0

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
