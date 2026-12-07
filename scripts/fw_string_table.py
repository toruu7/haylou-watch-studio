"""Map, audit, and dry-run-plan localized UI string table edits in Watch 4S `app.bin`.

The watch UI references every on-screen label through rows of 26 `u32` pointers, one per
language, English first. This tool finds those 412 rows, audits edit safety and vendor
translation anomalies, and validates JSON localization edit plans offline — refusing any
suffix-aliased string, byte-length overflow, or unacknowledged shared-pointer edit.

By default this tool is 100% read-only and never writes `app.bin`.

Usage:
    python scripts/fw_string_table.py firmware_work/unpacked/app.bin --audit
    python scripts/fw_string_table.py firmware_work/unpacked/app.bin --csv strings.csv
    python scripts/fw_string_table.py firmware_work/unpacked/app.bin --find "HIIP"
    python scripts/fw_string_table.py firmware_work/unpacked/app.bin --plan edits.json
"""

from __future__ import annotations

import argparse
import csv
import json
import struct
import sys
from collections import Counter
from pathlib import Path

APP_BASE_VA = 0x06000120
ROW_LEN = 26
LANGS = [
    "en", "zh_Hans", "ja", "ko", "de", "fr", "es", "ar", "ru", "zh_Hant", "uk", "it", "pt",
    "nl", "pl", "hu", "cs", "sk", "ms", "th", "tr", "vi", "he", "id", "fa", "bn",
]
LANG_TO_IDX = {lang: i for i, lang in enumerate(LANGS)}
NON_LATIN_LANGS = ("zh_Hans", "ja", "ko", "ar", "ru", "zh_Hant", "uk", "th", "he", "fa", "bn")


def _string_at(app: bytes, va: int) -> str | None:
    off = va - APP_BASE_VA
    if not 0 <= off < len(app):
        return None
    end = app.find(b"\0", off, off + 600)
    if end < off:
        return None
    try:
        return app[off:end].decode("utf-8")
    except UnicodeDecodeError:
        return None


# Columns whose script is unambiguous: (column index, lowest code point, highest code point).
_SCRIPT_COLS = [
    (1, "\u3400", "\u9fff"),   # zh_Hans: CJK
    (3, "\uac00", "\ud7af"),   # ko: Hangul
    (7, "\u0600", "\u06ff"),   # ar: Arabic
    (8, "\u0400", "\u04ff"),   # ru: Cyrillic
    (19, "\u0e00", "\u0e7f"),  # th: Thai
    (22, "\u0590", "\u05ff"),  # he: Hebrew
    (25, "\u0980", "\u09ff"),  # bn: Bengali
]
MIN_SCRIPT_HITS = 4


def _script_hits(row: list[str]) -> int:
    return sum(1 for k, lo, hi in _SCRIPT_COLS if any(lo <= c <= hi for c in row[k]))


def find_rows(app: bytes) -> list[dict]:
    words = [w for (w,) in struct.iter_unpack("<I", app[: len(app) // 4 * 4])]
    refcount = Counter(words)
    vals = [_string_at(app, w) for w in words]

    def row_ok(i: int) -> bool:
        row = vals[i : i + ROW_LEN]
        if len(row) < ROW_LEN or any(v is None for v in row):
            return False
        return row[0] != "" and row[0].isascii() and _script_hits(row) >= MIN_SCRIPT_HITS

    starts: list[int] = []
    i = 0
    while i <= len(vals) - ROW_LEN:
        if row_ok(i):
            starts.append(i)
            i += ROW_LEN  # rows never overlap
        else:
            i += 1

    rows = []
    for i in starts:
        en_va = words[i]
        en_off = en_va - APP_BASE_VA
        text = vals[i]
        lang_vas = {LANGS[k]: words[i + k] for k in range(ROW_LEN)}
        rows.append({
            "row": len(rows),
            "table_off": i * 4,
            "en_file_off": en_off,
            "en": text,
            "en_bytes": len(text.encode("utf-8")),
            "en_shared_refs": refcount[en_va],
            "suffix_of_other_string": en_off > 0 and app[en_off - 1] != 0,
            "langs": {LANGS[k]: vals[i + k] for k in range(ROW_LEN)},
            "lang_vas": lang_vas,
            "lang_refs": {LANGS[k]: refcount[words[i + k]] for k in range(ROW_LEN)},
        })
    return rows


def cell_safety_info(app: bytes, row: dict, lang: str) -> dict:
    """Return exact byte offset, capacity, refcount, suffix flag, and safety tier for one cell."""
    if lang not in LANG_TO_IDX:
        raise ValueError(f"Unknown language column: {lang!r}")
    va = row["lang_vas"][lang]
    off = va - APP_BASE_VA
    text = row["langs"][lang]
    byte_len = len(text.encode("utf-8"))
    refs = row["lang_refs"][lang]
    is_suffix = off > 0 and app[off - 1] != 0
    if is_suffix:
        tier = "BLOCKED_SUFFIX"
    elif refs > 1:
        tier = "SHARED_WARN"
    else:
        tier = "SAFE_UNIQUE"
    return {
        "row": row["row"],
        "lang": lang,
        "text": text,
        "file_off": off,
        "byte_len": byte_len,
        "shared_refs": refs,
        "suffix_of_other_string": is_suffix,
        "safety_tier": tier,
    }


def audit_rows(app: bytes, rows: list[dict]) -> dict:
    """Audit all detected rows for edit-safety distribution and vendor localization anomalies."""
    tiers = Counter()
    untranslated: dict[str, list[dict]] = {lang: [] for lang in NON_LATIN_LANGS}
    en_spacing_anomalies: list[dict] = []
    suffix_aliases: list[dict] = []

    for r in rows:
        info = cell_safety_info(app, r, "en")
        tiers[info["safety_tier"]] += 1
        if info["suffix_of_other_string"]:
            # Walk back to find the parent string it shares a tail with
            p = info["file_off"]
            while p > 0 and app[p - 1] != 0:
                p -= 1
            parent_end = app.find(b"\0", p, p + 200)
            parent = app[p:parent_end].decode("utf-8", errors="replace") if parent_end > p else ""
            suffix_aliases.append({
                "row": r["row"],
                "en": r["en"],
                "parent_string": parent,
            })

        en = r["en"]
        if "  " in en or en.startswith(" ") or en.endswith(" "):
            en_spacing_anomalies.append({"row": r["row"], "en": en})

        for lang in NON_LATIN_LANGS:
            val = r["langs"][lang]
            if len(en) >= 4 and val.isascii() and any(c.isalpha() for c in val):
                untranslated[lang].append({"row": r["row"], "en": en, lang: val})

    return {
        "total_rows": len(rows),
        "safety_tiers": {
            "SAFE_UNIQUE": tiers["SAFE_UNIQUE"],
            "SHARED_WARN": tiers["SHARED_WARN"],
            "BLOCKED_SUFFIX": tiers["BLOCKED_SUFFIX"],
        },
        "suffix_aliases": suffix_aliases,
        "en_spacing_anomalies": en_spacing_anomalies,
        "untranslated_non_latin": {k: v for k, v in untranslated.items() if v},
    }


def plan_localization_edits(app: bytes, rows: list[dict], edits: list[dict]) -> list[dict]:
    """Validate a list of localization edits strictly offline without modifying `app`.

    Each edit item accepts:
      - `row` (int) OR `en` (exact English string match, must be unique if used)
      - `lang` (str, defaults to `"en"`)
      - `replace` (str, UTF-8 byte length must be <= original byte length)
      - `allow_shared` (bool, optional, required when `shared_refs > 1`)
    """
    plan: list[dict] = []
    seen_offsets: set[int] = set()

    for idx, req in enumerate(edits):
        lang = req.get("lang", "en")
        replacement = req.get("replace")
        allow_shared = bool(req.get("allow_shared", False))

        def reject(reason: str, extra: dict | None = None) -> dict:
            out = {"index": idx, "status": "REJECTED", "reason": reason, "lang": lang}
            if extra:
                out.update(extra)
            return out

        if not isinstance(replacement, str) or "\x00" in replacement:
            plan.append(reject("Replacement must be a non-NUL string"))
            continue
        if lang not in LANG_TO_IDX:
            plan.append(reject(f"Unknown language column {lang!r}"))
            continue

        target_row = None
        if "row" in req:
            r_idx = req["row"]
            if not isinstance(r_idx, int) or not (0 <= r_idx < len(rows)):
                plan.append(reject(f"Row index {r_idx!r} out of range (0..{len(rows) - 1})"))
                continue
            target_row = rows[r_idx]
        elif "en" in req:
            matches = [r for r in rows if r["en"] == req["en"]]
            if len(matches) == 0:
                plan.append(reject(f"No row with exact English label {req['en']!r}"))
                continue
            if len(matches) > 1:
                plan.append(reject(f"Ambiguous English label {req['en']!r} matches rows {[m['row'] for m in matches]}; specify 'row'"))
                continue
            target_row = matches[0]
        else:
            plan.append(reject("Edit must specify either 'row' or 'en'"))
            continue

        info = cell_safety_info(app, target_row, lang)
        old_bytes = info["text"].encode("utf-8")
        new_bytes_raw = replacement.encode("utf-8")

        if info["suffix_of_other_string"]:
            plan.append(reject(
                "BLOCKED_SUFFIX: string is stored as the suffix tail of a longer string",
                {"row": info["row"], "file_off": hex(info["file_off"]), "old": info["text"]},
            ))
            continue
        if info["shared_refs"] > 1 and not allow_shared:
            plan.append(reject(
                f"SHARED_WARN: pointer is referenced {info['shared_refs']} times; set allow_shared=true to acknowledge",
                {"row": info["row"], "file_off": hex(info["file_off"]), "old": info["text"], "shared_refs": info["shared_refs"]},
            ))
            continue
        if len(new_bytes_raw) > len(old_bytes):
            plan.append(reject(
                f"UTF-8 byte length {len(new_bytes_raw)} exceeds in-place capacity {len(old_bytes)}",
                {"row": info["row"], "file_off": hex(info["file_off"]), "old": info["text"]},
            ))
            continue
        if info["file_off"] in seen_offsets:
            plan.append(reject(
                f"Duplicate edit targeting the same string offset {hex(info['file_off'])}",
                {"row": info["row"], "file_off": hex(info["file_off"])},
            ))
            continue

        seen_offsets.add(info["file_off"])
        padded = new_bytes_raw + b"\x00" * (len(old_bytes) - len(new_bytes_raw))
        plan.append({
            "index": idx,
            "status": "OK",
            "row": info["row"],
            "lang": lang,
            "safety_tier": info["safety_tier"],
            "shared_refs": info["shared_refs"],
            "file_off": info["file_off"],
            "old": info["text"],
            "replace": replacement,
            "byte_capacity": len(old_bytes),
            "new_bytes_len": len(new_bytes_raw),
            "padded_hex": padded.hex(),
        })

    return plan


def apply_localization_plan(app: bytes, plan: list[dict]) -> bytes:
    """Apply a validated localization plan in memory (refuses if any entry is REJECTED)."""
    rejected = [p for p in plan if p.get("status") != "OK"]
    if rejected:
        reasons = "; ".join(f"#{r['index']}: {r.get('reason')}" for r in rejected)
        raise ValueError(f"Refusing to apply plan with {len(rejected)} rejected edit(s): {reasons}")

    buf = bytearray(app)
    for item in plan:
        off = item["file_off"]
        cap = item["byte_capacity"]
        old_expected = item["old"].encode("utf-8")
        if bytes(buf[off : off + cap]) != old_expected or buf[off + cap] != 0:
            raise ValueError(f"Mismatch at {hex(off)}: expected NUL-terminated {item['old']!r}")
        if off > 0 and buf[off - 1] != 0:
            raise ValueError(f"Safety check failed at {hex(off)}: byte before string is non-NUL")
        new_bytes = bytes.fromhex(item["padded_hex"])
        assert len(new_bytes) == cap
        buf[off : off + cap] = new_bytes

    assert len(buf) == len(app)
    return bytes(buf)


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("app_bin", help="Decrypted app.bin from jieli_fw_unpacker.py")
    ap.add_argument("--csv", help="Write every row (all 26 languages) to this CSV")
    ap.add_argument("--find", help="Show rows whose English text contains this (case-insensitive)")
    ap.add_argument("--audit", action="store_true", help="Print edit-safety and translation anomaly audit")
    ap.add_argument("--plan", help="Validate a JSON list of localization edits (dry-run only)")
    args = ap.parse_args()

    app = Path(args.app_bin).read_bytes()
    rows = find_rows(app)
    shared = sum(1 for r in rows if r["en_shared_refs"] > 1)
    suffix = sum(1 for r in rows if r["suffix_of_other_string"])
    print(f"[*] {len(rows)} localized UI rows x {ROW_LEN} languages")
    print(f"    English entries reused by >1 pointer: {shared}; stored as a suffix of a longer string: {suffix}")

    if args.audit:
        rep = audit_rows(app, rows)
        t = rep["safety_tiers"]
        print(f"[*] Safety tiers (en): SAFE_UNIQUE={t['SAFE_UNIQUE']}  SHARED_WARN={t['SHARED_WARN']}  BLOCKED_SUFFIX={t['BLOCKED_SUFFIX']}")
        print(f"[*] English spacing/padding anomalies: {len(rep['en_spacing_anomalies'])}")
        print("[*] Suffix-aliased English entries (sample):")
        for item in rep["suffix_aliases"][:10]:
            print(f"    row {item['row']:3d}: {item['en']!r}  <-- suffix of {item['parent_string']!r}")
        print("[*] Untranslated ASCII fallbacks in non-Latin columns:")
        for lang, items in rep["untranslated_non_latin"].items():
            preview = ", ".join(f"row {x['row']}:{x['en']!r}" for x in items[:3])
            print(f"    {lang:8s}: {len(items):2d} ({preview})")

    if args.find:
        needle = args.find.lower()
        for r in rows:
            if needle in r["en"].lower():
                print(
                    f"  row {r['row']:4d} table@{r['table_off']:#x} en@{r['en_file_off']:#x} "
                    f"bytes={r['en_bytes']} refs={r['en_shared_refs']} "
                    f"suffix={r['suffix_of_other_string']} {r['en']!r}"
                )

    if args.plan:
        edits = json.loads(Path(args.plan).read_text(encoding="utf-8"))
        plan = plan_localization_edits(app, rows, edits)
        ok_cnt = sum(1 for p in plan if p["status"] == "OK")
        bad_cnt = len(plan) - ok_cnt
        print(f"[*] Plan validation (dry-run): {ok_cnt} OK, {bad_cnt} REJECTED")
        for p in plan:
            if p["status"] == "OK":
                print(
                    f"    [OK]       #{p['index']} row {p['row']} [{p['lang']}] @{hex(p['file_off'])} "
                    f"{p['old']!r} -> {p['replace']!r} ({p['new_bytes_len']}/{p['byte_capacity']} B, {p['safety_tier']})"
                )
            else:
                print(f"    [REJECTED] #{p['index']} [{p['lang']}] {p['reason']}")
        if bad_cnt:
            return 1

    if args.csv:
        with open(args.csv, "w", newline="", encoding="utf-8") as f:
            w = csv.writer(f)
            w.writerow(["row", "table_off", "en_file_off", "en_bytes", "en_shared_refs", "suffix_of_other_string", *LANGS])
            for r in rows:
                w.writerow([
                    r["row"], hex(r["table_off"]), hex(r["en_file_off"]), r["en_bytes"],
                    r["en_shared_refs"], r["suffix_of_other_string"],
                    *(r["langs"][k] for k in LANGS),
                ])
        print(f"[+] wrote {args.csv}")
    return 0


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    sys.exit(main())
