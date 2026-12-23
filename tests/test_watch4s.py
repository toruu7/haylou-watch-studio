"""Automated regression tests for Haylou Watch 4S compiler, DEX/APK signer, and Studio security."""

from __future__ import annotations

import hashlib
import json
import os
import struct
import sys
import tempfile
import unittest
import zipfile
import zlib

from PIL import Image

REPO_ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
SCRIPTS_DIR = os.path.join(REPO_ROOT, "scripts")
STUDIO_DIR = os.path.join(REPO_ROOT, "studio")
TOOLS_DIR = os.path.join(REPO_ROOT, "tools")
VOICE_BRIDGE_DIR = os.path.join(REPO_ROOT, "tools", "voice_bridge")
for p in (SCRIPTS_DIR, STUDIO_DIR, TOOLS_DIR, VOICE_BRIDGE_DIR):
    if p not in sys.path:
        sys.path.insert(0, p)

import amazfit_unpacker
import apk_signer
import crypto_envelope
import dex_patcher_lib
import jieli_fw_repacker
import jieli_fw_unpacker
import pc_listener
import server as studio_server
import watch4s_ble_tool
import watchface_bin_maker
import watchface_compiler
import watch_battery_stats
import wrist_macro_controller


class TestWatchfaceCompiler(unittest.TestCase):
    def test_pure_gradient_bin_valid_and_within_budget(self):
        cfg = {
            "background": {"mode": "gradient", "c1": "#08101c", "c2": "#13294b"},
            "digital_clock": {"enabled": False},
            "analog_hands": {"enabled": False},
        }
        with tempfile.TemporaryDirectory() as td:
            out = os.path.join(td, "pure.bin")
            prev = os.path.join(td, "prev.png")
            watchface_compiler.compile_config_to_bin(cfg, out, save_preview_path=prev)
            with open(out, "rb") as f:
                raw = f.read()
            info = watchface_compiler.inspect_watchface_bin(raw)
            self.assertTrue(info["valid"], info.get("errors"))
            self.assertTrue(info["within_flash_budget"])
            self.assertLessEqual(len(raw), watchface_compiler.MAX_WATCH_BIN_BYTES)
            self.assertTrue(os.path.isfile(prev))
            decoded = watchface_compiler.decode_bin_preview(out)
            self.assertEqual(decoded.size, (466, 466))

    def test_multilayer_digital_weather_bt_gauge_compiles(self):
        cfg = {
            "background": {"mode": "gradient", "c1": "#04070d", "c2": "#0d1b2a"},
            "bezel": {"enabled": True, "style": "minimal_dots", "color": "#38bdf8"},
            "digital_clock": {"enabled": True, "layout": "horizontal", "x": 233, "y": 180, "font_size": 56},
            "weather": {"enabled": True, "x": 233, "y": 110},
            "bluetooth": {"enabled": True, "x": 233, "y": 72},
            "gauges": [{"id": "g1", "enabled": True, "metric": "battery", "style": "outer_ring", "color": "#30d158"}],
            "telemetry": {"enabled": True, "steps": {"enabled": True, "x": 150, "y": 310}},
        }
        with tempfile.TemporaryDirectory() as td:
            out = os.path.join(td, "hud.bin")
            watchface_compiler.compile_config_to_bin(cfg, out)
            with open(out, "rb") as f:
                raw = f.read()
            info = watchface_compiler.inspect_watchface_bin(raw)
            self.assertTrue(info["valid"], info.get("errors"))
            self.assertTrue(info["within_flash_budget"])
            opcodes = set(info["opcodes"])
            for expected in ("01 00", "01 02", "01 07", "01 12", "01 14", "01 1b"):
                self.assertIn(expected, opcodes, f"Missing expected opcode {expected} in {opcodes}")

    def test_analog_tap_switch_emits_anim_header_and_dummy_dt0_invariant(self):
        """Regression test for Watch 4S Error Code 3: 01 1a without digital numbers must still emit DT#0."""
        cfg = {
            "background": {"mode": "omnitrix", "omni_style": "alien_force", "omni_color": "green"},
            "tap_switch": {"enabled": True, "mode": "omnitrix"},
            "digital_clock": {"enabled": False},
            "analog_hands": {"enabled": True, "style": "omnitrix_glass"},
        }
        with tempfile.TemporaryDirectory() as td:
            out = os.path.join(td, "tap.bin")
            watchface_compiler.compile_config_to_bin(cfg, out)
            with open(out, "rb") as f:
                raw = f.read()
            info = watchface_compiler.inspect_watchface_bin(raw)
            self.assertTrue(info["valid"], info.get("errors"))
            self.assertTrue(info["has_anim_header"])
            self.assertGreaterEqual(info["digit_tables"], 1)
            self.assertIn("01 1a", info["opcodes"])

    def test_rle_encoder_non_empty_and_4byte_aligned(self):
        img = Image.new("RGBA", (32, 32), (57, 255, 20, 255))
        blob = bytearray(watchface_bin_maker.encode_image_rle_argb565(img))
        watchface_bin_maker.pad4_ff(blob)
        self.assertGreater(len(blob), 32 * 4)
        self.assertEqual(len(blob) % 4, 0)

    def test_builtin_pipboy_3000_template_compiles_under_budget(self):
        pdir = os.path.join(REPO_ROOT, "studio", "assets", "pipboy_3000")
        frames = []
        for name in ("green", "amber", "cyan", "red"):
            fp = os.path.join(pdir, f"bg_pipboy_{name}.png")
            self.assertTrue(os.path.isfile(fp), f"Missing {fp}")
            frames.append({"label": name, "image_path": fp})
        cfg = {
            "layer_order": ["background", "tap_switch", "gauges", "weather", "weekday", "date", "clock", "telemetry"],
            "background": {"mode": "solid", "color": "#000000", "color2": "#000000", "brightness": 100, "vignette": 0},
            "tap_switch": {"enabled": True, "mode": "custom_images", "size": 466, "circular": True, "opacity": 100, "brightness": 100, "x": 233, "y": 233, "frames": frames},
            "weekday": {"enabled": True, "x": 233, "y": 36, "font_size": 28, "color": "#f0fff6", "stroke_width": 0, "uppercase": True},
            "date": {"enabled": True, "format": "DD/MM", "show_year": True, "x": 125, "y": 90, "font_size": 18, "color": "#f0fff6", "stroke_width": 0},
            "weather": {"enabled": True, "show_icon": True, "icon_style": "mono", "icon_color": "#f0fff6", "icon_size": 30, "icon_x": 332, "icon_y": 92, "show_temp": True, "temp_x": 386, "temp_y": 92, "font_size": 22, "color": "#f0fff6", "stroke_width": 0},
            "digital_clock": {"enabled": True, "layout": "stacked", "x": 374, "y": 232, "font_size": 82, "color": "#ffffff", "color2": "#e0ffe8", "stroke_width": 0, "glow_radius": 1, "spacing": 12, "show_colon": False, "show_seconds": True, "seconds_x": 376, "seconds_y": 348, "seconds_size": 22, "seconds_color": "#f0fff6", "show_ampm": True, "ampm_x": 376, "ampm_y": 376, "ampm_size": 20, "ampm_color": "#f0fff6"},
            "gauges": [
                {"id": "g_kcal", "enabled": True, "metric": "calories", "style": "bar", "x": 134, "y": 166, "width": 86, "height": 10, "color": "#f0fff6", "track_color": "#182420"},
                {"id": "g_hr",   "enabled": True, "metric": "active",   "style": "bar", "x": 122, "y": 230, "width": 84, "height": 10, "color": "#f0fff6", "track_color": "#182420"},
                {"id": "g_dist", "enabled": True, "metric": "distance", "style": "bar", "x": 134, "y": 294, "width": 86, "height": 10, "color": "#f0fff6", "track_color": "#182420"},
                {"id": "g_step", "enabled": True, "metric": "steps",    "style": "bar", "x": 233, "y": 344, "width": 84, "height": 10, "color": "#f0fff6", "track_color": "#182420"},
            ],
            "telemetry": {"enabled": True, "show_icons": False, "font_size": 22, "color": "#f0fff6", "stroke_width": 0, "calories": {"enabled": True, "x": 56, "y": 158, "align": 2}, "heart_rate": {"enabled": True, "x": 44, "y": 222, "align": 2}, "distance": {"enabled": True, "x": 56, "y": 286, "align": 2}, "battery_pct": {"enabled": True, "x": 94, "y": 374, "align": 2}, "steps": {"enabled": True, "x": 233, "y": 372, "align": 2}},
        }
        with tempfile.TemporaryDirectory() as td:
            out = os.path.join(td, "pipboy3000_4theme.bin")
            watchface_compiler.compile_config_to_bin(cfg, out)
            with open(out, "rb") as f:
                raw = f.read()
            info = watchface_compiler.inspect_watchface_bin(raw)
            self.assertTrue(info["valid"], info.get("errors"))
            self.assertTrue(info["within_flash_budget"])
            self.assertIn("01 1a", info["opcodes"])
            self.assertLessEqual(len(raw), watchface_compiler.MAX_WATCH_BIN_BYTES)

    def test_builtin_rpg_boss_battle_template_compiles_under_budget(self):
        rdir = os.path.join(REPO_ROOT, "studio", "assets", "rpg_boss_battle")
        boss_files = ["bg_01_slime.png", "bg_02_dragon.png", "bg_03_mecha.png", "bg_04_lich.png"]
        frames = []
        for fn in boss_files:
            fp = os.path.join(rdir, fn)
            self.assertTrue(os.path.isfile(fp), f"Missing {fp}")
            frames.append({"label": fn, "image_path": fp})
        hero_fp = os.path.join(rdir, "hero_knight_idle.webp")
        self.assertTrue(os.path.isfile(hero_fp), f"Missing {hero_fp}")

        # Verify inverted pixel_bar gauge produces 11 frames where step=0 (full Boss HP) != step=10 (K.O.!)
        _gx, _gy, g_frames = watchface_compiler.build_battery_widget({
            "metric": "steps", "style": "pixel_bar", "invert": True, "ko_text": "K.O.!",
            "color": "#ef4444", "width": 196, "height": 18, "x": 248, "y": 108,
        })
        self.assertEqual(len(g_frames), 11)
        self.assertNotEqual(g_frames[0].tobytes(), g_frames[10].tobytes())

        cfg = {
            "layer_order": ["background", "tap_switch", "anim:an_hero", "gauge:g_boss_hp", "gauge:g_hero_mp", "weather", "weekday", "date", "clock", "telemetry", "bluetooth"],
            "background": {"mode": "solid", "color": "#080a14", "color2": "#080a14", "brightness": 100, "vignette": 0},
            "tap_switch": {"enabled": True, "mode": "custom_images", "size": 466, "circular": True, "opacity": 100, "brightness": 100, "x": 233, "y": 233, "frames": frames},
            "anim_sprites": [{"id": "an_hero", "name": "Pixel Hero Knight", "enabled": True, "image_path": hero_fp, "frames": 6, "fps": 4, "size": 84, "circular": False, "brightness": 100, "x": 120, "y": 306}],
            "gauges": [
                {"id": "g_boss_hp", "enabled": True, "kind": "progress", "metric": "steps", "style": "pixel_bar", "invert": True, "ko_text": "K.O.!", "color": "#ef4444", "track_color": "#161020", "border_color": "#f1f5f9", "width": 196, "height": 18, "thickness": 8, "x": 248, "y": 108},
                {"id": "g_hero_mp", "enabled": True, "kind": "progress", "metric": "battery", "style": "pixel_bar", "invert": False, "color": "#38bdf8", "track_color": "#0c182c", "border_color": "#bae6fd", "width": 132, "height": 14, "thickness": 6, "x": 280, "y": 353},
            ],
            "weekday": {"enabled": True, "x": 158, "y": 50, "font_size": 16, "color": "#fde047", "stroke_width": 1, "uppercase": True},
            "date": {"enabled": True, "format": "MM/DD", "show_year": False, "x": 229, "y": 50, "font_size": 15, "color": "#f8fafc", "stroke_width": 1},
            "weather": {"enabled": True, "show_icon": True, "icon_style": "color", "icon_color": "#38bdf8", "icon_size": 20, "icon_x": 283, "icon_y": 50, "show_temp": True, "temp_x": 312, "temp_y": 50, "font_size": 14, "color": "#e2e8f0", "stroke_width": 1},
            "digital_clock": {"enabled": True, "layout": "horizontal", "x": 263, "y": 306, "font_size": 42, "color": "#ffffff", "color2": "#fde047", "stroke_width": 2, "stroke_color": "#080a14", "glow_radius": 1, "spacing": 2, "show_colon": True, "show_seconds": True, "seconds_size": 18, "seconds_color": "#38bdf8", "show_ampm": False},
            "telemetry": {"enabled": True, "show_icons": False, "font_size": 17, "color": "#f8fafc", "stroke_width": 1, "align": 0, "steps": {"enabled": True, "x": 150, "y": 396, "align": 0}, "heart_rate": {"enabled": True, "x": 266, "y": 396, "align": 0}, "battery_pct": {"enabled": True, "x": 354, "y": 344, "align": 0}},
            "bluetooth": {"enabled": True, "style": "dot_ring", "connected_color": "#38bdf8", "disconnected_color": "#ef4444", "size": 16, "x": 233, "y": 440},
            "analog_hands": {"enabled": False}, "bezel": {"enabled": False},
        }
        with tempfile.TemporaryDirectory() as td:
            out = os.path.join(td, "rpg_boss_battle.bin")
            watchface_compiler.compile_config_to_bin(cfg, out)
            with open(out, "rb") as f:
                raw = f.read()
            info = watchface_compiler.inspect_watchface_bin(raw)
            self.assertTrue(info["valid"], info.get("errors"))
            self.assertTrue(info["within_flash_budget"])
            self.assertTrue(info["has_anim_header"])
            for op in ("01 1a", "01 2e", "01 12", "01 1b", "01 1c", "01 02", "01 18", "01 07", "01 06", "01 15", "01 14"):
                self.assertIn(op, info["opcodes"])
            self.assertLessEqual(len(raw), watchface_compiler.MAX_WATCH_BIN_BYTES)

    def test_builtin_xray_caseback_template_compiles_under_budget(self):
        xdir = os.path.join(REPO_ROOT, "studio", "assets", "xray_caseback")
        layer_files = ["layer_01_dress.png", "layer_02_skeleton.png", "layer_03_blueprint.png", "layer_04_thermal.png"]
        frames = []
        for fn in layer_files:
            fp = os.path.join(xdir, fn)
            self.assertTrue(os.path.isfile(fp), f"Missing {fp}")
            frames.append({"label": fn, "image_path": fp})
        tourb_fp = os.path.join(xdir, "tourbillon_wheel.webp")
        self.assertTrue(os.path.isfile(tourb_fp), f"Missing {tourb_fp}")

        # Verify subdial_arc produces 11 frames at requested compact size
        _gx, _gy, a_frames = watchface_compiler.build_battery_widget({
            "metric": "battery", "style": "subdial_arc", "color": "#f59e0b",
            "thickness": 5, "size": 80, "start_angle": 125, "end_angle": 235, "x": 122, "y": 233,
        })
        self.assertEqual(len(a_frames), 11)
        self.assertEqual(a_frames[0].size, (80, 80))

        cfg = {
            "layer_order": ["background", "tap_switch", "anim:an_tourbillon", "gauge:g_reserve", "weekday", "date", "telemetry", "hands"],
            "background": {"mode": "solid", "color": "#080a10", "color2": "#080a10", "brightness": 100, "vignette": 0},
            "tap_switch": {"enabled": True, "mode": "custom_images", "size": 466, "circular": True, "opacity": 100, "brightness": 100, "x": 233, "y": 233, "frames": frames},
            "anim_sprites": [{"id": "an_tourbillon", "name": "Spinning Tourbillon", "enabled": True, "image_path": tourb_fp, "frames": 8, "fps": 6, "size": 80, "circular": True, "brightness": 100, "x": 233, "y": 326}],
            "gauges": [{"id": "g_reserve", "enabled": True, "kind": "progress", "metric": "battery", "style": "subdial_arc", "color": "#f59e0b", "track_color": "#26303d", "thickness": 5, "size": 80, "start_angle": 125, "end_angle": 235, "x": 122, "y": 233}],
            "weekday": {"enabled": True, "x": 233, "y": 128, "font_size": 17, "color": "#cbd5e1", "stroke_width": 1, "uppercase": True},
            "date": {"enabled": True, "format": "DD", "show_year": False, "x": 348, "y": 233, "font_size": 21, "color": "#f8fafc", "stroke_width": 1},
            "telemetry": {"enabled": True, "show_icons": False, "font_size": 16, "color": "#e2e8f0", "stroke_width": 1, "align": 2, "heart_rate": {"enabled": True, "x": 132, "y": 219, "align": 2}},
            "analog_hands": {"enabled": True, "style": "dauphine", "color": "#f59e0b", "accent_color": "#f1f5f9", "show_seconds": True, "center_cap": True},
            "digital_clock": {"enabled": False}, "bezel": {"enabled": False}, "weather": {"enabled": False}, "bluetooth": {"enabled": False},
        }
        with tempfile.TemporaryDirectory() as td:
            out = os.path.join(td, "xray_caseback.bin")
            watchface_compiler.compile_config_to_bin(cfg, out)
            with open(out, "rb") as f:
                raw = f.read()
            info = watchface_compiler.inspect_watchface_bin(raw)
            self.assertTrue(info["valid"], info.get("errors"))
            self.assertTrue(info["within_flash_budget"])
            self.assertTrue(info["has_anim_header"])
            for op in ("01 1a", "01 2e", "01 12", "01 0a", "01 04", "01 0d", "01 06"):
                self.assertIn(op, info["opcodes"])
            self.assertLessEqual(len(raw), watchface_compiler.MAX_WATCH_BIN_BYTES)

    def test_builtin_seiko_presage_template_compiles_under_budget(self):
        pdir = os.path.join(REPO_ROOT, "studio", "assets", "seiko_presage")
        for fn in ("dial.png", "hand_hour.png", "hand_min.png", "hand_sec.png", "hand_cap.png"):
            self.assertTrue(os.path.isfile(os.path.join(pdir, fn)), f"Missing {fn}")

        # Verify power_reserve_needle generates 11 distinct sweep frames for 0%..100% battery
        _gx, _gy, n_frames = watchface_compiler.build_battery_widget({
            "metric": "battery", "style": "power_reserve_needle", "color": "#dfc173",
            "start_angle": -79, "end_angle": 34, "length": 141, "tail": 0, "x": 233, "y": 233,
        })
        self.assertEqual(len(n_frames), 11)
        self.assertNotEqual(n_frames[0].tobytes(), n_frames[10].tobytes())

        cfg = {
            "layer_order": ["background", "gauge:g_power_reserve", "date", "hands"],
            "background": {"mode": "image", "image_path": os.path.join(pdir, "dial.png"), "brightness": 100, "vignette": 0},
            "gauges": [{"id": "g_power_reserve", "enabled": True, "kind": "progress", "metric": "battery", "style": "power_reserve_needle", "color": "#dfc173", "start_angle": -79, "end_angle": 34, "length": 141, "tail": 0, "x": 233, "y": 233}],
            "date": {"enabled": True, "format": "DD", "show_year": False, "x": 233, "y": 314, "font_size": 18, "spacing": 0, "color": "#ecd38a", "stroke_width": 1, "stroke_color": "#04160e"},
            "analog_hands": {
                "enabled": True, "style": "custom", "exact_pivot": True, "show_seconds": True, "center_cap": True,
                "hour_image_path": os.path.join(pdir, "hand_hour.png"),
                "min_image_path": os.path.join(pdir, "hand_min.png"),
                "sec_image_path": os.path.join(pdir, "hand_sec.png"),
                "cap_image_path": os.path.join(pdir, "hand_cap.png"),
                "hour_length": 152, "min_length": 218, "sec_length": 250,
                "hour_tail_pct": 17.1, "min_tail_pct": 11.9, "sec_tail_pct": 21.6, "cap_size": 22,
            },
            "digital_clock": {"enabled": False}, "bezel": {"enabled": False}, "weather": {"enabled": False},
            "bluetooth": {"enabled": False}, "weekday": {"enabled": False}, "telemetry": {"enabled": False},
        }
        with tempfile.TemporaryDirectory() as td:
            out = os.path.join(td, "seiko_presage.bin")
            watchface_compiler.compile_config_to_bin(cfg, out)
            with open(out, "rb") as f:
                raw = f.read()
            info = watchface_compiler.inspect_watchface_bin(raw)
            self.assertTrue(info["valid"], info.get("errors"))
            self.assertTrue(info["within_flash_budget"])
            for op in ("01 00", "01 12", "01 0d", "01 0a"):
                self.assertIn(op, info["opcodes"])
            self.assertEqual(info["opcodes"].count("01 0a"), 3)
            self.assertLess(len(raw), 256 * 1024, f"Presage exceeded 4x64KB sectors: {len(raw)} B")
            self.assertLessEqual(len(raw), watchface_compiler.MAX_WATCH_BIN_BYTES)

    def test_builtin_seiko_prospex_padi_template_compiles_under_budget(self):
        pdir = os.path.join(REPO_ROOT, "studio", "assets", "seiko_prospex_padi")
        for fn in ("dial.png", "hand_hour.png", "hand_min.png", "hand_sec.png", "hand_cap.png"):
            self.assertTrue(os.path.isfile(os.path.join(pdir, fn)), f"Missing {fn}")

        cfg = {
            "layer_order": ["background", "date", "hands"],
            "background": {"mode": "image", "image_path": os.path.join(pdir, "dial.png"), "brightness": 100, "vignette": 0},
            "date": {"enabled": True, "format": "DD", "show_year": False, "x": 406, "y": 233, "font_size": 26, "spacing": 0, "color": "#c0cf58", "stroke_width": 0, "stroke_color": "#040608"},
            "analog_hands": {
                "enabled": True, "style": "custom", "exact_pivot": True, "show_seconds": True, "center_cap": True,
                "hour_image_path": os.path.join(pdir, "hand_hour.png"),
                "min_image_path": os.path.join(pdir, "hand_min.png"),
                "sec_image_path": os.path.join(pdir, "hand_sec.png"),
                "cap_image_path": os.path.join(pdir, "hand_cap.png"),
                "hour_length": 180, "min_length": 238, "sec_length": 298,
                "hour_tail_pct": 20.0, "min_tail_pct": 15.1, "sec_tail_pct": 24.8, "cap_size": 20,
            },
            "digital_clock": {"enabled": False}, "bezel": {"enabled": False}, "weather": {"enabled": False},
            "bluetooth": {"enabled": False}, "weekday": {"enabled": False}, "telemetry": {"enabled": False},
        }
        with tempfile.TemporaryDirectory() as td:
            out = os.path.join(td, "seiko_prospex_padi.bin")
            watchface_compiler.compile_config_to_bin(cfg, out)
            with open(out, "rb") as f:
                raw = f.read()
            info = watchface_compiler.inspect_watchface_bin(raw)
            self.assertTrue(info["valid"], info.get("errors"))
            self.assertTrue(info["within_flash_budget"])
            for op in ("01 00", "01 0d", "01 0a"):
                self.assertIn(op, info["opcodes"])
            self.assertEqual(info["opcodes"].count("01 0a"), 3)
            self.assertLess(len(raw), 450 * 1024, f"Prospex PADI exceeded 450KB: {len(raw)} B")
            self.assertLessEqual(len(raw), watchface_compiler.MAX_WATCH_BIN_BYTES)

    def test_builtin_montrex_avanti_templates_compile_under_budget(self):
        mdir = os.path.join(REPO_ROOT, "studio", "assets", "montrex_avanti")
        for fn in ("dial_clean.png", "dial_fungus.png", "hand_hour.png", "hand_min.png", "hand_sec.png", "hand_cap.png"):
            self.assertTrue(os.path.isfile(os.path.join(mdir, fn)), f"Missing {fn}")
        mfont = os.path.join(REPO_ROOT, "studio", "assets", "fonts", "MontrexAvantiDate.ttf")
        self.assertTrue(os.path.isfile(mfont), f"Missing {mfont}")
        fonts = studio_server.get_all_fonts()
        self.assertTrue(
            any(f["label"] == "Montrex Avanti Date (Built-in)" and os.path.realpath(f["path"]) == os.path.realpath(mfont) for f in fonts),
            f"Montrex Avanti Date font not listed in Studio fonts: {fonts[:5]}",
        )

        for variant in ("dial_clean.png", "dial_fungus.png"):
            cfg = {
                "layer_order": ["background", "date", "hands"],
                "background": {"mode": "image", "image_path": os.path.join(mdir, variant), "brightness": 100, "vignette": 0},
                "date": {
                    "enabled": True, "format": "DD", "show_year": False,
                    "font_path": "builtin://fonts/MontrexAvantiDate.ttf",
                    "x": 355, "y": 233, "font_size": 18, "spacing": 0,
                    "color": "#1c2024", "stroke_width": 0, "stroke_color": "#f8f9f6",
                },
                "analog_hands": {
                    "enabled": True, "style": "custom", "exact_pivot": True, "show_seconds": True, "center_cap": True,
                    "hour_image_path": os.path.join(mdir, "hand_hour.png"),
                    "min_image_path": os.path.join(mdir, "hand_min.png"),
                    "sec_image_path": os.path.join(mdir, "hand_sec.png"),
                    "cap_image_path": os.path.join(mdir, "hand_cap.png"),
                    "hour_length": 146, "min_length": 198, "sec_length": 243,
                    "hour_tail_pct": 15.8, "min_tail_pct": 12.6, "sec_tail_pct": 18.1, "cap_size": 24,
                },
                "digital_clock": {"enabled": False}, "bezel": {"enabled": False}, "weather": {"enabled": False},
                "bluetooth": {"enabled": False}, "weekday": {"enabled": False}, "telemetry": {"enabled": False},
            }
            with tempfile.TemporaryDirectory() as td:
                out = os.path.join(td, f"{variant}.bin")
                watchface_compiler.compile_config_to_bin(cfg, out)
                with open(out, "rb") as f:
                    raw = f.read()
                info = watchface_compiler.inspect_watchface_bin(raw)
                self.assertTrue(info["valid"], info.get("errors"))
                self.assertTrue(info["within_flash_budget"])
                for op in ("01 00", "01 0d", "01 0a"):
                    self.assertIn(op, info["opcodes"])
                self.assertEqual(info["opcodes"].count("01 0a"), 3)
                self.assertLess(len(raw), 192 * 1024, f"Montrex {variant} exceeded 3x64KB sectors: {len(raw)} B")
                self.assertLessEqual(len(raw), watchface_compiler.MAX_WATCH_BIN_BYTES)

    def test_builtin_pipboy_3000_static_template_compiles_under_budget(self):
        bg_fp = os.path.join(REPO_ROOT, "studio", "assets", "pipboy_3000", "bg_pipboy_green.png")
        self.assertTrue(os.path.isfile(bg_fp), f"Missing {bg_fp}")
        cfg = {
            "layer_order": ["background", "gauge:g_kcal", "gauge:g_hr", "gauge:g_dist", "gauge:g_step", "weather", "weekday", "date", "clock", "telemetry"],
            "background": {"mode": "image", "image_path": bg_fp, "brightness": 100, "vignette": 0},
            "tap_switch": {"enabled": False},
            "weekday": {"enabled": True, "x": 233, "y": 45, "font_size": 28, "color": "#08f17a", "uppercase": True},
            "date": {"enabled": True, "format": "DD/MM", "month_uppercase": True, "show_year": False, "x": 125, "y": 90, "font_size": 18, "color": "#08f17a", "stroke_width": 0},
            "weather": {"enabled": True, "show_icon": False, "show_temp": True, "temp_x": 357, "temp_y": 87, "font_size": 18, "color": "#08f17a", "align": 2, "unit_preview": "C"},
            "digital_clock": {"enabled": True, "layout": "stacked", "x": 374, "y": 232, "font_size": 82, "color": "#08f17a", "color2": "#08f17a", "stroke_width": 0, "glow_radius": 1, "spacing": 12, "show_colon": False, "show_seconds": False, "show_ampm": True, "ampm_x": 373, "ampm_y": 349, "ampm_size": 20, "ampm_color": "#08f17a"},
            "gauges": [
                {"id": "g_kcal", "enabled": True, "kind": "progress", "metric": "calories", "style": "bar", "x": 134, "y": 164, "width": 86, "height": 10, "color": "#08f17a", "track_color": "#182420"},
                {"id": "g_hr",   "enabled": True, "kind": "progress", "metric": "active",   "style": "bar", "x": 117, "y": 227, "width": 84, "height": 10, "color": "#08f17a", "track_color": "#182420"},
                {"id": "g_dist", "enabled": True, "kind": "progress", "metric": "distance", "style": "bar", "x": 134, "y": 287, "width": 86, "height": 10, "color": "#08f17a", "track_color": "#182420"},
                {"id": "g_step", "enabled": True, "kind": "progress", "metric": "steps",    "style": "bar", "x": 235, "y": 349, "width": 88, "height": 10, "color": "#08f17a", "track_color": "#182420", "thickness": 7},
            ],
            "telemetry": {
                "enabled": True, "show_icons": False, "font_size": 22, "color": "#08f17a", "align": 2, "show_distance_unit": False,
                "calories":    {"enabled": True, "x": 56,  "y": 152, "align": 2},
                "heart_rate":  {"enabled": True, "x": 44,  "y": 215, "align": 2},
                "distance":    {"enabled": True, "x": 56,  "y": 276, "align": 2},
                "battery_pct": {"enabled": True, "x": 94,  "y": 367, "align": 2},
                "steps":       {"enabled": True, "x": 233, "y": 366, "align": 2},
            },
            "analog_hands": {"enabled": False}, "bezel": {"enabled": False}, "bluetooth": {"enabled": False},
        }
        with tempfile.TemporaryDirectory() as td:
            out = os.path.join(td, "pipboy_3000_static.bin")
            watchface_compiler.compile_config_to_bin(cfg, out)
            with open(out, "rb") as f:
                raw = f.read()
            info = watchface_compiler.inspect_watchface_bin(raw)
            self.assertTrue(info["valid"], info.get("errors"))
            self.assertTrue(info["within_flash_budget"])
            self.assertFalse(info["has_anim_header"])
            for op in ("01 00", "01 02", "01 04", "01 06", "01 07", "01 08", "01 09", "01 0d", "01 0f", "01 11", "01 12", "01 15", "01 1c"):
                self.assertIn(op, info["opcodes"])
            self.assertEqual(info["opcodes"].count("01 12"), 4)
            self.assertLess(len(raw), 256 * 1024, f"Pip-Boy Static exceeded 4x64KB sectors: {len(raw)} B")
            self.assertLessEqual(len(raw), watchface_compiler.MAX_WATCH_BIN_BYTES)

    def test_amazfit_huami_bitmap_unpacker(self):
        # Build a synthetic Huami BM\xff\xff 64x64 32-bit BGRA bitmap inside a payload
        w, h = 64, 64
        px = bytes([0x79, 0xF2, 0x02, 0xFF]) * (w * h)
        blob = b"\x00" * 64 + b"BM\xff\xff" + struct.pack("<IIIII", w, h, 32, 24, 1) + px
        res = amazfit_unpacker.unpack_amazfit_bin(blob)
        self.assertEqual(res["source_size"], (64, 64))
        self.assertEqual(res["background"].size, (466, 466))
        self.assertEqual(res["total_images"], 1)


class TestDexAndApkSigner(unittest.TestCase):
    def test_dex_checksum_recomputation(self):
        buf = bytearray(b"dex\n035\x00" + b"\x00" * 120)
        out = dex_patcher_lib.recompute_dex_checksums(buf)
        self.assertEqual(out[12:32], hashlib.sha1(out[32:]).digest())
        expected_adler = zlib.adler32(out[12:]) & 0xFFFFFFFF
        self.assertEqual(struct.unpack_from("<I", out, 8)[0], expected_adler)

    def test_uleb128_4bytes_encoding(self):
        val = 0x234567
        enc = dex_patcher_lib.encode_uleb128_4bytes(val)
        self.assertEqual(len(enc), 4)
        decoded = (enc[0] & 0x7F) | ((enc[1] & 0x7F) << 7) | ((enc[2] & 0x7F) << 14) | ((enc[3] & 0x7F) << 21)
        self.assertEqual(decoded, val)

    def test_pure_python_apk_align_sign_and_verify(self):
        with tempfile.TemporaryDirectory() as td:
            src = os.path.join(td, "in.apk")
            out = os.path.join(td, "out.apk")
            ks = os.path.join(td, "debug.keystore")
            with zipfile.ZipFile(src, "w") as zf:
                zf.writestr("AndroidManifest.xml", b"manifest-placeholder")
                zf.writestr("resources.arsc", b"arsc-placeholder")
                zf.writestr("classes.dex", b"dex\n035\x00" + b"\x00" * 64)
            apk_signer.repack_align_and_sign_apk(src, out, {}, ks)
            self.assertTrue(os.path.isfile(out))
            v = apk_signer.verify_apk_signatures(out)
            self.assertTrue(v.get("v2"), f"v2 verify failed: {v}")
            self.assertTrue(v.get("v3"), f"v3 verify failed: {v}")


class TestStudioSecurity(unittest.TestCase):
    def test_safe_preset_dir_blocks_traversal(self):
        for bad in ("", ".", "..", "../etc", "a/b", "a\\b", "/abs", "C:\\Windows"):
            self.assertIsNone(studio_server.safe_preset_dir(bad), f"Should reject {bad!r}")
        self.assertIsNotNone(studio_server.safe_preset_dir("valid_preset_123"))

    def test_host_and_origin_guards(self):
        self.assertTrue(studio_server.host_allowed({"Host": "127.0.0.1:8466"}))
        self.assertTrue(studio_server.host_allowed({"Host": "localhost:8466"}))
        self.assertFalse(studio_server.host_allowed({"Host": "evil.example:8466"}))
        self.assertTrue(studio_server.origin_allowed({"Origin": f"http://127.0.0.1:{studio_server.PORT}"}))
        self.assertFalse(studio_server.origin_allowed({"Origin": "https://evil.example"}))

    def test_studio_patcher_offers_every_patch_module(self):
        import inspect
        import re
        import patch_and_build_apk

        params = inspect.signature(patch_and_build_apk.build_modded_apk).parameters.values()
        modules = {"--" + p.name.replace("_", "-") for p in params if isinstance(p.default, bool)}
        self.assertIn("--xoss-companion", modules)
        with open(os.path.join(STUDIO_DIR, "index.html"), encoding="utf-8-sig") as f:
            offered = set(re.findall(r'type="checkbox" value="(--[a-z0-9-]+)"', f.read()))
        self.assertEqual(offered, modules)
        self.assertEqual(studio_server.ALLOWED_PATCH_FLAGS - {"--all"}, modules)


class TestJieliFirmwareUnpacker(unittest.TestCase):
    def test_lfsr_and_sfc_xor_roundtrip_across_0x400_boundary(self):
        # Verify 32-byte block SFC XOR encryption/decryption across the 0x400 bit-flip boundary
        plain = bytes((i * 37 + 11) & 0xFF for i in range(1500))
        enc = jieli_fw_unpacker.sfc_xor_decrypt(plain, 0x0120, sfc_key=0x1607)
        self.assertNotEqual(enc, plain)
        dec = jieli_fw_unpacker.sfc_xor_decrypt(enc, 0x0120, sfc_key=0x1607)
        self.assertEqual(dec, plain)
        self.assertEqual(jieli_fw_unpacker.jl_crc16(dec), jieli_fw_unpacker.jl_crc16(plain))

    def test_jlfs_entry_parse_and_att_db_parser(self):
        # Build a valid synthetic 32-byte JLFS directory entry encrypted with 0x1607
        payload = struct.pack("<HIIBBH", 0xA19F, 0x0120, 0x1000, 0x82, 0xFF, 0) + b"app.bin\x00" + b"\xff" * 8
        entry_plain = struct.pack("<H", jieli_fw_unpacker.jl_crc16(payload)) + payload
        entry_enc = jieli_fw_unpacker.jl_enc_stream(entry_plain, 0x1607)
        parsed = jieli_fw_unpacker.parse_jlfs_entry(entry_enc, 0x1607)
        self.assertIsNotNone(parsed)
        self.assertEqual(parsed["name"], "app.bin")
        self.assertEqual(parsed["data_crc"], 0xA19F)

        # Build a minimal BTstack ATT DB (GAP 0x1800 + MoYoung 0xFEEA + terminator)
        att_blob = (
            struct.pack("<HHHHH", 10, 0x0002, 0x0001, 0x2800, 0x1800)
            + struct.pack("<HHHHH", 10, 0x0002, 0x001B, 0x2800, 0xFEEA)
            + b"\x00\x00"
        )
        rows = jieli_fw_unpacker.parse_att_db(att_blob)
        self.assertEqual(len(rows), 2)
        self.assertIn("0x1800", rows[0]["detail"])
        self.assertIn("0xFEEA", rows[1]["detail"])


class TestJieliFirmwareRepacker(unittest.TestCase):
    @staticmethod
    def _build_synthetic_ufw(app_bytes: bytes, cfg_bytes: bytes, extra_ota: bytes = b"OTA_OK") -> bytes:
        # Build synthetic flash.bin with root JLFS @ 0x0020 and SFC-encrypted app_dir_head @ 0x1000
        sfc_key = 0x1607
        flash = bytearray(b"\xff" * 0x3000)

        # Root JLFS entries @ 0x0020 (uboot.boot) and 0x0040 (app_dir_head)
        uboot_bytes = b"UBOOT_JL701N_CRC_ONLY"
        flash[0x00A0 : 0x00A0 + len(uboot_bytes)] = uboot_bytes
        flash[0x0020:0x0040] = jieli_fw_repacker.build_jlfs_entry(
            None, name="uboot.boot", addr=0x00A0, length=len(uboot_bytes),
            data_crc=jieli_fw_unpacker.jl_crc16(uboot_bytes), key=0xFFFF,
        )
        flash[0x0040:0x0060] = jieli_fw_repacker.build_jlfs_entry(
            None, name="app_dir_head", addr=0x1000, length=0xFFFFFFFF,
            data_crc=0xFFFF, key=0xFFFF,
        )

        # SFC-encrypted app_dir_head @ 0x1000: app.bin @ +0x0120, cfg_tool.bin @ +0x0900
        app_rel = 0x0120
        cfg_rel = 0x0900
        flash[0x1000:0x1020] = jieli_fw_repacker.build_jlfs_entry(
            None, name="app.bin", addr=app_rel, length=len(app_bytes),
            data_crc=jieli_fw_unpacker.jl_crc16(app_bytes), key=sfc_key,
        )
        flash[0x1020:0x1040] = jieli_fw_repacker.build_jlfs_entry(
            None, name="cfg_tool.bin", addr=cfg_rel, length=len(cfg_bytes),
            data_crc=jieli_fw_unpacker.jl_crc16(cfg_bytes), key=(sfc_key ^ 0x08),
        )
        flash[0x1000 + app_rel : 0x1000 + app_rel + len(app_bytes)] = jieli_fw_repacker.sfc_xor_encrypt(
            app_bytes, app_rel, sfc_key
        )
        flash[0x1000 + cfg_rel : 0x1000 + cfg_rel + len(cfg_bytes)] = jieli_fw_repacker.sfc_xor_encrypt(
            cfg_bytes, cfg_rel, sfc_key
        )
        flash_bytes = bytes(flash)

        # Wrap flash.bin and ota.bin into a synthetic UFW container (64 B hdr + 2x80 B part dir)
        parts_data = [("flash.bin", 1, flash_bytes), ("ota.bin", 2, extra_ota)]
        data_start = 0x40 + len(parts_data) * 0x50
        body = bytearray()
        part_entries_enc = bytearray()
        for idx, (name, ftype, blob) in enumerate(parts_data):
            off = data_start + len(body)
            body.extend(blob)
            ent = bytearray(0x50)
            struct.pack_into("<HHHHII", ent, 0, ftype, idx, jieli_fw_unpacker.jl_crc16(blob), 0, off, len(blob))
            nb = name.encode("ascii")
            ent[0x40 : 0x40 + len(nb)] = nb
            part_entries_enc.extend(jieli_fw_unpacker.jl_enc_stream(bytes(ent), 0xFFFF))

        total_size = data_start + len(body)
        hdr = bytearray(0x40)
        struct.pack_into("<HHIH", hdr, 0, 0, 0x1F2E, total_size, len(parts_data))
        hdr[16:22] = b"JL701N"
        struct.pack_into("<H", hdr, 0, jieli_fw_unpacker.jl_crc16(bytes(hdr[2:0x40])))
        return jieli_fw_unpacker.jl_enc_stream(bytes(hdr), 0xFFFF) + bytes(part_entries_enc) + bytes(body)

    def test_ufw_repack_roundtrip_and_slot_guard(self):
        orig_app = b"HAYLOU Watch 4S\x00" + bytes(range(256)) * 4
        orig_cfg = b"CFG_TOOL_V1" + b"\x11\x22\x33\x44"
        ufw_raw = self._build_synthetic_ufw(orig_app, orig_cfg)

        patched_app = orig_app.replace(b"HAYLOU Watch 4S", b"CUSTOM Watch 4S")
        repacked, info = jieli_fw_repacker.repack_ufw_container(ufw_raw, app_replacements={"app.bin": patched_app})
        self.assertEqual(len(repacked), len(ufw_raw))
        self.assertEqual(info["crc_mode"], "hdr_2_64")

        # Re-unpack from scratch and confirm both app.bin (patched) and cfg_tool.bin (untouched) pass CRC16
        v_ufw = jieli_fw_unpacker.parse_ufw_container(repacked)
        fp = next(p for p in v_ufw["parts"] if p["name"] == "flash.bin")
        f_blob = repacked[fp["offset"] : fp["offset"] + fp["length"]]
        self.assertEqual(jieli_fw_unpacker.jl_crc16(f_blob), fp["data_crc"])
        parsed_flash = jieli_fw_unpacker.parse_flash_image(f_blob)
        self.assertTrue(parsed_flash["files"]["app.bin"]["crc_ok"])
        self.assertTrue(parsed_flash["files"]["cfg_tool.bin"]["crc_ok"])
        self.assertEqual(parsed_flash["files"]["app.bin"]["bytes"], patched_app)
        self.assertEqual(parsed_flash["files"]["cfg_tool.bin"]["bytes"], orig_cfg)

        # Slot overflow guard must refuse an oversized app.bin that would collide with cfg_tool.bin
        with self.assertRaises(ValueError):
            jieli_fw_repacker.repack_ufw_container(ufw_raw, app_replacements={"app.bin": b"\x00" * 0x900})

    def test_ufw_security_audit_detects_crc_only_vs_signature(self):
        ufw_clean = self._build_synthetic_ufw(b"APP_DATA" * 32, b"CFG_DATA" * 4)
        res_clean = jieli_fw_repacker.audit_ufw_security(ufw_clean)
        self.assertEqual(res_clean["verdict"], "CRC16_ONLY_LIKELY")
        self.assertEqual(res_clean["signature_hits"], 0)

        ufw_signed = self._build_synthetic_ufw(b"APP_DATA" * 32, b"CFG_DATA" * 4, extra_ota=b"VERIFY_SIGN_RSA2048")
        res_signed = jieli_fw_repacker.audit_ufw_security(ufw_signed)
        self.assertEqual(res_signed["verdict"], "SIGNATURE_INDICATORS_FOUND")
        self.assertGreater(res_signed["signature_hits"], 0)

    def test_ufw_audit_decrypts_sfc_metadata_parts_and_uboot(self):
        # Verify audit_ufw_security handles w[6] encrypt_len > 0 parts (SFC-encrypted at part offset)
        sfc_key = 0x1607
        base = self._build_synthetic_ufw(b"APP_DATA" * 16, b"CFG_DATA" * 2)
        ufw = jieli_fw_unpacker.parse_ufw_container(base)
        plain_isd = b"[SYS_CFG_PARAM]\nAUTH_CODE=1;\nFLASH_WRITE_PROTECT=YES;\n"
        # Append SFC-encrypted isd_config.ini aligned at end of synthetic container
        new_off = (len(base) + 0x50 + 31) & ~31
        enc_isd = jieli_fw_repacker.sfc_xor_encrypt(plain_isd, new_off, sfc_key)
        parts_orig = ufw["parts"] + [{
            "index": len(ufw["parts"]),
            "type": 0x34,
            "data_crc": jieli_fw_unpacker.jl_crc16(plain_isd),
            "offset": new_off,
            "length": len(plain_isd),
            "encrypt_len": (len(plain_isd) + 31) & ~31,
            "name": "isd_config.ini",
        }]
        # Rebuild 64B header + N*80B part table + body with updated offsets (+0x50 from extra entry)
        body = bytearray()
        part_entries_enc = bytearray()
        data_start = 0x40 + len(parts_orig) * 0x50
        for idx, p in enumerate(parts_orig):
            while (data_start + len(body)) % 32 != 0:
                body.append(0xFF)
            off = data_start + len(body)
            if p["name"] == "isd_config.ini":
                blob = jieli_fw_repacker.sfc_xor_encrypt(plain_isd, off, sfc_key)
                dcrc = jieli_fw_unpacker.jl_crc16(plain_isd)
                elen = (len(plain_isd) + 31) & ~31
            else:
                blob = base[p["offset"] : p["offset"] + p["length"]]
                dcrc = p["data_crc"]
                elen = 0
            body.extend(blob)
            ent = bytearray(0x50)
            struct.pack_into("<HHHHIIIII", ent, 0, p["type"], idx, dcrc, 0, off, len(blob), len(blob), 0, elen)
            nb = p["name"].encode("ascii")
            ent[0x40 : 0x40 + len(nb)] = nb
            part_entries_enc.extend(jieli_fw_unpacker.jl_enc_stream(bytes(ent), 0xFFFF))

        hdr = bytearray(0x40)
        struct.pack_into("<HHIH", hdr, 0, 0, 0x1F2E, data_start + len(body), len(parts_orig))
        hdr[16:22] = b"JL701N"
        struct.pack_into("<H", hdr, 0, jieli_fw_unpacker.jl_crc16(bytes(hdr[2:0x40])))
        ufw_with_isd = jieli_fw_unpacker.jl_enc_stream(bytes(hdr), 0xFFFF) + bytes(part_entries_enc) + bytes(body)

        res = jieli_fw_repacker.audit_ufw_security(ufw_with_isd)
        self.assertTrue(res["parts"]["isd_config.ini"]["crc_ok"])
        self.assertTrue(res["parts"]["isd_config.ini"]["sfc_encrypted"])
        self.assertIn("write_protect", res["parts"]["isd_config.ini"]["flags"])
        self.assertEqual(res["verdict"], "CRC16_ONLY_LIKELY")


class TestWatch4sBleTool(unittest.TestCase):
    def test_feea_packet_encode_decode_and_sig_decoders(self):
        # Verify exact CRREPA FE EA framing for queryBrightness (0x7F) and queryVibrationStrength (0xB8, 0x01)
        p_bright = watch4s_ble_tool.encode_feea_packet(0x7F, b"")
        self.assertEqual(p_bright, bytes([0xFE, 0xEA, 0x20, 0x05, 0x7F]))
        d_bright = watch4s_ble_tool.decode_feea_packet(p_bright)
        self.assertIsNotNone(d_bright)
        self.assertEqual(d_bright["cmd_id"], 0x7F)
        self.assertEqual(d_bright["payload"], b"")

        p_vib = watch4s_ble_tool.encode_feea_packet(0xB8, b"\x01")
        self.assertEqual(p_vib, bytes([0xFE, 0xEA, 0x20, 0x06, 0xB8, 0x01]))
        self.assertIn("current=3, max=5", watch4s_ble_tool.format_feea_reply(0x7F, bytes([3, 5])))
        self.assertIn("hand=left", watch4s_ble_tool.format_feea_reply(0x24, bytes([0])))
        self.assertEqual(watch4s_ble_tool.decode_hr_measurement(bytes([0x00, 74])), 74)
        self.assertEqual(watch4s_ble_tool.decode_hr_measurement(bytes([0x01, 0x04, 0x01])), 260)
        self.assertEqual(watch4s_ble_tool.decode_wechat_steps(bytes([0x01, 0x39, 0x30, 0x00])), 12345)


class TestVoiceBridge(unittest.TestCase):
    def test_crypto_envelope_seal_open_tamper_expiry_and_replay(self):
        psk = bytes(range(32))
        now_ms = 1_795_880_000_000
        env = crypto_envelope.seal_command("run pytest on backend", psk, ts_ms=now_ms)
        self.assertEqual(env["v"], 1)
        self.assertEqual(env["enc"], "aes-256-gcm")

        with tempfile.TemporaryDirectory() as td:
            ns = crypto_envelope.NonceStore(os.path.join(td, "nonces.json"))
            opened = crypto_envelope.open_command(env, psk, nonce_store=ns, now_ms=now_ms + 5000)
            self.assertEqual(opened["text"], "run pytest on backend")

            # Replay must be rejected
            with self.assertRaises(ValueError):
                crypto_envelope.open_command(env, psk, nonce_store=ns, now_ms=now_ms + 6000)

            # Tampered signature must be rejected
            bad_sig = dict(env, sig="0" * 64)
            with self.assertRaises(ValueError):
                crypto_envelope.open_command(bad_sig, psk, now_ms=now_ms + 5000)

            # Expired timestamp (>60s) must be rejected
            with self.assertRaises(ValueError):
                crypto_envelope.open_command(env, psk, now_ms=now_ms + 120_000)

    def test_busy_agent_queue_and_flush(self):
        with tempfile.TemporaryDirectory() as td:
            st_path = os.path.join(td, "state.json")
            with open(st_path, "w", encoding="utf-8") as f:
                f.write('{"state": "RUN_STATE_RUNNING"}')

            disp = pc_listener.VoiceBridgeDispatcher(mode="linked", state_path=st_path)
            orig_notify = pc_listener.notify_wrist
            orig_create = pc_listener.create_linked_conversation
            try:
                pc_listener.notify_wrist = lambda *a, **kw: None
                dispatched = []
                pc_listener.create_linked_conversation = lambda txt, sess, fresh=False: (dispatched.append((txt, fresh)) or True, "linked-thread")

                status, _ = disp.dispatch_or_queue("build apk")
                self.assertEqual(status, "queued")
                self.assertEqual(len(disp.queue), 1)
                self.assertEqual(dispatched, [])

                with open(st_path, "w", encoding="utf-8") as f:
                    f.write('{"state": "RUN_STATE_IDLE"}')
                flushed = disp.flush_queue_if_idle()
                self.assertEqual(len(flushed), 1)
                self.assertEqual(flushed[0][0], "dispatched")
                self.assertEqual(dispatched, [("build apk", False)])

                self.assertEqual(pc_listener.parse_voice_intent("New chat, check weather"), (True, "check weather"))
                self.assertEqual(pc_listener.parse_voice_intent("start a fresh conversation: fix tests"), (True, "fix tests"))
                self.assertEqual(pc_listener.parse_voice_intent("run unit tests"), (False, "run unit tests"))
            finally:
                pc_listener.notify_wrist = orig_notify
                pc_listener.create_linked_conversation = orig_create


class TestWristMacroController(unittest.TestCase):
    def test_parse_vk_and_profile_matching(self):
        self.assertEqual(wrist_macro_controller.parse_vk("RIGHT"), 0x27)
        self.assertEqual(wrist_macro_controller.parse_vk("m"), 0x4D)
        self.assertEqual(wrist_macro_controller.parse_vk("F9"), 0x78)
        self.assertEqual(wrist_macro_controller.parse_vk("0x7C"), 0x7C)

        ppt = wrist_macro_controller.match_profile({"exe": "powerpnt.exe", "title": "Deck.pptx - PowerPoint"})
        self.assertIsNotNone(ppt)
        self.assertEqual(ppt["name"], "PowerPoint / Impress")

        slides = wrist_macro_controller.match_profile({"exe": "chrome.exe", "title": "Q4 Roadmap - Google Slides - Google Chrome"})
        self.assertIsNotNone(slides)
        self.assertEqual(slides["name"], "Browser Slides & PDFs")

        obs = wrist_macro_controller.match_profile({"exe": "obs64.exe", "title": "OBS 30.1 - Profile: Default"})
        self.assertIsNotNone(obs)
        self.assertEqual(obs["name"], "OBS Studio")

        code = wrist_macro_controller.match_profile({"exe": "code.exe", "title": "test_watch4s.py - Visual Studio Code"})
        self.assertIsNotNone(code)
        self.assertEqual(code["name"], "Coding / Terminal / Antigravity")

        self.assertIsNone(wrist_macro_controller.match_profile({"exe": "notepad.exe", "title": "Untitled - Notepad"}))

    def test_resolve_action_per_window(self):
        prof_name, action = wrist_macro_controller.resolve_action({"exe": "powerpnt.exe", "title": "Deck.pptx"}, "next")
        self.assertEqual(prof_name, "PowerPoint / Impress")
        self.assertEqual(action, {"keys": ["right"]})

        prof_obs, action_obs = wrist_macro_controller.resolve_action({"exe": "obs64.exe", "title": "OBS"}, "play_pause")
        self.assertEqual(prof_obs, "OBS Studio")
        self.assertEqual(action_obs, {"keys": ["f15"]})

        prof_pass, action_pass = wrist_macro_controller.resolve_action({"exe": "spotify.exe", "title": "Spotify"}, "next")
        self.assertIsNone(prof_pass)
        self.assertEqual(action_pass, "pass_through")

    def test_trigger_normalization_and_extended_vks(self):
        self.assertEqual(wrist_macro_controller.normalize_trigger("double_next"), "next*2")
        self.assertEqual(wrist_macro_controller.normalize_trigger("TRIPLE_PLAY_PAUSE"), "play_pause*3")
        self.assertEqual(wrist_macro_controller.normalize_trigger("vol_down + play_pause"), "vol_down>play_pause")
        self.assertEqual(wrist_macro_controller.normalize_trigger("next*1"), "next")
        self.assertEqual(wrist_macro_controller.parse_vk("win"), 0x5B)
        self.assertEqual(wrist_macro_controller.parse_vk("."), 0xBE)
        self.assertEqual(wrist_macro_controller.parse_vk(","), 0xBC)

        disc = wrist_macro_controller.match_profile({"exe": "discord.exe", "title": "General - Discord"})
        self.assertIsNotNone(disc)
        self.assertEqual(disc["name"], "Discord")
        meet = wrist_macro_controller.match_profile({"exe": "chrome.exe", "title": "Meet - abc-defg-hij - Google Chrome"})
        self.assertIsNone(meet)  # Does not false-match generic titles without 'Google Meet'/'meet.google'
        meet_ok = wrist_macro_controller.match_profile({"exe": "chrome.exe", "title": "Google Meet - Weekly Sync"})
        self.assertIsNotNone(meet_ok)
        self.assertEqual(meet_ok["name"], "Browser Meetings (Meet / Teams)")

    def test_multitap_disambiguation_and_early_fire(self):
        sm = wrist_macro_controller.GestureStateMachine(tap_window_ms=350, chord_window_ms=500, debounce_ms=50)
        ppt = {"exe": "powerpnt.exe", "title": "Deck.pptx"}

        # Single tap `next`: waits for potential `next*2`, then flushes as single `right`
        evs, dl = sm.feed("next", ppt, now=1.00)
        self.assertEqual(evs, [])
        self.assertIsNotNone(dl)
        self.assertEqual(sm.flush(now=1.20), [])
        flushed = sm.flush(now=1.40)
        self.assertEqual(len(flushed), 1)
        self.assertEqual(flushed[0]["trigger"], "next")
        self.assertEqual(flushed[0]["action"], {"keys": ["right"]})

        # Double tap `next*2`: no `next*3` exists -> early-fires immediately on 2nd tap (deadline=None)
        evs1, dl1 = sm.feed("next", ppt, now=2.00)
        self.assertEqual(evs1, [])
        self.assertIsNotNone(dl1)
        evs2, dl2 = sm.feed("next", ppt, now=2.18)
        self.assertIsNone(dl2)
        self.assertEqual(len(evs2), 1)
        self.assertEqual(evs2[0]["trigger"], "next*2")
        self.assertEqual(evs2[0]["action"], {"keys": ["end"]})

        # Triple tap `play_pause*3`: waits after 1st & 2nd, early-fires cycle_layer on 3rd tap
        e1, d1 = sm.feed("play_pause", ppt, now=3.00)
        self.assertEqual(e1, [])
        self.assertIsNotNone(d1)
        e2, d2 = sm.feed("play_pause", ppt, now=3.15)
        self.assertEqual(e2, [])
        self.assertIsNotNone(d2)
        e3, d3 = sm.feed("play_pause", ppt, now=3.30)
        self.assertIsNone(d3)
        self.assertEqual(len(e3), 1)
        self.assertEqual(e3[0]["trigger"], "play_pause*3")
        self.assertEqual(e3[0]["action"], {"builtin": "cycle_layer"})

    def test_two_button_chords_and_mismatch_flush(self):
        sm = wrist_macro_controller.GestureStateMachine(tap_window_ms=350, chord_window_ms=500, debounce_ms=50)
        ppt = {"exe": "powerpnt.exe", "title": "Deck.pptx"}

        # `vol_down` then `play_pause` within 500ms -> immediate `lock_pc` chord (never fires vol_down/f5)
        e1, d1 = sm.feed("vol_down", ppt, now=10.00)
        self.assertEqual(e1, [])
        self.assertIsNotNone(d1)
        e2, d2 = sm.feed("play_pause", ppt, now=10.22)
        self.assertIsNone(d2)
        self.assertEqual(len(e2), 1)
        self.assertEqual(e2[0]["trigger"], "vol_down>play_pause")
        self.assertEqual(e2[0]["action"], {"builtin": "lock_pc"})

        # Unbound combo `next` then `prev` -> flushes `next` immediately and buffers `prev`, losing zero taps
        e3, _ = sm.feed("next", ppt, now=12.00)
        self.assertEqual(e3, [])
        e4, d4 = sm.feed("prev", ppt, now=12.15)
        self.assertEqual(len(e4), 1)
        self.assertEqual(e4[0]["trigger"], "next")
        self.assertEqual(e4[0]["action"], {"keys": ["right"]})
        self.assertIsNotNone(d4)
        e5 = sm.flush(now=12.60)
        self.assertEqual(len(e5), 1)
        self.assertEqual(e5[0]["trigger"], "prev")
        self.assertEqual(e5[0]["action"], {"keys": ["left"]})

    def test_switchable_macro_layers_and_media_pass_through(self):
        sm = wrist_macro_controller.GestureStateMachine(tap_window_ms=350, chord_window_ms=500, debounce_ms=50)
        notepad = {"exe": "notepad.exe", "title": "Notes.txt"}

        # Cycle through all 5 default layers and wrap back to auto
        expected_ids = ["auto", "presentation", "meeting", "system", "media", "auto"]
        self.assertEqual(sm.active_layer_id, expected_ids[0])
        for exp in expected_ids[1:]:
            wrist_macro_controller.execute_action({"builtin": "cycle_layer"}, machine=sm)
            self.assertEqual(sm.active_layer_id, exp)

        # Presentation layer forces slide controls even when Notepad is focused
        sm.set_layer("presentation")
        e1, _ = sm.feed("next", notepad, now=20.00)
        self.assertEqual(e1, [])
        flushed = sm.flush(now=20.50)
        self.assertEqual(flushed[0]["action"], {"keys": ["right"]})

        # System layer maps virtual desktops + double vol_up display_off
        sm.set_layer("system")
        sm.feed("next", notepad, now=22.00)
        self.assertEqual(sm.flush(now=22.50)[0]["action"], {"keys": ["win", "ctrl", "right"]})
        sm.feed("vol_up", notepad, now=24.00)
        e_disp, d_disp = sm.feed("vol_up", notepad, now=24.18)
        self.assertIsNone(d_disp)
        self.assertEqual(e_disp[0]["action"], {"builtin": "display_off"})

        # Media Pass-Through layer: `next`/`prev` pass straight through at 0ms lag (`should_intercept_key=False`),
        # single `play_pause` carries fallback_keys for replay, while `play_pause*3` still cycles layer!
        sm.set_layer("media")
        self.assertFalse(sm.should_intercept_key("next", notepad))
        self.assertFalse(sm.should_intercept_key("prev", notepad))
        self.assertTrue(sm.should_intercept_key("play_pause", notepad))
        sm.feed("play_pause", notepad, now=30.00)
        single_pp = sm.flush(now=30.50)
        self.assertEqual(single_pp[0]["action"], "pass_through")
        self.assertEqual(single_pp[0]["fallback_keys"], ["play_pause"])

        sm.feed("play_pause", notepad, now=32.00)
        sm.feed("play_pause", notepad, now=32.15)
        e_cyc, _ = sm.feed("play_pause", notepad, now=32.30)
        self.assertEqual(e_cyc[0]["action"], {"builtin": "cycle_layer"})
        wrist_macro_controller.execute_action(e_cyc[0]["action"], machine=sm)
        self.assertEqual(sm.active_layer_id, "auto")

    def test_load_config_full_and_legacy_formats(self):
        with tempfile.TemporaryDirectory() as td:
            full_p = os.path.join(td, "full.json")
            full_cfg = wrist_macro_controller.load_config("")
            full_cfg["settings"]["initial_layer"] = "system"
            full_cfg["settings"]["tap_window_ms"] = 420
            with open(full_p, "w", encoding="utf-8") as f:
                json.dump(full_cfg, f)
            loaded = wrist_macro_controller.load_config(full_p)
            self.assertEqual(loaded["settings"]["initial_layer"], "system")
            self.assertEqual(loaded["settings"]["tap_window_ms"], 420)
            self.assertEqual(len(loaded["layers"]), len(wrist_macro_controller.DEFAULT_LAYERS))

            legacy_p = os.path.join(td, "legacy.json")
            with open(legacy_p, "w", encoding="utf-8") as f:
                json.dump({"profiles": [{"name": "Custom", "exe": ["foo.exe"], "actions": {"next": {"keys": ["a"]}}}]}, f)
            loaded_leg = wrist_macro_controller.load_config(legacy_p)
            self.assertEqual(len(loaded_leg["profiles"]), 1)
            self.assertEqual(loaded_leg["profiles"][0]["name"], "Custom")
            self.assertEqual(len(loaded_leg["layers"]), len(wrist_macro_controller.DEFAULT_LAYERS))

    def test_ble_watch_button_decoder_and_pipeline(self):
        dec = wrist_macro_controller.decode_ble_watch_button
        # Verified CRREPA 0x67 PhoneOperationType bytes
        self.assertEqual(dec(bytes([0xFE, 0xEA, 0x20, 0x06, 0x67, 0x00]))[0], "play_pause")
        self.assertEqual(dec(bytes([0xFE, 0xEA, 0x20, 0x06, 0x67, 0x01]))[0], "prev")
        self.assertEqual(dec(bytes([0xFE, 0xEA, 0x20, 0x06, 0x67, 0x02]))[0], "next")
        self.assertEqual(dec(bytes([0xFE, 0xEA, 0x20, 0x06, 0x67, 0x04]))[0], "vol_up")
        self.assertEqual(dec(bytes([0xFE, 0xEA, 0x20, 0x06, 0x67, 0x05]))[0], "vol_down")
        self.assertEqual(dec(bytes([0xFE, 0xEA, 0x20, 0x06, 0x67, 0x06]))[0], "play_pause")
        self.assertEqual(dec(bytes([0xFE, 0xEA, 0x20, 0x06, 0x67, 0x07]))[0], "play_pause")
        # Camera Shutter (0x66) & Quick-Settings Find Phone (0x62, 0x00)
        self.assertEqual(dec(bytes([0xFE, 0xEA, 0x20, 0x05, 0x66]))[0], "camera")
        self.assertEqual(dec(bytes([0xFE, 0xEA, 0x20, 0x06, 0x62, 0x00]))[0], "find_phone")
        self.assertIsNone(dec(bytes([0xFE, 0xEA, 0x20, 0x06, 0x62, 0x01]))[0])
        self.assertEqual(dec(b"\x01\x02\x03"), (None, None))

        # Feed decoded BLE packets directly into GestureStateMachine
        sm = wrist_macro_controller.GestureStateMachine()
        win = {"exe": "notepad.exe", "title": "Scratch"}
        btn_fp, _ = dec(bytes([0xFE, 0xEA, 0x20, 0x06, 0x62, 0x00]))
        evs, dl = sm.feed(btn_fp, win, now=1.0)
        self.assertIsNone(dl)
        self.assertEqual(evs[0]["action"], {"builtin": "cycle_layer"})
        btn_cam, _ = dec(bytes([0xFE, 0xEA, 0x20, 0x05, 0x66]))
        evs_c, dl_c = sm.feed(btn_cam, win, now=2.0)
        self.assertIsNone(dl_c)
        self.assertEqual(evs_c[0]["action"], {"keys": ["win", "shift", "s"]})


class TestJieliFirmwareToneTable(unittest.TestCase):
    def test_parse_and_swap_app_tone_table_and_ufw_roundtrip(self):
        base_va = jieli_fw_unpacker.APP_ENTRY_VA
        str_alarm = b"mnt/sdfile/res/tone/alarm.*\x00"
        str_beep = b"mnt/sdfile/res/tone/Beep_Alarm.*\x00"
        header = bytearray(0x80)
        off_alarm = len(header)
        off_beep = off_alarm + len(str_alarm)
        header += str_alarm + str_beep
        # Align to 4 bytes and append two dual-table pointer slots referencing alarm.*
        while len(header) % 4:
            header.append(0)
        va_alarm = base_va + off_alarm
        va_beep = base_va + off_beep
        slot1 = len(header)
        header += struct.pack("<I", va_alarm)
        slot2 = len(header)
        header += struct.pack("<I", va_alarm)
        app_bytes = bytes(header)

        table = jieli_fw_repacker.parse_app_tone_table(app_bytes, base_va=base_va)
        self.assertIn("alarm", table)
        self.assertIn("Beep_Alarm", table)
        self.assertEqual(table["alarm"]["slots"], [slot1, slot2])

        patched, count = jieli_fw_repacker.swap_app_tone(app_bytes, "alarm", "Beep_Alarm", base_va=base_va)
        self.assertEqual(count, 2)
        self.assertEqual(len(patched), len(app_bytes))
        self.assertEqual(struct.unpack_from("<I", patched, slot1)[0], va_beep)
        self.assertEqual(struct.unpack_from("<I", patched, slot2)[0], va_beep)


class TestHaylouRS5Support(unittest.TestCase):
    """Verify Haylou RS5 (LS19, 410x502) RLE codec, binary container, templates & Studio server."""

    def test_rs5_rle_rgb565_roundtrip_and_transparency(self):
        from PIL import ImageDraw
        import rs5_compiler as rs5

        # Construct a 64x32 image exercising solid runs, literal runs, equal-length pattern runs & alpha chroma-key
        img = Image.new("RGBA", (64, 32), (0, 0, 0, 0))
        d = ImageDraw.Draw(img)
        d.rectangle([4, 4, 20, 26], fill=(255, 48, 32, 255))
        d.rectangle([21, 4, 37, 26], fill=(32, 248, 64, 255))
        # Dark visible outline should clamp to non-zero 0x0821 rather than turning transparent
        d.rectangle([40, 6, 56, 24], fill=(2, 2, 2, 255))
        # Single-pixel gradient strip (literal run P>1, R=1)
        for x in range(4, 60):
            img.putpixel((x, 28), ((x * 4) % 256, 128, 220, 255))

        blob = rs5.encode_rs5_rle_rgb565(img, transparent_black=True)
        dec, nxt = rs5.decode_rs5_rle_rgb565(blob, 0, 64, 32, transparent_black=True)
        self.assertEqual(nxt, len(blob))
        self.assertEqual(dec.size, (64, 32))
        # Transparent pixel stays transparent
        self.assertEqual(dec.getpixel((0, 0))[3], 0)
        # Solid red & green blocks survive lossless RGB565 quantization
        r1, g1, b1, a1 = dec.getpixel((10, 10))
        self.assertEqual(a1, 255)
        self.assertGreater(r1, 230)
        self.assertLess(g1, 64)
        # Near-black visible pixel clamped to non-zero (remains opaque)
        self.assertEqual(dec.getpixel((48, 15))[3], 255)

    def test_rs5_digital_hud_analog_and_device_dispatch(self):
        import zlib
        import rs5_compiler as rs5
        import watchface_compiler as wc

        hud_cfg = {
            "device": "rs5",
            "background": {"mode": "solid", "color": "#050911", "color2": "#0d1a2e", "gradient": "vertical"},
            "bezel": {"enabled": True, "style": "radar_hud", "color": "#38bdf8", "accent_color": "#39ff14"},
            "bluetooth": {"enabled": True, "x": 318, "y": 42, "size": 22, "connected_color": "#38bdf8"},
            "date": {"enabled": True, "format": "MM/DD", "x": 148, "y": 78, "font_size": 24, "show_year": True},
            "weekday": {"enabled": True, "x": 264, "y": 78, "font_size": 24, "color": "#39ff14"},
            "digital_clock": {
                "enabled": True, "layout": "horizontal", "x": 205, "y": 188, "font_size": 80,
                "color": "#FFFFFF", "minute_color": "#39FF14", "show_colon": True,
                "show_seconds": True, "show_ampm": True,
            },
            "gauges": [
                {"id": "g1", "enabled": True, "metric": "battery", "style": "icon", "x": 96, "y": 42},
                {"id": "g2", "enabled": True, "metric": "steps", "style": "bar", "x": 205, "y": 284},
                {"id": "g3", "enabled": True, "metric": "calories", "style": "bar", "x": 205, "y": 314},
            ],
            "weather": {"enabled": True, "show_icon": True, "show_temp": True, "icon_x": 168, "icon_y": 364, "temp_x": 232, "temp_y": 364},
            "telemetry": {
                "enabled": True, "font_size": 20, "show_icons": True,
                "steps": {"enabled": True, "x": 108, "y": 432},
                "heart_rate": {"enabled": True, "x": 205, "y": 432},
                "calories": {"enabled": True, "x": 302, "y": 432},
                "distance": {"enabled": True, "x": 120, "y": 460},
                "show_distance_unit": True,
                "battery_pct": {"enabled": True, "x": 290, "y": 460},
            },
        }
        analog_cfg = {
            "device": "rs5",
            "background": {"mode": "solid", "color": "#050912", "color2": "#050912"},
            "bezel": {"enabled": True, "style": "arabic_numerals", "color": "#f1f5f9", "accent_color": "#f59e0b"},
            "analog_hands": {"enabled": True, "style": "dauphine", "color": "#f59e0b", "accent_color": "#f8fafc", "show_seconds": True, "center_cap": True},
            "date": {"enabled": True, "format": "DD", "x": 205, "y": 350, "font_size": 24},
            "weekday": {"enabled": True, "x": 205, "y": 152, "font_size": 22},
        }

        with tempfile.TemporaryDirectory() as td:
            hud_bin = os.path.join(td, "hud_rs5.bin")
            wc.compile_config_to_bin(hud_cfg, hud_bin)
            with open(hud_bin, "rb") as bf:
                raw = bf.read()
            self.assertTrue(rs5.is_rs5_bin(raw))
            self.assertTrue(studio_server.valid_bin(raw))
            self.assertEqual(studio_server.detect_bin_device(raw), "rs5")

            # Verify exact 24-byte RS5 header invariants
            did, psz, crc, w, h, ver, dtype, rsv, pmode, cnt = struct.unpack_from("<IIIHHBBBBB", raw, 0)
            self.assertEqual((w, h), (410, 502))
            self.assertEqual(psz, len(raw) - 24)
            self.assertEqual(crc, zlib.crc32(raw[24:]) & 0xFFFFFFFF)
            self.assertEqual((ver, dtype, rsv, pmode), (1, 1, 0xFF, 2))
            self.assertEqual(raw[21:24], b"\xff\xff\xff")
            self.assertEqual(raw[24 + cnt * 24 : 24 + cnt * 24 + 2], b"\x00\x00")

            info = wc.inspect_watchface_bin(hud_bin)
            self.assertTrue(info["valid"], info["errors"])
            self.assertEqual(info["device"], "rs5")
            self.assertTrue(info["within_flash_budget"])
            for op in ("0x04", "0x05", "0x06", "0x08", "0x09", "0x0a", "0x0b", "0x0d", "0x0f", "0x10", "0x11", "0x13", "0x14", "0x15", "0x16", "0x19", "0x1b", "0x1e", "0x20", "0x21", "0x22", "0x2f", "0x30", "0x31", "0x47"):
                self.assertIn(op, info["opcodes"])

            prev = wc.decode_bin_preview(hud_bin)
            self.assertEqual(prev.size, (410, 502))

            # Analog RS5 face: verify raw hand opcodes 0x01/0x02/0x03 and u8 ext packing
            an_bin = os.path.join(td, "analog_rs5.bin")
            wc.compile_config_to_bin(analog_cfg, an_bin)
            an_info = wc.inspect_watchface_bin(an_bin)
            self.assertTrue(an_info["valid"], an_info["errors"])
            self.assertIn("0x01", an_info["opcodes"])
            self.assertIn("0x02", an_info["opcodes"])
            self.assertIn("0x03", an_info["opcodes"])
            for el in an_info["elements"]:
                if el["etype"] in (1, 2, 3):
                    self.assertEqual((el["x"], el["y"]), (205, 251))
                    b0, b1, b2, b3 = struct.unpack("<BBBB", struct.pack("<I", el["extra"]))
                    self.assertEqual((b0, b1, b3), (0, el["h"], el["w"]))

    def test_studio_server_rs5_endpoints(self):
        import io
        import threading
        import urllib.request
        import urllib.error
        import rs5_compiler as rs5

        srv = studio_server.ThreadingHTTPServer(("127.0.0.1", 0), studio_server.StudioHandler)
        port = srv.server_address[1]
        t = threading.Thread(target=srv.serve_forever, daemon=True)
        t.start()
        base = f"http://127.0.0.1:{port}"
        cfg = {
            "device": "rs5",
            "background": {"mode": "solid", "color": "#060b14", "color2": "#102138"},
            "digital_clock": {"enabled": True, "layout": "stacked", "x": 160, "y": 210, "font_size": 100, "color": "#FFFFFF"},
            "date": {"enabled": True, "format": "MM/DD", "x": 310, "y": 260, "font_size": 24},
        }
        try:
            # 1. /api/render-preview returns 410x502 PNG
            req = urllib.request.Request(
                f"{base}/api/render-preview",
                data=json.dumps({"config": cfg}).encode("utf-8"),
                headers={"Content-Type": "application/json", "Host": f"127.0.0.1:{port}"},
            )
            with urllib.request.urlopen(req, timeout=15) as r:
                im = Image.open(io.BytesIO(r.read()))
                self.assertEqual(im.size, (410, 502))

            # 2. /api/inspect-compile reports device='rs5', 410x502, crc32_ok=True
            req = urllib.request.Request(
                f"{base}/api/inspect-compile",
                data=json.dumps({"config": cfg}).encode("utf-8"),
                headers={"Content-Type": "application/json", "Host": f"127.0.0.1:{port}"},
            )
            with urllib.request.urlopen(req, timeout=15) as r:
                data = json.loads(r.read().decode("utf-8"))
                self.assertTrue(data["ok"])
                self.assertEqual(data["device"], "rs5")
                self.assertEqual((data["width"], data["height"]), (410, 502))
                self.assertTrue(data["crc32_ok"])

            # 3. /api/export-bin returns a valid RS5 binary
            req = urllib.request.Request(
                f"{base}/api/export-bin",
                data=json.dumps({"name": "UnitTest RS5", "config": cfg}).encode("utf-8"),
                headers={"Content-Type": "application/json", "Host": f"127.0.0.1:{port}"},
            )
            with urllib.request.urlopen(req, timeout=15) as r:
                raw_bin = r.read()
                self.assertTrue(rs5.is_rs5_bin(raw_bin))
                self.assertTrue(rs5.inspect_rs5_bin(raw_bin)["valid"])
        finally:
            srv.shutdown()
            srv.server_close()

    def test_rs5_adapt_watch4s_preexisting_templates(self):
        import rs5_compiler as rs5
        import watchface_compiler as wc

        cases = [
            (
                "seiko_presage",
                {
                    "background": {"mode": "image", "image_path": "builtin://seiko_presage/dial.png", "brightness": 100},
                    "analog_hands": {
                        "enabled": True, "style": "custom", "exact_pivot": True,
                        "hour_image_path": "builtin://seiko_presage/hand_hour.png", "hour_tail_pct": 16,
                        "min_image_path": "builtin://seiko_presage/hand_min.png", "min_tail_pct": 15,
                        "sec_image_path": "builtin://seiko_presage/hand_sec.png", "sec_tail_pct": 28,
                        "show_seconds": True, "center_cap": False,
                    },
                    "gauges": [{
                        "id": "g_pr", "enabled": True, "kind": "progress", "metric": "battery",
                        "style": "power_reserve_needle", "color": "#dfc173",
                        "start_angle": -79, "end_angle": 34, "length": 141, "tail": 0, "x": 233, "y": 233,
                    }],
                    "date": {"enabled": True, "format": "DD", "x": 233, "y": 314, "font_size": 18, "color": "#fff8e8"},
                },
                {"0x01", "0x02", "0x03", "0x08", "0x0d"},
            ),
            (
                "rpg_boss_battle",
                {
                    "background": {"mode": "solid", "color": "#090b12", "color2": "#090b12"},
                    "tap_switch": {
                        "enabled": True, "mode": "custom_images", "size": 466, "circular": True,
                        "x": 233, "y": 233, "preview_index": 0,
                        "frames": [
                            {"image_path": "builtin://rpg_boss_battle/bg_01_slime.png"},
                            {"image_path": "builtin://rpg_boss_battle/bg_02_dragon.png"},
                        ],
                    },
                    "anim_sprites": [{
                        "id": "an_hero", "enabled": True, "image_path": "builtin://rpg_boss_battle/hero_knight_idle.webp",
                        "frames": 6, "fps": 6, "size": 68, "circular": False, "x": 92, "y": 315,
                    }],
                    "gauges": [
                        {"id": "g_hp", "enabled": True, "metric": "steps", "style": "pixel_bar", "invert": True, "ko_text": "BOSS KO!", "color": "#ef4444", "x": 216, "y": 117, "width": 170, "height": 14},
                        {"id": "g_mp", "enabled": True, "metric": "battery", "style": "pixel_bar", "color": "#38bdf8", "x": 248, "y": 339, "width": 112, "height": 12},
                    ],
                    "digital_clock": {"enabled": True, "layout": "horizontal", "x": 225, "y": 297, "font_size": 40, "show_seconds": True, "seconds_x": 330, "seconds_y": 304},
                    "telemetry": {"enabled": True, "font_size": 15, "steps": {"enabled": True, "x": 168, "y": 388}, "heart_rate": {"enabled": True, "x": 266, "y": 388}},
                },
                {"0x04", "0x05", "0x06", "0x08", "0x13", "0x18", "0x19", "0x20", "0x31"},
            ),
            (
                "alien_force_holograms",
                {
                    "background": {"mode": "image", "image_path": "builtin://alien_force_holograms/bg_bezel.png"},
                    "tap_switch": {
                        "enabled": True, "mode": "custom_images", "size": 466, "circular": True,
                        "x": 233, "y": 233, "preview_index": 1,
                        "frames": [
                            {"image_path": "builtin://alien_force_holograms/ts_00_clear.png"},
                            {"image_path": "builtin://alien_force_holograms/ts_01_swampfire.png"},
                        ],
                    },
                    "gauges": [{
                        "id": "g_low", "enabled": True, "metric": "battery", "style": "omnitrix_low_red",
                        "image_path": "builtin://alien_force_holograms/omnitrix_red_core.png",
                        "green_image_path": "builtin://alien_force_holograms/omnitrix_green_core.png",
                        "threshold_pct": 50,
                    }],
                    "layer_order": ["background", "gauge:g_low", "tap_switch"],
                },
                {"0x08", "0x0a", "0x11"},
            ),
            (
                "pipboy_3000",
                {
                    "background": {"mode": "image", "image_path": "builtin://pipboy_3000/bg_pipboy_green.png"},
                    "digital_clock": {"enabled": True, "layout": "stacked", "x": 374, "y": 225, "font_size": 68, "show_ampm": True, "ampm_x": 374, "ampm_y": 334},
                    "gauges": [
                        {"id": "g_kcal", "enabled": True, "metric": "calories", "style": "bar", "x": 134, "y": 164, "width": 86, "height": 10},
                        {"id": "g_hr", "enabled": True, "metric": "active", "style": "bar", "x": 117, "y": 227, "width": 84, "height": 10},
                        {"id": "g_dist", "enabled": True, "metric": "distance", "style": "bar", "x": 134, "y": 287, "width": 86, "height": 10},
                        {"id": "g_step", "enabled": True, "metric": "steps", "style": "bar", "x": 235, "y": 349, "width": 88, "height": 10},
                    ],
                    "telemetry": {
                        "enabled": True, "font_size": 20, "show_icons": False,
                        "steps": {"enabled": True, "x": 235, "y": 366, "align": 2},
                        "calories": {"enabled": True, "x": 78, "y": 156, "align": 1},
                        "heart_rate": {"enabled": True, "x": 66, "y": 219, "align": 1},
                        "distance": {"enabled": True, "x": 78, "y": 279, "align": 1},
                        "battery_pct": {"enabled": True, "x": 116, "y": 366, "align": 2},
                    },
                },
                {"0x04", "0x05", "0x10", "0x12", "0x13", "0x19", "0x1e", "0x20", "0x21", "0x22", "0x2f", "0x47"},
            ),
            (
                "pure_photo_guard",
                {
                    "background": {"mode": "solid", "color": "#101828", "color2": "#1d4ed8"},
                    "digital_clock": {"enabled": False},
                    "analog_hands": {"enabled": False},
                },
                {"0x04", "0x05", "0x0a", "0x11"},
            ),
        ]

        with tempfile.TemporaryDirectory() as td:
            for name, raw_cfg, req_ops in cases:
                resolved = studio_server.resolve_config_assets(raw_cfg, temp_dir=td)
                rs5_cfg = rs5.adapt_watch4s_config_to_rs5(resolved)
                self.assertEqual(rs5_cfg["device"], "rs5")
                out_bin = os.path.join(td, f"{name}_rs5.bin")
                wc.compile_config_to_bin(rs5_cfg, out_bin)
                info = wc.inspect_watchface_bin(out_bin)
                self.assertTrue(info["valid"], f"{name} errors: {info['errors']}")
                self.assertEqual(info["device"], "rs5")
                self.assertTrue(info["crc32_ok"])
                self.assertTrue(info["within_flash_budget"], f"{name} exceeded budget: {info['size_bytes']}")
                for op in req_ops:
                    self.assertIn(op, info["opcodes"], f"{name} missing {op}")
                self.assertEqual(wc.decode_bin_preview(out_bin).size, (410, 502))

    def test_rs5_cli_compile_and_default_config_device(self):
        import subprocess
        import rs5_compiler as rs5

        with tempfile.TemporaryDirectory() as td:
            cfg_path = os.path.join(td, "w4s_sample.json")
            out_bin = os.path.join(td, "out_rs5.bin")
            out_png = os.path.join(td, "out_rs5.png")
            with open(cfg_path, "w", encoding="utf-8") as f:
                json.dump({
                    "background": {"mode": "solid", "color": "#050911", "color2": "#10203a"},
                    "digital_clock": {"enabled": True, "layout": "horizontal", "x": 233, "y": 220, "font_size": 72, "color": "#ffffff"},
                    "date": {"enabled": True, "format": "MM/DD", "x": 233, "y": 140, "font_size": 22},
                }, f)
            script = os.path.join(os.path.dirname(os.path.abspath(rs5.__file__)), "rs5_compiler.py")
            res = subprocess.run(
                [sys.executable, script, "--compile", cfg_path, "-o", out_bin, "--save-preview", out_png],
                capture_output=True, text=True, timeout=30,
            )
            self.assertEqual(res.returncode, 0, res.stderr + res.stdout)
            info = rs5.inspect_rs5_bin(out_bin)
            self.assertTrue(info["valid"], info["errors"])
            self.assertTrue(os.path.isfile(out_png))
            with Image.open(out_png) as prev_im:
                self.assertEqual(prev_im.size, (410, 502))

            # Verify default_config_for preserves RS5 device metadata when opening imported raw RS5 presets
            cfg_auto = studio_server.default_config_for("__nonexistent_rs5_test__", {"device": "rs5"})
            self.assertEqual(cfg_auto.get("device"), "rs5")

    def test_builtin_swiss_horology_templates_compile_compact_on_both_devices(self):
        import rs5_compiler as rs5
        import watchface_compiler as wc

        templates = [
            (
                "jlc_master_moon",
                {
                    "layer_order": ["background", "date", "hands"],
                    "background": {"mode": "image", "image_path": "builtin://jlc_master_moon/dial.png", "brightness": 100},
                    "date": {"enabled": True, "format": "DD", "x": 233, "y": 372, "font_size": 16, "color": "#e8f0fa"},
                    "analog_hands": {
                        "enabled": True, "style": "custom", "exact_pivot": True, "show_seconds": True, "center_cap": True,
                        "hour_image_path": "builtin://jlc_master_moon/hand_hour.png",
                        "min_image_path": "builtin://jlc_master_moon/hand_min.png",
                        "sec_image_path": "builtin://jlc_master_moon/hand_sec.png",
                        "cap_image_path": "builtin://jlc_master_moon/hand_cap.png",
                        "hour_length": 148, "min_length": 212, "sec_length": 240,
                        "hour_tail_pct": 15.8, "min_tail_pct": 11.9, "sec_tail_pct": 21.1, "cap_size": 22,
                    },
                },
                {"0x01", "0x02", "0x03", "0x0d"},
            ),
            (
                "breguet_classique",
                {
                    "layer_order": ["background", "gauge:g_pr", "date", "hands"],
                    "background": {"mode": "image", "image_path": "builtin://breguet_classique/dial.png", "brightness": 100},
                    "gauges": [{
                        "id": "g_pr", "enabled": True, "kind": "progress", "metric": "battery", "style": "power_reserve_needle",
                        "needle_style": "lancet", "color": "#184fae", "start_angle": 98, "end_angle": 47, "length": 97, "tail": 0, "x": 118, "y": 113,
                    }],
                    "date": {"enabled": True, "format": "DD", "x": 233, "y": 365, "font_size": 20, "color": "#141820"},
                    "analog_hands": {
                        "enabled": True, "style": "custom", "exact_pivot": True, "show_seconds": True, "center_cap": True,
                        "hour_image_path": "builtin://breguet_classique/hand_hour.png",
                        "min_image_path": "builtin://breguet_classique/hand_min.png",
                        "sec_image_path": "builtin://breguet_classique/hand_sec.png",
                        "cap_image_path": "builtin://breguet_classique/hand_cap.png",
                        "hour_length": 146, "min_length": 208, "sec_length": 236,
                        "hour_tail_pct": 16.2, "min_tail_pct": 12.3, "sec_tail_pct": 19.8, "cap_size": 28,
                    },
                },
                {"0x01", "0x02", "0x03", "0x08", "0x0d"},
            ),
            (
                "longines_sector",
                {
                    "layer_order": ["background", "gauge:g_sub", "hands"],
                    "background": {"mode": "image", "image_path": "builtin://longines_sector/dial.png", "brightness": 100},
                    "gauges": [{
                        "id": "g_sub", "enabled": True, "kind": "progress", "metric": "battery", "style": "power_reserve_needle",
                        "needle_style": "lancet", "color": "#184fae", "start_angle": -90, "end_angle": 240, "length": 48, "tail": 11, "x": 232, "y": 328,
                    }],
                    "analog_hands": {
                        "enabled": True, "style": "custom", "exact_pivot": True, "show_seconds": True, "center_cap": True,
                        "hour_image_path": "builtin://longines_sector/hand_hour.png",
                        "min_image_path": "builtin://longines_sector/hand_min.png",
                        "sec_image_path": "builtin://longines_sector/hand_sec.png",
                        "cap_image_path": "builtin://longines_sector/hand_cap.png",
                        "hour_length": 144, "min_length": 210, "sec_length": 236,
                        "hour_tail_pct": 15.8, "min_tail_pct": 12.1, "sec_tail_pct": 20.0, "cap_size": 22,
                    },
                },
                {"0x01", "0x02", "0x03", "0x08"},
            ),
            (
                "tissot_prx",
                {
                    "layer_order": ["background", "date", "hands"],
                    "background": {"mode": "image", "image_path": "builtin://tissot_prx/dial.png", "brightness": 100},
                    "date": {"enabled": True, "format": "DD", "x": 378, "y": 231, "font_size": 20, "color": "#14181c"},
                    "analog_hands": {
                        "enabled": True, "style": "custom", "exact_pivot": True, "show_seconds": True, "center_cap": True,
                        "hour_image_path": "builtin://tissot_prx/hand_hour.png",
                        "min_image_path": "builtin://tissot_prx/hand_min.png",
                        "sec_image_path": "builtin://tissot_prx/hand_sec.png",
                        "cap_image_path": "builtin://tissot_prx/hand_cap.png",
                        "hour_length": 148, "min_length": 212, "sec_length": 240,
                        "hour_tail_pct": 15.5, "min_tail_pct": 12.1, "sec_tail_pct": 21.3, "cap_size": 22,
                    },
                },
                {"0x01", "0x02", "0x03", "0x0d"},
            ),
        ]

        with tempfile.TemporaryDirectory() as td:
            for name, raw_cfg, rs5_ops in templates:
                resolved = studio_server.resolve_config_assets(raw_cfg, temp_dir=td)
                # 1. Watch 4S compilation & compact size check (< 380 KB)
                b4s = os.path.join(td, f"{name}_4s.bin")
                wc.compile_config_to_bin(resolved, b4s)
                i4s = wc.inspect_watchface_bin(b4s)
                self.assertTrue(i4s["valid"], f"{name} 4S errors: {i4s['errors']}")
                self.assertTrue(i4s["within_flash_budget"])
                self.assertLess(i4s["size_bytes"], 380 * 1024, f"{name} 4S not compact: {i4s['size_bytes']}")
                # 2. Haylou RS5 compilation & CRC32/size check (< 560 KB)
                cfg_r = rs5.adapt_watch4s_config_to_rs5(resolved)
                brs5 = os.path.join(td, f"{name}_rs5.bin")
                wc.compile_config_to_bin(cfg_r, brs5)
                irs5 = wc.inspect_watchface_bin(brs5)
                self.assertTrue(irs5["valid"], f"{name} RS5 errors: {irs5['errors']}")
                self.assertTrue(irs5["crc32_ok"])
                self.assertTrue(irs5["within_flash_budget"])
                self.assertLess(irs5["size_bytes"], 560 * 1024, f"{name} RS5 not compact: {irs5['size_bytes']}")
                for op in rs5_ops:
                    self.assertIn(op, irs5["opcodes"], f"{name} RS5 missing {op}")
                self.assertEqual(wc.decode_bin_preview(brs5).size, (410, 502))

    def test_rs5_sideload_dest_path_and_adb_push_routing(self):
        from unittest import mock
        import rs5_compiler as rs5
        import watchface_compiler as wc

        rs5_cfg = {
            "device": "rs5",
            "background": {"mode": "solid", "color": "#060b14", "color2": "#102138"},
            "digital_clock": {"enabled": True, "layout": "horizontal", "x": 205, "y": 220, "font_size": 72},
        }
        w4s_cfg = {
            "device": "watch4s",
            "background": {"mode": "gradient", "c1": "#08101c", "c2": "#13294b"},
            "digital_clock": {"enabled": False},
            "analog_hands": {"enabled": False},
        }
        with tempfile.TemporaryDirectory() as td:
            rs5_bin = os.path.join(td, "custom_rs5.bin")
            w4s_bin = os.path.join(td, "custom_4s.bin")
            rs5.compile_rs5_config_to_bin(rs5_cfg, rs5_bin)
            wc.compile_config_to_bin(w4s_cfg, w4s_bin)

            expected_rs5 = "/sdcard/Android/data/com.yingsheng.hayloufun/cache/dial/rect_410x502/ls19plate.bin"
            expected_w4s = "/sdcard/Android/data/com.yingsheng.hayloufun/cache/ls25plate.bin"

            self.assertEqual(watchface_bin_maker.get_sideload_dest_path(device="rs5"), expected_rs5)
            self.assertEqual(watchface_bin_maker.get_sideload_dest_path(device="LS19"), expected_rs5)
            self.assertEqual(watchface_bin_maker.get_sideload_dest_path(device="watch4s"), expected_w4s)
            self.assertEqual(watchface_bin_maker.get_sideload_dest_path(device="LS26"), expected_w4s)
            # Auto-detection from .bin header when device=None must NEVER misroute RS5 to ls25plate.bin
            self.assertEqual(watchface_bin_maker.get_sideload_dest_path(bin_path=rs5_bin), expected_rs5)
            self.assertNotIn("ls25plate", watchface_bin_maker.get_sideload_dest_path(bin_path=rs5_bin))
            self.assertEqual(watchface_bin_maker.get_sideload_dest_path(bin_path=w4s_bin), expected_w4s)

            recorded = []

            def fake_run(cmd, **kwargs):
                recorded.append(list(cmd))
                return mock.Mock(returncode=0, stdout="1 file pushed", stderr="")

            with mock.patch.object(watchface_bin_maker, "find_adb", return_value="adb"), \
                 mock.patch.object(watchface_bin_maker.subprocess, "run", side_effect=fake_run):
                self.assertTrue(watchface_bin_maker.push_bin_to_phone(rs5_bin))
                self.assertTrue(watchface_bin_maker.push_bin_to_phone(w4s_bin))

            self.assertEqual(recorded[0], ["adb", "shell", "mkdir", "-p", "/sdcard/Android/data/com.yingsheng.hayloufun/cache/dial/rect_410x502"])
            self.assertEqual(recorded[1], ["adb", "push", rs5_bin, expected_rs5])
            self.assertEqual(recorded[2], ["adb", "shell", "mkdir", "-p", "/sdcard/Android/data/com.yingsheng.hayloufun/cache"])
            self.assertEqual(recorded[3], ["adb", "push", w4s_bin, expected_w4s])

    def test_studio_save_and_push_new_rs5_watchface_uses_rect_cache_path(self):
        import threading
        import urllib.request
        from unittest import mock

        recorded = []

        def fake_run(cmd, **kwargs):
            recorded.append(list(cmd))
            return mock.Mock(returncode=0, stdout="1 file pushed", stderr="")

        expected_rs5 = "/sdcard/Android/data/com.yingsheng.hayloufun/cache/dial/rect_410x502/ls19plate.bin"
        expected_w4s = "/sdcard/Android/data/com.yingsheng.hayloufun/cache/ls25plate.bin"

        with tempfile.TemporaryDirectory() as tmp_presets:
            srv = studio_server.ThreadingHTTPServer(("127.0.0.1", 0), studio_server.StudioHandler)
            port = srv.server_address[1]
            t = threading.Thread(target=srv.serve_forever, daemon=True)
            t.start()
            base = f"http://127.0.0.1:{port}"
            try:
                with mock.patch.object(studio_server, "PRESETS_DIR", tmp_presets), \
                     mock.patch.object(studio_server, "check_adb", return_value={"connected": True, "model": "TestPhone", "app_installed": True}), \
                     mock.patch.object(watchface_bin_maker, "find_adb", return_value="adb"), \
                     mock.patch.object(watchface_bin_maker.subprocess, "run", side_effect=fake_run):
                    # 1. Save & Push a brand-new RS5 watchface
                    rs5_cfg = {
                        "device": "rs5",
                        "background": {"mode": "solid", "color": "#060b14", "color2": "#102138"},
                        "digital_clock": {"enabled": True, "layout": "horizontal", "x": 205, "y": 210, "font_size": 76},
                    }
                    req = urllib.request.Request(
                        f"{base}/api/save-preset",
                        data=json.dumps({"name": "New RS5 Face", "edit_id": "", "config": rs5_cfg, "push": True}).encode("utf-8"),
                        headers={"Content-Type": "application/json", "Host": f"127.0.0.1:{port}"},
                    )
                    with urllib.request.urlopen(req, timeout=20) as r:
                        save_res = json.loads(r.read().decode("utf-8"))
                    self.assertTrue(save_res["ok"])
                    self.assertEqual(save_res["device"], "rs5")
                    self.assertTrue(save_res["pushed"])
                    self.assertEqual(save_res["dest_path"], expected_rs5)
                    self.assertIn("cache/dial/rect_410x502/ls19plate.bin", save_res["message"])
                    self.assertEqual(recorded[0][-1], "/sdcard/Android/data/com.yingsheng.hayloufun/cache/dial/rect_410x502")
                    self.assertEqual(recorded[1][-1], expected_rs5)
                    self.assertNotIn("ls25plate", " ".join(recorded[1]))

                    # 2. Push that saved RS5 preset via /api/push-preset
                    recorded.clear()
                    req = urllib.request.Request(
                        f"{base}/api/push-preset",
                        data=json.dumps({"id": save_res["id"]}).encode("utf-8"),
                        headers={"Content-Type": "application/json", "Host": f"127.0.0.1:{port}"},
                    )
                    with urllib.request.urlopen(req, timeout=15) as r:
                        push_res = json.loads(r.read().decode("utf-8"))
                    self.assertTrue(push_res["ok"])
                    self.assertEqual(push_res["device"], "rs5")
                    self.assertEqual(push_res["dest_path"], expected_rs5)
                    self.assertEqual(recorded[0][-1], "/sdcard/Android/data/com.yingsheng.hayloufun/cache/dial/rect_410x502")
                    self.assertEqual(recorded[1][-1], expected_rs5)

                    # 3. Verify Watch 4S Save & Push still targets cache/ls25plate.bin
                    recorded.clear()
                    w4s_cfg = {
                        "device": "watch4s",
                        "background": {"mode": "gradient", "c1": "#08101c", "c2": "#13294b"},
                        "digital_clock": {"enabled": False},
                        "analog_hands": {"enabled": False},
                    }
                    req = urllib.request.Request(
                        f"{base}/api/save-preset",
                        data=json.dumps({"name": "New 4S Face", "edit_id": "", "config": w4s_cfg, "push": True}).encode("utf-8"),
                        headers={"Content-Type": "application/json", "Host": f"127.0.0.1:{port}"},
                    )
                    with urllib.request.urlopen(req, timeout=20) as r:
                        w4s_res = json.loads(r.read().decode("utf-8"))
                    self.assertTrue(w4s_res["ok"])
                    self.assertEqual(w4s_res["device"], "watch4s")
                    self.assertTrue(w4s_res["pushed"])
                    self.assertEqual(w4s_res["dest_path"], expected_w4s)
                    self.assertEqual(recorded[1][-1], expected_w4s)
            finally:
                srv.shutdown()
                srv.server_close()

    def test_apk_patcher_rs5_sideload_hooks_and_all_module_compatibility(self):
        base_apk = os.path.abspath(os.path.join(REPO_ROOT, "..", "installed_base.apk"))
        if not os.path.isfile(base_apk):
            self.skipTest("installed_base.apk not present locally")

        import patch_and_build_apk as pba

        with zipfile.ZipFile(base_apk, "r") as zf:
            c6_orig = zf.read("classes6.dex")
            c7_orig = zf.read("classes7.dex")

        # 1. classes6.dex: RS5 DIY deleteAllInDir NOPed in sideload mode, restored in capture mode, idempotent
        c6_s1 = pba.patch_classes6_sideload(c6_orig, mode="sideload")
        c6_s2 = pba.patch_classes6_sideload(c6_s1, mode="sideload")
        self.assertEqual(c6_s1, c6_s2)
        c6_cap = pba.patch_classes6_sideload(c6_s1, mode="capture")
        self.assertEqual(pba.patch_classes6_sideload(c6_cap, mode="sideload"), c6_s1)

        d6 = dex_patcher_lib.DexFile(c6_s1)
        m_df = d6.find_method_info(
            "Lcom/liesheng/module_device/dial/helper/d;",
            "Lcom/liesheng/module_device/dial/helper/d;->f(Lcom/yingsheng/protocol/data/bean/WatchFaceInfo;)V",
        )
        df_off = m_df["code_off"] + 16 + 0x5B * 2
        self.assertEqual(c6_s1[df_off : df_off + 6], b"\x00" * 6)
        self.assertEqual(c6_cap[df_off : df_off + 6], bytes([0x71, 0x10, 0x3F, 0x0C, 0x05, 0x00]))

        # 2. classes7.dex: RS5 UteWatchControlHelper sideload + capture + idempotency + payload check
        c7_s1 = pba.patch_classes7_rs5_sideload(c7_orig, mode="sideload")
        c7_s2 = pba.patch_classes7_rs5_sideload(c7_s1, mode="sideload")
        self.assertEqual(c7_s1, c7_s2)
        c7_cap = pba.patch_classes7_rs5_sideload(c7_s1, mode="capture")
        self.assertEqual(pba.patch_classes7_rs5_sideload(c7_cap, mode="capture"), c7_cap)
        self.assertEqual(pba.patch_classes7_rs5_sideload(c7_cap, mode="sideload"), c7_s1)

        d7 = dex_patcher_lib.DexFile(c7_s1)
        m_sp4 = d7.find_method_info(
            "Lcom/yingsheng/protocol/business/watch/UteWatchControlHelper$sendPlate$4;",
            "Lcom/yingsheng/protocol/business/watch/UteWatchControlHelper$sendPlate$4;->invokeSuspend(Ljava/lang/Object;)Ljava/lang/Object;",
        )
        sp4_off = m_sp4["code_off"] + 16 + 0x0C * 2
        self.assertEqual(c7_s1[sp4_off : sp4_off + 4], bytes([0x29, 0x00, 0x29, 0x00]))
        self.assertEqual(c7_cap[sp4_off : sp4_off + 4], bytes([0x38, 0x09, 0x29, 0x00]))

        m_sbf = d7.find_method_info(
            "Lcom/yingsheng/protocol/business/watch/UteWatchControlHelper$sendBinFile$1;",
            "Lcom/yingsheng/protocol/business/watch/UteWatchControlHelper$sendBinFile$1;->invokeSuspend(Ljava/lang/Object;)Ljava/lang/Object;",
        )
        m_qq = d7.find_method_info(
            "Lcom/tencent/connect/emotion/QQEmotion;",
            "Lcom/tencent/connect/emotion/QQEmotion;->setEmotions(Landroid/app/Activity;Ljava/util/ArrayList;Lcom/tencent/tauth/IUiListener;)V",
        )
        self.assertEqual(m_sbf["insns_size"], 354)
        self.assertEqual(m_qq["insns_size"], 110)
        self.assertEqual(c7_s1[m_qq["code_off"] + 16 : m_qq["code_off"] + 18], b"\x0e\x00")
        self.assertIn(b"dial/rect_410x502/ls19plate.bin", c7_s1[m_sbf["code_off"] : m_sbf["code_off"] + 16 + 354 * 2])

        # 3. Verify zero-collision compatibility with all other classes7.dex patch modules
        c7_all = pba.patch_classes7_unlock_cards(c7_s1)
        c7_all = pba.patch_classes7_hrv_active(c7_all)
        c7_all = pba.patch_classes7_hourly_charts(c7_all)
        c7_all = pba.patch_classes7_rhr(c7_all)
        c7_all = pba.patch_classes7_night_quickview(c7_all)
        self.assertEqual(struct.unpack_from("<I", c7_all, 8)[0], zlib.adler32(c7_all[12:]) & 0xFFFFFFFF)
        self.assertEqual(c7_all[12:32], hashlib.sha1(c7_all[32:]).digest())
        d7_all = dex_patcher_lib.DexFile(c7_all)
        m_sbf_all = d7_all.find_method_info(
            "Lcom/yingsheng/protocol/business/watch/UteWatchControlHelper$sendBinFile$1;",
            "Lcom/yingsheng/protocol/business/watch/UteWatchControlHelper$sendBinFile$1;->invokeSuspend(Ljava/lang/Object;)Ljava/lang/Object;",
        )
        self.assertEqual(m_sbf_all["code_off"], m_sbf["code_off"])
        self.assertIn(b"dial/rect_410x502/ls19plate.bin", c7_all[m_sbf_all["code_off"] : m_sbf_all["code_off"] + 16 + 354 * 2])


class TestWatchBatteryStats(unittest.TestCase):
    def test_decrypt_logan_and_parse_charge_drain_and_settings(self):
        import gzip
        from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes

        t0 = 1_795_800_000_000  # base timestamp (ms)
        sample_lines = [
            json.dumps({"l": t0, "c": 'WatchData_JSON > {"batteryValue":50,"hrAutoMonitor":{"enable":true},"allDayPressureMonitor":{"enable":true},"allDaySpo2Monitor":{"enable":false},"raiseWristScreenEnable":true,"screenBrightDur":5,"watchConfig":{"isSupportSleepRemSetting":false},"watchFwInfo":{"fwVersion":"V24.28.001.1.1.1.1.38","serialNumber":"LS26TEST"}}'}),
            json.dumps({"l": t0 + 2 * 3_600_000, "c": 'WatchData_JSON > {"batteryValue":95,"hrAutoMonitor":{"enable":true},"allDayPressureMonitor":{"enable":true},"allDaySpo2Monitor":{"enable":false},"raiseWristScreenEnable":true,"screenBrightDur":5,"watchConfig":{"isSupportSleepRemSetting":false},"watchFwInfo":{"fwVersion":"V24.28.001.1.1.1.1.38","serialNumber":"LS26TEST"}}'}),
            json.dumps({"l": t0 + 14 * 3_600_000, "c": "[CRPSDK]sendPlate..plateId 0x0042..ls25plate.bin"}),
            json.dumps({"l": t0 + 26 * 3_600_000, "c": 'WatchData_JSON > {"batteryValue":71,"hrAutoMonitor":{"enable":true},"allDayPressureMonitor":{"enable":true},"allDaySpo2Monitor":{"enable":false},"raiseWristScreenEnable":true,"screenBrightDur":5,"watchConfig":{"isSupportSleepRemSetting":false},"watchFwInfo":{"fwVersion":"V24.28.001.1.1.1.1.38","serialNumber":"LS26TEST"}}'}),
        ]
        gz = gzip.compress("\n".join(sample_lines).encode("utf-8"))
        pad = 16 - (len(gz) % 16)
        padded = gz + bytes([pad]) * pad
        enc = Cipher(algorithms.AES(watch_battery_stats.LOGAN_KEY), modes.CBC(watch_battery_stats.LOGAN_IV)).encryptor()
        ct = enc.update(padded) + enc.finalize()
        frame = b"\x01" + struct.pack(">I", len(ct)) + ct + b"\x00"

        dec_lines = watch_battery_stats.decrypt_logan_bytes(frame)
        self.assertEqual(len(dec_lines), 4)

        rep = watch_battery_stats.parse_logan_lines(dec_lines)
        self.assertTrue(rep["ok"])
        self.assertEqual(rep["device"]["serial"], "LS26TEST")
        self.assertEqual(rep["summary"]["current_pct"], 71)
        self.assertEqual(len(rep["charge_events"]), 1)
        self.assertEqual(rep["charge_events"][0]["from_pct"], 50)
        self.assertEqual(rep["charge_events"][0]["to_pct"], 95)
        self.assertAlmostEqual(rep["summary"]["drain_per_hr"], 1.0, places=2)
        self.assertAlmostEqual(rep["summary"]["drain_per_day"], 24.0, places=1)
        self.assertEqual(rep["summary"]["total_dial_pushes"], 1)
        self.assertTrue(rep["settings"]["hr_auto"])
        self.assertFalse(rep["settings"]["sleep_rem_supported"])


class BuiltinAssetResolutionTests(unittest.TestCase):
    """Direct compiler use must resolve builtin:// art; the VeloPulse bundle once shipped hands-only dials."""

    def test_builtin_image_paths_resolve_to_studio_assets(self):
        import watchface_compiler as wc

        cfg = {"background": {"mode": "image", "image_path": "builtin://jlc_master_moon/dial.png"},
               "analog_hands": {"hour_image_path": "builtin://jlc_master_moon/hand_hour.png"}}
        out = wc.resolve_builtin_paths(cfg)
        self.assertTrue(os.path.isfile(out["background"]["image_path"]))
        self.assertTrue(os.path.isfile(out["analog_hands"]["hour_image_path"]))
        self.assertEqual(cfg["background"]["image_path"], "builtin://jlc_master_moon/dial.png")  # input untouched

    def test_missing_or_escaping_builtin_asset_raises(self):
        import watchface_compiler as wc

        for bad in ("builtin://jlc_master_moon/no_such_dial.png", "builtin://../../README.md"):
            with self.assertRaises(FileNotFoundError):
                wc.resolve_builtin_paths({"background": {"mode": "image", "image_path": bad}})

    def test_compiled_photo_dial_keeps_its_artwork(self):
        import watchface_compiler as wc

        cfg = {"device": "watch4s", "background": {"mode": "image", "image_path": "builtin://jlc_master_moon/dial.png",
                                                   "brightness": 100}}
        preview = wc.render_config_preview(cfg).convert("RGB")
        # The JLC dial is navy blue; a dropped background renders near-black.
        r, g, b = preview.resize((1, 1), Image.Resampling.BOX).getpixel((0, 0))
        self.assertGreater(b, 25)


class FirmwareResearchToolsTests(unittest.TestCase):
    """Offline tests for fw_string_table (--audit / --plan) and fw_ble_catalog (FE EA codec & probes)."""

    @staticmethod
    def _build_synthetic_localized_app() -> bytes:
        import fw_string_table as fst

        # Build a tiny synthetic app.bin with 3 localized 26-language rows:
        #   row 0: "HIIP" (unique, standalone -> SAFE_UNIQUE)
        #   row 1: "Start" (tail-merged suffix of "AppBandStart" -> BLOCKED_SUFFIX)
        #   row 2: "Golf" (referenced twice -> SHARED_WARN)
        buf = bytearray(b"\x00" * 0x1200)
        cursor = 0x200

        def put_str(s: str) -> int:
            nonlocal cursor
            off = cursor
            raw = s.encode("utf-8") + b"\x00"
            buf[off : off + len(raw)] = raw
            cursor += len(raw)
            return fst.APP_BASE_VA + off

        # Shared non-Latin fillers that satisfy MIN_SCRIPT_HITS >= 4
        sample_langs = {
            "zh_Hans": "测试",
            "ja": "テスト",
            "ko": "테스트",
            "de": "Test",
            "fr": "Test",
            "es": "Test",
            "ar": "اختبار",
            "ru": "Тест",
            "zh_Hant": "測試",
            "uk": "Тест",
            "it": "Test",
            "pt": "Test",
            "nl": "Test",
            "pl": "Test",
            "hu": "Test",
            "cs": "Test",
            "sk": "Test",
            "ms": "Test",
            "th": "ทดสอบ",
            "tr": "Test",
            "vi": "Test",
            "he": "בדיקה",
            "id": "Test",
            "fa": "آزمایش",
            "bn": "পরীক্ষা",
        }
        lang_vas = {k: put_str(v) for k, v in sample_langs.items()}

        va_hiip = put_str("HIIP")
        va_band_start = put_str("AppBandStart")
        va_start_suffix = va_band_start + len("AppBand")  # points directly into "Start" suffix!
        va_golf = put_str("Golf")
        # Extra reference to va_golf so refcount == 2
        struct.pack_into("<I", buf, 0x100, va_golf)

        # Write 3 contiguous 26-u32 rows starting at offset 0x800
        table_off = 0x800
        for row_idx, en_va in enumerate((va_hiip, va_start_suffix, va_golf)):
            base = table_off + row_idx * fst.ROW_LEN * 4
            struct.pack_into("<I", buf, base, en_va)
            for k in range(1, fst.ROW_LEN):
                struct.pack_into("<I", buf, base + k * 4, lang_vas[fst.LANGS[k]])
        return bytes(buf)

    def test_string_table_audit_and_safe_plan_guards(self):
        import fw_string_table as fst

        app = self._build_synthetic_localized_app()
        rows = fst.find_rows(app)
        self.assertEqual(len(rows), 3)

        audit = fst.audit_rows(app, rows)
        self.assertEqual(audit["safety_tiers"], {"SAFE_UNIQUE": 1, "SHARED_WARN": 1, "BLOCKED_SUFFIX": 1})
        self.assertEqual(audit["suffix_aliases"][0]["en"], "Start")
        self.assertEqual(audit["suffix_aliases"][0]["parent_string"], "AppBandStart")

        # Valid safe unique edit (HIIP -> HIIT)
        ok_plan = fst.plan_localization_edits(app, rows, [{"en": "HIIP", "lang": "en", "replace": "HIIT"}])
        self.assertEqual(ok_plan[0]["status"], "OK")
        patched = fst.apply_localization_plan(app, ok_plan)
        self.assertEqual(len(patched), len(app))
        self.assertEqual(fst.find_rows(patched)[0]["en"], "HIIT")

        # Must reject BLOCKED_SUFFIX, unacknowledged SHARED_WARN, and UTF-8 overflow
        bad_plan = fst.plan_localization_edits(app, rows, [
            {"row": 1, "lang": "en", "replace": "Go"},
            {"row": 2, "lang": "en", "replace": "Tour"},
            {"row": 0, "lang": "en", "replace": "WAY_TOO_LONG"},
        ])
        self.assertEqual([p["status"] for p in bad_plan], ["REJECTED", "REJECTED", "REJECTED"])
        self.assertIn("BLOCKED_SUFFIX", bad_plan[0]["reason"])
        self.assertIn("SHARED_WARN", bad_plan[1]["reason"])
        self.assertIn("exceeds", bad_plan[2]["reason"])
        with self.assertRaises(ValueError):
            fst.apply_localization_plan(app, bad_plan)

        # Shared edit succeeds ONLY when explicitly acknowledged
        ack_plan = fst.plan_localization_edits(app, rows, [{"row": 2, "lang": "en", "replace": "Club", "allow_shared": True}])
        self.assertEqual(ack_plan[0]["status"], "OK")
        self.assertEqual(fst.find_rows(fst.apply_localization_plan(app, ack_plan))[2]["en"], "Club")

    def test_feea_packet_codec_and_handler_scanner(self):
        import fw_ble_catalog as fbc

        # Standard MTU=247 packet
        pkt = fbc.build_feea_packet(0xB8, b"\x00\x02")
        self.assertEqual(pkt, bytes([0xFE, 0xEA, 0x20, 0x07, 0xB8, 0x00, 0x02]))
        cmd, payload = fbc.parse_feea_packet(pkt)
        self.assertEqual((cmd, payload), (0xB8, b"\x00\x02"))

        # Legacy MTU=20 packet header byte 0x10
        pkt20 = fbc.build_feea_packet(0x52, b"", mtu=20)
        self.assertEqual(pkt20, bytes([0xFE, 0xEA, 0x10, 0x05, 0x52]))
        self.assertEqual(fbc.parse_feea_packet(pkt20), (0x52, b""))

        # Synthetic app.bin scan detects App* handler and capability probe
        synth = bytearray(b"\x00" * 0xA4000)
        s_off = 0xA3500
        synth[s_off : s_off + 29] = b"AppStartHealthMeasure %d %d\x00\x00"
        struct.pack_into("<I", synth, 0x1000, fbc.APP_BASE_VA + s_off)
        rep = fbc.scan_app_bin_handlers(bytes(synth))
        self.assertEqual(rep["app_handler_count"], 1)
        self.assertEqual(rep["app_handlers"][0]["symbol"], "AppStartHealthMeasure")
        self.assertIn("0x1000", rep["app_handlers"][0]["code_xrefs"])
        self.assertTrue(rep["capabilities"]["health_measure (0x68/6B/6D)"]["present"])
        self.assertFalse(rep["capabilities"]["tap_to_wake (0x9C)"]["present"])


class TestFluidNumberWatchface(unittest.TestCase):
    def test_fluid_number_monochrome_twotone_and_quad_custom_colors_compile_4s(self):
        cases = [
            (
                "acid_lime",
                {"mode": "solid", "color": "#000000", "color2": "#000000"},
                {
                    "enabled": True, "layout": "fluid_number",
                    "color": "#c8f032", "color2": "#c8f032",
                    "fluid_warp": 28, "fluid_bulge": 6, "fluid_radius": 221, "spacing": 7,
                },
            ),
            (
                "four_corner_custom_inverted",
                {"mode": "solid", "color": "#0e1b2b", "color2": "#0e1b2b"},
                {
                    "enabled": True, "layout": "fluid_number",
                    "color": "#ff5e7e", "color2": "#72f2ff",
                    "fluid_quad_colors": True,
                    "fluid_h1_color": "#ff5e7e", "fluid_h0_color": "#ffb84d",
                    "fluid_m1_color": "#72f2ff", "fluid_m0_color": "#c8f032",
                    "fluid_warp": 30, "fluid_bulge": 8, "fluid_radius": 220, "spacing": 8,
                    "preview_time": "23:59",
                },
            ),
        ]
        with tempfile.TemporaryDirectory() as td:
            for name, bg_cfg, clk_cfg in cases:
                cfg = {
                    "layer_order": ["background", "clock"],
                    "background": bg_cfg,
                    "digital_clock": clk_cfg,
                    "analog_hands": {"enabled": False},
                    "bezel": {"enabled": False},
                    "weather": {"enabled": False},
                    "bluetooth": {"enabled": False},
                    "weekday": {"enabled": False},
                    "date": {"enabled": False},
                    "telemetry": {"enabled": False},
                }
                out = os.path.join(td, f"{name}.bin")
                prev = os.path.join(td, f"{name}.png")
                watchface_compiler.compile_config_to_bin(cfg, out, save_preview_path=prev)
                with open(out, "rb") as f:
                    raw = f.read()
                info = watchface_compiler.inspect_watchface_bin(raw)
                self.assertTrue(info["valid"], f"{name}: {info.get('errors')}")
                self.assertTrue(info["within_flash_budget"])
                self.assertEqual(info["digit_tables"], 4, f"{name} must emit 4 quadrant digit tables")
                self.assertIn("01 00", info["opcodes"])
                self.assertIn("01 02", info["opcodes"])
                self.assertLess(len(raw), 450 * 1024, f"{name} unexpectedly large: {len(raw)} B")
                # Confirm 01 02 references 4 independent digit tables (0, 1, 2, 3)
                lo_off = struct.unpack_from("<H", raw, 14)[0]
                self.assertEqual(raw[lo_off + 14 : lo_off + 20], bytes([0x01, 0x02, 0x00, 0x01, 0x02, 0x03]))
                self.assertTrue(os.path.isfile(prev))

    def test_fluid_number_compiles_for_rs5(self):
        import rs5_compiler
        cfg = {
            "background": {"mode": "solid", "color": "#000000", "color2": "#000000"},
            "digital_clock": {
                "enabled": True, "layout": "fluid_number",
                "color": "#72e8ff", "color2": "#ff6b6b",
                "fluid_quad_colors": True,
                "fluid_h1_color": "#72e8ff", "fluid_h0_color": "#c8f032",
                "fluid_m1_color": "#ffb84d", "fluid_m0_color": "#ff6b6b",
            },
            "analog_hands": {"enabled": False},
        }
        with tempfile.TemporaryDirectory() as td:
            out = os.path.join(td, "fluid_rs5.bin")
            rs5_compiler.compile_rs5_config_to_bin(cfg, out)
            with open(out, "rb") as f:
                raw = f.read()
            info = rs5_compiler.inspect_rs5_bin(raw)
            self.assertTrue(info["valid"], info.get("errors"))
            self.assertIn("0x04", info["opcodes"])
            self.assertIn("0x05", info["opcodes"])
            self.assertLess(len(raw), 250 * 1024)

    def test_velopulse_bundled_fluid_assets_valid_and_spatial_removed(self):
        dials_dir = os.path.join(REPO_ROOT, "xoss-fit-merger", "app", "src", "main", "assets", "dials")
        catalog_path = os.path.join(dials_dir, "catalog.json")
        with open(catalog_path, "r", encoding="utf-8") as f:
            catalog = json.load(f)

        # Ensure Spatial Number is completely gone
        for fn in os.listdir(dials_dir):
            self.assertFalse(fn.startswith("spatial_"), f"Leftover spatial asset found: {fn}")
        for item in catalog:
            self.assertFalse(item["id"].startswith("spatial_"), f"Leftover spatial catalog entry: {item['id']}")

        # Verify mask atlas exists and matches 6x5 grid of 233x233
        atlas_path = os.path.join(dials_dir, "fluid_masks.png")
        self.assertTrue(os.path.isfile(atlas_path))
        with Image.open(atlas_path) as atlas:
            self.assertEqual(atlas.size, (233 * 6, 233 * 5))

        # Verify all 3 flagship Fluid Number bundled dials validate cleanly
        ids = {item["id"] for item in catalog}
        for fid in ("fluid_acid_lime", "fluid_ice_cyan", "fluid_warm_cream"):
            self.assertIn(fid, ids)
            bp = os.path.join(dials_dir, f"{fid}.bin")
            wp = os.path.join(dials_dir, f"{fid}.webp")
            self.assertTrue(os.path.isfile(bp), f"Missing {bp}")
            self.assertTrue(os.path.isfile(wp), f"Missing {wp}")
            with open(bp, "rb") as f:
                info = watchface_compiler.inspect_watchface_bin(f.read())
            self.assertTrue(info["valid"], f"{fid}: {info.get('errors')}")
            self.assertEqual(info["digit_tables"], 4)


if __name__ == "__main__":
    unittest.main()
