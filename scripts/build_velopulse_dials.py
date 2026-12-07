"""Rebuild the Watch 4S dial library bundled in VeloPulse (xoss-fit-merger/app/src/main/assets/dials/).

Each dial is compiled from the Studio's own built-in template, so the app ships exactly what the
desktop Studio exports, including dial artwork, custom hands and sprites (`builtin://` assets).

Steps:
  1. Start the Studio:  STUDIO_NO_BROWSER=1 python studio/server.py
  2. Run:               python scripts/build_velopulse_dials.py

The template configs are read from the running Studio page with Playwright (`pip install playwright`;
it drives the installed Chrome). Every compiled `.bin` must pass the size ceiling and a check that
its background is not left empty, then `.bin`, the 200x200 circular WebP preview and `catalog.json`
sizes are rewritten in place.
"""

from __future__ import annotations

import argparse
import io
import json
import math
import os
import sys
import tempfile

from PIL import Image, ImageDraw

ROOT = os.path.realpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
sys.path.insert(0, os.path.join(ROOT, "scripts"))
sys.path.insert(0, os.path.join(ROOT, "studio"))

import server as studio_server  # noqa: E402  (studio/server.py; no side effects on import)
from watchface_compiler import compile_config_to_bin  # noqa: E402

DIALS_DIR = os.path.join(ROOT, "xoss-fit-merger", "app", "src", "main", "assets", "dials")
MAX_BIN_BYTES = 960 * 1024
PREVIEW_PX = 200


def extract_configs(studio_url: str, template_ids: list[str]) -> dict[str, dict]:
    from playwright.sync_api import sync_playwright

    configs = {}
    with sync_playwright() as p:
        browser = p.chromium.launch(channel="chrome", headless=True)
        page = browser.new_page()
        page.goto(studio_url)
        page.wait_for_timeout(1500)
        for tid in template_ids:
            page.evaluate("t => applyTemplate(t)", tid)
            page.wait_for_timeout(800)
            configs[tid] = page.evaluate("getConfig()")
        browser.close()
    return configs


def circular_preview(png_path: str) -> bytes:
    im = Image.open(png_path).convert("RGBA").resize((PREVIEW_PX, PREVIEW_PX), Image.Resampling.LANCZOS)
    mask = Image.new("L", (PREVIEW_PX * 4, PREVIEW_PX * 4), 0)
    ImageDraw.Draw(mask).ellipse((0, 0, PREVIEW_PX * 4 - 1, PREVIEW_PX * 4 - 1), fill=255)
    mask = mask.resize((PREVIEW_PX, PREVIEW_PX), Image.Resampling.LANCZOS)
    im.putalpha(Image.composite(im.getchannel("A"), Image.new("L", im.size, 0), mask))
    buf = io.BytesIO()
    im.save(buf, "WEBP", quality=82, method=6)
    return buf.getvalue()


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--studio", default="http://127.0.0.1:8466/", help="URL of the running Studio")
    ap.add_argument("--only", nargs="*", help="Rebuild only these catalog ids")
    args = ap.parse_args()

    catalog_path = os.path.join(DIALS_DIR, "catalog.json")
    catalog = json.load(open(catalog_path, encoding="utf-8"))
    entries = [e for e in catalog if not args.only or e["id"] in args.only]
    configs = extract_configs(args.studio, [e["id"] for e in entries])

    failures = []
    with tempfile.TemporaryDirectory() as td:
        for e in entries:
            cfg = configs[e["id"]]
            uses_image_bg = cfg.get("background", {}).get("mode") in ("image", "animated_gif")
            resolved = studio_server.resolve_config_assets(cfg, temp_dir=td)
            out_bin = os.path.join(td, f"{e['id']}.bin")
            out_png = os.path.join(td, f"{e['id']}.png")
            compile_config_to_bin(resolved, out_bin, save_preview_path=out_png)
            data = open(out_bin, "rb").read()
            if len(data) > MAX_BIN_BYTES:
                failures.append(f"{e['id']}: {len(data):,} B exceeds 960 KB")
                continue
            if uses_image_bg and not resolved.get("background", {}).get("image_path"):
                failures.append(f"{e['id']}: background image did not resolve")
                continue
            with open(os.path.join(ROOT, "xoss-fit-merger", "app", "src", "main", "assets", e["binAsset"]), "wb") as f:
                f.write(data)
            with open(os.path.join(ROOT, "xoss-fit-merger", "app", "src", "main", "assets", e["previewAsset"]), "wb") as f:
                f.write(circular_preview(out_png))
            sectors = math.ceil(len(data) / 4096)
            e.update(sizeBytes=len(data), sectors=sectors, subtitle=f"{len(data) // 1024} KB · {sectors} sectors")
            print(f"  {e['id']:24s} {len(data):>9,} B  {sectors:3d} sectors")

    with open(catalog_path, "w", encoding="utf-8", newline="\r\n") as f:  # catalog.json is committed with CRLF
        json.dump(catalog, f, indent=2)
        f.write("\n")

    for msg in failures:
        print(f"[!] {msg}")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
