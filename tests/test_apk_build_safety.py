"""The APK builder must fail cleanly and never lose a key or a good build (no real APK needed)."""
from __future__ import annotations

import contextlib
import io
import os
import sys
import tempfile
import unittest
import zipfile
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, ".."))
for _p in (os.path.join(ROOT, "scripts"), os.path.join(ROOT, "studio")):
    if _p not in sys.path:
        sys.path.insert(0, _p)

import apk_signer
import dex_patcher_lib
import patch_and_build_apk as pba
import server as studio_server

OPTIONS = ("noclock", "unlock_cards", "rhr", "vitality_vo2", "night_raise_to_wake", "cycling_fixes",
           "xoss_companion", "voip_calls", "workout_analytics", "hrv_active", "hourly_charts")


def fake_dex(filler: bytes) -> bytes:
    data = bytearray(b"dex\n035\0" + bytes(104) + filler * 50)
    data[32:36] = len(data).to_bytes(4, "little")
    return dex_patcher_lib.recompute_dex_checksums(data)


class TestApkBuildSafety(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.dir = tmp.name
        self.src, self.out = self.path("src.apk"), self.path("out.apk")
        self.key = self.path("keys", "debug.keystore")
        self.make_apk(self.src)

    def path(self, *parts):
        return os.path.join(self.dir, *parts)

    def read(self, *parts):
        with open(self.path(*parts), "rb") as f:
            return f.read()

    def make_apk(self, path, package="com.yingsheng.hayloufun", version="V4.0.8", dexes=pba.REQUIRED_DEX):
        with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as zf:
            zf.writestr("AndroidManifest.xml", f"{package}\0{version}".encode("utf-16-le"))
            zf.writestr("resources.arsc", b"r" * 101)
            zf.writestr("lib/arm64-v8a/a.so", b"s" * 5000, zipfile.ZIP_STORED)
            for name in dexes:
                zf.writestr(name, fake_dex(b"stock"))

    def build(self, src=None, out=None, ks_pass="android", **on):
        opts = {name: False for name in OPTIONS}
        opts.update(on)
        with contextlib.redirect_stdout(io.StringIO()):
            return pba.build_modded_apk(src or self.src, out or self.out, self.key, ks_pass=ks_pass, **opts)

    def assert_rejected(self, text, **kw):
        with self.assertRaisesRegex(pba.BuildError, text):
            self.build(**kw)
        self.assertFalse(os.path.exists(self.out))

    def test_good_build_keeps_everything_else(self):
        patched = fake_dex(b"patched")
        with mock.patch.object(pba, "patch_classes7_rhr", return_value=patched):
            self.build(rhr=True)
        with zipfile.ZipFile(self.out) as zf:
            self.assertEqual(zf.read("classes7.dex"), patched)
            self.assertEqual(zf.read("classes6.dex"), fake_dex(b"stock"))
        self.assertEqual(sorted(os.listdir(self.dir)), ["keys", "out.apk", "src.apk"])

    def test_wrong_sources_are_explained(self):
        bad = self.path("bad.apk")
        self.assert_rejected("not found", src=self.path("nope.apk"))
        with open(bad, "wb") as f:
            f.write(b"not a zip")
        self.assert_rejected("damaged or is not an APK", src=bad)
        self.make_apk(bad, package="com.example")
        self.assert_rejected("not a Haylou Fun APK", src=bad)
        self.make_apk(bad, version="V4.0.9")
        self.assert_rejected("different Haylou Fun version", src=bad)
        self.make_apk(bad, dexes=("classes.dex",))
        self.assert_rejected("incomplete", src=bad)

    def test_corrupt_entry_is_caught(self):
        raw = bytearray(self.read("src.apk"))
        raw[raw.index(b"s" * 5000) + 10] ^= 1
        with open(self.src, "wb") as f:
            f.write(raw)
        self.assert_rejected("damaged")

    def test_source_is_never_overwritten(self):
        before = self.read("src.apk")
        with self.assertRaisesRegex(pba.BuildError, "source APK itself"):
            self.build(out=self.src)
        self.assertEqual(self.read("src.apk"), before)

    def test_failed_build_keeps_last_good_apk(self):
        self.build()
        before = self.read("out.apk")
        with mock.patch.object(pba, "patch_classes7_rhr", return_value=b"dex\n" + bytes(200)):
            with self.assertRaisesRegex(pba.BuildError, "not a valid DEX"):
                self.build(rhr=True)
        with mock.patch.object(pba, "repack_align_and_sign_apk", side_effect=KeyboardInterrupt):
            with self.assertRaises(KeyboardInterrupt):
                self.build()
        self.assertEqual(self.read("out.apk"), before)
        self.assertEqual(sorted(os.listdir(self.dir)), ["keys", "out.apk", "src.apk"])

    def test_wrong_password_fails_before_patching(self):
        self.build()
        os.remove(self.out)
        os.remove(self.path("keys", "debug_key.pem"))
        with mock.patch.object(pba, "patch_classes7_rhr", side_effect=AssertionError("patched too early")):
            self.assert_rejected("signing key", ks_pass="wrong", rhr=True)

    def test_surviving_key_copy_is_reused_not_replaced(self):
        self.build()
        pem, der = self.read("keys", "debug_key.pem"), self.read("keys", "debug_cert.der")
        os.remove(self.key)
        self.build()
        self.assertEqual((self.read("keys", "debug_key.pem"), self.read("keys", "debug_cert.der")), (pem, der))
        os.remove(self.path("keys", "debug_key.pem"))
        os.remove(self.path("keys", "debug_cert.der"))
        self.assertEqual(apk_signer.load_or_create_signing_key(self.key)[1], der)

    def test_mismatched_key_and_certificate_are_refused(self):
        with contextlib.redirect_stdout(io.StringIO()):
            apk_signer.load_or_create_signing_key(self.path("a"))
            apk_signer.load_or_create_signing_key(self.path("b"))
        os.replace(self.path("b", "debug_cert.der"), self.path("a", "debug_cert.der"))
        with self.assertRaisesRegex(ValueError, "do not belong together"):
            apk_signer.load_or_create_signing_key(self.path("a"))

    def test_unexpected_code_is_reported_without_traceback(self):
        with mock.patch.object(pba, "build_modded_apk", side_effect=KeyError("method not found")):
            with self.assertRaises(SystemExit) as caught:
                pba._build_or_exit()
        self.assertIn("does not match the official Haylou Fun 4.0.8", str(caught.exception.code))

    def test_studio_installs_the_newest_build(self):
        old, new = self.path("full.apk"), self.path("noclock.apk")
        for path, stamp in ((old, 1000), (new, 2000)):
            open(path, "wb").close()
            os.utime(path, (stamp, stamp))
        with mock.patch.object(studio_server, "MODDED_APK_CANDIDATES", (old, new)):
            self.assertEqual(studio_server.resolve_modded_apk(), new)

    def test_private_key_is_git_ignored(self):
        with open(os.path.join(ROOT, ".gitignore"), encoding="utf-8") as f:
            rules = f.read().split()
        for rule in ("keystore/", "debug_key.pem", "debug_cert.der", "*.apk"):
            self.assertIn(rule, rules)


if __name__ == "__main__":
    unittest.main()
