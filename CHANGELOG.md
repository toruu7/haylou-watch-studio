# Changelog

## Unreleased

### Added
- `--workout-analytics` now covers every activity with a GPS track, not just cycling: a 10-second speed stream, plus a matching pace stream (seconds per km) for runs, walks, hikes and any other activity with a pace chart in Haylou Fun, are filled in before the Haylou Cloud upload when the watch leaves them blank, aimed at the blocky per-kilometre Strava pace graph on runs (#1). Activities already on Strava do not change.
- Tests that execute the patcher's generated workout bytecode without needing the Haylou Fun APK.
- **Find My Watch and brightness in VeloPulse** (**Studio → On Watch**). Find My Watch sends the same request as Haylou Fun. Brightness appears only if the watch reports it, stays within the range the watch gives, and is read back after each change. Neither has been tried on a real watch yet.
- **Screen reader support:** VeloPulse's tabs, buttons, switches, sliders and charts now have spoken names or summaries, open sheets keep the reader inside them, and the trim slider can be adjusted without dragging. Settings, layers and gallery buttons in the desktop Studio are labelled too, and its drop areas and layers work from the keyboard.

### Security
- **Saved logins are encrypted.** VeloPulse keeps the Strava, Intervals.icu, u-blox and XOSS secrets encrypted with a key held by Android Keystore. Existing logins are converted automatically. They, and the Strava web session, are also left out of phone backups, so sign in again after moving to a new phone.
- **Heart rate received from other apps is checked.** VeloPulse refuses data that can't be a real workout and never lets a broadcast replace a saved workout with one that has less data. Another installed app could still send believable fake data, because Haylou Fun is signed with a different key on each computer that patches it.

### Fixed
- **Damaged watch faces are stopped before they reach the watch.** Studio and the command-line tools now check every image, digit table and layout element in a `.bin`, and refuse to import or push a file that is cut off, damaged, oversized or made for the other watch. Previously only the layout was read, and pushing did no check at all. VeloPulse applies the same full check to every design, not only simple two-element ones.
- **VeloPulse no longer claims an install worked when the watch stayed silent.** It asks the watch which face it is showing, and says so if the watch doesn't confirm. The same goes for **Activate** under **On Watch**.
- **Signing key safety:** the whole `keystore/` folder is now git-ignored (the unencrypted `debug_key.pem` was not), and a missing `debug.keystore` is restored from its backup instead of being replaced by a new key that could not update an installed app.
- **APK builds fail safely:** wrong, damaged or incomplete source APKs and unusable signing keys are rejected up front with a clear message. The finished APK is fully read back before it replaces the previous build, and the source APK can never be overwritten.
- Studio's **APK Patcher** shows the actual reason when a build fails, blocks overlapping builds, and installs or shares the newest build.
- Studio's **APK Patcher** tab now offers the XOSS G+ Gen2 Companion module (`--xoss-companion`). Previously, APKs built in the Studio left it out even with every box ticked, so VeloPulse never received Watch 4S heart rate for ride merging.

## 3.0.0 (VeloPulse 5.0.0, `versionCode 11`)

### Added
- **Direct Zero-Brick BLE Watch 4S Watchface Flasher (`Watch4sBleService` + `Watch4sProtocol`):** Push custom watchfaces directly from VeloPulse to Haylou Watch 4S (`LS26` / JieLi) over BLE — no PC and no Haylou Fun dial staging needed. Implements the complete JieLi transfer sequence (`0xB4 12` downloaded IDs + `0xB4 10` free flash bytes → automatic oldest-slot deletion via `0xB4 13` waiting for `0xB4 05 00` ACK → `0xBA 01` block size → `0x74` / `0xFEE6` 4-byte-aligned streaming with write retries → `0xFEEA`-seeded CRC16 verification → `0x74 00 00 00 00` → 1,000 ms pause → mandatory `0xB4 11 <uniqueFaceId LE> 01` commit & activation). Strictly forbids firmware OTA (`0xFEE5` / `0x63`, verified by unit test) and validates every `.bin` through `WatchfaceValidator` (`<= 960 KB`) before transmission.
- **Full Mobile WYSIWYG Watchface Studio (`Studio` tab):** Four modes — **Gallery** (26 bundled Watch 4S templates, all individually **Editable** and 1-tap **Flashable**, plus saved user presets & `.bin`/`.face.zip` import), **Fluid** (Galaxy Watch 6 **Fluid Number** customizer with 2D HSV Color Wheel for background and per-digit tints), **Editor** (on-phone multi-layer designer with touch-drag positioning, 1 px nudge D-pad, custom photos/TTF fonts/GIF sprites, Watch 4S + Haylou RS5 + `.face.zip` export), and **On Watch** (live remaining flash KB, active ID, 1-tap **Activate** via `0xB4 11`, and **Delete** via `0xB4 13`).
- **Galaxy Watch 6 Fluid Number Templates (Desktop & Mobile):** Added `fluid_acid_lime`, `fluid_ice_cyan`, and `fluid_warm_cream` presets across both the Python desktop Studio/compiler (`Watch 4S` + `RS5`) and VeloPulse's bundled gallery, with per-digit custom color support.
- **Pulse Biometrics Insights Engine (`PulseInsightsEngine`):** Plain-English explanations, 7d/30d progress trends, personal baseline comparisons, and actionable daily coaching across **Home · Sleep · Recovery · Strain · Workouts · Journal**, with Health Connect `ExerciseSessionRecord` Aerobic TE & EPOC population.

### Changed
- **Unified 3-Tab Apple Liquid Glass UI (`Pulse · Ride · Studio`):** Consolidated Sync/Ride/Cloud into one cohesive `Ride` tab matching `Pulse` and `Studio`, removing duplicate controls that belong in Haylou Fun.
- **Zero-Idle-Battery, Coexistence-First BLE Architecture:** `Watch4sBleService` runs strictly on-demand (`START_NOT_STICKY`), automatically disconnecting BLE, clearing its notification, and calling `stopSelf()` right after a watchface flash finishes, slot management idles out, or **Live HR** is toggled off — leaving 0 active services and 0 persistent notifications at idle so Haylou Fun stays undisturbed.

### Fixed
- **Live HR OFF toggle:** Turning off Live HR now writes `DISABLE_NOTIFICATION_VALUE` to `0x2A37` CCCD, disconnects BLE, clears the notification, and stops the service cleanly.
- **Watch 4S loading screen hang after watchface push:** Added the mandatory post-CRC `0xB4 11 <faceId LE> 01` registration/activation packet and fixed `0xB4 10` / `0xB4 12` response decoding so the watch exits the loading screen and switches directly to the newly flashed dial.

## 2.5.1 (VeloPulse 4.0.1, `versionCode 10`)

### Fixed
- **Dials tab library showed hands-only watchfaces.** The 23 bundled dials were compiled without their `builtin://` images, so photo dials (Seiko, Montrex, JLC, Breguet, Longines, Tissot) and sprite dials (RPG Boss, Pip-Boy, X-Ray, Alien Force) lost their artwork and custom hands, both in previews and on the watch. All 23 are rebuilt from the Studio templates (each still ≤ 960 KB). Re-stage any dial you flashed from v2.5.0.
- `watchface_compiler` now resolves `builtin://` images itself and errors on a missing asset instead of compiling a blank dial. `scripts/build_velopulse_dials.py` rebuilds the bundle reproducibly.

### Added
- Offline firmware research tools: `scripts/fw_string_table.py` (412-row × 26-language UI label map) and firmware teardown §7–§8 (safe-modification map, recovery evidence, string table).
- `jieli_fw_repacker.py patch-string` now patches whole NUL-terminated strings only.

## Unreleased

### XOSS G+ Gen2 Companion App & Cycling Sync Fixes
- Upgraded standalone zero-Gradle Android companion app [`xoss-fit-merger/`](xoss-fit-merger/README.md) (`com.yingsheng.hayloufun.hr` v3.4.0, 102 JVM unit tests):
  - **Direct XOSS Head-Unit BLE Control (`XossProtocol` + `XossBleClient` + `XossAgpsClient`):** Verified byte-for-byte against `co.xoss` — adds 1-tap **Clock Sync** (`CMD_SEND_TIME 0x56` UTC + local time), live **AGPS Expiry Check** (`0x77` → `0x78`), **AGPS `offline.gnss` YMODEM Upload** (`CMD_SEND_FILE 0x07`, space-separated Block 0, dual-EOT termination; supports u-blox Thingstream AssistNow token, optional XOSS token, or local `.gnss`/`.ubx` file import), live 28-byte **`XossFeatures` (`6e400005`)** capability decoding, and safe in-place **`settings.json` / `Setting.json`** read & write (`Auto-Pause`, `Backlight`, `Key Tone`, `Units`, `GNSS Mode`, `Wheel Size`) preserving all unknown firmware fields.
  - **Free Strava-Pro Ride Analytics & Zero-Key Weather (`RideInsights` + `WeatherProtocol` + `WeatherClient`):** Computes **Best Speed Splits** (`1/5/10/20 km`), **Peak HR** (`1m/5m/20m`), **Auto-Detected Climbs** (`>= 300m`, `>= 2%` grade, gain, max grade, VAM, avg HR, Cat 1–4), **Aerobic Decoupling** (`Speed:HR` 1st vs 2nd half drift `%` + rating badge), **Repeat-Route PR Matching** against archived rides, and cached **\$0 Open-Meteo Ride Weather + True Headwind/Tailwind/Crosswind Vectors** displayed in `Ride → Insights` and stamped onto exported `RideCardExporter` PNG share cards.
  - **`.fit` Power Tools (`FitHrInjector` + `FitTrimSliderView` + `FitGpxExporter`):** Interactive dual-handle visual **Trim Start & End** slider highlighting `> 55 km/h` car-drive tails in coral-red with 1-tap snap, chronological **Stitch Two Rides** (shifting Part 2 distance & merging `session` totals with valid FIT CRCs), and one-tap **`.gpx` 1.1 Export** (with `<ele>`, `<time>`, and `<gpxtpx:hr>`) to `Downloads/XOSS_Merged/` & Share Sheet.
  - **Bike Maintenance Odometer & Liquid Glass Home Widget (`MaintenanceStore` + `XossHomeWidgetProvider`):** Auto-tracks component mileage (`Chain Wax`, `Brake Pads`, `Chain Wear`, `Tires`, plus custom parts) once per unique ride with one-time service-due alerts and a frosted `Manage` sheet, plus an event-driven **4×2 Liquid Glass Home Screen Widget** (`updatePeriodMillis=0`, zero periodic polling) displaying 7-day volume bars, XOSS battery `%`, and 1-tap `Sync`.
  - **Apple Liquid Glass & Parallax Gradient Design (`LiquidGlass` + `AmbientBackdropView` + `GlassBottomSheet`):** Curated obsidian-slate palette with GPU-blurred (`RenderEffect` on API 31+) parallax ambient gradients linked to tab swipe progress, multi-layer translucent frosted glass surfaces with top sheen and directional specular rims, floating Liquid Glass capsule bottom bar (`Sync` · `Ride` · `Cloud`), 120Hz velocity-seeded spring swipe (`FluidTabPager`), and swipe-to-dismiss frosted bottom sheets replacing all stock Android `AlertDialog`s and `Spinner`s.
  - **Interactive Ride Telemetry, Offline GPS Map, Auto-Align HR & Share Cards (`HrSparklineView` + `RideRouteMapView` + `RideCardExporter`):** Touch-scrubbing crosshair across Dual Elevation + HR chart with floating glass readout pill and peak haptics; toggleable offline GPS vector route trace colored by HR Zone or Speed; one-tap **Snap HR** effort-to-HR cross-correlation offset alignment; and `1080×1350` Dark Liquid Glass or Transparent Story Sticker PNG export via Share Sheet.
  - **XOSS Hardware & Workflow Upgrades (`XossBleClient` + `XossSyncTileService` + `PullRefreshScrollView` + `RideArchiveStore`):** Standard BLE Battery Service (`0x180F`/`0x2A19`) badge + `< 20%` low-battery reminder, live inline YMODEM transfer progress bar & notification progress, Apple-style rubber-band pull-to-refresh on `Sync`, Android Quick Settings Tile (**`Sync XOSS`**), and local **Recent Rides** archive browser.
  - **Training Totals, Home Privacy Crop & Smart Titles (`WeeklyBarsView` + `PrivacyCropStore` + `IntervalsClient`):** 7-day / 30-day cycling volume totals with 7-day gradient bar chart, live Intervals.icu **Fitness / Fatigue / Form (CTL/ATL/TSB)** chips (30-min cached), optional Home radius / start-end time privacy crop with valid FIT CRC-16 recomputation, and automatic + one-tap preset ride titles.
  - **Deep Battery Optimization:** Switched passive XOSS BLE discovery to zero-duty-cycle `SCAN_MODE_OPPORTUNISTIC`, added 15-minute scan cooldown + Android Battery Saver respect + `+15 min` `STATE_MOTION` active-ride backoff, narrowed post-HR BLE wakeups strictly to recent `Spinning` (`type == 18`) sessions within 2h, added 90s service watchdog & fail-fast 9s connect timeout, deferred high-priority BLE link until device-idle confirmation, added full Chromium `WebView` pause/destroy lifecycle cleanup in `StravaWebUploadActivity`, cached HR session reloads in `onResume()`, and switched to pure OLED `#000000` background.
  - **Free Zero-Tap Cloud Analytics & Backup via Intervals.icu (`IntervalsClient` + `IntervalsProtocol`):** Automatic background `.fit` uploads using Intervals.icu's \$0 personal API key (`Basic API_KEY:<key>`, `external_id` deduplication) for CTL/ATL/TSB Fitness charts, HR Zones, Aerobic Decoupling, and permanent cloud `.fit` archiving, with automatic Max HR / Resting HR profile sync.
  - **Richer Pre-Upload Ride Preview (`FitHrInjector.RideAnalytics` + `HrSparklineView`):** Smooth Bezier Dual **Elevation + Heart Rate** overlay graph, Apple Fitness 3×2 tabular-numeral (`tnum`) metric grid, capsule-segmented **HR Zones (Z1–Z5)** strip, **Banister TRIMP** training load estimate, and **Moving vs. Elapsed time** + average/max speed (works for both merged rides and native-HR `.fit` files).
  - Direct XOSS G+ Gen2 BLE YMODEM `.fit` sync (`6e400001`, opportunistic passive wakeups, `STATE_MOTION` safety check, automatic first-sync old-ride baselining, non-destructive download), lossless binary `.fit` heart-rate injector (exact header + file CRC-16 recomputation), built-in \$0 **Free Strava Web Uploader** (auto-attaching staged `.fit` via `MergedFitProvider` with zero file picking), and automatic JSON HR backup/restore under `Downloads/XOSS_Merged/hr_backups/`.
- Added `--xoss-companion` module to `scripts/patch_and_build_apk.py`: exports raw Watch 4S cycling HR sidecar broadcasts (`com.yingsheng.hayloufun.hr.sport`, 30-day backfill + live sync) and suppresses duplicate Strava uploads exclusively for Watch 4S **`Spinning` (`type == 18`)** while keeping watch-only Outdoor cycle (`type == 2`), runs, and walks auto-syncing to Strava.
- Fixed cycling Daily Activities resetting Steps, Calories, Distance, and Exercise Time to `0`:
  - Restored stock `CRPBleConnection.syncStep()` (`this.c.g()` -> `BLE 0x10`) before queueing `BLE 0x59` `queryStepsCategory(TODAY)` in `patch_classes3_hourly_charts`.
  - Added `patch_classes6_empty_sync_guard` on `com.liesheng.haylou.db.b.invoke` so empty/timed-out BLE health syncs never wipe today's local Room SQLite rows via `deleteForGeRecordData`.
  - Hardened `cleanStepTable` (`--cycling-fixes`): clamps fresh `StepDataTable.baseSteps = -1 -> 0`, waits for exact `BLE 0x59` hardware overlap on today's row instead of blindly subtracting `duration / 2`, and prevents reducing non-zero days below `1` step (avoiding `WHERE TOTAL_STEPS > 0` query lockouts).

## 2.0.0

### Pure-Python Haylou Fun APK Patcher & Health/BLE Suite
- Replaced external Java/`zipalign`/`apksigner` requirements with zero-dependency pure-Python `scripts/dex_patcher_lib.py` and `scripts/apk_signer.py` (4-byte/4KB alignment + APK Signature Scheme v2 & v3 signing).
- Added modular CLI flags to `scripts/patch_and_build_apk.py`:
  - `--unlock-cards`: Unlocks PAI/Vitality, VO2 Max, HRV, Active/Standing Hours, High/Low HR Alert (`0x87 02`), and Daytime Sleep Naps (`0xBC 01`), while keeping unsupported Quick Reply getters at stock.
  - `--rhr`: Adds a 3rd Resting Heart Rate card to Heart Rate Details (Day, Week, Month & Year tabs).
  - `--vitality-vo2`: On-device Vitality Score (PAI) and VO2 Max engines (30-day backfill + live sync).
  - `--workout-analytics`: Aerobic/Anaerobic Training Effect (`0.2–5.0`), Exercise Load (EPOC), Recovery Time, per-workout VO2 Max, missing workout Avg/Max/Min HR stats from `heartrate[]`, and 10-second moving GPS cycling speed streams (`SportTable.speedArray` / `SportNetBean.speedList`) unlocking Haylou Fun's Speed Line Chart & Fastest Speed.
  - Health Connect Sleep sync fix (`patch_classes6_hc_sleep_fix`): guards `HealthConnectManager$insertSleep$1` against Watch 4S zero-duration sleep stages (`startTime must be before endTime`).
  - `--hrv-active`: Stress-derived 30-min HRV (`HrvTable`) and Hourly Active/Standing Hours (`StepDataTable.activeItems[24]`).
  - `--hourly-charts`: Unlocks Watch 4S BLE `0x59` 30-min hardware step histograms and Hourly Steps/Calories/Exercise Day (`D`) tabs.
  - `--night-raise-to-wake`: Wires Device Settings → DND schedule exclusively to BLE `0x72` Raise-to-Wake (`23:00–07:00` default off) while keeping calls & notifications active.
  - `--cycling-fixes`: Strips phantom handlebar-vibration steps via exact `0x59` overlap, computes true moving time/speed (keeping GPS points intact for Strava), and adds live GPS auto-pause/auto-resume.
  - `--voip-calls`: VoIP incoming call alerts with caller name (`BLE 0x41`) and wrist reject for WhatsApp, Messenger, Instagram, Telegram, Viber, and Discord.
- Fixed `ls25plate.bin` Dalvik size check (`if-lez` `0x3d`) and `01 1a` dummy `DT#0` invariant resolving watchface sync Error Code 3.

### Watch 4S Studio & LS26 `.bin` Compiler
- Full hardware-verified LS26 opcode suite (`01 00`–`01 2e`): Z-order layer stack, Tap-to-Switch (`01 1a`), procedural bezels, multi-zone animated GIF/WebP (`01 2e`), 9-state Weather (`01 1b`) + Temperature (`01 1c`), Bluetooth badge (`01 14`), live Seconds (`01 18`), AM/PM (`01 11`), multi-gauge stacking (`01 12`) + native battery bar (`01 05`), and custom PNG stickers & hands.
- Added built-in **Alien Force · 5 Holograms** template with unified `<50%` auto-red Omnitrix + color-matched battery ring (`01 12 sub=0x06`), 5 tap-switch holograms, and **Omnitrix Silver Glass** hands.
- Added built-in **16-Bit RPG Boss Battle** template (4 tap-switch pixel dungeon bosses, inverted `pixel_bar` Boss HP gauge that drains with live Steps to `K.O.!`, animated `01 2e` Hero Knight, MP battery bar, weather & live telemetry) and **X-Ray Caseback Peeler** template (4 pixel-aligned tap-switch cutaway layers — Dress, Mechanical Skeleton, CAD Blueprint, FLIR Thermal — with a live spinning `01 2e` tourbillon, `subdial_arc` power reserve, and 60Hz Skeleton Dauphine hands).
- Added built-in photorealistic horology templates **Seiko Presage · Mockingbird** (4x-supersampled 46-pleat emerald sunburst guilloché dial, diamond-cut applied indices, faceted silver Dauphine hands, gold teardrop-counterweight seconds hand, live battery-driven `power_reserve_needle` `01 12` hand sweeping `0–40`, and recessed 6 o'clock date subdial) and **Seiko Prospex · PADI Diver** (45° normal-mapped 3-rib metallic basket-weave dial, Lumibrite indices in PVD frames, brushed steel/black-channel sword hands, chartreuse-tipped sweep seconds hand, and recessed 3 o'clock live date window), plus `exact_pivot` & per-hand tail ratios for custom PNG hands.
- Added RLE blob deduplication, `960 KB` flash-budget validation, exclusive Windows port binding (`SO_EXCLUSIVEADDRUSE`), and ADB cold-start timeout fixes.
- Refreshed README, screenshots, and full technical documentation (`docs/apk_patcher_guide.md`, `docs/hardware_architecture.md`, `docs/haylou_watch4s_customizer_guide.md`).
- Added Watch 4S (`JL7012A7`) OTA firmware reverse engineering toolkit & teardown (`scripts/jieli_fw_unpacker.py`, `docs/firmware_teardown.md`): pure-Python JieLi `.ufw` / `JLFS` / 32-byte SFC XOR (`0x1607`) decrypter with CRC16 verification, verified silicon BOM (`VC30FS`, `ICOE CC1165W`, `CHSC6x`, `AW320xx`, on-watch GoMore), 16 MB flash partition table, 40-thread RTOS table, complete BLE GATT ATT database (`0x180D` HR, `0x180F` Battery, `0xFEEA` MoYoung, `0xFEE7` WeChat Sports), and `FE EA` BLE command map.

## 1.1.0

- Studio: added an inline, dismissible first-run guide and a reusable `?` help button.
- Studio: added single-file `.face.zip` export/import for sharing dials.
- Studio: preview renders are now sequenced — older responses cannot overwrite newer ones.
- Studio: drag positioning handles cancelled pointers, lost capture and window blur.
- Studio: arrow keys nudge the selected layer (hold Shift for 1px steps).
- Studio: long names and subtitles are truncated/clamped so the gallery grid stays intact.
- Studio: gallery, export, import and error states now use consistent JSON error messages.
- Backend: preset ids are containment-checked; uploads have size/format validation; cross-origin and foreign-Host requests are rejected.
- Backend: system font discovery now works on Windows, macOS and Linux.
- Backend: ADB status reports whether the patched Haylou Fun is installed.
- Packaging: pinned Pillow, added `pyproject.toml`, `launch_studio.sh`, CI and contributor docs.

## 1.0.0

- Initial public release of the visual Studio, `.bin` compiler, preset library and APK patcher.
