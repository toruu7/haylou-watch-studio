#!/usr/bin/env python3
"""
Zero-Gradle offline builder for the XOSS FIT Merger S24 companion APK.
Uses local JDK + Android SDK (aapt2, d8, zipalign) + pure-Python v2/v3 APK signer
(or apksigner), and runs the standalone FitHrInjectorTest JVM suite first.
"""
import argparse
import os
import shutil
import subprocess
import sys
import zipfile

ROOT = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.dirname(ROOT)
DEFAULT_SDK = os.path.expandvars(r"%LOCALAPPDATA%\Android\Sdk")
DEFAULT_JDK = os.path.expandvars(r"%LOCALAPPDATA%\Tools\jdk-21")
DEFAULT_KEYSTORE = os.path.join(os.path.dirname(REPO_ROOT), "keystore")
DEFAULT_OUT = os.path.join(os.path.dirname(REPO_ROOT), "xoss-fit-merger.apk")


def find_latest_dir(parent: str) -> str:
    dirs = sorted(d for d in os.listdir(parent) if os.path.isdir(os.path.join(parent, d)))
    if not dirs:
        raise RuntimeError(f"No versions found in {parent}")
    return os.path.join(parent, dirs[-1])


def run(cmd: list[str], desc: str) -> None:
    print(f"[*] {desc}...")
    r = subprocess.run(cmd, capture_output=True, text=True)
    if r.stdout.strip():
        print(r.stdout.strip())
    if r.returncode != 0:
        if r.stderr.strip():
            print(r.stderr.strip(), file=sys.stderr)
        raise RuntimeError(f"Command failed ({r.returncode}): {' '.join(cmd)}")


def build(sdk_dir: str, jdk_dir: str, keystore: str, ks_pass: str, out_apk: str) -> str:
    build_tools = find_latest_dir(os.path.join(sdk_dir, "build-tools"))
    platform_dir = find_latest_dir(os.path.join(sdk_dir, "platforms"))
    android_jar = os.path.join(platform_dir, "android.jar")

    exe = ".exe" if os.name == "nt" else ""
    bat = ".bat" if os.name == "nt" else ""
    javac = os.path.join(jdk_dir, "bin", "javac" + exe)
    java = os.path.join(jdk_dir, "bin", "java" + exe)
    aapt2 = os.path.join(build_tools, "aapt2" + exe)
    d8 = os.path.join(build_tools, "d8" + bat)
    zipalign = os.path.join(build_tools, "zipalign" + exe)

    build_dir = os.path.join(ROOT, "build")
    if os.path.exists(build_dir):
        shutil.rmtree(build_dir)
    os.makedirs(build_dir, exist_ok=True)

    # 1. Run pure-JVM unit tests for FitHrInjector + RideInsights + WeatherProtocol + FitGpxExporter + HrAligner + XossProtocol + IntervalsProtocol + FluidPhysics
    test_classes = os.path.join(build_dir, "test-classes")
    os.makedirs(test_classes, exist_ok=True)
    src_pkg = os.path.join(ROOT, "src", "com", "yingsheng", "hayloufun", "hr")
    run(
        [
            javac, "--release", "11", "-d", test_classes,
            os.path.join(src_pkg, "HrAligner.java"),
            os.path.join(src_pkg, "RideInsights.java"),
            os.path.join(src_pkg, "WeatherProtocol.java"),
            os.path.join(src_pkg, "FitGpxExporter.java"),
            os.path.join(src_pkg, "FitHrInjector.java"),
            os.path.join(src_pkg, "XossProtocol.java"),
            os.path.join(src_pkg, "IntervalsProtocol.java"),
            os.path.join(src_pkg, "FluidPhysics.java"),
            os.path.join(ROOT, "test", "FitHrInjectorTest.java"),
        ],
        "Compiling JVM unit tests",
    )
    run([java, "-cp", test_classes, "FitHrInjectorTest"], "Running pure-JVM unit tests (FIT, Insights, Weather, GPX, XOSS BLE, Intervals, Physics)")

    # 2. Compile Android resources with aapt2
    res_flat = os.path.join(build_dir, "res.zip")
    gen_java = os.path.join(build_dir, "gen")
    unsigned_apk = os.path.join(build_dir, "unsigned.apk")
    os.makedirs(gen_java, exist_ok=True)

    run([aapt2, "compile", "--dir", os.path.join(ROOT, "res"), "-o", res_flat], "Compiling Android resources (aapt2)")
    run(
        [
            aapt2, "link",
            "-o", unsigned_apk,
            "-I", android_jar,
            "--manifest", os.path.join(ROOT, "AndroidManifest.xml"),
            "--java", gen_java,
            "--min-sdk-version", "26",
            "--target-sdk-version", "35",
            res_flat,
        ],
        "Linking Android manifest and resources (aapt2)",
    )

    # 3. Compile all Android Java sources (including generated R.java)
    app_classes = os.path.join(build_dir, "classes")
    os.makedirs(app_classes, exist_ok=True)
    java_files = []
    for base in (os.path.join(ROOT, "src"), gen_java):
        for dp, _, fns in os.walk(base):
            for fn in fns:
                if fn.endswith(".java"):
                    java_files.append(os.path.join(dp, fn))
    run(
        [javac, "-source", "11", "-target", "11", "-classpath", android_jar, "-d", app_classes] + java_files,
        f"Compiling {len(java_files)} Android Java sources",
    )

    # 4. Pack compiled classes into a single JAR and dex with d8 (avoids Windows 8191-char cmd limit)
    dex_dir = os.path.join(build_dir, "dex")
    os.makedirs(dex_dir, exist_ok=True)
    classes_jar = os.path.join(build_dir, "classes.jar")
    with zipfile.ZipFile(classes_jar, "w", compression=zipfile.ZIP_DEFLATED) as jz:
        for dp, _, fns in os.walk(app_classes):
            for fn in fns:
                if fn.endswith(".class"):
                    full = os.path.join(dp, fn)
                    rel = os.path.relpath(full, app_classes).replace("\\", "/")
                    jz.write(full, rel)
    env = os.environ.copy()
    env["JAVA_HOME"] = jdk_dir
    env["PATH"] = os.path.join(jdk_dir, "bin") + os.pathsep + env.get("PATH", "")
    print("[*] Translating bytecode to classes.dex (d8)...")
    r = subprocess.run(
        [d8, "--min-api", "26", "--lib", android_jar, "--output", dex_dir, classes_jar],
        capture_output=True, text=True, env=env,
    )
    if r.returncode != 0:
        raise RuntimeError(f"d8 failed:\n{r.stdout}\n{r.stderr}")

    # 5. Add classes.dex into unsigned APK, align, and v2/v3 sign using existing pure-Python APK signer
    dex_path = os.path.join(dex_dir, "classes.dex")
    with zipfile.ZipFile(unsigned_apk, "a") as zf:
        zf.write(dex_path, "classes.dex", compress_type=zipfile.ZIP_STORED)

    sys.path.insert(0, os.path.join(REPO_ROOT, "scripts"))
    from apk_signer import repack_align_and_sign_apk, verify_apk_signatures

    print(f"[*] Packaging, 4B/4KB-aligning, and v2/v3 signing -> {out_apk}...")
    repack_align_and_sign_apk(
        unsigned_apk,
        out_apk,
        {},
        keystore,
        ks_pass=ks_pass,
    )
    ver = verify_apk_signatures(out_apk)
    assert ver["v2"] and ver["v3"] and ver["cd_aligned_4k"], f"APK signature self-check failed: {ver}"
    kb = os.path.getsize(out_apk) / 1024.0
    print(f"[+] Verified APK Signature Scheme v2 + v3 (4KB aligned, SHA-256: {ver['digest_sha256'][:16]}...)")

    # 6. Double-check with official Android SDK apksigner verify if available
    apksigner = os.path.join(build_tools, "apksigner" + bat)
    if os.path.isfile(apksigner):
        r2 = subprocess.run([apksigner, "verify", "--verbose", out_apk], capture_output=True, text=True, env=env)
        if r2.returncode != 0:
            raise RuntimeError(f"apksigner verify failed:\n{r2.stdout}\n{r2.stderr}")
        print("[+] Official Android SDK apksigner verify: PASSED")

    print(f"\n[SUCCESS] Built signed companion APK: {out_apk} ({kb:.1f} KB)")
    return out_apk


def main() -> None:
    p = argparse.ArgumentParser(description="Build & sign XOSS FIT Merger companion APK")
    p.add_argument("--sdk", default=os.environ.get("ANDROID_HOME") or DEFAULT_SDK)
    p.add_argument("--jdk", default=os.environ.get("JAVA_HOME") or DEFAULT_JDK)
    p.add_argument("--keystore", default=DEFAULT_KEYSTORE)
    p.add_argument("--ks-pass", default="android")
    p.add_argument("--out", default=DEFAULT_OUT)
    args = p.parse_args()
    build(args.sdk, args.jdk, args.keystore, args.ks_pass, args.out)


if __name__ == "__main__":
    main()
