"""Map the localized UI string table inside a decrypted Watch 4S `app.bin` (read-only).

The watch UI references every on-screen label through rows of 26 pointers, one per
language, English first. This tool finds those rows and reports, for each one, where the
English text lives and how many bytes an in-place edit may use. It never writes to
`app.bin`; editing is done separately with `jieli_fw_repacker.py patch-string`.

Usage:
    python scripts/fw_string_table.py firmware_work/unpacked/app.bin --csv strings.csv
    python scripts/fw_string_table.py firmware_work/unpacked/app.bin --find "Total Steps"
"""

from __future__ import annotations

import argparse
import csv
import struct
import sys
from collections import Counter

APP_BASE_VA = 0x06000120
ROW_LEN = 26
LANGS = [
    "en", "zh_Hans", "ja", "ko", "de", "fr", "es", "ar", "ru", "zh_Hant", "uk", "it", "pt",
    "nl", "pl", "hu", "cs", "sk", "ms", "th", "tr", "vi", "he", "id", "fa", "bn",
]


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
    (1, "㐀", "鿿"),   # zh_Hans: CJK
    (3, "가", "힯"),   # ko: Hangul
    (7, "؀", "ۿ"),   # ar: Arabic
    (8, "Ѐ", "ӿ"),   # ru: Cyrillic
    (19, "฀", "๿"),  # th: Thai
    (22, "֐", "׿"),  # he: Hebrew
    (25, "ঀ", "৿"),  # bn: Bengali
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
        # English first, and enough language columns written in their expected script.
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
        rows.append({
            "row": len(rows),
            "table_off": i * 4,
            "en_file_off": en_off,
            "en": text,
            "en_bytes": len(text.encode("utf-8")),
            # Other pointer slots sharing this exact string: an in-place edit changes all of them.
            "en_shared_refs": refcount[en_va],
            "suffix_of_other_string": en_off > 0 and app[en_off - 1] != 0,
            "langs": {LANGS[k]: vals[i + k] for k in range(ROW_LEN)},
        })
    return rows


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("app_bin", help="Decrypted app.bin from jieli_fw_unpacker.py")
    ap.add_argument("--csv", help="Write every row (all 26 languages) to this CSV")
    ap.add_argument("--find", help="Show rows whose English text contains this (case-insensitive)")
    args = ap.parse_args()

    app = open(args.app_bin, "rb").read()
    rows = find_rows(app)
    shared = sum(1 for r in rows if r["en_shared_refs"] > 1)
    suffix = sum(1 for r in rows if r["suffix_of_other_string"])
    print(f"[*] {len(rows)} localized UI rows x {ROW_LEN} languages")
    print(f"    English entries reused by >1 pointer: {shared}; stored as a suffix of a longer string: {suffix}")

    if args.find:
        needle = args.find.lower()
        for r in rows:
            if needle in r["en"].lower():
                print(f"  row {r['row']:4d} table@{r['table_off']:#x} en@{r['en_file_off']:#x} "
                      f"bytes={r['en_bytes']} refs={r['en_shared_refs']} "
                      f"suffix={r['suffix_of_other_string']} {r['en']!r}")

    if args.csv:
        with open(args.csv, "w", newline="", encoding="utf-8") as f:
            w = csv.writer(f)
            w.writerow(["row", "table_off", "en_file_off", "en_bytes", "en_shared_refs",
                        "suffix_of_other_string", *LANGS])
            for r in rows:
                w.writerow([r["row"], hex(r["table_off"]), hex(r["en_file_off"]), r["en_bytes"],
                            r["en_shared_refs"], r["suffix_of_other_string"],
                            *(r["langs"][k] for k in LANGS)])
        print(f"[+] wrote {args.csv}")
    return 0


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    sys.exit(main())
