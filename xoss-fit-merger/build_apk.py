#!/usr/bin/env python3
"""
VeloPulse (Android Companion App) builder.

Delegates to the Gradle Wrapper (`gradlew` / `gradlew.bat`) to compile all Kotlin + Java
sources, bundle all 23 Watch 4S Studio templates, run all JVM unit tests
(FitHrInjectorJUnitTest, PulseScoringEngineTest, WatchfaceCompilerTest), sign with the
repo debug keystore, copy the signed APK to `--out`, and verify APK v2/v3 signatures.
"""
import argparse
import os
import shutil
import subprocess
import sys

ROOT = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.dirname(ROOT)
DEFAULT_SDK = os.path.expandvars(r"%LOCALAPPDATA%\Android\Sdk") if os.name == "nt" else os.path.expanduser("~/Android/Sdk")
DEFAULT_JDK = os.path.expandvars(r"%LOCALAPPDATA%\Tools\jdk-21") if os.name == "nt" else ""
DEFAULT_OUT = os.path.join(os.path.dirname(REPO_ROOT), "velopulse.apk")


def find_latest_dir(parent: str) -> str:
    if not os.path.isdir(parent):
        return ""
    dirs = sorted(d for d in os.listdir(parent) if os.path.isdir(os.path.join(parent, d)))
    return os.path.join(parent, dirs[-1]) if dirs else ""


def build(sdk_dir: str, jdk_dir: str, out_apk: str, skip_tests: bool = False) -> str:
    gradlew = os.path.join(ROOT, "gradlew.bat" if os.name == "nt" else "gradlew")
    if not os.path.isfile(gradlew):
        raise RuntimeError(f"Gradle wrapper not found at {gradlew}")

    env = os.environ.copy()
    if sdk_dir and os.path.isdir(sdk_dir):
        env["ANDROID_HOME"] = sdk_dir
        env["ANDROID_SDK_ROOT"] = sdk_dir
    if jdk_dir and os.path.isdir(jdk_dir):
        env["JAVA_HOME"] = jdk_dir
        env["PATH"] = os.path.join(jdk_dir, "bin") + os.pathsep + env.get("PATH", "")

    tasks = ["assembleDebug"] if skip_tests else ["testDebugUnitTest", "assembleDebug"]
    cmd = [gradlew] + tasks + ["--no-daemon", "-Pkotlin.compiler.execution.strategy=in-process"]
    print(f"[*] Running Gradle ({' '.join(tasks)})...")
    r = subprocess.run(cmd, cwd=ROOT, env=env)
    if r.returncode != 0:
        raise RuntimeError(f"Gradle build failed (exit {r.returncode})")

    built_apk = os.path.join(ROOT, "app", "build", "outputs", "apk", "debug", "app-debug.apk")
    if not os.path.isfile(built_apk):
        raise RuntimeError(f"Expected Gradle APK not found at {built_apk}")

    out_dir = os.path.dirname(os.path.abspath(out_apk))
    if out_dir:
        os.makedirs(out_dir, exist_ok=True)
    shutil.copy2(built_apk, out_apk)

    # Verify APK signature with SDK apksigner if present
    build_tools = find_latest_dir(os.path.join(sdk_dir, "build-tools")) if sdk_dir else ""
    apksigner = os.path.join(build_tools, "apksigner.bat" if os.name == "nt" else "apksigner") if build_tools else ""
    if apksigner and os.path.isfile(apksigner):
        r2 = subprocess.run([apksigner, "verify", "--verbose", out_apk], capture_output=True, text=True, env=env)
        if r2.returncode != 0:
            raise RuntimeError(f"apksigner verify failed:\n{r2.stdout}\n{r2.stderr}")
        print("[+] Official Android SDK apksigner verify: PASSED")

    mb = os.path.getsize(out_apk) / (1024.0 * 1024.0)
    print(f"\n[SUCCESS] Built signed VeloPulse APK: {out_apk} ({mb:.2f} MB)")
    return out_apk


def main() -> None:
    p = argparse.ArgumentParser(description="Build & test VeloPulse Android companion APK via Gradle")
    p.add_argument("--sdk", default=os.environ.get("ANDROID_HOME") or DEFAULT_SDK)
    p.add_argument("--jdk", default=os.environ.get("JAVA_HOME") or DEFAULT_JDK)
    p.add_argument("--out", default=DEFAULT_OUT)
    p.add_argument("--skip-tests", action="store_true", help="Skip JVM unit tests")
    args = p.parse_args()
    build(args.sdk, args.jdk, args.out, skip_tests=args.skip_tests)


if __name__ == "__main__":
    main()
