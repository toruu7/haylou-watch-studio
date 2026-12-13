"""
Haylou RS5 (LS19) — Native 410x502 Watchface Compiler, Renderer & Binary Validator

Reverse-engineered and bit-verified against 151 official Haylou RS5 (LS19001)
cloud watchface `.bin` binaries (and full 32-binary sprite decode verification):
  - Display: 410 x 502 AMOLED rounded rectangle (squircle corner radius ~98 px)
  - 24-byte header: `<IIIHHBBBBB3B`
      dial_id (u32), payload_size (u32 = len - 24), crc32 (u32 = zlib.crc32(raw[24:])),
      width=410 (u16), height=502 (u16), version=1 (u8), dial_type=1 (u8),
      reserved=0xFF (u8), compress_mode=2 (u8), element_count (u8), pad=FF FF FF
  - Element table: element_count x 24-byte descriptors `<HHIHHHHII`
      (etype, w, data_off, h, x, y, align_or_interval, frame_count, extra)
      followed by a mandatory 2-byte `0x00 0x00` gap before the first sprite.
  - Compression (`compress_mode = 2`):
      * All non-hand sprites use row-indexed RGB565 RLE (BIG-ENDIAN RGB565):
        [blob_size: u32][row_offs: h x u32][row tokens...]
        where each row token is `[P: u8, R: u8, px_0..px_{P-1}: P x u16 BE]`
        meaning emit each of the P pixels repeated R times (`P * R` pixels).
      * Analog hands (`0x01` Hour, `0x02` Min, `0x03` Sec) are stored as RAW
        big-endian RGB565 (`w * h * 2` bytes), centered at `(205, 251)`, with
        `extra = (w << 24) | (pivot_y << 16) | (h << 8)` (all u8: <= 255).
      * Chroma-key transparency: `0x0000` (pure black) is transparent on foreground
        sprites & hands; `0x0A` (Preview) and `0x11` (Background) are opaque 410x502.
  - Digit glyph order (`cnt = 14`): exact ASCII 0x2D..0x3A `"-./0123456789:"`.
  - Weekday order (`cnt = 14`): 7 CN (Sun..Sat) + 7 EN (SUN..SAT).
"""

from __future__ import annotations

import argparse
import hashlib
import math
import os
import struct
import sys
import zlib
from PIL import Image, ImageDraw, ImageFilter, ImageFont

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
if SCRIPT_DIR not in sys.path:
    sys.path.insert(0, SCRIPT_DIR)

RS5_W = 410
RS5_H = 502
RS5_CX = RS5_W // 2  # 205
RS5_CY = RS5_H // 2  # 251
RS5_CORNER_RADIUS = 98
RS5_MAX_BIN_BYTES = 1_040_000  # Official LS19001 cloud dials range 129 KB .. 1,042,858 B
RS5_GLYPH_CHARS = "-./0123456789:"
RS5_WEEKDAYS_EN = ("SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT")
RS5_WEEKDAYS_CN = ("周日", "周一", "周二", "周三", "周四", "周五", "周六")

# Verified Haylou RS5 (LS19) element opcodes (proven across 151 official LS19001 bins)
RS5_OP_HAND_HOUR = 0x01
RS5_OP_HAND_MIN = 0x02
RS5_OP_HAND_SEC = 0x03
RS5_OP_HOUR = 0x04
RS5_OP_MIN = 0x05
RS5_OP_SEC = 0x06
RS5_OP_BATTERY_ICON = 0x08
RS5_OP_BLUETOOTH = 0x09
RS5_OP_PREVIEW = 0x0A
RS5_OP_MONTH = 0x0B
RS5_OP_DAY = 0x0D
RS5_OP_DATE_SEP = 0x0E
RS5_OP_WEEKDAY = 0x0F
RS5_OP_AMPM = 0x10
RS5_OP_BACKGROUND = 0x11
RS5_OP_HR_GAUGE = 0x12
RS5_OP_HEART_RATE = 0x13
RS5_OP_WEATHER_ICON = 0x14
RS5_OP_TEMPERATURE = 0x15
RS5_OP_TEMP_UNIT = 0x16
RS5_OP_BPM_LABEL = 0x17
RS5_OP_ANIM_SPRITE = 0x18
RS5_OP_STEPS = 0x19
RS5_OP_STEPS_LABEL = 0x1A
RS5_OP_YEAR = 0x1B
RS5_OP_CALORIES = 0x1E
RS5_OP_KCAL_LABEL = 0x1F
RS5_OP_STEPS_PROGRESS = 0x20
RS5_OP_BATTERY_PCT = 0x21
RS5_OP_PERCENT_SIGN = 0x22
RS5_OP_DISTANCE = 0x2F
RS5_OP_DIST_UNIT = 0x30
RS5_OP_TIME_COLON = 0x31
RS5_OP_KCAL_PROGRESS = 0x47

RS5_OPCODE_NAMES = {
    0x01: "Hand:Hour",
    0x02: "Hand:Min",
    0x03: "Hand:Sec",
    0x04: "Clock:Hour",
    0x05: "Clock:Min",
    0x06: "Clock:Sec",
    0x08: "Battery:Icon",
    0x09: "Bluetooth",
    0x0A: "Preview",
    0x0B: "Date:Month",
    0x0C: "Date:MonthName",
    0x0D: "Date:Day",
    0x0E: "Date:Sep",
    0x0F: "Weekday",
    0x10: "AM/PM",
    0x11: "Background",
    0x12: "HR:Gauge",
    0x13: "HeartRate",
    0x14: "Weather:Icon",
    0x15: "Weather:Temp",
    0x16: "Weather:Unit",
    0x17: "Label:BPM",
    0x18: "AnimSprite",
    0x19: "Steps",
    0x1A: "Label:Steps",
    0x1B: "Date:Year",
    0x1E: "Calories",
    0x1F: "Label:Kcal",
    0x20: "Steps:Progress",
    0x21: "Battery:Pct",
    0x22: "PercentSign",
    0x2F: "Distance",
    0x30: "Dist:Unit",
    0x31: "Time:Colon",
    0x47: "Kcal:Progress",
}

# Raw RGB565 opcodes even inside compress_mode == 2
RS5_RAW_HAND_OPS = (RS5_OP_HAND_HOUR, RS5_OP_HAND_MIN, RS5_OP_HAND_SEC)
RS5_RAW_SPECIAL_OPS = tuple(range(0x23, 0x2F))


# --------------------------------------------------------------------------- #
# RGB565 & Row-Indexed RLE Codec (Bit-Exact Verified)
# --------------------------------------------------------------------------- #

def _rgb_to_rgb565_u16(r: int, g: int, b: int) -> int:
    return ((r & 0xF8) << 8) | ((g & 0xFC) << 3) | (b >> 3)


def _rgb565_u16_to_rgb(val: int) -> tuple[int, int, int]:
    return (
        ((val >> 11) & 0x1F) * 255 // 31,
        ((val >> 5) & 0x3F) * 255 // 63,
        (val & 0x1F) * 255 // 31,
    )


def _rgba_to_rgb565_rows(img: Image.Image, transparent_black: bool = True) -> list[list[int]]:
    """Convert a PIL image to rows of 16-bit RGB565 integers.

    When transparent_black=True (for overlay glyphs, icons, hands):
      - alpha < 96 -> 0x0000 (RS5 chroma-key transparent)
      - visible pixel that rounds to 0x0000 -> clamped to 0x0821 so intentional dark
        outlines never punch accidental transparent holes.
    When transparent_black=False (for opaque 410x502 background & preview):
      - composited over pure black #000000 so true OLED black stays 0x0000.
    """
    rgba = img.convert("RGBA")
    w, h = rgba.size
    if not transparent_black:
        base = Image.new("RGBA", (w, h), (0, 0, 0, 255))
        rgba = Image.alpha_composite(base, rgba)
    px = rgba.load()
    rows: list[list[int]] = []
    for y in range(h):
        row = [0] * w
        if transparent_black:
            for x in range(w):
                r, g, b, a = px[x, y]
                if a < 96:
                    row[x] = 0
                else:
                    v = ((r & 0xF8) << 8) | ((g & 0xFC) << 3) | (b >> 3)
                    row[x] = 0x0821 if v == 0 else v
        else:
            for x in range(w):
                r, g, b, _ = px[x, y]
                row[x] = ((r & 0xF8) << 8) | ((g & 0xFC) << 3) | (b >> 3)
        rows.append(row)
    return rows


def encode_rs5_raw_rgb565(img: Image.Image, transparent_black: bool = True) -> bytes:
    """Encode an image as raw big-endian RGB565 (used by RS5 analog hands 0x01/0x02/0x03)."""
    rows = _rgba_to_rgb565_rows(img, transparent_black=transparent_black)
    out = bytearray()
    for row in rows:
        for v in row:
            out.append((v >> 8) & 0xFF)
            out.append(v & 0xFF)
    return bytes(out)


def decode_rs5_raw_rgb565(raw: bytes, off: int, w: int, h: int, transparent_black: bool = False) -> Image.Image:
    """Decode raw big-endian RGB565 pixels into an RGBA PIL image."""
    img = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    px = img.load()
    p = off
    for y in range(h):
        for x in range(w):
            v = (raw[p] << 8) | raw[p + 1]
            p += 2
            if transparent_black and v == 0:
                px[x, y] = (0, 0, 0, 0)
            else:
                r, g, b = _rgb565_u16_to_rgb(v)
                px[x, y] = (r, g, b, 255)
    return img


def encode_rs5_rle_rgb565(img: Image.Image, transparent_black: bool = True) -> bytes:
    """Encode an image using Haylou RS5's verified row-indexed big-endian RGB565 RLE format.

    Binary layout:
      [blob_size: u32 LE]           (byte length of row_offs + row_data)
      [row_offs: h x u32 LE]        (offsets relative to start of row_offs; row_offs[0] == h * 4)
      [row_data...]                 (concatenated row streams)

    Row token grammar:
      [P: u8 (1..255)][R: u8 (1..255)][px_0: u16 BE]...[px_{P-1}: u16 BE]
      Decodes as: for each px_i in px_0..px_{P-1}: emit px_i repeated R times.
    """
    rows = _rgba_to_rgb565_rows(img, transparent_black=transparent_black)
    h = len(rows)
    row_blobs: list[bytes] = []

    for row in rows:
        w = len(row)
        # Step 1: Split row into maximal (color, run_len) chunks with 1 <= run_len <= 255
        runs: list[tuple[int, int]] = []
        i = 0
        while i < w:
            val = row[i]
            j = i + 1
            lim = min(w, i + 255)
            while j < lim and row[j] == val:
                j += 1
            runs.append((val, j - i))
            i = j

        # Step 2: Merge adjacent runs sharing identical run_len R into [P, R, c_0..c_{P-1}] (1 <= P <= 255)
        rb = bytearray()
        idx = 0
        n_runs = len(runs)
        while idx < n_runs:
            rep = runs[idx][1]
            end_idx = idx + 1
            lim = min(n_runs, idx + 255)
            while end_idx < lim and runs[end_idx][1] == rep:
                end_idx += 1
            pat_len = end_idx - idx
            rb.append(pat_len)
            rb.append(rep)
            for k in range(idx, end_idx):
                v = runs[k][0]
                rb.append((v >> 8) & 0xFF)
                rb.append(v & 0xFF)
            idx = end_idx
        row_blobs.append(bytes(rb))

    row_offs = []
    cur = h * 4
    for rb in row_blobs:
        row_offs.append(cur)
        cur += len(rb)

    blob_size = cur
    out = bytearray(4 + h * 4)
    struct.pack_into("<I", out, 0, blob_size)
    struct.pack_into(f"<{h}I", out, 4, *row_offs)
    for rb in row_blobs:
        out.extend(rb)
    return bytes(out)


def decode_rs5_rle_rgb565(
    raw: bytes,
    off: int,
    w: int,
    h: int,
    transparent_black: bool = False,
) -> tuple[Image.Image, int]:
    """Decode one Haylou RS5 row-indexed RGB565 RLE sprite frame. Returns (RGBA image, next_offset)."""
    if off + 4 > len(raw):
        raise ValueError(f"RS5 RLE truncated at blob_size (off=0x{off:x})")
    blob_size = struct.unpack_from("<I", raw, off)[0]
    bs = off + 4
    be = bs + blob_size
    if blob_size < h * 4 or be > len(raw):
        raise ValueError(f"RS5 RLE invalid blob_size={blob_size} for {w}x{h} at off=0x{off:x}")
    row_offs = struct.unpack_from(f"<{h}I", raw, bs)

    img = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    px = img.load()
    for y in range(h):
        rs = bs + row_offs[y]
        re_ = bs + (row_offs[y + 1] if y + 1 < h else blob_size)
        if rs > re_ or re_ > be:
            raise ValueError(f"RS5 RLE bad row offset y={y} at off=0x{off:x}")
        p = rs
        x = 0
        while p < re_:
            if p + 2 > re_:
                raise ValueError(f"RS5 RLE truncated token header y={y} at off=0x{off:x}")
            pat_len = raw[p]
            rep_cnt = raw[p + 1]
            p += 2
            if p + pat_len * 2 > re_:
                raise ValueError(f"RS5 RLE truncated pixels P={pat_len} R={rep_cnt} y={y}")
            for _ in range(pat_len):
                v = (raw[p] << 8) | raw[p + 1]
                p += 2
                if transparent_black and v == 0:
                    col = (0, 0, 0, 0)
                else:
                    r, g, b = _rgb565_u16_to_rgb(v)
                    col = (r, g, b, 255)
                for _ in range(rep_cnt):
                    if x < w:
                        px[x, y] = col
                    x += 1
        if x != w:
            raise ValueError(f"RS5 RLE row width mismatch y={y}: decoded {x}, expected {w}")
    return img, be


# --------------------------------------------------------------------------- #
# Binary Detection, Validation & Preview Decoding
# --------------------------------------------------------------------------- #

def is_rs5_bin(raw: bytes) -> bool:
    """Detect whether raw bytes match the Haylou RS5 (LS19) 410x502 binary container."""
    if not raw or len(raw) < 24:
        return False
    did, psz, crc, w, h, ver, dtype, rsv, pmode, cnt = struct.unpack_from("<IIIHHBBBBB", raw, 0)
    if (w, h) != (RS5_W, RS5_H):
        return False
    if dtype != 1 or rsv != 0xFF or pmode not in (1, 2) or raw[21:24] != b"\xff\xff\xff":
        return False
    if cnt == 0 or 24 + cnt * 24 + 2 > len(raw):
        return False
    return psz == len(raw) - 24


def inspect_rs5_bin(raw_or_path, verify_rle: bool = True) -> dict:
    """Validate any Haylou RS5 (LS19) `.bin` file against the verified official specification."""
    if isinstance(raw_or_path, (bytes, bytearray)):
        raw = bytes(raw_or_path)
    else:
        with open(raw_or_path, "rb") as f:
            raw = f.read()

    errors: list[str] = []
    if len(raw) < 26:
        return {
            "valid": False,
            "device": "rs5",
            "size_bytes": len(raw),
            "max_bytes": RS5_MAX_BIN_BYTES,
            "within_flash_budget": False,
            "opcodes": [],
            "errors": ["File smaller than 24-byte RS5 header"],
        }

    did, psz, crc, w, h, ver, dtype, rsv, pmode, cnt = struct.unpack_from("<IIIHHBBBBB", raw, 0)
    pad3 = raw[21:24]
    calc_crc = zlib.crc32(raw[24:]) & 0xFFFFFFFF

    if (w, h) != (RS5_W, RS5_H):
        errors.append(f"Invalid RS5 dimensions: {w}x{h} (expected {RS5_W}x{RS5_H})")
    if psz != len(raw) - 24:
        errors.append(f"Payload size mismatch: header={psz}, actual={len(raw) - 24}")
    if crc != calc_crc:
        errors.append(f"CRC32 mismatch: header=0x{crc:08x}, computed=0x{calc_crc:08x}")
    if dtype != 1 or rsv != 0xFF or pad3 != b"\xff\xff\xff":
        errors.append(f"Unexpected header sentinel bytes: dtype={dtype}, rsv=0x{rsv:02x}, pad={pad3.hex()}")
    if pmode not in (1, 2):
        errors.append(f"Unsupported compress_mode: {pmode}")
    if cnt == 0 or 24 + cnt * 24 + 2 > len(raw):
        errors.append(f"Invalid element_count={cnt} for file size {len(raw)}")
        return {
            "valid": False,
            "device": "rs5",
            "size_bytes": len(raw),
            "max_bytes": RS5_MAX_BIN_BYTES,
            "within_flash_budget": len(raw) <= RS5_MAX_BIN_BYTES,
            "opcodes": [],
            "errors": errors,
        }

    gap2 = raw[24 + cnt * 24 : 24 + cnt * 24 + 2]
    if gap2 != b"\x00\x00":
        errors.append(f"Expected 0x0000 gap after element table, got {gap2.hex()}")

    opcodes: list[str] = []
    elements_info: list[dict] = []
    seen_offs: set[int] = set()
    has_preview = False
    has_bg = False

    for i in range(cnt):
        et, ew, off, eh, ex, ey, al, fc, ext = struct.unpack_from("<HHIHHHHII", raw, 24 + i * 24)
        op_hex = f"0x{et:02x}"
        opcodes.append(op_hex)
        elements_info.append({
            "index": i,
            "etype": et,
            "name": RS5_OPCODE_NAMES.get(et, f"0x{et:02x}"),
            "w": ew,
            "h": eh,
            "x": ex,
            "y": ey,
            "align": al,
            "frames": fc,
            "off": off,
            "extra": ext,
        })
        if et == RS5_OP_PREVIEW and (ew, eh) == (RS5_W, RS5_H):
            has_preview = True
        if et == RS5_OP_BACKGROUND and (ew, eh) == (RS5_W, RS5_H):
            has_bg = True

        if et in RS5_RAW_HAND_OPS:
            b0, b1, b2, b3 = struct.unpack("<BBBB", struct.pack("<I", ext))
            if b0 != 0 or b1 != eh or b3 != ew:
                errors.append(f"Hand 0x{et:02x} ext=0x{ext:08x} mismatches dims {ew}x{eh}")
            if ew == 0 or eh == 0 or ew > 255 or eh > 255:
                errors.append(f"Hand 0x{et:02x} dims {ew}x{eh} out of u8 range (1..255)")

        if fc == 0 or ew == 0 or eh == 0:
            continue
        if off >= len(raw):
            errors.append(f"Element #{i} (0x{et:02x}) offset 0x{off:x} out of bounds")
            continue
        if off in seen_offs:
            continue
        seen_offs.add(off)

        is_raw = (pmode == 1) or (et in RS5_RAW_HAND_OPS) or (et in RS5_RAW_SPECIAL_OPS)
        if is_raw:
            need = off + ew * eh * 2 * fc
            if need > len(raw):
                errors.append(f"Raw element #{i} (0x{et:02x}) overflows EOF ({need} > {len(raw)})")
        elif verify_rle:
            cur = off
            for fi in range(fc):
                try:
                    _, cur = decode_rs5_rle_rgb565(raw, cur, ew, eh, transparent_black=False)
                except Exception as exc:
                    errors.append(f"Element #{i} (0x{et:02x}) frame {fi}/{fc}: {exc}")
                    break

    if not has_preview:
        errors.append("Missing 410x502 preview element (0x0a)")
    if not has_bg:
        errors.append("Missing 410x502 background element (0x11)")

    return {
        "valid": len(errors) == 0,
        "device": "rs5",
        "width": w,
        "height": h,
        "dial_id": did,
        "version": ver,
        "compress_mode": pmode,
        "crc32_ok": crc == calc_crc,
        "element_count": cnt,
        "digit_tables": len({e["off"] for e in elements_info if e["frames"] == 14}),
        "has_anim_header": any(e["etype"] == RS5_OP_ANIM_SPRITE for e in elements_info),
        "opcodes": opcodes,
        "elements": elements_info,
        "size_bytes": len(raw),
        "max_bytes": RS5_MAX_BIN_BYTES,
        "within_flash_budget": len(raw) <= RS5_MAX_BIN_BYTES,
        "errors": errors,
    }


def decode_rs5_bin_preview(raw_or_path) -> Image.Image:
    """Decode the 410x502 preview thumbnail (0x0A, falling back to 0x11) from an RS5 .bin file."""
    if isinstance(raw_or_path, (bytes, bytearray)):
        raw = bytes(raw_or_path)
    else:
        with open(raw_or_path, "rb") as f:
            raw = f.read()

    if not is_rs5_bin(raw):
        raise ValueError("Not a valid Haylou RS5 (LS19) .bin file")
    pmode = raw[19]
    cnt = raw[20]
    chosen = None
    for target_et in (RS5_OP_PREVIEW, RS5_OP_BACKGROUND):
        for i in range(cnt):
            et, ew, off, eh, ex, ey, al, fc, ext = struct.unpack_from("<HHIHHHHII", raw, 24 + i * 24)
            if et == target_et and ew > 0 and eh > 0:
                chosen = (et, ew, off, eh)
                break
        if chosen:
            break
    if not chosen:
        raise ValueError("RS5 .bin contains neither 0x0A preview nor 0x11 background")
    _, ew, off, eh = chosen
    if pmode == 1:
        img = decode_rs5_raw_rgb565(raw, off, ew, eh, transparent_black=False)
    else:
        img, _ = decode_rs5_rle_rgb565(raw, off, ew, eh, transparent_black=False)
    return apply_rs5_screen_mask(img)


# --------------------------------------------------------------------------- #
# Rounded-Rectangle RS5 Screen Mask & Background Helpers
# --------------------------------------------------------------------------- #

_RS5_MASK_CACHE: dict[tuple[int, int, int], Image.Image] = {}


def get_rs5_screen_mask(w: int = RS5_W, h: int = RS5_H, radius: int = RS5_CORNER_RADIUS) -> Image.Image:
    """High-resolution anti-aliased rounded-rectangle screen mask matching official RS5 0x11 edges."""
    key = (w, h, radius)
    cached = _RS5_MASK_CACHE.get(key)
    if cached is not None:
        return cached
    scale = 2
    m = Image.new("L", (w * scale, h * scale), 0)
    d = ImageDraw.Draw(m)
    d.rounded_rectangle([0, 0, w * scale - 1, h * scale - 1], radius=radius * scale, fill=255)
    mask = m.resize((w, h), Image.Resampling.LANCZOS)
    _RS5_MASK_CACHE[key] = mask
    return mask


def apply_rs5_screen_mask(img: Image.Image) -> Image.Image:
    """Clip an image cleanly to the Haylou RS5 410x502 rounded-rectangle screen silhouette."""
    rgba = img.convert("RGBA")
    if rgba.size != (RS5_W, RS5_H):
        rgba = rgba.resize((RS5_W, RS5_H), Image.Resampling.LANCZOS)
    out = Image.new("RGBA", (RS5_W, RS5_H), (0, 0, 0, 0))
    out.paste(rgba, (0, 0), get_rs5_screen_mask())
    return out


def _cover_crop_rs5(img: Image.Image, w: int = RS5_W, h: int = RS5_H) -> Image.Image:
    """Aspect-preserving center cover-crop onto (w, h)."""
    src = img.convert("RGBA")
    sw, sh = src.size
    if sw == 0 or sh == 0:
        return Image.new("RGBA", (w, h), (0, 0, 0, 255))
    scale = max(w / sw, h / sh)
    nw = max(w, int(round(sw * scale)))
    nh = max(h, int(round(sh * scale)))
    resized = src.resize((nw, nh), Image.Resampling.LANCZOS)
    x0 = (nw - w) // 2
    y0 = (nh - h) // 2
    return resized.crop((x0, y0, x0 + w, y0 + h))


def _load_cjk_font(size: int, fallback_path: str | None = None):
    """Find a font supporting CJK glyphs for CN weekday/AM-PM slots, falling back cleanly."""
    from watchface_compiler import load_font

    for cand in (
        r"C:\Windows\Fonts\msyhbd.ttc",
        r"C:\Windows\Fonts\simhei.ttf",
        "/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc",
        "/usr/share/fonts/truetype/noto/NotoSansCJK-Bold.ttc",
        "/System/Library/Fonts/PingFang.ttc",
    ):
        if os.path.exists(cand):
            try:
                return ImageFont.truetype(cand, size), True
            except Exception:
                pass
    return load_font(fallback_path, size), False


def _build_rs5_solid_gradient_bg(bg_cfg: dict) -> Image.Image:
    from watchface_compiler import _safe_hex_rgb

    c1 = _safe_hex_rgb(bg_cfg.get("color", "#080d16"), (8, 13, 22))
    c2 = _safe_hex_rgb(bg_cfg.get("color2", bg_cfg.get("color", "#080d16")), c1)
    gtype = bg_cfg.get("gradient", "radial")
    img = Image.new("RGBA", (RS5_W, RS5_H), (*c1, 255))
    if c1 != c2:
        if gtype == "vertical":
            dr = ImageDraw.Draw(img)
            for y in range(RS5_H):
                t = y / max(1, RS5_H - 1)
                col = tuple(int(c1[i] + (c2[i] - c1[i]) * t) for i in range(3))
                dr.line([(0, y), (RS5_W, y)], fill=(*col, 255))
        elif gtype == "diagonal":
            px = img.load()
            denom = float(RS5_W + RS5_H - 2)
            for y in range(RS5_H):
                for x in range(RS5_W):
                    t = (x + y) / denom
                    px[x, y] = (
                        int(c1[0] + (c2[0] - c1[0]) * t),
                        int(c1[1] + (c2[1] - c1[1]) * t),
                        int(c1[2] + (c2[2] - c1[2]) * t),
                        255,
                    )
        else:  # radial
            px = img.load()
            max_r = math.hypot(RS5_CX, RS5_CY)
            for y in range(RS5_H):
                dy = y - RS5_CY
                for x in range(RS5_W):
                    t = min(1.0, math.hypot(x - RS5_CX, dy) / max_r)
                    px[x, y] = (
                        int(c1[0] + (c2[0] - c1[0]) * t),
                        int(c1[1] + (c2[1] - c1[1]) * t),
                        int(c1[2] + (c2[2] - c1[2]) * t),
                        255,
                    )
    return img


def _is_circular_dial_image(img: Image.Image) -> bool:
    """Detect square circular-dial artwork (e.g. 466x466 Watch 4S dials with black/transparent corners)."""
    rgba = img.convert("RGBA")
    w, h = rgba.size
    if w != h or w < 120:
        return False
    corners = (
        rgba.getpixel((0, 0)),
        rgba.getpixel((w - 1, 0)),
        rgba.getpixel((0, h - 1)),
        rgba.getpixel((w - 1, h - 1)),
    )
    return all((a < 24) or (r + g + b < 18) for r, g, b, a in corners)


def build_rs5_background(bg_cfg: dict) -> Image.Image:
    """Build a 410x502 RS5 base background (image, solid/gradient, or omnitrix)."""
    from watchface_compiler import apply_amoled_dimmer, draw_omnitrix_bg, palette_from_hex, resolve_palette

    mode = bg_cfg.get("mode", "solid")
    y_off = (RS5_H - RS5_W) // 2  # 46 px vertical letterbox for 1:1 circular dials
    if mode == "omnitrix":
        omni_style = bg_cfg.get("omni_style", "alien_force")
        omni_hex = bg_cfg.get("omni_hex")
        colorway = bg_cfg.get("omni_colorway", bg_cfg.get("omni_theme", "green"))
        pal = (
            palette_from_hex(omni_hex, bg_cfg.get("omni_accent"))
            if omni_hex
            else resolve_palette(colorway)
        )
        omni_sq = draw_omnitrix_bg(
            omni_style,
            pal,
            glow_strength=float(bg_cfg.get("omni_glow", 1.0)),
            show_ticks=bool(bg_cfg.get("omni_ticks", True)),
        ).resize((RS5_W, RS5_W), Image.Resampling.LANCZOS)
        base = Image.new("RGBA", (RS5_W, RS5_H), (0, 0, 0, 255))
        base.paste(omni_sq, (0, y_off), omni_sq)
    elif mode == "image" and bg_cfg.get("image_path") and os.path.exists(bg_cfg["image_path"]):
        with Image.open(bg_cfg["image_path"]) as raw_im:
            fit = bg_cfg.get("fit")
            if fit == "contain" or (fit != "cover" and _is_circular_dial_image(raw_im)):
                sq = raw_im.convert("RGBA").resize((RS5_W, RS5_W), Image.Resampling.LANCZOS)
                base = Image.new("RGBA", (RS5_W, RS5_H), (0, 0, 0, 255))
                base.paste(sq, (0, y_off), sq)
            else:
                base = _cover_crop_rs5(raw_im, RS5_W, RS5_H)
    else:
        base = _build_rs5_solid_gradient_bg(bg_cfg)

    base = apply_amoled_dimmer(
        base,
        float(bg_cfg.get("brightness", 100)),
        float(bg_cfg.get("vignette", 0)),
    )
    return apply_rs5_screen_mask(base)


def build_rs5_bezel_layer(bezel_cfg: dict) -> Image.Image | None:
    """Build a 410x502 bezel / tick-mark overlay tailored to the RS5 rounded-rectangle frame."""
    from watchface_compiler import _safe_hex_rgb, build_bezel_layer

    if not bezel_cfg or not bezel_cfg.get("enabled"):
        return None

    style = bezel_cfg.get("style", "baton_classic")
    col = _safe_hex_rgb(bezel_cfg.get("color", "#FFFFFF"), (255, 255, 255))
    acc = _safe_hex_rgb(bezel_cfg.get("accent_color", bezel_cfg.get("color", "#39FF14")), col)
    inset = max(4, min(40, int(bezel_cfg.get("inset", bezel_cfg.get("radius_inset", 14)))))
    layer = Image.new("RGBA", (RS5_W, RS5_H), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)

    if style == "radar_hud":
        # Square-friendly tactical HUD frame + perimeter graduation ticks
        r_box = max(36, RS5_CORNER_RADIUS - inset)
        d.rounded_rectangle(
            [inset, inset, RS5_W - 1 - inset, RS5_H - 1 - inset],
            radius=r_box,
            outline=(*col, 95),
            width=2,
        )
        d.rounded_rectangle(
            [inset + 10, inset + 10, RS5_W - 11 - inset, RS5_H - 11 - inset],
            radius=max(24, r_box - 10),
            outline=(*acc, 55),
            width=1,
        )
        for x in range(110, RS5_W - 109, 18):
            h_len = 8 if (x - 110) % 54 == 0 else 4
            d.line([(x, inset + 2), (x, inset + 2 + h_len)], fill=(*acc, 180), width=2)
            d.line([(x, RS5_H - 3 - inset - h_len), (x, RS5_H - 3 - inset)], fill=(*acc, 180), width=2)
        for y in range(120, RS5_H - 119, 22):
            w_len = 8 if (y - 120) % 66 == 0 else 4
            d.line([(inset + 2, y), (inset + 2 + w_len, y)], fill=(*col, 150), width=2)
            d.line([(RS5_W - 3 - inset - w_len, y), (RS5_W - 3 - inset, y)], fill=(*col, 150), width=2)
        return layer

    # Reuse Watch 4S's full-fidelity circular bezel generator (Roman/Arabic numerals, Diver, Neon, Baton, Dots)
    # scaled cleanly onto the centered 410x410 dial area (y = 46..456)
    bz_cfg_w4s = dict(bezel_cfg)
    if style == "arabic":
        bz_cfg_w4s["style"] = "arabic_numerals"
    elif style == "roman":
        bz_cfg_w4s["style"] = "roman_numerals"
    elif style == "diver":
        bz_cfg_w4s["style"] = "diver_indices"
    elif style == "neon_ring":
        bz_cfg_w4s["style"] = "neon_rings"
    bz_w4s = build_bezel_layer(bz_cfg_w4s)
    if bz_w4s is not None:
        scaled = bz_w4s.resize((RS5_W, RS5_W), Image.Resampling.LANCZOS)
        layer.paste(scaled, (0, (RS5_H - RS5_W) // 2), scaled)
        return layer
    return None


# --------------------------------------------------------------------------- #
# 14-Glyph ASCII Sprite Set Builder ("-./0123456789:")
# --------------------------------------------------------------------------- #

def build_rs5_digit_set(
    font_path=None,
    font_size: int = 44,
    color: str = "#FFFFFF",
    color2=None,
    stroke_width: int = 0,
    stroke_color: str = "#000000",
    glow_radius: int = 0,
    glow_color=None,
    min_box=(10, 14),
    max_box=(136, 176),
    pad_extra: int = 4,
):
    """Build Haylou RS5's exact 14-glyph ASCII sprite list `"-./0123456789:"`.

    Returns (sprites_list_14, (dw, dh), font).
    """
    from watchface_compiler import load_font, render_styled_text_sprite

    font_size = max(12, min(140, int(font_size)))
    font = load_font(font_path, font_size)
    stroke_w = max(0, int(stroke_width))
    glow_r = max(0, int(glow_radius))
    pad_x = stroke_w * 2 + glow_r * 2 + max(2, pad_extra // 2)
    pad_y = stroke_w * 2 + glow_r * 2 + pad_extra

    tmp = ImageDraw.Draw(Image.new("RGBA", (10, 10)))
    max_w, max_h = min_box
    for ch in "0123456789":
        bb = tmp.textbbox((0, 0), ch, font=font, stroke_width=stroke_w)
        max_w = max(max_w, bb[2] - bb[0])
        max_h = max(max_h, bb[3] - bb[1])
    dw = min(max_box[0], max(min_box[0], int(max_w + pad_x)))
    dh = min(max_box[1], max(min_box[1], int(max_h + pad_y)))

    sprites = [
        render_styled_text_sprite(
            ch,
            dw,
            dh,
            font,
            color=color,
            color2=color2,
            stroke_width=stroke_w,
            stroke_color=stroke_color,
            glow_radius=glow_r,
            glow_color=glow_color,
        )
        for ch in RS5_GLYPH_CHARS
    ]
    return sprites, (dw, dh), font


def _rs5_char_index(ch: str) -> int:
    idx = RS5_GLYPH_CHARS.find(ch)
    return idx if idx >= 0 else 3  # default '0'


def _paste_rs5_string(canvas: Image.Image, text: str, sprites: list[Image.Image], x: int, y: int):
    """Draw a string left-aligned at (x, y) using the 14-glyph RS5 table."""
    dw = sprites[0].width
    cx = int(x)
    for ch in text:
        sp = sprites[_rs5_char_index(ch)]
        canvas.alpha_composite(sp, (max(0, min(RS5_W - dw, cx)), max(0, min(RS5_H - sp.height, int(y)))))
        cx += dw


# --------------------------------------------------------------------------- #
# RS5 Widget Asset Builders
# --------------------------------------------------------------------------- #

def build_rs5_clock_assets(clk_cfg: dict):
    """Build RS5 digital clock assets (Hour 0x04, Min 0x05, optional Colon 0x31, Sec 0x06, AM/PM 0x10)."""
    from watchface_compiler import (
        _render_fluid_flat_digit_cached,
        _resolve_fluid_font_path,
        _safe_hex_rgb,
        render_styled_text_sprite,
    )

    if not clk_cfg or not clk_cfg.get("enabled"):
        return None

    layout = clk_cfg.get("layout", "horizontal")
    if layout == "fluid_number":
        # Full-bleed bold stacked display numerals adapted cleanly to RS5's 410x502 rounded squircle!
        font_key = _resolve_fluid_font_path(clk_cfg.get("font_path")) or ""
        gap_x = max(4, min(20, int(clk_cfg.get("spacing", 7))))
        gap_y = max(4, min(24, int(clk_cfg.get("spacing", 7)) + 4))
        pad_x = 18
        pad_y = 26
        dw = ((RS5_W - pad_x * 2 - gap_x) // 2) & ~1
        dh = ((RS5_H - pad_y * 2 - gap_y) // 2) & ~1
        c_top = _safe_hex_rgb(clk_cfg.get("color", "#C8F032"), (200, 240, 50))
        c_bot = _safe_hex_rgb(clk_cfg.get("color2") or clk_cfg.get("color", "#C8F032"), c_top)

        def _make_row(col_rgb):
            blank = Image.new("RGBA", (dw, dh), (0, 0, 0, 0))
            out = []
            for ch in RS5_GLYPH_CHARS:
                if ch.isdigit():
                    m = _render_fluid_flat_digit_cached(int(ch), font_key, dw - gap_x, dh)
                    sp = Image.new("RGBA", (dw, dh), (0, 0, 0, 0))
                    fg = Image.new("RGBA", m.size, (*col_rgb, 255))
                    fg.putalpha(m)
                    sp.paste(fg, (gap_x // 2, 0), fg)
                    out.append(sp)
                else:
                    out.append(blank)
            return out

        hr_sprites = _make_row(c_top)
        mn_sprites = hr_sprites if c_bot == c_top else _make_row(c_bot)
        hr_x = (RS5_W - dw * 2) // 2
        hr_y = (RS5_H - (dh * 2 + gap_y)) // 2
        return {
            "hour": {"x": hr_x, "y": hr_y, "sprites": hr_sprites, "dw": dw, "dh": dh},
            "min": {"x": hr_x, "y": hr_y + dh + gap_y, "sprites": mn_sprites, "dw": dw, "dh": dh},
            "colon": None,
            "sec": None,
            "ampm": None,
        }

    size = max(18, min(136, int(clk_cfg.get("font_size", 76))))
    color = clk_cfg.get("color", "#FFFFFF")
    color2 = clk_cfg.get("color2") or None
    sw = int(clk_cfg.get("stroke_width", 0))
    sc = clk_cfg.get("stroke_color", "#000000")
    gr = int(clk_cfg.get("glow_radius", 0))
    gc = clk_cfg.get("glow_color") or color
    fpath = clk_cfg.get("font_path")
    cx = int(clk_cfg.get("x", RS5_CX))
    cy = int(clk_cfg.get("y", 170))
    show_colon = bool(clk_cfg.get("show_colon", True))

    sprites, (dw, dh), font = build_rs5_digit_set(
        font_path=fpath,
        font_size=size,
        color=color,
        color2=color2,
        stroke_width=sw,
        stroke_color=sc,
        glow_radius=gr,
        glow_color=gc,
        min_box=(16, 20),
        max_box=(138, 176),
    )

    min_color = clk_cfg.get("minute_color") or color
    if min_color.lower() != color.lower():
        min_sprites, _, _ = build_rs5_digit_set(
            font_path=fpath,
            font_size=size,
            color=min_color,
            color2=clk_cfg.get("minute_color2") or None,
            stroke_width=sw,
            stroke_color=sc,
            glow_radius=gr,
            glow_color=min_color,
            min_box=(dw, dh),
            max_box=(dw, dh),
        )
    else:
        min_sprites = sprites

    colon_item = None
    if layout in ("stacked", "vertical"):
        gap_y = max(4, int(dh * 0.08))
        total_h = dh * 2 + gap_y
        hr_x = max(8, min(RS5_W - dw * 2 - 8, cx - dw))
        hr_y = max(8, min(RS5_H - total_h - 8, cy - total_h // 2))
        mn_x = hr_x
        mn_y = hr_y + dh + gap_y
    else:
        colon_w = max(12, dw // 2) if show_colon else max(6, dw // 5)
        total_w = dw * 4 + colon_w
        hr_x = max(8, min(RS5_W - total_w - 8, cx - total_w // 2))
        hr_y = max(8, min(RS5_H - dh - 8, cy - dh // 2))
        mn_x = hr_x + dw * 2 + colon_w
        mn_y = hr_y
        if show_colon:
            col_sp = render_styled_text_sprite(
                ":", colon_w, dh, font,
                color=color, color2=color2, stroke_width=sw, stroke_color=sc,
                glow_radius=gr, glow_color=gc,
            )
            colon_item = {"x": hr_x + dw * 2, "y": hr_y, "sprite": col_sp}

    sec_item = None
    if clk_cfg.get("show_seconds"):
        sec_sz = max(14, min(64, int(clk_cfg.get("seconds_size") or max(18, int(size * 0.42)))))
        sec_col = clk_cfg.get("seconds_color") or color
        s_sprites, (sdw, sdh), _ = build_rs5_digit_set(
            font_path=fpath,
            font_size=sec_sz,
            color=sec_col,
            stroke_width=max(0, sw - 1),
            stroke_color=sc,
            glow_radius=max(0, gr - 1),
            glow_color=sec_col,
            min_box=(10, 14),
            max_box=(56, 76),
        )
        default_sx = min(RS5_W - sdw - 10, mn_x + dw * 2 + 8 + sdw) if layout == "horizontal" else min(RS5_W - sdw - 14, mn_x + dw * 2 + 12 + sdw)
        default_sy = mn_y + dh - sdh // 2
        sx_c = int(clk_cfg.get("seconds_x")) if clk_cfg.get("seconds_x") is not None else default_sx
        sy_c = int(clk_cfg.get("seconds_y")) if clk_cfg.get("seconds_y") is not None else default_sy
        sx = max(4, min(RS5_W - sdw * 2 - 4, sx_c - sdw))
        sy = max(4, min(RS5_H - sdh - 4, sy_c - sdh // 2))
        sec_item = {"x": sx, "y": sy, "sprites": s_sprites, "dw": sdw, "dh": sdh}

    ampm_item = None
    if clk_cfg.get("show_ampm"):
        am_sz = max(14, min(36, int(clk_cfg.get("ampm_size") or max(16, int(size * 0.28)))))
        am_col = clk_cfg.get("ampm_color") or color
        from watchface_compiler import load_font
        en_font = load_font(fpath, am_sz)
        cn_font, has_cjk = _load_cjk_font(am_sz, fpath)
        aw = max(32, int(am_sz * 2.1))
        ah = max(18, int(am_sz * 1.35))
        labels = ("上午", "下午", "AM", "PM") if has_cjk else ("AM", "PM", "AM", "PM")
        frames = [
            render_styled_text_sprite(
                lbl, aw, ah, cn_font if (i < 2 and has_cjk) else en_font,
                color=am_col, stroke_width=max(0, sw - 1), stroke_color=sc,
            )
            for i, lbl in enumerate(labels)
        ]
        default_ax = RS5_CX
        default_ay = max(14 + ah // 2, hr_y - ah // 2 - 6)
        ax_c = int(clk_cfg.get("ampm_x")) if clk_cfg.get("ampm_x") is not None else default_ax
        ay_c = int(clk_cfg.get("ampm_y")) if clk_cfg.get("ampm_y") is not None else default_ay
        ax = max(4, min(RS5_W - aw - 4, ax_c - aw // 2))
        ay = max(4, min(RS5_H - ah - 4, ay_c - ah // 2))
        ampm_item = {"x": ax, "y": ay, "frames": frames, "w": aw, "h": ah}

    return {
        "hour": {"x": hr_x, "y": hr_y, "sprites": sprites, "dw": dw, "dh": dh},
        "min": {"x": mn_x, "y": mn_y, "sprites": min_sprites, "dw": dw, "dh": dh},
        "colon": colon_item,
        "sec": sec_item,
        "ampm": ampm_item,
    }


def build_rs5_date_assets(date_cfg: dict):
    """Build RS5 date assets (Month 0x0B, Day 0x0D, optional Sep 0x0E, optional Year 0x1B)."""
    from watchface_compiler import render_styled_text_sprite

    if not date_cfg or not date_cfg.get("enabled"):
        return None

    size = max(14, min(64, int(date_cfg.get("font_size", 26))))
    color = date_cfg.get("color", "#DCE6F2")
    sw = int(date_cfg.get("stroke_width", 0))
    sc = date_cfg.get("stroke_color", "#000000")
    fpath = date_cfg.get("font_path")
    fmt = date_cfg.get("format", "MM/DD")
    cx = int(date_cfg.get("x", RS5_CX))
    cy = int(date_cfg.get("y", 92))
    show_year = bool(date_cfg.get("show_year", False))

    sprites, (dw, dh), font = build_rs5_digit_set(
        font_path=fpath, font_size=size, color=color,
        stroke_width=sw, stroke_color=sc,
        min_box=(10, 14), max_box=(56, 76),
    )

    sep_char = "-" if "-" in fmt else "/"
    sep_w = max(8, int(dw * 0.65))
    sep_sp = render_styled_text_sprite(sep_char, sep_w, dh, font, color=color, stroke_width=sw, stroke_color=sc)

    month_item = None
    day_item = None
    sep_item = None
    year_item = None
    explicit_year_pos = show_year and (date_cfg.get("year_x") is not None or date_cfg.get("year_y") is not None)

    if fmt == "DD":
        dx = max(6, min(RS5_W - dw * 2 - 6, cx - dw))
        dy = max(6, min(RS5_H - dh - 6, cy - dh // 2))
        day_item = {"x": dx, "y": dy, "sprites": sprites, "dw": dw, "dh": dh}
    else:
        day_first = fmt.startswith("DD")
        inline_year = show_year and not explicit_year_pos
        total_w = (dw * 4 + sep_w) + ((dw * 4 + sep_w) if inline_year else 0)
        x0 = max(6, min(RS5_W - total_w - 6, cx - total_w // 2))
        y0 = max(6, min(RS5_H - dh - 6, cy - dh // 2))
        cur = x0
        if inline_year:
            year_item = {"x": cur, "y": y0, "sprites": sprites, "dw": dw, "dh": dh}
            cur += dw * 4 + sep_w
        if day_first:
            day_item = {"x": cur, "y": y0, "sprites": sprites, "dw": dw, "dh": dh}
            cur += dw * 2
            sep_item = {"x": cur, "y": y0, "sprite": sep_sp, "char": sep_char}
            cur += sep_w
            month_item = {"x": cur, "y": y0, "sprites": sprites, "dw": dw, "dh": dh}
        else:
            month_item = {"x": cur, "y": y0, "sprites": sprites, "dw": dw, "dh": dh}
            cur += dw * 2
            sep_item = {"x": cur, "y": y0, "sprite": sep_sp, "char": sep_char}
            cur += sep_w
            day_item = {"x": cur, "y": y0, "sprites": sprites, "dw": dw, "dh": dh}

    if explicit_year_pos:
        ysize = max(12, min(48, int(date_cfg.get("year_size") or size)))
        ycol = date_cfg.get("year_color") or color
        if ysize == size and ycol.lower() == color.lower():
            ysprites, ydw, ydh = sprites, dw, dh
        else:
            ysprites, (ydw, ydh), _ = build_rs5_digit_set(
                font_path=fpath, font_size=ysize, color=ycol,
                stroke_width=sw, stroke_color=sc,
                min_box=(8, 12), max_box=(44, 60),
            )
        ycx = int(date_cfg.get("year_x", RS5_CX))
        ycy = int(date_cfg.get("year_y", max(18, cy - dh - 6)))
        yx = max(6, min(RS5_W - ydw * 4 - 6, ycx - ydw * 2))
        yy = max(6, min(RS5_H - ydh - 6, ycy - ydh // 2))
        year_item = {"x": yx, "y": yy, "sprites": ysprites, "dw": ydw, "dh": ydh}

    return {
        "month": month_item,
        "day": day_item,
        "sep": sep_item,
        "year": year_item,
        "sprites": sprites,
        "dw": dw,
        "dh": dh,
    }


def build_rs5_weekday_assets(wk_cfg: dict):
    """Build RS5 14-frame bilingual Weekday (`0x0F`: 7 CN + 7 EN, Sun..Sat)."""
    from watchface_compiler import load_font, render_styled_text_sprite

    if not wk_cfg or not wk_cfg.get("enabled"):
        return None
    size = max(14, min(48, int(wk_cfg.get("font_size", 24))))
    color = wk_cfg.get("color", "#39FF14")
    sw = int(wk_cfg.get("stroke_width", 0))
    sc = wk_cfg.get("stroke_color", "#000000")
    fpath = wk_cfg.get("font_path")
    cx = int(wk_cfg.get("x", RS5_CX))
    cy = int(wk_cfg.get("y", 58))

    en_font = load_font(fpath, size)
    cn_font, has_cjk = _load_cjk_font(size, fpath)

    tmp = ImageDraw.Draw(Image.new("RGBA", (10, 10)))
    max_w, max_h = 44, 18
    for txt in RS5_WEEKDAYS_EN:
        bb = tmp.textbbox((0, 0), txt, font=en_font, stroke_width=sw)
        max_w = max(max_w, bb[2] - bb[0] + sw * 2 + 8)
        max_h = max(max_h, bb[3] - bb[1] + sw * 2 + 6)
    bw, bh = min(220, int(max_w)), min(64, int(max_h))

    cn_labels = RS5_WEEKDAYS_CN if has_cjk else RS5_WEEKDAYS_EN
    frames = []
    for txt in cn_labels:
        frames.append(render_styled_text_sprite(txt, bw, bh, cn_font if has_cjk else en_font, color=color, stroke_width=sw, stroke_color=sc))
    for txt in RS5_WEEKDAYS_EN:
        frames.append(render_styled_text_sprite(txt, bw, bh, en_font, color=color, stroke_width=sw, stroke_color=sc))

    wx = max(6, min(RS5_W - bw - 6, cx - bw // 2))
    wy = max(6, min(RS5_H - bh - 6, cy - bh // 2))
    return {"x": wx, "y": wy, "w": bw, "h": bh, "frames": frames}


def build_rs5_telemetry_assets(telem_cfg: dict):
    """Build RS5 live telemetry widgets: Steps(0x19), HR(0x13), Cal(0x1E), Dist(0x2F+0x30), Batt%(0x21+0x22)."""
    from watchface_compiler import _draw_mini_icon, _safe_hex_rgb, load_font, render_styled_text_sprite

    if not telem_cfg or not telem_cfg.get("enabled"):
        return None

    size = max(14, min(42, int(telem_cfg.get("font_size", 22))))
    color = telem_cfg.get("color", "#FFFFFF")
    icon_color = _safe_hex_rgb(telem_cfg.get("icon_color", color), (255, 255, 255))
    sw = int(telem_cfg.get("stroke_width", 0))
    sc = telem_cfg.get("stroke_color", "#000000")
    fpath = telem_cfg.get("font_path")
    show_icons = bool(telem_cfg.get("show_icons", True))

    sprites, (dw, dh), font = build_rs5_digit_set(
        font_path=fpath, font_size=size, color=color,
        stroke_width=sw, stroke_color=sc,
        min_box=(10, 14), max_box=(36, 48),
    )

    # Metric defaults adapted cleanly to RS5 410x502 lower HUD band
    metric_specs = (
        ("steps", RS5_OP_STEPS, "10000", 5, (72, 396)),
        ("heart_rate", RS5_OP_HEART_RATE, "80", 3, (205, 396)),
        ("calories", RS5_OP_CALORIES, "300", 4, (326, 396)),
        ("distance", RS5_OP_DISTANCE, "7.5", 4, (118, 444)),
        ("battery_pct", RS5_OP_BATTERY_PCT, "80", 3, (292, 444)),
    )

    items = []
    pct_item = None
    dist_unit_item = None

    for key, opcode, sample_val, max_digits, (def_x, def_y) in metric_specs:
        m = telem_cfg.get(key)
        if not isinstance(m, dict) or not m.get("enabled"):
            continue
        cx = int(m.get("x", def_x))
        cy = int(m.get("y", def_y))
        align = int(m.get("align", telem_cfg.get("align", 2)))
        # RS5 aligns multi-digit numbers left-to-right starting at (ex, ey).
        # Map Studio's align (0=left, 1=right, 2=center) cleanly into RS5 top-left (ex, ey).
        vis_len = len(sample_val)
        if align == 0:
            ex = max(4, min(RS5_W - dw * vis_len - 4, cx))
        elif align == 1:
            ex = max(4, min(RS5_W - dw * vis_len - 4, cx - dw * vis_len))
        else:
            ex = max(4, min(RS5_W - dw * vis_len - 4, cx - (dw * vis_len) // 2))
        ey = max(4, min(RS5_H - dh - 4, cy - dh // 2))
        icon_sp = _draw_mini_icon(key, max(14, int(dh * 0.85)), icon_color) if show_icons else None
        items.append({
            "key": key,
            "opcode": opcode,
            "x": ex,
            "y": ey,
            "cx": ex + (dw * vis_len) // 2,
            "cy": cy,
            "dw": dw,
            "dh": dh,
            "sample": sample_val,
            "icon": icon_sp,
        })
        if key == "battery_pct":
            pw = max(10, int(dw * 1.1))
            pct_sp = render_styled_text_sprite("%", pw, dh, font, color=color, stroke_width=sw, stroke_color=sc)
            px_pos = min(RS5_W - pw - 4, ex + dw * len(sample_val) + 2)
            pct_item = {"x": px_pos, "y": ey, "sprite": pct_sp}
        elif key == "distance" and (
            telem_cfg.get("show_distance_unit")
            or (isinstance(telem_cfg.get("distance_unit"), dict) and telem_cfg["distance_unit"].get("enabled"))
        ):
            u_sz = max(12, int(size * 0.72))
            ufont = load_font(fpath, u_sz)
            cn_f, has_cjk = _load_cjk_font(u_sz, fpath)
            uw, uh = max(24, int(u_sz * 2.0)), max(14, dh)
            u_labels = ("千米", "英里", "KM", "MI") if has_cjk else ("KM", "MI", "KM", "MI")
            u_frames = [
                render_styled_text_sprite(lb, uw, uh, cn_f if (i < 2 and has_cjk) else ufont, color=color, stroke_width=max(0, sw - 1), stroke_color=sc)
                for i, lb in enumerate(u_labels)
            ]
            du_cfg = telem_cfg.get("distance_unit") if isinstance(telem_cfg.get("distance_unit"), dict) else {}
            ux = int(du_cfg.get("x")) if du_cfg.get("x") is not None else min(RS5_W - uw - 4, ex + dw * 4 + 4)
            uy = int(du_cfg.get("y")) if du_cfg.get("y") is not None else ey
            ux = max(4, min(RS5_W - uw - 4, ux))
            uy = max(4, min(RS5_H - uh - 4, uy))
            dist_unit_item = {"x": ux, "y": uy, "w": uw, "h": uh, "frames": u_frames}

    if not items:
        return None
    return {
        "sprites": sprites,
        "dw": dw,
        "dh": dh,
        "items": items,
        "pct": pct_item,
        "dist_unit": dist_unit_item,
        "show_icons": show_icons,
    }


def build_rs5_weather_assets(w_cfg: dict):
    """Build RS5 Weather Icon (`0x14`, 16 states), Temperature (`0x15`, 14 glyphs), Unit (`0x16`, °C/°F)."""
    from watchface_compiler import _draw_weather_icon, _safe_hex_rgb, load_font, render_styled_text_sprite

    if not w_cfg or not w_cfg.get("enabled"):
        return None

    icon_item = None
    if w_cfg.get("show_icon", True):
        sz = max(24, min(96, int(w_cfg.get("icon_size", 46))))
        style = w_cfg.get("icon_style", "color")
        tint = _safe_hex_rgb(w_cfg.get("icon_color") or w_cfg.get("color", "#FFFFFF"), (255, 255, 255))
        # RS5 0x14 uses 16 weather icon frames; map our 9 verified icon states cleanly across 0..15
        state_map = (5, 0, 2, 3, 3, 3, 4, 4, 1, 6, 7, 5, 0, 2, 3, 8)
        frames = [_draw_weather_icon(st, sz, style, tint) for st in state_map]
        ix = max(6, min(RS5_W - sz - 6, int(w_cfg.get("icon_x", 160)) - sz // 2))
        iy = max(6, min(RS5_H - sz - 6, int(w_cfg.get("icon_y", 336)) - sz // 2))
        icon_item = {"x": ix, "y": iy, "w": sz, "h": sz, "frames": frames}

    temp_item = None
    unit_item = None
    if w_cfg.get("show_temp", True):
        tsz = max(14, min(48, int(w_cfg.get("font_size", 24))))
        col = w_cfg.get("color", "#FFFFFF")
        sw = int(w_cfg.get("stroke_width", 0))
        sc = w_cfg.get("stroke_color", "#000000")
        fpath = w_cfg.get("font_path")
        sprites, (dw, dh), font = build_rs5_digit_set(
            font_path=fpath, font_size=tsz, color=col,
            stroke_width=sw, stroke_color=sc,
            min_box=(10, 14), max_box=(40, 56),
        )
        uw = max(16, int(dw * 1.4))
        u_frames = [
            render_styled_text_sprite("°C", uw, dh, font, color=col, stroke_width=sw, stroke_color=sc),
            render_styled_text_sprite("°F", uw, dh, font, color=col, stroke_width=sw, stroke_color=sc),
        ]
        align = int(w_cfg.get("align", 2))
        tcx = int(w_cfg.get("temp_x", 226))
        tcy = int(w_cfg.get("temp_y", 336))
        if align == 0:
            tx = max(4, min(RS5_W - dw * 2 - uw - 4, tcx))
        elif align == 1:
            tx = max(4, min(RS5_W - dw * 2 - uw - 4, tcx - dw * 2 - uw))
        else:
            tx = max(4, min(RS5_W - dw * 2 - uw - 4, tcx - (dw * 2 + uw) // 2))
        ty = max(4, min(RS5_H - dh - 4, tcy - dh // 2))
        temp_item = {"x": tx, "y": ty, "dw": dw, "dh": dh, "sprites": sprites}
        unit_item = {"x": min(RS5_W - uw - 4, tx + dw * 2 + 1), "y": ty, "w": uw, "h": dh, "frames": u_frames}

    if not icon_item and not temp_item:
        return None
    return {"icon": icon_item, "temp": temp_item, "unit": unit_item}


def build_rs5_bluetooth_assets(bt_cfg: dict):
    """Build RS5 Bluetooth icon (`0x09`, 2 frames: disconnected, connected)."""
    from watchface_compiler import _draw_bt_sprite, _safe_hex_rgb

    if not bt_cfg or not bt_cfg.get("enabled"):
        return None
    sz = max(16, min(48, int(bt_cfg.get("size", 24))))
    style = bt_cfg.get("style", "bt_rune")
    conn_col = _safe_hex_rgb(bt_cfg.get("connected_color") or bt_cfg.get("color", "#4DA6FF"), (77, 166, 255))
    disc_col = _safe_hex_rgb(bt_cfg.get("disconnected_color", "#FF453A"), (255, 69, 58))
    disc = _draw_bt_sprite(False, sz, style, disc_col)
    conn = _draw_bt_sprite(True, sz, style, conn_col)
    bx = max(6, min(RS5_W - sz - 6, int(bt_cfg.get("x", 326)) - sz // 2))
    by = max(6, min(RS5_H - sz - 6, int(bt_cfg.get("y", 42)) - sz // 2))
    return {"x": bx, "y": by, "w": sz, "h": sz, "frames": [disc, conn]}


W4S_DIAL_SCALE = RS5_W / 466.0  # ~0.879828
W4S_DIAL_YOFF = (RS5_H - RS5_W) // 2  # 46 px

_W4S_FULL_DIAL_GAUGE_STYLES = {
    "ring", "inner_ring", "arc", "left_arc", "right_arc",
    "omnitrix_low_red", "ring_mask", "power_reserve_needle",
}


def _build_rs5_tap_switch_overlay(config: dict):
    """Build the active Watch 4S tap-switch scene (preview_index) adapted onto RS5 410x502."""
    from watchface_compiler import build_tap_switch_assets

    ts_cfg = config.get("tap_switch")
    if not isinstance(ts_cfg, dict) or not ts_cfg.get("enabled"):
        return None
    # Build in native 466x466 coordinate space so custom_images / omnitrix_themes / day_night render cleanly
    ts_w4s = dict(ts_cfg)
    ts_w4s["x"] = 233
    ts_w4s["y"] = 233
    ts_w4s["size"] = min(466, max(120, int(round(float(ts_cfg.get("size", 466)) / W4S_DIAL_SCALE)))) if int(ts_cfg.get("size", 466)) < 420 else 466
    tx, ty, frames = build_tap_switch_assets(ts_w4s)
    if not frames:
        return None
    idx = int(ts_cfg.get("preview_index", 0)) % len(frames)
    fr = frames[idx]
    nw = max(16, min(RS5_W, int(round(fr.width * W4S_DIAL_SCALE))))
    nh = max(16, min(RS5_W, int(round(fr.height * W4S_DIAL_SCALE))))
    scaled = fr.resize((nw, nh), Image.Resampling.LANCZOS)
    rx = max(0, min(RS5_W - nw, int(round(tx * W4S_DIAL_SCALE))))
    ry = max(0, min(RS5_H - nh, W4S_DIAL_YOFF + int(round(ty * W4S_DIAL_SCALE))))
    return {"x": rx, "y": ry, "w": nw, "h": nh, "sprite": scaled, "index": idx}


def _sample_frames(frames: list[Image.Image], target_n: int) -> list[Image.Image]:
    """Sample `target_n` evenly distributed frames from an 11-frame Watch 4S gauge list."""
    if len(frames) == target_n:
        return list(frames)
    if target_n == 5 and len(frames) == 11:
        return [frames[i] for i in (0, 2, 5, 8, 10)]
    if target_n == 7 and len(frames) == 11:
        return [frames[i] for i in (0, 2, 3, 5, 7, 8, 10)]
    return [frames[min(len(frames) - 1, int(round(i * (len(frames) - 1) / max(1, target_n - 1))))] for i in range(target_n)]


def build_rs5_gauges(config: dict, tap_overlay=None) -> tuple[list[dict], list[dict]]:
    """Build RS5 native progress gauges AND any static-baked fallback gauges (e.g. distance bar).

    Returns (live_gauges, static_bg_gauges):
      - Battery  -> 0x08 (5 frames: 0/20/50/80/100%, including omnitrix_low_red, power_reserve_needle, ring, arc, pixel_bar, subdial_arc)
      - Steps    -> 0x20 (11 frames: 0..100%, including left_arc, pixel_bar inverted Boss HP, bar, ring)
      - Calories -> 0x47 (11 frames: 0..100%, including right_arc, bar, ring)
      - Active/HR -> 0x12 (7 frames)
    """
    from watchface_compiler import _safe_hex_rgb, build_battery_widget, normalize_gauges

    live: list[dict] = []
    static_bg: list[dict] = []
    layer_order = config.get("layer_order") if isinstance(config.get("layer_order"), list) else []

    for g in normalize_gauges(config):
        if not g.get("enabled", True):
            continue
        metric = g.get("metric", "battery")
        style = g.get("style", "pill")
        col = _safe_hex_rgb(g.get("color", "#39FF14"), (57, 255, 20))
        track = _safe_hex_rgb(g.get("track_color", "#263244"), (38, 50, 68))

        op_meta = {
            "battery": (RS5_OP_BATTERY_ICON, 5, 4),
            "steps": (RS5_OP_STEPS_PROGRESS, 11, 8),
            "calories": (RS5_OP_KCAL_PROGRESS, 11, 8),
            "active": (RS5_OP_HR_GAUGE, 7, 5),
            "heart_rate": (RS5_OP_HR_GAUGE, 7, 5),
        }

        # Reuse Watch 4S rich gauge builders for all advanced Watch 4S styles!
        if style in _W4S_FULL_DIAL_GAUGE_STYLES or style in ("pixel_bar", "subdial_arc"):
            g_w4s = dict(g)
            if style in ("pixel_bar", "subdial_arc"):
                g_w4s["x"] = 233
                g_w4s["y"] = 233
                bx_raw, by_raw, w4s_frames = build_battery_widget(g_w4s)
                if not w4s_frames:
                    continue
                fw, fh = w4s_frames[0].size
                gx = max(4, min(RS5_W - fw - 4, int(g.get("x", RS5_CX)) - fw // 2))
                gy = max(4, min(RS5_H - fh - 4, int(g.get("y", RS5_CY)) - fh // 2))
                scaled_frames = list(w4s_frames)
            else:
                bx_raw, by_raw, w4s_frames = build_battery_widget(g_w4s)
                if not w4s_frames:
                    continue
                nw = max(8, min(RS5_W, int(round(w4s_frames[0].width * W4S_DIAL_SCALE))))
                nh = max(8, min(RS5_W, int(round(w4s_frames[0].height * W4S_DIAL_SCALE))))
                scaled_frames = [f.resize((nw, nh), Image.Resampling.LANCZOS) for f in w4s_frames]
                gx = max(0, min(RS5_W - nw, int(round(bx_raw * W4S_DIAL_SCALE))))
                gy = max(0, min(RS5_H - nh, W4S_DIAL_YOFF + int(round(by_raw * W4S_DIAL_SCALE))))

            # For alien_force_holograms: if tap_switch sits ABOVE this omnitrix_low_red gauge,
            # composite the selected alien hologram onto each frame so it floats above the live Green/Red core!
            if style == "omnitrix_low_red" and tap_overlay is not None:
                gid_tok = f"gauge:{g.get('id', '')}"
                if "tap_switch" in layer_order and gid_tok in layer_order and layer_order.index("tap_switch") > layer_order.index(gid_tok):
                    ov_sp = tap_overlay["sprite"]
                    ox = tap_overlay["x"] - gx
                    oy = tap_overlay["y"] - gy
                    merged_frames = []
                    for f in scaled_frames:
                        m = f.copy()
                        m.alpha_composite(ov_sp, (ox, oy))
                        merged_frames.append(m)
                    scaled_frames = merged_frames

            if metric in op_meta:
                opcode, n_target, prev_idx = op_meta[metric]
                rs5_frames = _sample_frames(scaled_frames, n_target)
                if g.get("invert"):
                    prev_idx = max(0, len(rs5_frames) - 1 - 2)
                live.append({
                    "opcode": opcode, "metric": metric, "style": style,
                    "x": gx, "y": gy, "w": rs5_frames[0].width, "h": rs5_frames[0].height,
                    "frames": rs5_frames, "preview_idx": min(prev_idx, len(rs5_frames) - 1),
                })
            else:
                static_bg.append({"x": gx, "y": gy, "sprite": scaled_frames[min(7, len(scaled_frames) - 1)]})
            continue

        if metric == "battery":
            opcode = RS5_OP_BATTERY_ICON
            n_frames = 5
            gw = max(28, min(180, int(g.get("width", 52))))
            gh = max(10, min(60, int(g.get("height", 24))))
            gx = max(6, min(RS5_W - gw - 6, int(g.get("x", 84)) - gw // 2))
            gy = max(6, min(RS5_H - gh - 6, int(g.get("y", 42)) - gh // 2))
            frames = []
            for fi in range(n_frames):
                im = Image.new("RGBA", (gw, gh), (0, 0, 0, 0))
                d = ImageDraw.Draw(im)
                if style in ("pill", "bar"):
                    d.rounded_rectangle([0, 0, gw - 1, gh - 1], radius=gh // 2, fill=(*track, 255))
                    frac = fi / (n_frames - 1)
                    if frac > 0:
                        fw = max(gh, int(round(gw * frac)))
                        fill_c = (255, 68, 68) if fi == 1 else col
                        d.rounded_rectangle([0, 0, min(gw - 1, fw), gh - 1], radius=gh // 2, fill=(*fill_c, 255))
                else:  # segmented battery icon / native_bar
                    border_c = _safe_hex_rgb(g.get("border_color", g.get("color", "#39FF14")), col)
                    body_w = gw - 5
                    d.rounded_rectangle([0, 1, body_w - 1, gh - 2], radius=4, outline=(*border_c, 255), width=2)
                    d.rectangle([body_w, gh // 3, gw - 1, gh - gh // 3], fill=(*border_c, 255))
                    inner_w = body_w - 8
                    if fi > 0:
                        segs = 4
                        seg_w = max(2, (inner_w - (segs - 1) * 2) // segs)
                        fill_c = (255, 68, 68) if fi == 1 else col
                        for si in range(fi):
                            sx = 4 + si * (seg_w + 2)
                            d.rectangle([sx, 4, min(body_w - 5, sx + seg_w - 1), gh - 5], fill=(*fill_c, 255))
                frames.append(im)
            live.append({"opcode": opcode, "metric": metric, "style": style, "x": gx, "y": gy, "w": gw, "h": gh, "frames": frames, "preview_idx": 4})

        else:
            gw = max(44, min(320, int(g.get("width", 160))))
            gh = max(8, min(36, int(g.get("height", 14))))
            gx = max(6, min(RS5_W - gw - 6, int(g.get("x", RS5_CX)) - gw // 2))
            gy = max(6, min(RS5_H - gh - 6, int(g.get("y", 344)) - gh // 2))
            if metric in op_meta:
                opcode, n_frames, prev_idx = op_meta[metric]
                frames = []
                for fi in range(n_frames):
                    im = Image.new("RGBA", (gw, gh), (0, 0, 0, 0))
                    d = ImageDraw.Draw(im)
                    d.rounded_rectangle([0, 0, gw - 1, gh - 1], radius=max(2, gh // 2), fill=(*track, 255))
                    if fi > 0:
                        fw = max(gh, int(round(gw * (fi / (n_frames - 1)))))
                        d.rounded_rectangle([0, 0, min(gw - 1, fw), gh - 1], radius=max(2, gh // 2), fill=(*col, 255))
                    frames.append(im)
                live.append({"opcode": opcode, "metric": metric, "style": style, "x": gx, "y": gy, "w": gw, "h": gh, "frames": frames, "preview_idx": prev_idx})
            else:
                # Distance bar has no dedicated RS5 progress opcode -> bake clean 70% bar into 0x11 background
                im = Image.new("RGBA", (gw, gh), (0, 0, 0, 0))
                d = ImageDraw.Draw(im)
                d.rounded_rectangle([0, 0, gw - 1, gh - 1], radius=max(2, gh // 2), fill=(*track, 255))
                d.rounded_rectangle([0, 0, int(gw * 0.7), gh - 1], radius=max(2, gh // 2), fill=(*col, 255))
                static_bg.append({"x": gx, "y": gy, "sprite": im})

    return live, static_bg


def build_rs5_analog_hands(hand_cfg: dict) -> list[dict]:
    """Adapt Watchface Studio analog hands to Haylou RS5's (205, 251) raw BE RGB565 hand format.

    Each returned hand dict contains:
      opcode (0x01/0x02/0x03), img (RGBA pointing 12 o'clock), w, h, pivot_y, ext (u32).
    Strict RS5 hardware guard: 1 <= w <= 255, 1 <= h <= 255, 0 <= pivot_y <= 255.
    """
    from watchface_compiler import build_analog_hands, CY as W4S_CY

    if not hand_cfg or not hand_cfg.get("enabled"):
        return []

    raw_hands, cap_img = build_analog_hands(hand_cfg)
    # Match Watch 4S's 466px dial hands cleanly onto RS5's 410px dial diameter (410 / 466 ~= 0.8798)
    scale = W4S_DIAL_SCALE

    op_map = {0: RS5_OP_HAND_HOUR, 1: RS5_OP_HAND_MIN, 2: RS5_OP_HAND_SEC}
    built: list[dict] = []
    for hid, hx, hy, himg in raw_hands:
        orig_pivot_y = W4S_CY - hy
        nw = max(4, int(round(himg.width * scale)))
        nh = max(16, int(round(himg.height * scale)))
        npiv = int(round(orig_pivot_y * scale))
        if (nw, nh) != himg.size:
            img = himg.resize((nw, nh), Image.Resampling.LANCZOS)
        else:
            img = himg.copy()

        # Clamp strictly to RS5's u8 ext limit (max 255)
        if nw > 255 or nh > 255 or npiv > 255:
            lim_scale = min(255 / max(1, nw), 255 / max(1, nh), 255 / max(1, npiv))
            nw = max(4, min(255, int(nw * lim_scale)))
            nh = max(16, min(255, int(nh * lim_scale)))
            npiv = max(0, min(255, int(npiv * lim_scale)))
            img = img.resize((nw, nh), Image.Resampling.LANCZOS)

        built.append({
            "hid": hid,
            "opcode": op_map[hid],
            "img": img,
            "w": img.width,
            "h": img.height,
            "pivot_y": npiv,
        })

    # Bake center cap directly onto the topmost hand (sec if present, else min)
    if cap_img is not None and built:
        top = built[-1]
        cap = cap_img.copy()
        if scale != 1.0:
            cap = cap.resize((max(10, int(cap.width * scale)), max(10, int(cap.height * scale))), Image.Resampling.LANCZOS)
        cw, ch = cap.size
        old_im = top["img"]
        ow, oh, opiv = old_im.width, old_im.height, top["pivot_y"]
        new_w = min(255, max(ow, cw + 2))
        if new_w % 2 != ow % 2 and new_w < 255:
            new_w += 1
        extra_bot = max(0, (opiv + ch // 2 + 2) - oh)
        new_h = min(255, oh + extra_bot)
        merged = Image.new("RGBA", (new_w, new_h), (0, 0, 0, 0))
        merged.alpha_composite(old_im, ((new_w - ow) // 2, 0))
        cap_x = (new_w - cw) // 2
        cap_y = max(0, min(new_h - ch, opiv - ch // 2))
        merged.alpha_composite(cap, (cap_x, cap_y))
        top["img"] = merged
        top["w"] = merged.width
        top["h"] = merged.height
        top["pivot_y"] = min(255, opiv)

    for h in built:
        h["ext"] = (h["w"] << 24) | (h["pivot_y"] << 16) | (h["h"] << 8)
    return built


def _composite_rotated_rs5_hand(canvas: Image.Image, hand: dict, angle_deg: float):
    """Rotate a 12-o'clock RS5 hand clockwise around (w/2, pivot_y) onto (205, 251)."""
    im = hand["img"]
    w, h = im.size
    piv_y = hand["pivot_y"]
    pad = max(w, h) + 20
    sq = Image.new("RGBA", (pad * 2, pad * 2), (0, 0, 0, 0))
    sq.alpha_composite(im, (pad - w // 2, pad - piv_y))
    rot = sq.rotate(-angle_deg, resample=Image.Resampling.BICUBIC, center=(pad, pad))
    canvas.alpha_composite(rot, (RS5_CX - pad, RS5_CY - pad))


def build_rs5_anim_sprite(config: dict, posterize_bits=None):
    """Build optional native RS5 0x18 animated sprite (from anim_sprites[0] or animated_gif bg)."""
    from watchface_compiler import extract_animated_frames, normalize_anim_sprites

    specs = normalize_anim_sprites(config)
    if not specs:
        return None
    sp = dict(specs[0])
    target_x = RS5_CX if sp.get("is_bg_anim") else int(sp.get("x", RS5_CX))
    target_y = RS5_CY if sp.get("is_bg_anim") else int(sp.get("y", RS5_CY))
    if sp.get("is_bg_anim"):
        sp["size"] = min(RS5_W, int(sp.get("size", 240)))
        sp["circular"] = False
    else:
        sp["size"] = max(24, min(RS5_W - 16, int(sp.get("size", 120))))
    sp["x"] = 233
    sp["y"] = 233
    sp["frames"] = max(2, min(11, int(sp.get("frames", 6))))
    frs, rect, iv, _ = extract_animated_frames(sp, posterize_bits=posterize_bits)
    if len(frs) < 2:
        return None
    rw, rh = frs[0].size
    rx = max(0, min(RS5_W - rw, target_x - rw // 2))
    ry = max(0, min(RS5_H - rh, target_y - rh // 2))
    return {
        "x": rx,
        "y": ry,
        "w": rw,
        "h": rh,
        "interval_ms": max(50, min(1000, int(iv))),
        "frames": frs,
    }


# --------------------------------------------------------------------------- #
# Full RS5 Scene Renderer & Compiler
# --------------------------------------------------------------------------- #

def _build_rs5_static_background_layer(config: dict, telem_assets=None, tap_overlay=None, static_gauges=None) -> Image.Image:
    """Compose the clean 410x502 `0x11` background layer (BG + Tap-Switch Scene + Bezel + Stickers + Labels)."""
    from watchface_compiler import build_overlay_sprite, build_text_label_sprite

    canvas = build_rs5_background(config.get("background", {}))

    # Bake selected tap_switch scene into 0x11 unless it is overlaid on an omnitrix_low_red live gauge
    has_omni_low_above_bg = any(
        isinstance(g, dict) and g.get("enabled", True) and g.get("style") == "omnitrix_low_red"
        for g in (config.get("gauges") or [])
    )
    if tap_overlay is not None and not has_omni_low_above_bg:
        canvas.alpha_composite(tap_overlay["sprite"], (tap_overlay["x"], tap_overlay["y"]))

    bz = build_rs5_bezel_layer(config.get("bezel", {}))
    if bz is not None:
        canvas = Image.alpha_composite(canvas, bz)

    for sg in (static_gauges or []):
        canvas.alpha_composite(sg["sprite"], (sg["x"], sg["y"]))

    for ov in (config.get("overlays") or []):
        if not isinstance(ov, dict) or not ov.get("enabled", True):
            continue
        built_ov = build_overlay_sprite(ov)
        if built_ov:
            sp = built_ov["sprite"]
            if sp.width > RS5_W or sp.height > RS5_H:
                sp = sp.copy()
                sp.thumbnail((RS5_W, RS5_H), Image.Resampling.LANCZOS)
            ox = max(0, min(RS5_W - sp.width, int(ov.get("x", RS5_CX)) - sp.width // 2))
            oy = max(0, min(RS5_H - sp.height, int(ov.get("y", RS5_CY)) - sp.height // 2))
            canvas.alpha_composite(sp, (ox, oy))

    for lbl in (config.get("text_labels") or []):
        if not isinstance(lbl, dict) or not lbl.get("enabled", True):
            continue
        built_lb = build_text_label_sprite(lbl)
        if built_lb:
            sp = built_lb["sprite"]
            if sp.width > RS5_W - 8:
                sp = sp.copy()
                sp.thumbnail((RS5_W - 8, RS5_H - 8), Image.Resampling.LANCZOS)
            lx = max(0, min(RS5_W - sp.width, int(lbl.get("x", RS5_CX)) - sp.width // 2))
            ly = max(0, min(RS5_H - sp.height, int(lbl.get("y", 160)) - sp.height // 2))
            canvas.alpha_composite(sp, (lx, ly))

    # Bake static telemetry mini-icons cleanly into the 0x11 background just above each metric
    if telem_assets and telem_assets.get("show_icons"):
        for it in telem_assets["items"]:
            ic = it.get("icon")
            if ic is not None:
                ix = max(6, min(RS5_W - ic.width - 6, it["cx"] - ic.width // 2))
                iy = max(6, it["y"] - ic.height - 4)
                canvas.alpha_composite(ic, (ix, iy))

    return apply_rs5_screen_mask(canvas)


def _render_rs5_scene(config: dict, anim_frame_idx: int = 0, sec_val: int = 30, prebuilt_anim=None) -> Image.Image:
    """Render a full 410x502 live preview of a Haylou RS5 watchface config."""
    telem = build_rs5_telemetry_assets(config.get("telemetry", {}))
    tap_ov = _build_rs5_tap_switch_overlay(config)
    live_gauges, static_gauges = build_rs5_gauges(config, tap_overlay=tap_ov)
    canvas = _build_rs5_static_background_layer(config, telem_assets=telem, tap_overlay=tap_ov, static_gauges=static_gauges)

    anim = prebuilt_anim if prebuilt_anim is not None else build_rs5_anim_sprite(config)
    if anim:
        fr = anim["frames"][anim_frame_idx % len(anim["frames"])]
        canvas.alpha_composite(fr, (anim["x"], anim["y"]))

    for g in live_gauges:
        canvas.alpha_composite(g["frames"][g["preview_idx"]], (g["x"], g["y"]))

    bt = build_rs5_bluetooth_assets(config.get("bluetooth", {}))
    if bt:
        canvas.alpha_composite(bt["frames"][1], (bt["x"], bt["y"]))

    wa = build_rs5_weather_assets(config.get("weather", {}))
    if wa:
        if wa["icon"]:
            canvas.alpha_composite(wa["icon"]["frames"][0], (wa["icon"]["x"], wa["icon"]["y"]))
        if wa["temp"]:
            _paste_rs5_string(canvas, "24", wa["temp"]["sprites"], wa["temp"]["x"], wa["temp"]["y"])
        if wa["unit"]:
            canvas.alpha_composite(wa["unit"]["frames"][0], (wa["unit"]["x"], wa["unit"]["y"]))

    wk = build_rs5_weekday_assets(config.get("weekday", {}))
    if wk:
        # Index 10 = English WED (7 + 3)
        canvas.alpha_composite(wk["frames"][10], (wk["x"], wk["y"]))

    da = build_rs5_date_assets(config.get("date", {}))
    if da:
        if da["year"]:
            _paste_rs5_string(canvas, "2026", da["year"]["sprites"], da["year"]["x"], da["year"]["y"])
        if da["month"]:
            _paste_rs5_string(canvas, "05", da["month"]["sprites"], da["month"]["x"], da["month"]["y"])
        if da["sep"]:
            canvas.alpha_composite(da["sep"]["sprite"], (da["sep"]["x"], da["sep"]["y"]))
        if da["day"]:
            _paste_rs5_string(canvas, "20", da["day"]["sprites"], da["day"]["x"], da["day"]["y"])

    clk = build_rs5_clock_assets(config.get("digital_clock", {}))
    if clk:
        _paste_rs5_string(canvas, "10", clk["hour"]["sprites"], clk["hour"]["x"], clk["hour"]["y"])
        if clk["colon"]:
            canvas.alpha_composite(clk["colon"]["sprite"], (clk["colon"]["x"], clk["colon"]["y"]))
        _paste_rs5_string(canvas, "08", clk["min"]["sprites"], clk["min"]["x"], clk["min"]["y"])
        if clk["sec"]:
            _paste_rs5_string(canvas, f"{sec_val:02d}", clk["sec"]["sprites"], clk["sec"]["x"], clk["sec"]["y"])
        if clk["ampm"]:
            canvas.alpha_composite(clk["ampm"]["frames"][2], (clk["ampm"]["x"], clk["ampm"]["y"]))

    if telem:
        for it in telem["items"]:
            _paste_rs5_string(canvas, it["sample"], telem["sprites"], it["x"], it["y"])
        if telem["pct"]:
            canvas.alpha_composite(telem["pct"]["sprite"], (telem["pct"]["x"], telem["pct"]["y"]))
        if telem["dist_unit"]:
            canvas.alpha_composite(telem["dist_unit"]["frames"][2], (telem["dist_unit"]["x"], telem["dist_unit"]["y"]))

    for h in build_rs5_analog_hands(config.get("analog_hands", {})):
        ang = {0: 304.0, 1: 48.0, 2: (sec_val % 60) * 6.0}[h["hid"]]
        _composite_rotated_rs5_hand(canvas, h, ang)

    return apply_rs5_screen_mask(canvas)


def render_rs5_preview(config: dict) -> Image.Image:
    """Render a static 410x502 preview PNG for a Haylou RS5 config."""
    return _render_rs5_scene(config, anim_frame_idx=0, sec_val=30)


def render_rs5_animated_preview(config: dict):
    """Render an animated GIF preview when an RS5 animated sprite is configured."""
    anim = build_rs5_anim_sprite(config)
    if not anim or len(anim["frames"]) < 2:
        return None, 0
    n = len(anim["frames"])
    frames = [_render_rs5_scene(config, anim_frame_idx=i, sec_val=30 + i, prebuilt_anim=anim) for i in range(n)]
    return frames, anim["interval_ms"]


def _build_rs5_preview_thumbnail(preview_rgba: Image.Image) -> Image.Image:
    """Build the 410x502 `0x0A` watchface-picker thumbnail with subtle RS5 bezel border."""
    thumb = Image.new("RGBA", (RS5_W, RS5_H), (0, 0, 0, 255))
    thumb.paste(preview_rgba, (0, 0), get_rs5_screen_mask())
    # Subtle outer frame edge matching official LS19 0x0A picker thumbnails
    d = ImageDraw.Draw(thumb)
    d.rounded_rectangle(
        [2, 2, RS5_W - 3, RS5_H - 3],
        radius=RS5_CORNER_RADIUS - 2,
        outline=(70, 76, 86, 200),
        width=2,
    )
    return thumb


def _pack_rs5_binary(elements: list[dict], dial_id: int) -> bytes:
    """Assemble a bit-verified Haylou RS5 (LS19) `.bin` binary from element descriptors + encoded blobs.

    Each element dict has:
      etype, w, h, x, y, align, frames, ext, payload (bytes)
    Elements with identical `payload` share the same `data_off` (matching official LS19 dials).
    """
    # Sort strictly in ascending etype order (matches 100% of official LS19 cloud dials)
    sorted_elems = sorted(elements, key=lambda e: (e["etype"], e["y"], e["x"]))
    cnt = len(sorted_elems)
    header_end = 24 + cnt * 24 + 2  # 24B header + N*24B table + 2B 0x0000 gap

    payload_buf = bytearray()
    payload_cache: dict[bytes, int] = {}
    elem_offsets: list[int] = []

    for el in sorted_elems:
        blob = el["payload"]
        cached_off = payload_cache.get(blob)
        if cached_off is not None:
            elem_offsets.append(cached_off)
        else:
            off = header_end + len(payload_buf)
            payload_cache[blob] = off
            elem_offsets.append(off)
            payload_buf.extend(blob)

    table = bytearray(cnt * 24 + 2)  # last 2 bytes remain 0x00 0x00
    for idx, el in enumerate(sorted_elems):
        struct.pack_into(
            "<HHIHHHHII",
            table,
            idx * 24,
            el["etype"],
            el["w"],
            elem_offsets[idx],
            el["h"],
            el["x"],
            el["y"],
            el["align"],
            el["frames"],
            el["ext"],
        )

    body = bytes(table) + bytes(payload_buf)
    crc = zlib.crc32(body) & 0xFFFFFFFF
    header = struct.pack(
        "<IIIHHBBBBB3B",
        dial_id & 0xFFFFFFFF,
        len(body),
        crc,
        RS5_W,
        RS5_H,
        1,     # version
        1,     # dial_type
        0xFF,  # reserved
        2,     # compress_mode = 2 (row-indexed RGB565 RLE)
        cnt,
        0xFF,
        0xFF,
        0xFF,
    )
    return header + body


def _derive_rs5_dial_id(config: dict) -> int:
    """Derive a stable non-colliding RS5 dial_id in 0x00900001..0x009FFFFF."""
    explicit = config.get("rs5_dial_id")
    if isinstance(explicit, int) and explicit > 0:
        return explicit & 0xFFFFFFFF
    digest = hashlib.sha256(repr(sorted(config.items())).encode("utf-8", "replace")).digest()
    lo = struct.unpack_from("<I", digest, 0)[0] & 0x000FFFFF
    return 0x00900001 | lo


def compile_rs5_config_to_bin(config: dict, out_bin_path: str, save_preview_path: str | None = None) -> str:
    """Compile a Watchface Studio config into a verified Haylou RS5 (LS19, 410x502) `.bin` file."""
    from watchface_compiler import _posterize_for_rle

    preview_full = render_rs5_preview(config)
    if save_preview_path:
        os.makedirs(os.path.dirname(os.path.abspath(save_preview_path)), exist_ok=True)
        preview_full.save(save_preview_path)

    telem = build_rs5_telemetry_assets(config.get("telemetry", {}))
    tap_ov = _build_rs5_tap_switch_overlay(config)
    gauges, static_gauges = build_rs5_gauges(config, tap_overlay=tap_ov)
    bg_clean = _build_rs5_static_background_layer(config, telem_assets=telem, tap_overlay=tap_ov, static_gauges=static_gauges)
    prev_thumb = _build_rs5_preview_thumbnail(preview_full)

    clk = build_rs5_clock_assets(config.get("digital_clock", {}))
    da = build_rs5_date_assets(config.get("date", {}))
    wk = build_rs5_weekday_assets(config.get("weekday", {}))
    wa = build_rs5_weather_assets(config.get("weather", {}))
    bt = build_rs5_bluetooth_assets(config.get("bluetooth", {}))
    hands = build_rs5_analog_hands(config.get("analog_hands", {}))
    dial_id = _derive_rs5_dial_id(config)

    def encode_frames_rle(frames: list[Image.Image], transparent_black: bool = True) -> bytes:
        return b"".join(encode_rs5_rle_rgb565(f, transparent_black=transparent_black) for f in frames)

    def assemble(posterize_bits: int | None = None) -> bytes:
        bg_use = _posterize_for_rle(bg_clean, bits=posterize_bits) if posterize_bits else bg_clean
        pv_use = _posterize_for_rle(prev_thumb, bits=posterize_bits) if posterize_bits else prev_thumb

        elements: list[dict] = [
            {
                "etype": RS5_OP_PREVIEW,
                "w": RS5_W,
                "h": RS5_H,
                "x": 0,
                "y": 0,
                "align": 0,
                "frames": 1,
                "ext": 0,
                "payload": encode_rs5_rle_rgb565(pv_use, transparent_black=False),
            },
            {
                "etype": RS5_OP_BACKGROUND,
                "w": RS5_W,
                "h": RS5_H,
                "x": 0,
                "y": 0,
                "align": 0,
                "frames": 1,
                "ext": 0,
                "payload": encode_rs5_rle_rgb565(bg_use, transparent_black=False),
            },
        ]

        # Analog hands (raw big-endian RGB565, centered at 205, 251)
        for h in hands:
            elements.append({
                "etype": h["opcode"],
                "w": h["w"],
                "h": h["h"],
                "x": RS5_CX,
                "y": RS5_CY,
                "align": 0,
                "frames": 1,
                "ext": h["ext"],
                "payload": encode_rs5_raw_rgb565(h["img"], transparent_black=True),
            })

        # Digital clock
        if clk:
            hr_payload = encode_frames_rle(clk["hour"]["sprites"])
            mn_payload = hr_payload if (clk["min"]["sprites"] is clk["hour"]["sprites"]) else encode_frames_rle(clk["min"]["sprites"])
            elements.append({
                "etype": RS5_OP_HOUR,
                "w": clk["hour"]["dw"], "h": clk["hour"]["dh"],
                "x": clk["hour"]["x"], "y": clk["hour"]["y"],
                "align": 0, "frames": 14, "ext": 0, "payload": hr_payload,
            })
            elements.append({
                "etype": RS5_OP_MIN,
                "w": clk["min"]["dw"], "h": clk["min"]["dh"],
                "x": clk["min"]["x"], "y": clk["min"]["y"],
                "align": 0, "frames": 14, "ext": 0, "payload": mn_payload,
            })
            if clk["colon"]:
                cs = clk["colon"]["sprite"]
                elements.append({
                    "etype": RS5_OP_TIME_COLON,
                    "w": cs.width, "h": cs.height,
                    "x": clk["colon"]["x"], "y": clk["colon"]["y"],
                    "align": 0, "frames": 1, "ext": 0,
                    "payload": encode_rs5_rle_rgb565(cs, transparent_black=True),
                })
            if clk["sec"]:
                elements.append({
                    "etype": RS5_OP_SEC,
                    "w": clk["sec"]["dw"], "h": clk["sec"]["dh"],
                    "x": clk["sec"]["x"], "y": clk["sec"]["y"],
                    "align": 0, "frames": 14, "ext": 0,
                    "payload": encode_frames_rle(clk["sec"]["sprites"]),
                })
            if clk["ampm"]:
                elements.append({
                    "etype": RS5_OP_AMPM,
                    "w": clk["ampm"]["w"], "h": clk["ampm"]["h"],
                    "x": clk["ampm"]["x"], "y": clk["ampm"]["y"],
                    "align": 0, "frames": 4, "ext": 0,
                    "payload": encode_frames_rle(clk["ampm"]["frames"]),
                })

        # Date & Year
        if da:
            date_payload = encode_frames_rle(da["sprites"])
            if da["month"]:
                elements.append({
                    "etype": RS5_OP_MONTH,
                    "w": da["dw"], "h": da["dh"],
                    "x": da["month"]["x"], "y": da["month"]["y"],
                    "align": 0, "frames": 14, "ext": 0, "payload": date_payload,
                })
            if da["day"]:
                elements.append({
                    "etype": RS5_OP_DAY,
                    "w": da["dw"], "h": da["dh"],
                    "x": da["day"]["x"], "y": da["day"]["y"],
                    "align": 0, "frames": 14, "ext": 0, "payload": date_payload,
                })
            if da["sep"]:
                sp = da["sep"]["sprite"]
                elements.append({
                    "etype": RS5_OP_DATE_SEP,
                    "w": sp.width, "h": sp.height,
                    "x": da["sep"]["x"], "y": da["sep"]["y"],
                    "align": 0, "frames": 1, "ext": 0,
                    "payload": encode_rs5_rle_rgb565(sp, transparent_black=True),
                })
            if da["year"]:
                yr = da["year"]
                yr_payload = date_payload if (yr["sprites"] is da["sprites"]) else encode_frames_rle(yr["sprites"])
                elements.append({
                    "etype": RS5_OP_YEAR,
                    "w": yr["dw"], "h": yr["dh"],
                    "x": yr["x"], "y": yr["y"],
                    "align": 0, "frames": 14, "ext": 0, "payload": yr_payload,
                })

        # Weekday
        if wk:
            elements.append({
                "etype": RS5_OP_WEEKDAY,
                "w": wk["w"], "h": wk["h"],
                "x": wk["x"], "y": wk["y"],
                "align": 0, "frames": len(wk["frames"]), "ext": 0,
                "payload": encode_frames_rle(wk["frames"]),
            })

        # Telemetry
        if telem:
            telem_payload = encode_frames_rle(telem["sprites"])
            for it in telem["items"]:
                elements.append({
                    "etype": it["opcode"],
                    "w": it["dw"], "h": it["dh"],
                    "x": it["x"], "y": it["y"],
                    "align": 0, "frames": 14, "ext": 0, "payload": telem_payload,
                })
            if telem["pct"]:
                ps = telem["pct"]["sprite"]
                elements.append({
                    "etype": RS5_OP_PERCENT_SIGN,
                    "w": ps.width, "h": ps.height,
                    "x": telem["pct"]["x"], "y": telem["pct"]["y"],
                    "align": 0, "frames": 1, "ext": 0,
                    "payload": encode_rs5_rle_rgb565(ps, transparent_black=True),
                })
            if telem["dist_unit"]:
                du = telem["dist_unit"]
                elements.append({
                    "etype": RS5_OP_DIST_UNIT,
                    "w": du["w"], "h": du["h"],
                    "x": du["x"], "y": du["y"],
                    "align": 0, "frames": len(du["frames"]), "ext": 0,
                    "payload": encode_frames_rle(du["frames"]),
                })

        # Progress gauges (0x08 Battery, 0x20 Steps, 0x47 Kcal, 0x12 HR/Active)
        seen_gauge_ops: set[int] = set()
        for g in gauges:
            if g["opcode"] in seen_gauge_ops:
                continue
            seen_gauge_ops.add(g["opcode"])
            g_frames = g["frames"]
            if posterize_bits and (g["w"] >= 180 or g["h"] >= 180):
                g_frames = [_posterize_for_rle(f, bits=posterize_bits) for f in g_frames]
            elements.append({
                "etype": g["opcode"],
                "w": g["w"], "h": g["h"],
                "x": g["x"], "y": g["y"],
                "align": 0, "frames": len(g_frames), "ext": 0,
                "payload": encode_frames_rle(g_frames),
            })

        # Weather
        if wa:
            if wa["icon"]:
                ic = wa["icon"]
                elements.append({
                    "etype": RS5_OP_WEATHER_ICON,
                    "w": ic["w"], "h": ic["h"],
                    "x": ic["x"], "y": ic["y"],
                    "align": 0, "frames": len(ic["frames"]), "ext": 0,
                    "payload": encode_frames_rle(ic["frames"]),
                })
            if wa["temp"]:
                tp = wa["temp"]
                elements.append({
                    "etype": RS5_OP_TEMPERATURE,
                    "w": tp["dw"], "h": tp["dh"],
                    "x": tp["x"], "y": tp["y"],
                    "align": 0, "frames": 14, "ext": 0,
                    "payload": encode_frames_rle(tp["sprites"]),
                })
            if wa["unit"]:
                un = wa["unit"]
                elements.append({
                    "etype": RS5_OP_TEMP_UNIT,
                    "w": un["w"], "h": un["h"],
                    "x": un["x"], "y": un["y"],
                    "align": 0, "frames": len(un["frames"]), "ext": 0,
                    "payload": encode_frames_rle(un["frames"]),
                })

        # Bluetooth
        if bt:
            elements.append({
                "etype": RS5_OP_BLUETOOTH,
                "w": bt["w"], "h": bt["h"],
                "x": bt["x"], "y": bt["y"],
                "align": 0, "frames": 2, "ext": 0,
                "payload": encode_frames_rle(bt["frames"]),
            })

        # Animated Sprite (0x18)
        anim = build_rs5_anim_sprite(config, posterize_bits=posterize_bits)
        if anim:
            elements.append({
                "etype": RS5_OP_ANIM_SPRITE,
                "w": anim["w"], "h": anim["h"],
                "x": anim["x"], "y": anim["y"],
                "align": anim["interval_ms"], "frames": len(anim["frames"]), "ext": 0,
                "payload": encode_frames_rle(anim["frames"]),
            })

        # Pure-photo / zero-widget safety guard: ensure at least a clock element exists
        # (matches official LS19 cloud dials, which always have >= 4 elements including time)
        if len(elements) == 2:
            blank = Image.new("RGBA", (4, 4), (0, 0, 0, 0))
            blank_14 = encode_frames_rle([blank] * 14, transparent_black=True)
            elements.append({
                "etype": RS5_OP_HOUR, "w": 4, "h": 4, "x": 0, "y": 0,
                "align": 0, "frames": 14, "ext": 0, "payload": blank_14,
            })
            elements.append({
                "etype": RS5_OP_MIN, "w": 4, "h": 4, "x": 4, "y": 0,
                "align": 0, "frames": 14, "ext": 0, "payload": blank_14,
            })

        return _pack_rs5_binary(elements, dial_id=dial_id)

    raw_bin = assemble(posterize_bits=None)
    if len(raw_bin) > RS5_MAX_BIN_BYTES:
        for bits in (5, 4, 3):
            cand = assemble(posterize_bits=bits)
            if len(cand) <= RS5_MAX_BIN_BYTES:
                raw_bin = cand
                break
            raw_bin = cand

    os.makedirs(os.path.dirname(os.path.abspath(out_bin_path)), exist_ok=True)
    with open(out_bin_path, "wb") as f:
        f.write(raw_bin)
    return out_bin_path


def adapt_watch4s_config_to_rs5(cfg: dict) -> dict:
    """Adapt any Watch 4S (466x466) watchface config cleanly to Haylou RS5 (410x502).

    Maps the 466x466 dial coordinate space uniformly onto the centered 410x410 dial box
    (x -> round(x * 410/466), y -> 46 + round(y * 410/466)) so circular artwork, date
    windows, subdial arcs, animated tourbillons/knights, and Pip-Boy boxes align pixel-exact
    without aspect distortion or corner clipping.
    """
    import copy

    out = copy.deepcopy(cfg or {})
    if str(out.get("device", "")).strip().lower() in ("rs5", "ls19", "haylou_rs5"):
        out["device"] = "rs5"
        return out

    s = W4S_DIAL_SCALE
    yoff = W4S_DIAL_YOFF

    def mx(v):
        return max(4, min(RS5_W - 4, int(round(float(v) * s))))

    def my(v):
        return max(4, min(RS5_H - 4, yoff + int(round(float(v) * s))))

    def ms(v, lo=8, hi=240):
        return max(lo, min(hi, int(round(float(v) * s))))

    out["device"] = "rs5"

    clk = out.get("digital_clock")
    if isinstance(clk, dict):
        if "x" in clk: clk["x"] = mx(clk["x"])
        if "y" in clk: clk["y"] = my(clk["y"])
        if "font_size" in clk: clk["font_size"] = ms(clk["font_size"], 14, 136)
        if "seconds_size" in clk: clk["seconds_size"] = ms(clk["seconds_size"], 12, 64)
        if clk.get("seconds_x") is not None: clk["seconds_x"] = mx(clk["seconds_x"])
        if clk.get("seconds_y") is not None: clk["seconds_y"] = my(clk["seconds_y"])
        if "ampm_size" in clk: clk["ampm_size"] = ms(clk["ampm_size"], 12, 36)
        if clk.get("ampm_x") is not None: clk["ampm_x"] = mx(clk["ampm_x"])
        if clk.get("ampm_y") is not None: clk["ampm_y"] = my(clk["ampm_y"])

    dt = out.get("date")
    if isinstance(dt, dict):
        if "x" in dt: dt["x"] = mx(dt["x"])
        if "y" in dt: dt["y"] = my(dt["y"])
        if "font_size" in dt: dt["font_size"] = ms(dt["font_size"], 12, 64)
        if dt.get("year_x") is not None: dt["year_x"] = mx(dt["year_x"])
        if dt.get("year_y") is not None: dt["year_y"] = my(dt["year_y"])
        if dt.get("year_size") is not None: dt["year_size"] = ms(dt["year_size"], 12, 48)

    wk = out.get("weekday")
    if isinstance(wk, dict):
        if "x" in wk: wk["x"] = mx(wk["x"])
        if "y" in wk: wk["y"] = my(wk["y"])
        if "font_size" in wk: wk["font_size"] = ms(wk["font_size"], 12, 48)

    wa = out.get("weather")
    if isinstance(wa, dict):
        if "icon_x" in wa: wa["icon_x"] = mx(wa["icon_x"])
        if "icon_y" in wa: wa["icon_y"] = my(wa["icon_y"])
        if "icon_size" in wa: wa["icon_size"] = ms(wa["icon_size"], 18, 96)
        if "temp_x" in wa: wa["temp_x"] = mx(wa["temp_x"])
        if "temp_y" in wa: wa["temp_y"] = my(wa["temp_y"])
        if "font_size" in wa: wa["font_size"] = ms(wa["font_size"], 12, 48)

    bt = out.get("bluetooth")
    if isinstance(bt, dict):
        if "x" in bt: bt["x"] = mx(bt["x"])
        if "y" in bt: bt["y"] = my(bt["y"])
        if "size" in bt: bt["size"] = ms(bt["size"], 14, 48)

    telem = out.get("telemetry")
    if isinstance(telem, dict):
        if "font_size" in telem: telem["font_size"] = ms(telem["font_size"], 12, 42)
        t_y_nudge = int(round(float(telem.get("font_size", 18)) * 0.55))
        for mk in ("steps", "heart_rate", "calories", "distance", "battery_pct", "distance_unit"):
            m = telem.get(mk)
            if isinstance(m, dict):
                if "x" in m: m["x"] = mx(m["x"])
                if "y" in m: m["y"] = min(RS5_H - 6, my(m["y"]) + (0 if mk == "distance_unit" else t_y_nudge))
                if "font_size" in m: m["font_size"] = ms(m["font_size"], 10, 36)

    for g in (out.get("gauges") or []):
        if not isinstance(g, dict):
            continue
        if g.get("style") not in _W4S_FULL_DIAL_GAUGE_STYLES:
            if "x" in g: g["x"] = mx(g["x"])
            if "y" in g: g["y"] = my(g["y"])
            if "width" in g: g["width"] = ms(g["width"], 24, 320)
            if "height" in g: g["height"] = ms(g["height"], 8, 60)
            if "size" in g: g["size"] = ms(g["size"], 24, 240)

    for ov in (out.get("overlays") or []):
        if isinstance(ov, dict):
            if "x" in ov: ov["x"] = mx(ov["x"])
            if "y" in ov: ov["y"] = my(ov["y"])
            if "size" in ov: ov["size"] = ms(ov["size"], 16, RS5_W)

    for lb in (out.get("text_labels") or []):
        if isinstance(lb, dict):
            if "x" in lb: lb["x"] = mx(lb["x"])
            if "y" in lb: lb["y"] = my(lb["y"])
            if "font_size" in lb: lb["font_size"] = ms(lb["font_size"], 11, 64)
            if str(lb.get("text", "")).upper() == "WATCH 4S PRO":
                lb["text"] = "HAYLOU RS5"

    for sp in (out.get("anim_sprites") or []):
        if isinstance(sp, dict):
            if "x" in sp: sp["x"] = mx(sp["x"])
            if "y" in sp: sp["y"] = my(sp["y"])
            if "size" in sp: sp["size"] = ms(sp["size"], 24, RS5_W - 16)

    return out


if __name__ == "__main__":
    import json

    parser = argparse.ArgumentParser(
        description="Haylou RS5 (LS19, 410x502) Watchface Compiler & Binary Inspector"
    )
    parser.add_argument("bin_file", nargs="?", help="Path to a Haylou RS5 .bin file to inspect")
    parser.add_argument("--compile", dest="compile_cfg", default=None,
                        help="Compile a Studio config.json (auto-adapting Watch 4S configs to RS5 410x502)")
    parser.add_argument("-o", "--out", default=None, help="Output .bin path when using --compile")
    parser.add_argument("--save-preview", default=None, help="Optional PNG path to dump rendered/decoded 410x502 preview")
    parser.add_argument(
        "--push",
        action="store_true",
        help="Push the RS5 .bin via ADB to /sdcard/Android/data/com.yingsheng.hayloufun/cache/dial/rect_410x502/ls19plate.bin",
    )
    args = parser.parse_args()

    if args.compile_cfg:
        with open(args.compile_cfg, "r", encoding="utf-8") as cf:
            cfg = json.load(cf)
        if isinstance(cfg.get("config"), dict):
            inner = cfg.pop("config")
            for k, v in inner.items():
                cfg.setdefault(k, v)
        cfg = adapt_watch4s_config_to_rs5(cfg)
        out_path = args.out or (os.path.splitext(args.compile_cfg)[0] + "_rs5.bin")
        compile_rs5_config_to_bin(cfg, out_path, save_preview_path=args.save_preview)
        info = inspect_rs5_bin(out_path)
        print(f"Compiled RS5 .bin -> {out_path}")
        print(f"Valid: {info['valid']} | {info.get('width')}x{info.get('height')} | Size: {info['size_bytes']:,} B ({info['size_bytes']/1024:.1f} KB) | CRC32 OK: {info.get('crc32_ok')} | Elements: {info.get('element_count')}")
        if info["errors"]:
            for e in info["errors"]:
                print("  ERROR:", e)
            sys.exit(1)
        if args.save_preview:
            print(f"Saved preview -> {args.save_preview}")
        if args.push:
            from watchface_bin_maker import push_bin_to_phone
            if not push_bin_to_phone(out_path, device="rs5"):
                sys.exit(1)
        sys.exit(0)

    if not args.bin_file:
        parser.error("Provide a .bin file to inspect, or --compile <config.json>.")

    info = inspect_rs5_bin(args.bin_file)
    print(f"Valid: {info['valid']} | Device: {info['device']} | {info.get('width')}x{info.get('height')} | Size: {info['size_bytes']:,} B ({info['size_bytes']/1024:.1f} KB)")
    print(f"Dial ID: 0x{info.get('dial_id', 0):08x} | Compress: {info.get('compress_mode')} | CRC32 OK: {info.get('crc32_ok')} | Elements: {info.get('element_count')}")
    for el in info.get("elements", []):
        print(f"  #{el['index']:02d} 0x{el['etype']:02x} ({el['name']:15s}) {el['w']:3d}x{el['h']:3d} @({el['x']:3d},{el['y']:3d}) al={el['align']:3d} fc={el['frames']:2d} off=0x{el['off']:06x} ext=0x{el['extra']:08x}")
    if info["errors"]:
        print("ERRORS:")
        for e in info["errors"]:
            print("  -", e)
    if args.save_preview:
        decode_rs5_bin_preview(args.bin_file).save(args.save_preview)
        print(f"Saved preview -> {args.save_preview}")
    if args.push:
        if not info["valid"]:
            print("[-] Refusing to push invalid RS5 .bin.")
            sys.exit(1)
        from watchface_bin_maker import push_bin_to_phone
        if not push_bin_to_phone(args.bin_file, device="rs5"):
            sys.exit(1)
