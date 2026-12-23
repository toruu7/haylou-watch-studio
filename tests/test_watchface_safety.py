"""Damaged watch faces must never be sent to a phone."""
from __future__ import annotations

import contextlib
import glob
import io
import os
import struct
import sys
import tempfile
import unittest
from unittest import mock

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
for _p in (os.path.join(ROOT, "scripts"), os.path.join(ROOT, "studio")):
    if _p not in sys.path:
        sys.path.insert(0, _p)

import watchface_bin_maker as maker
import watchface_compiler as wc

DIALS = os.path.join(ROOT, "xoss-fit-merger", "app", "src", "main", "assets", "dials")


def read(name):
    with open(os.path.join(DIALS, name), "rb") as f:
        return f.read()


def patched(raw, fmt, at, *values):
    out = bytearray(raw)
    struct.pack_into(fmt, out, at, *values)
    return bytes(out)


class TestWatchfaceSafety(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.good = read("fitness_hud.bin")
        cls.info = wc.inspect_watchface_bin(cls.good)

    def push(self, raw, device=None):
        """Return (result, adb commands) for pushing these bytes with a fake adb."""
        with tempfile.TemporaryDirectory() as td:
            path = os.path.join(td, "face.bin")
            with open(path, "wb") as f:
                f.write(raw)
            with mock.patch.object(maker, "find_adb", return_value="adb"), \
                 mock.patch.object(maker.subprocess, "run", return_value=mock.Mock(returncode=0)) as run, \
                 contextlib.redirect_stdout(io.StringIO()):
                return maker.push_bin_to_phone(path, device), run.call_count

    def test_every_bundled_dial_passes(self):
        paths = glob.glob(os.path.join(DIALS, "*.bin"))
        self.assertTrue(paths)
        for path in paths:
            with self.subTest(os.path.basename(path)):
                self.assertEqual(wc.inspect_watchface_bin(path)["errors"], [])
                self.assertIsNone(wc.push_problem(path, "watch4s"))

    def test_good_dial_is_pushed(self):
        self.assertEqual(self.push(self.good), (True, 2))

    def test_damaged_dials_never_reach_adb(self):
        good, lo, prev = self.good, self.info["lo_off"], self.info["preview_off"]
        first_image = struct.unpack_from("<I", good, lo + 6)[0]
        bad = {
            "empty": b"",
            "header only": good[:16],
            "cut off": good[:-20000],
            "cut in half": good[: len(good) // 2],
            "image past the end": patched(good, "<I", lo + 6, len(good) + 999),
            "image row past the end": patched(good, "<I", first_image, 0xFFFFFFFF),
            "damaged preview row": patched(good, "<I", prev, 0),
            "wrong image width": patched(good, "<H", lo + 10, 400),
            "zero-length run": patched(good, "<B", first_image + 466 * 4, 0),
            "missing digit table": patched(good, "<B", self._clock(good) + 2, 99),
            "layout offset": patched(good, "<H", 14, 0xFFF0),
            "digit tables cut": patched(good, "<H", 14, 0x20),
            "too big": good + b"\xff" * 1_310_720,
            "text": b"hello world" * 100,
        }
        for name, raw in bad.items():
            with self.subTest(name):
                self.assertEqual(self.push(raw), (False, 0))

    def _clock(self, raw):
        p = self.info["lo_off"]
        while raw[p + 1] != 0x02:
            p += wc._layout_element(raw[p + 1], raw[p : p + 4])[0]
        return p

    def test_any_cut_or_flipped_header_is_handled(self):
        """No input may crash the inspector: it must always answer valid or not."""
        head = self.info["lo_off"] + 400
        for at in range(0, head, 3):
            wc.inspect_watchface_bin(patched(self.good, "<B", at, self.good[at] ^ 0xFF))
            wc.inspect_watchface_bin(self.good[:at])

    def test_wrong_watch_is_refused(self):
        self.assertEqual(self.push(self.good, "rs5"), (False, 0))

    def test_cut_off_rs5_dial_is_refused(self):
        import rs5_compiler as rs5
        with tempfile.TemporaryDirectory() as td:
            path = os.path.join(td, "rs5.bin")
            rs5.compile_rs5_config_to_bin({"device": "rs5", "background": {"type": "color", "color": "#102030"}}, path)
            with open(path, "rb") as f:
                raw = f.read()
        self.assertEqual(self.push(raw), (True, 2))
        self.assertEqual(self.push(raw[:-500]), (False, 0))
        self.assertEqual(self.push(patched(raw, "<B", len(raw) - 9, raw[-9] ^ 0xFF)), (False, 0))
        self.assertEqual(self.push(raw, "watch4s"), (False, 0))


if __name__ == "__main__":
    unittest.main()
