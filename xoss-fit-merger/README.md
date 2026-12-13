# VeloPulse (Android Companion App — Direct BLE Watch 4S Studio, Pulse Biometrics & XOSS Sync)

Zero-cost (**\$0**, no Strava or Whoop subscription required), phone-only Android companion app (`com.yingsheng.hayloufun.hr`, **v5.0.0**) built with a unified 3-tab Apple Liquid Glass interface (**Pulse · Ride · Studio**) that coexists cleanly alongside Haylou Fun with zero idle battery drain:

- **Direct BLE Watch 4S Studio (`Studio` tab):** Push custom watchfaces straight to **Haylou Watch 4S (`LS26`)** over BLE without a PC or Haylou Fun dial staging — **26 bundled Watch 4S templates** (every template editable in-app), Galaxy Watch 6 **Fluid Number** customizer with a 2D HSV Color Wheel, full on-phone WYSIWYG **Editor** (photos, custom fonts, animated GIFs, analog hands, Watch 4S + RS5 + `.face.zip` export), and **On Watch** live storage & cloud dial manager (`0xB4 10/11/12/13`). Every binary passes a 6-point RLE/flash-budget validator (`10 KB–960 KB`) and `0xFEEA` CRC16 check before activation.
- **Pulse Biometrics Hub (`Pulse` tab):** Whoop-style dashboard (**Home · Sleep · Recovery · Strain · Workouts · Journal**) backed by **Android Health Connect** + local SQLite (`PulseStore`) + `PulseInsightsEngine` plain-English trend coaching, 9 interactive Canvas charts, 30-night personal baseline bands, Watch 4S HRV estimation, daily Journal habits/notes & next-day Recovery correlations, **Morning Readiness Notification**, and on-demand **Watch 4S Live BLE HR (`0x180D`)** that disconnects and clears its notification completely when toggled off.
- **XOSS G+ Gen2 Direct BLE Sync & HR Merger (`Ride` tab):** Combines **XOSS G+ Gen2** cycling `.fit` files (GPS, barometric elevation, speed, distance) with **Haylou Watch 4S** workout heart rate exported by patched **Haylou Fun v4.0.8** (`--xoss-companion`), producing **one Strava activity** with zero duplicate uploads while keeping **walks, runs, and watch-only Outdoor cycle rides** auto-syncing to Strava.

## How It Works

1. **Patched Haylou Fun (`--xoss-companion` in [`scripts/patch_and_build_apk.py`](../scripts/patch_and_build_apk.py)):**
   - Marks Watch 4S **`Spinning` / Indoor cycle (`type == 18`)** workouts `SportTable.isUpdate = true` before Haylou Cloud upload, preventing duplicate Strava uploads while keeping local **Vitality/PAI**, **Training Load**, **Recovery Time**, and handlebar phantom-step stripping (`--cycling-fixes`) active.
   - Leaves **watch-only Outdoor cycle (`type == 2`)**, **walks**, **runs**, and all other workouts with `isUpdate = false` so they keep auto-syncing to Strava untouched.
   - Broadcasts raw workout heart rate (`startTime`, `endTime`, `duration`, `type`, `hearrateInterval`, `heartrate[]`) for all cycling rides (`mainType == 2`) directly to `com.yingsheng.hayloufun.hr` on watch sync and Haylou Fun Home refresh (last 30 days) — avoiding stock `HealthConnectManager`'s integer-division timestamp drift bug.

2. **VeloPulse v5.0.0 APK (`com.yingsheng.hayloufun.hr`, Kotlin + Java Gradle build):**
   - **Direct BLE Watch 4S Studio (`dials/` + `watch/`):** Bundles all **26 Watch 4S Studio templates** (`app/src/main/assets/dials/`, including Galaxy Watch 6 Fluid Number presets), on-phone WYSIWYG compiler (`WatchfaceStudioCompiler.kt` + `WatchfaceCompiler.kt`), 2D HSV Color Wheel (`LiquidColorWheelSheet.kt`), touch-drag canvas (`WatchfaceCanvasView.kt`), 6-point RLE validator (`WatchfaceValidator.kt`), and on-demand direct BLE JieLi flasher (`Watch4sBleService.kt` + `Watch4sProtocol.kt` with CRC16 verification, `0xB4 11` commit/activation, and zero-brick OTA guard).
   - **Pulse Biometrics & Insights (`pulse/`):** 6-subpage dashboard (`PulseTabController.kt`), plain-English insights engine (`PulseInsightsEngine.kt`), bidirectional Health Connect bridge (`HealthConnectBridge.kt`), local SQLite store (`PulseStore.kt`), pure-JVM scoring engine (`PulseScoringEngine.kt`), 9 interactive Canvas charts (`PulseChartsView.kt`), and Morning Readiness notifications (`PulseNotificationHelper.kt`).
   - **Direct XOSS Head-Unit BLE Control (`XossProtocol` + `XossBleClient` + `XossAgpsClient`):** Verified directly against live **XOSS G+ Gen2 (`N8`)** hardware & GATT services — reads standard `0x180A` DIS (**Model, Firmware, Hardware Rev, Serial**), flash **Storage Capacity** (`0x09` → `0x0A`, free/total MB + remaining recording hours), active bike profile (**`gear_profile.json`** wheel circumference & weight), rider zones (**`user_profile.json`** Max HR / LTHR / FTP), 1-tap **Clock Sync** (`0x54` 4-byte LE UTC on `N8`/Sprint; `0x56` dual UTC+local on Nav/X2), **AGPS `offline.gnss` YMODEM Upload** (`CMD_SEND_FILE 0x07`), optional `CHAR_FEATURES` (`6e400005`), and accurate in-place **`settings.json` / `gear_profile.json`** read & write (`Auto-Pause` `0=On/1=Off`, `Key Tone`, `Auto-Overwrite` `0=On/1=Off`, `Backlight`, `Units`, `Temperature °C/°F`, `Clock 24h/12h`, `Wheel Size`) showing only controls actually present on the connected unit.
   - **Free Strava-Pro Ride Analytics & Zero-Key Weather (`RideInsights` + `WeatherProtocol` + `WeatherClient`):** Automatic **Best Speed Splits** (`1 / 5 / 10 / 20 km`), **Peak HR** (`1m / 5m / 20m`), **Auto-Detected Climbs** (`>= 300m`, `>= 2%` grade, gain, max grade, VAM, avg HR, Cat 1–4), **Aerobic Decoupling** (`Speed:HR` 1st vs 2nd half drift `%` + rating), **Repeat-Route PR Matching** against archived rides, and **\$0 Open-Meteo Ride Weather + True Headwind/Tailwind/Crosswind Vectors** displayed on `Ride` and stamped onto exported PNG share cards.
   - **`.fit` Power Tools (`FitHrInjector` + `FitTrimSliderView` + `FitGpxExporter`):** Visual dual-handle **Trim Start & End** slider with automatic **`> 55 km/h` Car-Drive Tail** detection & 1-tap snap, chronological **Stitch Two Rides** (rebasing distance & merging `session` totals with valid FIT CRCs), and one-tap **`.gpx` 1.1 Export** (with `<ele>`, `<time>`, and `<gpxtpx:hr>`) to `Downloads/XOSS_Merged/` & Android Share Sheet.
   - **Bike Maintenance Odometer & Liquid Glass Home Widget (`MaintenanceStore` + `XossHomeWidgetProvider`):** Tracks component wear (`Chain Wax 300 km`, `Brake Pads 2,000 km`, `Chain Wear 3,000 km`, `Tires 4,000 km`, plus custom parts) automatically from unique merged rides with one-time service-due notifications, plus an event-driven **4×2 Liquid Glass Home Screen Widget** (`updatePeriodMillis=0`, zero background polling) showing 7-day volume bars, battery `%`, and 1-tap `Sync`.
   - **Apple Liquid Glass & Parallax Gradient Design (`LiquidGlass` + `AmbientBackdropView` + `GlassBottomSheet`):** Curated obsidian-slate dark palette with tab-synced parallax ambient gradients blurred natively on GPU (`RenderEffect` on Android 12+), translucent frosted glass cards with directional specular rims & top sheen, a floating Liquid Glass capsule bottom tab bar (`Sync` · `Ride` · `Cloud`), 120Hz velocity-seeded spring swipe (`FluidTabPager`), and custom swipe-to-dismiss frosted bottom sheets replacing all stock Android dialogs & dropdowns.
   - **Interactive Ride Telemetry, Offline GPS Map & Share Cards (`HrSparklineView` + `RideRouteMapView` + `RideCardExporter`):** Touch-scrub across the Dual Elevation + HR graph for live BPM/altitude/speed/distance/time readouts with peak haptics, toggle to an offline GPS vector route trace colored by HR Zone or Speed, snap clock drift automatically with **Snap HR** cross-correlation, and export `1080×1350` Dark Liquid Glass or Transparent Story Sticker PNG cards directly to Share Sheet.
   - **Direct Hardware & Quick Workflow Upgrades (`XossBleClient` + `XossSyncTileService` + `PullRefreshScrollView`):** Reads XOSS G+ Gen2 BLE battery (`0x180F`/`0x2A19`) with `< 20%` low-battery reminders, shows inline YMODEM download `%` progress, supports rubber-band pull-to-refresh on `Sync`, adds an Android Quick Settings Tile (**`Sync XOSS`**), and indexes **Recent Rides** locally for one-tap inspection.
   - **Training Trends, Privacy & Smart Titles (`RideArchiveStore` + `WeeklyBarsView` + `PrivacyCropStore`):** 7-day / 30-day cycling volume totals with a 7-day capsule bar chart, live Intervals.icu **Fitness / Fatigue / Form (CTL/ATL/TSB)** strip, optional **Home Privacy Crop** (home radius and/or start-end time trim with CRC recalculation), and one-tap smart ride title presets.
   - **Battery-First Architecture:** Zero-duty-cycle `SCAN_MODE_OPPORTUNISTIC` BLE discovery, 15-minute cooldown + Battery Saver pause + `+15 min` `STATE_MOTION` backoff, targeted post-`Spinning` wakeups only, 90s service watchdog, full Chromium `WebView` pause/destroy cleanup, and zero idle animation timers.
   - **Direct XOSS G+ Gen2 BLE Sync (no XOSS app needed):** Connects directly to the XOSS G+ Gen2 GATT service (`6e400001-b5a3-f393-e0a9-e50e24dcca9e`), checks `STATE_IDLE` (`0x04`) vs `STATE_MOTION` (`0xAC`) so active rides are never interrupted, reads `workouts.json` (with `filelist.txt` fallback), auto-baselines existing rides on first sync (zero old-ride duplicate spam), and downloads only new `.fit` rides over XOSS YMODEM (`6e400002`/`6e400003`/`6e400004`, Garmin FIT/Modbus LSB-first CRC-16) **non-destructively** (originals stay on your bike computer).
   - **Automatic background merge & pass-through:** Pairs opportunistic BLE wakeups with Watch 4S HR broadcasts. Rides that already carry `>= 70%` native HR (e.g. from an ANT+ chest strap/armband) pass straight through; rides without HR auto-merge with Watch 4S HR when overlap is `>= 70%`.
   - **Zero-Tap Free Cloud Analytics & Backup via Intervals.icu (\$0):** Optional free personal API key (`intervals.icu -> Settings -> Developer Settings -> API Key`, HTTP Basic `API_KEY:<key>`) automatically uploads every finished `.fit` in the background (`POST /api/v1/athlete/0/activities` with `external_id` deduplication) for Strava-Subscription-level **CTL/ATL/TSB Fitness & Fatigue**, **HR Zones**, **Aerobic Decoupling**, and permanent cloud `.fit` archiving — plus auto-syncs your Max HR & Resting HR into the local preview.
   - **Built-in \$0 Free Strava Web Uploader (no Strava API subscription needed):** Loads `https://www.strava.com/upload/select` in a persistent-cookie `WebView` backed by a private read-only `MergedFitProvider` (`content://`). Tapping **`Choose Files`** automatically attaches the merged `.fit` file with **zero file picking**, preserving `XOSS G+ Gen2` as the Strava device name, full barometric altitude, and Watch 4S HR.
   - **Share Sheet fallback + HR JSON Backup/Restore:** Still supports `Share / Export .fit` from the official XOSS app, automatically backs up every Watch 4S HR session to `Downloads/XOSS_Merged/hr_backups/hr_<date>_<timestamp>.json`, and lets you restore them via **Restore HR Backup**.

## One-Time Setup on Android

1. Install both signed APKs:
   - Patched Haylou Fun (`haylou-fun-v4-0-8-xoss-companion.apk` or `haylou-fun-v4-0-8-full-health.apk`).
   - Companion app (`xoss-fit-merger.apk`, ~144 KB).
2. Open **XOSS FIT Merger**:
   - Grant **Nearby Devices (Bluetooth)** and **Notifications** permissions when prompted, and exclude `XOSS FIT Merger` from Samsung Deep Sleep / battery optimization (`adb shell dumpsys deviceidle whitelist +com.yingsheng.hayloufun.hr`).
   - Power on your **XOSS G+ Gen2**, tap **`Pair XOSS G+ Gen2`**, select your unit, and leave **`Auto-sync XOSS over BLE when unit powers on`** enabled.
   - Tap **`Free Strava`** (top-right) once and sign into your free Strava account using your Strava **email + password** or **email login code** (Google blocks "Continue with Google" inside Android `WebView`s; cookies stay saved afterward).
3. In the official **XOSS app**:
   - Turn **OFF** automatic Strava sync (prevents HR-less duplicates).
   - Turn **OFF** background auto-sync so the XOSS app does not compete with **XOSS FIT Merger** for the bike computer's single BLE connection. Keep the official XOSS app installed for occasional screen-layout edits, firmware updates, and AGPS (`offline.gnss`) updates.

## Daily Ride Workflow (\$0, No XOSS App Needed)

1. **Riding with XOSS G+ Gen2:** Start recording on **XOSS G+ Gen2**, and start **`Spinning`** (`type=18`, Watch 4S's English label for Indoor Cycling) on **Haylou Watch 4S** for live wrist BPM and local Vitality/PAI + Training Load.
2. **Riding watch-only (no XOSS):** Start normal **Outdoor cycle** (`type=2`), **Walk**, or **Run** on Watch 4S — Haylou Fun syncs these directly to Strava automatically.
3. **After a XOSS + Watch 4S ride:**
   - Stop & save the ride on XOSS G+ Gen2 (leave the unit powered on for ~15–30 seconds) and stop `Spinning` on Watch 4S.
   - Open Haylou Fun to sync Watch 4S (or wait for Watch 4S sync); **XOSS FIT Merger** automatically pulls the new `.fit` over BLE, merges Watch 4S HR, saves to `Downloads/XOSS_Merged/`, and pops a notification.
   - Tap the notification → tap **`Choose Files`** (merged `.fit` attaches automatically!) → tap **`Save & View`**.

*(Strava API note: Strava now requires a paid Strava Subscription to create personal API apps at `strava.com/settings/api`. Optional OAuth API upload remains available under **`Strava API (Paid Sub)`** for subscribers, while the built-in Free Strava Web Uploader works at \$0 for every account.)*

## Backup & Restore

- **Raw Watch 4S HR backups:** Automatically written to `Downloads/XOSS_Merged/hr_backups/hr_<yyyyMMdd_HHmm>_<startMs>.json`. Re-import any time via **Restore HR Backup (.json)** in XOSS FIT Merger.
- **Merged `.fit` archive:** Every merged ride is written to `Downloads/XOSS_Merged/`.
- **Original XOSS `.fit` files:** Never deleted from your XOSS G+ Gen2 by this app.

## Architecture & Source Files

- `src/com/yingsheng/hayloufun/hr/IntervalsProtocol.java` & `IntervalsClient.java` — Zero-dependency Intervals.icu personal API client (`Basic API_KEY:<key>`, multipart `.fit` upload, `external_id` deduplication, Max HR / Resting HR sync).
- `src/com/yingsheng/hayloufun/hr/XossProtocol.java` — Pure-Java XOSS GATT UUIDs, `XLinkCommand` XOR framing, Garmin FIT/Modbus LSB-first CRC-16, chunked YMODEM (`SOH`/`STX`/`EOT`) reassembler, Block 0 header parser, `yyyyMMddHHmmss.fit` timestamp parser, and `workouts.json` / `filelist.txt` parsers.
- `src/com/yingsheng/hayloufun/hr/XossBleClient.java` — Direct Android BLE GATT + YMODEM downloader with `STATE_MOTION` safety check (never interrupts active rides) and first-sync old-ride baselining.
- `src/com/yingsheng/hayloufun/hr/XossBleSyncService.java` & `XossBleScanReceiver.java` — `connectedDevice` foreground sync service + passive hardware-offloaded BLE discovery (`PendingIntent`, `CALLBACK_TYPE_FIRST_MATCH`) + reboot re-registration.
- `src/com/yingsheng/hayloufun/hr/XossSyncStore.java` — Paired device store, deduplicated pending `.fit` queue, auto-merge / native-HR pass-through engine, Intervals.icu background auto-sync, `Downloads/XOSS_Merged/` archiver, and notifications.
- `src/com/yingsheng/hayloufun/hr/MergedFitProvider.java` & `StravaWebUploadActivity.java` — Private `ContentProvider` + embedded persistent-cookie Strava web uploader with automatic `onShowFileChooser` `.fit` injection.
- `src/com/yingsheng/hayloufun/hr/FitHrInjector.java` & `HrSparklineView.java` — Zero-dependency binary FIT parser/rewriter (exact header & file CRC-16 recalculation, lossless record/session/lap HR injection), elevation/speed/moving-time/Z1–Z5 HR zones/Banister TRIMP engine, and dual Elevation+HR + Zone strip chart view.
- `src/com/yingsheng/hayloufun/hr/HrAligner.java` — Timestamp alignment, automatic whole-hour timezone-drift detection, interpolation/nearest matching, gap sentinel handling.
- `src/com/yingsheng/hayloufun/hr/HrExportReceiver.java` & `HrSessionStore.java` — Watch 4S HR broadcast ingestion + automatic JSON backup/restore + auto-merge trigger.
- `src/com/yingsheng/hayloufun/hr/LiquidGlass.java`, `AmbientBackdropView.java`, `GlassBottomSheet.java`, `PullRefreshScrollView.java` — Multi-layer GPU Liquid Glass drawables, tab-synced parallax ambient gradient backdrop (`RenderEffect` blur on API 31+), swipe-to-dismiss frosted bottom sheets, and rubber-band pull-to-refresh.
- `src/com/yingsheng/hayloufun/hr/FluidPhysics.java`, `FluidTabPager.java` & `AppleFloatingTabBar.java` — Pure-Java Apple WWDC rubber-banding, momentum projection, and sub-stepped spring physics, custom 120Hz `Choreographer`-driven 1:1 swipe pager, and floating Liquid Glass capsule bottom tab bar.
- `src/com/yingsheng/hayloufun/hr/RideRouteMapView.java`, `RideCardExporter.java` & `WeeklyBarsView.java` — Offline HR/Speed-colored GPS route trace, `1080×1350` Dark Liquid Glass & Transparent Sticker PNG ride card renderer, and 7-day volume capsule bar chart.
- `src/com/yingsheng/hayloufun/hr/XossSyncTileService.java`, `RideArchiveStore.java` & `PrivacyCropStore.java` — Android Quick Settings Tile (`Sync XOSS`), local recent-rides archive & 7d/30d aggregator, and optional home-radius/time privacy crop store.
- `src/com/yingsheng/hayloufun/hr/XossAgpsClient.java`, `RideInsights.java`, `WeatherProtocol.java` & `WeatherClient.java` — AGPS (`offline.gnss`) download/import cache, pure-Java best splits / peak HR / climb detection / aerobic decoupling / repeat-route PR engine, and cached zero-key Open-Meteo weather + wind-vector client.
- `src/com/yingsheng/hayloufun/hr/FitTrimSliderView.java`, `FitGpxExporter.java`, `MaintenanceStore.java` & `XossHomeWidgetProvider.java` — Visual dual-handle FIT trim slider (highlighting `> 55 km/h` car tails), GPX 1.1 XML exporter, bike component odometer & service alerts, and event-driven 4×2 Liquid Glass home screen widget.
- `src/com/yingsheng/hayloufun/hr/MainActivity.java` — Five-tab (`Sync`, `Ride`, `Cloud`, `Pulse`, `Dials`) Liquid Glass interface tying together all BLE, head-unit control, telemetry, insights, FIT power tools, route map, share cards, archive, maintenance, training trends, privacy crop, Pulse biometrics, Watch 4S Studio, and cloud workflows.
- `app/src/main/java/com/yingsheng/hayloufun/hr/pulse/` — `PulseTabController.kt`, `PulseScoringEngine.kt`, `PulseChartsView.kt`, `HealthConnectBridge.kt`, `PulseStore.kt`, `PulseNotificationHelper.kt`, `WatchLiveHrBleClient.kt`, `PrivacyPolicyActivity.kt`.
- `app/src/main/java/com/yingsheng/hayloufun/hr/dials/` — `DialsTabController.kt`, `WatchfaceCompiler.kt`, `WatchfaceValidator.kt`, `DialBridgeProvider.kt`.
- `app/src/main/assets/dials/` — All 23 compiled Watch 4S Studio templates (`.bin` + circular `.webp` previews + `catalog.json`).
- `test/FitHrInjectorTest.java` & `app/src/test/java/` — Pure-JVM JUnit test suite (`FitHrInjectorJUnitTest` 107 legacy FIT/XOSS/Physics tests, `PulseScoringEngineTest`, and `WatchfaceCompilerTest` validating synthetic builds and all 23 bundled `.bin` templates).

## Building & Testing Locally

Requires JDK 17+ (`JAVA_HOME`) and Android SDK Platform 35 (`ANDROID_HOME`):

```bash
# Direct Gradle wrapper (runs all JVM unit tests + builds signed debug APK):
cd xoss-fit-merger
./gradlew testDebugUnitTest assembleDebug   # Windows: .\gradlew.bat testDebugUnitTest assembleDebug

# Or via Python convenience wrapper (runs Gradle tests + build, copies APK, verifies signature):
python xoss-fit-merger/build_apk.py
```
