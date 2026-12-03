# XOSS FIT Merger (Android Companion App)

Zero-cost, phone-only Android Share-Target companion app for combining **XOSS G+ Gen2** cycling `.fit` files (GPS, barometric elevation, speed, distance) with **Haylou Watch 4S** workout heart rate exported by the patched **Haylou Fun v4.0.8** APK (`--xoss-companion`), producing **one Strava activity** with zero duplicate uploads while keeping **walks, runs, and watch-only Outdoor cycle rides** auto-syncing to Strava.

## How It Works

1. **Patched Haylou Fun (`--xoss-companion` in [`scripts/patch_and_build_apk.py`](../scripts/patch_and_build_apk.py)):**
   - Marks Watch 4S **`Spinning` / Indoor cycle (`type == 18`)** workouts `SportTable.isUpdate = true` before Haylou Cloud upload, preventing duplicate Strava uploads while keeping local **Vitality/PAI**, **Training Load**, **Recovery Time**, and handlebar phantom-step stripping (`--cycling-fixes`) active.
   - Leaves **watch-only Outdoor cycle (`type == 2`)**, **walks**, **runs**, and all other workouts with `isUpdate = false` so they keep auto-syncing to Strava untouched.
   - Broadcasts raw workout heart rate (`startTime`, `endTime`, `duration`, `type`, `hearrateInterval`, `heartrate[]`) for all cycling rides (`mainType == 2`) directly to `com.yingsheng.hayloufun.hr` on watch sync and Haylou Fun Home refresh (last 30 days) — avoiding stock `HealthConnectManager`'s integer-division timestamp drift bug.
   - Note: Haylou Cloud's `SportNetBean` has no client-side `noStrava` flag (Strava forwarding is decided server-side), so suppressing duplicate Strava uploads for `Spinning` also keeps those `Spinning` sessions local to your phone instead of uploading to Haylou Cloud.

2. **XOSS FIT Merger APK (`com.yingsheng.hayloufun.hr`, ~84 KB, zero external dependencies):**
   - Receives Watch 4S HR broadcasts in the background (`HrExportReceiver`) and stores recent sessions locally (`HrSessionStore`), automatically backing up every session as a plain JSON file to `Downloads/XOSS_Merged/hr_backups/hr_<date>_<timestamp>.json` via `MediaStore.Downloads` so your HR history survives uninstalling the app.
   - Registers as an Android **Share Sheet** target (`ACTION_SEND` / `ACTION_VIEW`) for XOSS `.fit` exports.
   - Performs lossless binary FIT HR injection (`FitHrInjector.java`): keeps XOSS `file_id`, `device_info` (preserving `XOSS G+ Gen2` as the Strava device name), barometric altitude, GPS, and developer fields verbatim; injects `record` field `3` (`heart_rate`, `uint8`, `0xFF` sentinel for gaps) plus `session`/`lap` avg/max HR; and recomputes exact 14-byte header CRC-16 and trailing file CRC-16.
   - Previews alignment (`HR coverage %`, `Avg/Max/Min BPM`, live HR sparkline, auto timezone shift + manual offset fine-tuning) and supports optional **Auto-upload to Strava when shared** (uploads automatically when HR overlap is `>= 70%` and Strava is connected), plus **Save Merged .fit to Downloads** (`Downloads/XOSS_Merged/`) and **Restore HR Backup (.json)**.

## One-Time Setup on Android

1. Build and install both signed APKs:
   - Patched Haylou Fun (`haylou-fun-v4-0-8-xoss-companion.apk` or `haylou-fun-v4-0-8-full-health.apk` built with `--all` or `--xoss-companion`).
   - Companion app (`xoss-fit-merger.apk`, ~84 KB).
2. Open **XOSS FIT Merger** once so Android moves it out of initial stopped state, and exclude `XOSS FIT Merger` from aggressive battery optimization / Deep Sleep so background broadcasts from Haylou Fun deliver immediately (`adb shell dumpsys deviceidle whitelist +com.yingsheng.hayloufun.hr`).
3. In the **XOSS app**, turn **OFF** automatic Strava sync (so XOSS does not upload an HR-less duplicate).
4. **Optional (for 1-tap automatic Strava upload):**
   - Visit `https://www.strava.com/settings/api` and create a personal app.
   - Set **Authorization Callback Domain** to `localhost`.
   - Tap **Strava Setup** in XOSS FIT Merger, enter your **Client ID** and **Client Secret**, and tap **Connect Strava**.
   - Enable **`Auto-upload to Strava when shared (if HR coverage >= 70%)`**.
   - *(Even without Strava API setup, **Save Merged .fit to Downloads** + **Open strava.com/upload/select** works immediately.)*

## Daily Ride Workflow (1-Tap Share)

1. **Riding with XOSS G+ Gen2:** Start recording on **XOSS G+ Gen2**, and start **`Spinning`** (`type=18`, Watch 4S's English label for Indoor Cycling) on **Haylou Watch 4S** for live wrist BPM and local Vitality/PAI + Training Load.
2. **Riding watch-only (no XOSS):** Start normal **Outdoor cycle** (`type=2`), **Walk**, or **Run** on Watch 4S — Haylou Fun syncs these directly to Strava as usual.
3. **After a XOSS + Watch 4S ride:**
   - Sync Watch 4S in patched **Haylou Fun** (HR automatically exports to XOSS FIT Merger and backs up to `Downloads/XOSS_Merged/hr_backups/`).
   - Sync your XOSS G+ Gen2 in the **XOSS app**, tap **Export / Share `.fit` → XOSS FIT Merger**.
   - With Auto-upload enabled (and HR coverage `>= 70%`), the merged `.fit` saves to `Downloads/XOSS_Merged/` and uploads directly to Strava in one step.

## Backup & Restore

- **Raw Watch 4S HR backups:** Automatically written to `Downloads/XOSS_Merged/hr_backups/hr_<yyyyMMdd_HHmm>_<startMs>.json`. Re-import any time via **Restore HR Backup (.json)** in XOSS FIT Merger.
- **Merged `.fit` archive:** Every merged ride is written to `Downloads/XOSS_Merged/`.

## Architecture & Source Files

- `src/com/yingsheng/hayloufun/hr/FitHrInjector.java` — Zero-dependency binary FIT parser/rewriter (CRC-16 header & file recalculation, lossless record/session/lap HR injection, compressed timestamp & developer-field preservation).
- `src/com/yingsheng/hayloufun/hr/HrAligner.java` — Timestamp alignment, automatic whole-hour timezone-drift detection, interpolation/nearest matching, gap sentinel handling, and summary stats.
- `src/com/yingsheng/hayloufun/hr/HrExportReceiver.java` — Explicit broadcast receiver (`com.yingsheng.hayloufun.hr.sport`) ingesting Watch 4S cycling HR from patched Haylou Fun.
- `src/com/yingsheng/hayloufun/hr/HrSessionStore.java` — Private session storage + automatic `MediaStore.Downloads` JSON backup & restore.
- `src/com/yingsheng/hayloufun/hr/StravaClient.java` — OAuth2 (`xossfitmerger://localhost`) + token refresh + `.fit` multipart upload client.
- `src/com/yingsheng/hayloufun/hr/MainActivity.java` — Share-target UI, HR sparkline preview, offset fine-tuning, Auto-upload on Share, and Backup Restore.
- `test/FitHrInjectorTest.java` — Standalone 27-case JVM unit test suite covering binary FIT injection, CRC integrity, timezone drift, gaps, and edge cases.

## Building & Testing Locally

Requires JDK 11+ (`JAVA_HOME`) and Android SDK Build-Tools + Platform (`ANDROID_HOME`), with zero Gradle required:

```bash
# Runs all 27 JVM unit tests, compiles resources & Java, dexes with d8,
# 4KB-aligns & signs with pure-Python v2/v3 signer, and runs SDK apksigner verify:
python xoss-fit-merger/build_apk.py
```
