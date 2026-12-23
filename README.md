# VeloPulse & Haylou Watchface Studio — Watch 4S, RS5 & Companion Patcher

[![VeloPulse Release](https://img.shields.io/badge/VeloPulse%20APK-Download%20Latest-22C55E?style=flat-square)](https://github.com/toruu7/haylou-watch-studio/releases/latest)
[![Watch 4S](https://img.shields.io/badge/Watch%204S-LS26%20%C2%B7%20466%C3%97466%20Round-0A84FF?style=flat-square)](docs/hardware_architecture.md)
[![Haylou RS5](https://img.shields.io/badge/Haylou%20RS5-LS19%20%C2%B7%20410%C3%97502%20Square-A855F7?style=flat-square)](docs/protocol_specs.md)
[![Python](https://img.shields.io/badge/Python-3.9%2B%20(Zero%20Java)-FFD60A?style=flat-square)](requirements.txt)
[![License](https://img.shields.io/badge/License-MIT-8E8E93?style=flat-square)](LICENSE)

An all-in-one open-source suite for **Haylou Watch 4S** (`LS26` · `466×466` Round AMOLED) and **Haylou RS5** (`LS19` · `410×502` Square AMOLED):

- **[VeloPulse Android App](https://github.com/toruu7/haylou-watch-studio/releases/latest)** (`xoss-fit-merger/`) — 3-tab Liquid Glass OLED companion app (**Pulse · Ride · Studio**) with **Direct BLE Watch 4S Flashing** (26 editable bundled templates, Galaxy Watch 6 Fluid Number + 2D HSV Color Wheel, on-phone WYSIWYG Editor, 6-point validator + CRC16 + JieLi slot manager, zero PC and zero Haylou Fun staging needed), **Pulse Biometrics & Insights** (Recovery, Sleep, Strain, Workouts, HRV, Journal, plain-English trend insights & on-demand Live BLE HR with zero idle battery drain), and **XOSS G+ Gen2** direct BLE `.fit` HR merger + \$0 Strava web uploader.
- **Desktop Watchface Studio in your browser** (`studio/`) — switch cleanly between **Haylou Watch 4S (`466×466` Round)** and **Haylou RS5 (`410×502` Square)** with device-accurate watch bezels, automatic live coordinate & dial scaling when toggling devices, drag-and-drop placement, **28 built-in templates** (4 native RS5 + all 24 Watch 4S templates auto-adapted for RS5: Jaeger-LeCoultre Master Ultra Thin Moon, Breguet Classique 7137, Longines Heritage Classic Sector, Tissot PRX Powermatic 80, Montrex Avanti, Seiko Presage/Prospex, Ben 10 Omnitrix, Alien Force Holograms, Fallout Pip-Boy 3000, 16-Bit RPG Boss Battle, X-Ray Caseback Peeler, Tactical HUD, Diver Chrono, etc.), custom fonts, analog hands, live weather/steps/HR/battery gauges, animated sprites, and direct `.bin` import/export.
- **Haylou Fun v4.0.8 Companion Patcher** (`scripts/patch_and_build_apk.py`) — unlocks hidden Watch 4S health cards, bridges PC-less watchfaces from VeloPulse with automatic 3-dial full-storage cleanup, fixes cycling phantom steps & missing speed/HR charts, fixes Health Connect sleep sync crashes, adds night-only wrist-wake off, and rings your watch for WhatsApp/Messenger/Telegram/Discord/Instagram/Viber calls with working wrist reject.
- **Offline firmware research tools** (`scripts/jieli_fw_*.py`, `scripts/fw_string_table.py`) — decrypt and inspect your own Watch 4S `.ufw` OTA, audit its integrity, map the 412-row × 26-language UI text table, and repack byte-identical images. These tools are read-only by default and never talk to the watch.
- **100% safe & reversible** — the Studio, app and patcher never flash watch firmware or bootloaders. Every `.bin` passes a 6-point RLE & flash-ceiling validator (`<= 960 KB`), and switching faces on the watch restores stock dials instantly.

> **Important note for Haylou RS5 (`LS19`) users:** While the generated `.bin` structure, CRC32, big-endian RGB565 RLE, glyph order (`"-./0123456789:"`), and analog hand headers match official `LS19001` binaries byte-for-byte (verified against **151** official cloud headers and **32** full binary decodes), RS5 sideloading has **not been tested on physical Haylou RS5 hardware**. Haylou RS5 (`LS19`, `Watch152`) uses **`UteWatchControlHelper`** (YouCy / UTE protocol, `classes7.dex`) and the `cache/dial/rect_410x502/` directory — not Watch 4S's `CrpWatchControlHelper` (`cache/ls25plate.bin`). Both Studio's **Save & Push** / **Push to Watch** and the `--noclock` APK patch now target `/sdcard/Android/data/com.yingsheng.hayloufun/cache/dial/rect_410x502/ls19plate.bin` for RS5 (while Watch 4S continues using `cache/ls25plate.bin`), and **Download `.bin`** remains available anytime.

![Watch 4S Studio Designer](docs/screenshots/studio_designer.png)

![Watchface Showcase](docs/screenshots/watchface_showcase.png)

<details>
<summary><strong>View Watch Face Gallery Screenshot</strong></summary>

![Watch 4S Studio Gallery](docs/screenshots/studio_gallery.png)

</details>

---

## Table of Contents

- [VeloPulse Android App (PC-Less Dials, Pulse Biometrics & XOSS Sync)](#velopulse-android-app-pc-less-dials-pulse-biometrics--xoss-sync)
- [Easy Step-by-Step Setup Guide (Desktop Studio & APK Patcher)](#easy-step-by-step-setup-guide-for-beginners)
- [What Watchface Studio Can Build](#what-watchface-studio-can-build)
- [What the Haylou Fun App Patcher Unlocks & Fixes](#what-the-haylou-fun-app-patcher-unlocks--fixes)
- [Command-Line Tools (Optional / Advanced)](#command-line-tools-optional--advanced)
- [Firmware Research Tools (Offline, Advanced)](#firmware-research-tools-offline-advanced)
- [Troubleshooting & FAQ](#troubleshooting--faq)
- [Documentation & Specs](#documentation--specs)
- [Project Layout](#project-layout)
- [Disclaimer & License](#disclaimer--license)

---

## VeloPulse Android App (PC-Less Dials, Pulse Biometrics & XOSS Sync)

Download the latest signed **`VeloPulse`** Android APK directly from **[GitHub Releases](https://github.com/toruu7/haylou-watch-studio/releases/latest)** *(note: stock/patched Haylou Fun APKs are never distributed in releases for copyright reasons — build your patched Haylou Fun locally with Step 3 below)*.

| Tab | Features |
| :--- | :--- |
| **Pulse (Biometrics & Insights)** | Whoop-style dashboard (**Home · Sleep · Recovery · Strain · Workouts · Journal**) backed by Android Health Connect + local SQLite store + plain-English `PulseInsightsEngine` progress coaching, 9 interactive Canvas charts, Watch 4S HRV estimation, Health Connect workout Aerobic TE & EPOC, custom Journal habits/notes, **Morning Readiness Notification**, and strictly on-demand **Watch 4S Live BLE HR (`0x180D`)** that disconnects completely when toggled off. |
| **Ride (XOSS G+ Gen2 & Cloud)** | Unified Liquid Glass cycling hub: pull `.fit` rides directly from **XOSS G+ Gen2** over BLE (no XOSS app needed), control head-unit settings/clock/AGPS, inject lossless Watch 4S heart rate, inspect splits/climbs/decoupling/weather/route map, trim/stitch `.fit` or export `.gpx`, auto-sync to **Intervals.icu (\$0)**, and upload via the built-in **\$0 Free Strava Web Uploader**. |
| **Studio (Direct BLE Watch 4S Studio)** | Build, edit, and flash custom watchfaces straight to Watch 4S over BLE without a PC or Haylou Fun dial staging: **26 bundled Watch 4S templates** (every template individually **Editable** and 1-tap **Flashable**, including **Galaxy Watch 6 Fluid Number**, Seiko Presage/Prospex, Montrex Avanti, JLC Master Moon, Breguet Classique, Longines Sector, Tissot PRX, 16-Bit RPG Boss, X-Ray Caseback, Alien Force 5 Holograms, Pip-Boy 3000 & all 5 Omnitrix dials), **Fluid** 2D HSV Color Wheel customizer, full on-phone WYSIWYG **Editor** (photos, custom TTF fonts, GIF sprites, Watch 4S + RS5 + `.face.zip` export), and **On Watch** live storage & cloud dial manager (`0xB4 10/11/12/13`). Every binary passes a 6-point RLE validator (`10 KB–960 KB`) + `0xFEEA` CRC16 check + `0xB4 11` commit/activation, then releases BLE automatically so Haylou Fun resumes with zero idle battery drain. |

<p align="center"><img src="docs/screenshots/velopulse_dials.png" width="300" alt="VeloPulse Studio tab: direct BLE Watch 4S watchface designer and flash guard"></p>

### Flashing Watchfaces Directly Over BLE (1 Tap, Zero PC)
1. Open **VeloPulse → Studio**.
2. Pick any of the 26 bundled templates (tap **Edit** to customize layers, or open **Fluid** / **Editor** to design your own / import `.bin` or `.face.zip`).
3. Tap **Flash** — VeloPulse validates the binary, automatically checks free flash (`0xB4 10/12`) and clears an old cloud slot if needed (`0xB4 13` / `0xB4 05`), streams over BLE (`0x74` + `0xFEE6`), verifies CRC16, registers & activates the dial (`0xB4 11`), and disconnects automatically.

---

## Easy Step-by-Step Setup Guide (For Beginners)

You do **not** need Java, Android Studio, or coding experience. Everything can be done from a simple browser window.

### What You Need Before Starting

1. **A Windows, macOS, or Linux computer** with **[Python 3.9+](https://www.python.org/downloads/)** installed.
   - *Windows tip:* On the first screen of the Python installer, make sure you tick **"Add python.exe to PATH"**.
2. **An Android phone with USB Debugging enabled** (needed to send custom watchfaces from your PC to your phone):
   - Open phone **Settings → About phone → Software information**.
   - Tap **Build number** 7 times until it says *"Developer mode has been turned on"*.
   - Go back to **Settings → Developer options** and turn on **USB debugging**.
   - Install **Android Platform Tools (`adb`)** on your PC ([official Google download](https://developer.android.com/tools/releases/platform-tools)) and add it to your `PATH` (or place `adb.exe` where your system can find it).
3. **A copy of the official Haylou Fun `v4.0.8` APK file** *(not included in this repo for copyright reasons)*.
   - Download **Haylou Fun v4.0.8** as a single `.apk` (not `.xapk`) from a trusted archive such as APKPure (APKMirror does not list it) and save it in your `Downloads` folder as `haylou-fun-v4-0-8.apk` (or anywhere on your computer).

---

### Step 1 — Download & Install This Tool

Download this repository (green **Code → Download ZIP** button on GitHub, then unzip it), **or** run:

```bash
git clone https://github.com/toruu7/haylou-watch-studio.git
cd haylou-watch-studio
```

Open a terminal / Command Prompt inside the folder and install the two small Python packages (`Pillow` and `cryptography`):

```bash
pip install -r requirements.txt
```

---

### Step 2 — Launch Watch 4S Studio

- **Windows:** Double-click **`launch_studio.bat`**
- **macOS / Linux:** Run **`./launch_studio.sh`** (or `python3 studio/server.py`)

Your web browser will open **Watch 4S Studio** at **`http://127.0.0.1:8466`**.

---

### Step 3 — Patch & Install Haylou Fun (One-Time Setup)

You only need to do this once so Haylou Fun accepts your custom watchfaces and includes all Watch 4S health/smart fixes.

1. At the top of Watch 4S Studio, click the **`APK Patcher`** tab.
2. Click the upload box and pick your official **`haylou-fun-v4-0-8.apk`** (if it's already in your `Downloads` folder, Studio detects it automatically).
3. Leave all feature checkboxes ticked *(recommended)*, and optionally adjust the **Night Raise-to-Wake Off Window** (default `23:00-07:00` keeps your watch screen off while sleeping without muting calls or alarms).
4. Click **`Build & Sign Patched APK`** and wait ~30–60 seconds while Python patches and signs the app.
5. **Install the patched APK onto your phone** (choose either option):
   - **Option A — USB Cable (Fastest):** Plug your phone into your PC, unlock your phone, tap **Allow** on the *"Allow USB debugging?"* prompt, and click **`Install via USB (ADB)`**.
   - **Option B — Over Wi-Fi (No Cable):** Make sure your phone and PC are on the same Wi-Fi, click **`Start Wireless Download Server`**, open the link shown on your phone's browser, download the APK, and tap it to install.

> **First-time switch from Google Play Store:** Android won't let a self-signed APK overwrite the Play Store signature on the first install. Simply **uninstall** the Play Store version of Haylou Fun first, install the patched APK, and **log back into your Haylou account** — your cloud data restores automatically. All future patched updates install right on top without losing any data.
>
> **Very Important — Stop Play Store Auto-Updates:** Open **Google Play Store → search "Haylou Fun" → tap `⋮` (top right) → uncheck `Enable auto update`**. Otherwise Google Play will replace your patched app with the stock version later.

---

### Step 4 — Create & Send a Custom Watchface to Your Watch

1. Plug your phone into your PC over USB (keep the screen unlocked).
2. In Watchface Studio (**Designer** tab), either:
   - Pick any of the **28 built-in templates** in the left sidebar — **4 native Haylou RS5 templates** plus **24 Watch 4S templates** (like **Jaeger-LeCoultre Master Ultra Thin Moon**, **Breguet Classique 7137**, **Longines Heritage Classic Sector**, **Tissot PRX Powermatic 80**, **Seiko Presage · Mockingbird**, **Seiko Prospex · PADI Diver**, **Montrex Avanti**, **Alien Force · 5 Holograms**, **Pip-Boy 3000 · 4 Themes**, **16-Bit RPG Boss Battle**, **X-Ray Caseback Peeler**, **Tactical Weather HUD**, **Diver Chronograph**, **Fitness HUD**, or **Pure Photo (No Clock)**), **all of which work on both Watch 4S and Haylou RS5**, **or**
   - Upload your own photo, GIF, custom `.ttf`/`.otf` font, or even an Amazfit `.bin` watchface, and drag elements directly on the live watch preview.
3. Click **`Save & Push`** (or **`Download .bin`**). Studio compiles your `.bin` file, validates CRC32 / opcodes / flash budget (`960 KB` Watch 4S · `1,040 KB` RS5), saves it to your Gallery, and pushes over USB ADB to `cache/ls25plate.bin` (Watch 4S) or `cache/dial/rect_410x502/ls19plate.bin` (Haylou RS5).
4. Now pick up your phone and open the patched **Haylou Fun** app (with your watch connected):
   - Go to **Device → Dial Center / Watch Face Market**.
   - Tap **any free cloud watchface** and tap **Sync / Install** *(on RS5, DIY Watchface sync also works)*.
   - Instead of that stock dial, the patched app streams **your custom watchface** straight to the watch!

> **Using Haylou RS5 (`LS19` · `410×502` Square)?** Switch the target device pill at the top of the Designer to **`Haylou RS5 · 410×502 Square`** — every inspector opcode badge updates automatically (`0x01..0x47`), and **both the 4 native RS5 templates and all 24 preexisting Watch 4S templates** adapt cleanly onto the `410×502` canvas (with uniform `410×410` circular dial fit, scaled custom hands, live RS5 gauges, `0x18` animated sprites, and active scene picking via **Simulate Watch Tap · Next Scene ↻** on tap-switch templates). Click **`Save & Push`** to send your RS5 binary directly to `/sdcard/Android/data/com.yingsheng.hayloufun/cache/dial/rect_410x502/ls19plate.bin` for the `--noclock` patched APK (`UteWatchControlHelper` hook), or **`Download .bin`** to export it. *(Note: RS5 sideloading has not yet been tested on physical RS5 hardware.)*

---

## What Watchface Studio Can Build

| Category | What You Can Do |
| :--- | :--- |
| **Multi-Device Live Editor** | Pixel-exact `466×466` Round (Watch 4S) and `410×502` Square (Haylou RS5) AMOLED previews, live Watch 4S ↔ RS5 switching with automatic coordinate/font scaling, device-accurate opcode badges, drag-and-drop layers, snap-to-center guides, arrow-key nudging (`Shift` for 1px), full back-to-front layer ordering, and automatic flash-budget validation (`960 KB` 4S / `1,040 KB` RS5). |
| **28 Built-In Templates (Watch 4S & RS5)** | **4 native RS5 dials** (**RS5 Tactical Square HUD**, **RS5 Bold Stacked · Lookout**, **RS5 Classic Chrono Analog**, **RS5 Minimal Digital**) plus **24 Watch 4S dials that all auto-adapt to RS5**: **Jaeger-LeCoultre Master Ultra Thin Moon**, **Breguet Classique 7137** (clous de Paris guilloché + blued pomme hands + live Battery power-reserve fan), **Longines Heritage Classic Sector** (two-tone silver sector + live 6 o'clock sub-dial), **Tissot PRX Powermatic 80** (emerald tapisserie waffle), **Seiko Presage · Mockingbird**, **Seiko Prospex · PADI Diver**, **Montrex Avanti** (Clean & Fungus), **Alien Force · 5 Holograms**, **Pip-Boy 3000** (4 themes + static variant), **16-Bit RPG Boss Battle**, **X-Ray Caseback Peeler**, **Tactical Weather HUD**, **Diver Chronograph**, **Fitness HUD**, **Stacked Neon**, **Pure Photo (No Clock)**, and 5 Omnitrix styles. |
| **Tap-to-Switch (`01 1a`)** | Tap your watch screen to cycle through 2–8 backgrounds or themes (including a **Simulate Watch Tap** button right in Studio). |
| **Animated GIF / WebP (`01 2e`)** | Full-screen animated loops or up to **3 floating GIF zones** at any layer depth, with automatic frame compression and duplicate-frame deduplication. |
| **Analog Hands (`01 0a`)** | Smooth 60Hz Hour/Minute/Second hands — 8 built-in packs (**Omnitrix**, **Omnitrix Silver Glass**, **Stark Arc Reactor**, **Skeleton Dauphine**, **8-Bit Pixel**, **Classic**, **Neon**, **Minimalist**) plus **Custom PNG hand & center-cap uploads**. |
| **Bezels, Clock, Date & Weather** | 8 procedural bezel styles, horizontal or stacked digital `HH:MM` with blinking colon, live seconds (`01 18`), AM/PM (`01 11`), custom `.ttf`/`.otf` fonts, weekday (`01 04`), date/year, 9-state weather icon (`01 1b`) + temperature (`01 1c`), and Bluetooth badge (`01 14`). |
| **Live Health & Battery Widgets** | Live Steps (`01 07`), Heart Rate BPM (`01 06` + `01 23` `--`), Calories (`01 09`), Distance (`01 08` + `km`/`mi`), Battery % (`01 15`), up to 4 stacked circular/bar gauges (`01 12`), and native clipped Battery Fill Bar (`01 05`). |
| **Import, Export & Share** | Save & duplicate presets, share single-file `.face.zip` bundles (all assets included), import raw Watch 4S `.bin` dials, or unpack **Amazfit UIHH `.bin`** watchfaces. |

---

## What the Haylou Fun App Patcher Unlocks & Fixes

All patches are applied locally to **Haylou Fun v4.0.8** using pure Python (`scripts/patch_and_build_apk.py`) and can be toggled individually in Studio's **APK Patcher** tab or via CLI flags. See [`docs/apk_patcher_guide.md`](docs/apk_patcher_guide.md) for deep technical details.

| Module (CLI Flag) | Plain-English Summary of What It Does |
| :--- | :--- |
| **Watchface Sideloading + FB Login Fix** (`--noclock`) | Lets you load custom watchfaces through Dial Center on both **Watch 4S** (`cache/ls25plate.bin` + free-space fix preventing Error Code 3) and **Haylou RS5** (`cache/dial/rect_410x502/ls19plate.bin` via `UteWatchControlHelper` + duplicate-dial bypass + DIY cache preservation), hides the stock clock overlay on Watch 4S photo dials, and fixes Facebook login on self-signed builds. |
| **Hidden Watch 4S Health Cards** (`--unlock-cards`) | Unlocks hidden cards & watch settings that Watch 4S hardware supports: **Vitality/PAI**, **VO2 Max**, **HRV**, **Active/Standing Hours**, **High/Low Heart Rate Alerts**, and **Daytime Sleep Naps**. |
| **Resting Heart Rate Card** (`--rhr`) | Adds a 3rd **Resting Heart Rate** card inside Heart Rate Details (Day, Week, Month & Year tabs) calculated from your quietest sustained heart rate window. |
| **Vitality (PAI) & VO2 Max Engine** (`--vitality-vo2`) | Calculates daily **PAI Vitality Score** and **VO2 Max** directly on your phone from Watch 4S heart rate data (automatically backfills the last 30 days and updates live on sync). |
| **Workout Analytics, HR Stats & Speed Chart** (`--workout-analytics`) | Fills in the workout panels Watch 4S leaves blank: **Aerobic & Anaerobic Training Effect (`0.2–5.0`)**, **Training Load (EPOC)**, **Recovery Time**, **Per-Workout VO2 Max**, missing **Avg / Max / Min Heart Rate**, and a continuous **10-second GPS Speed Stream** (`speedList`, shown as the Speed Line Chart + Fastest Speed on rides) for every GPS activity, plus a **10-second Pace Chart** (`paceList`) for runs, walks and hikes (30-day backfill + live before cloud upload). |
| **Health Connect Sleep Sync Fix** *(always included)* | Fixes a stock Haylou Fun crash (`startTime must be before endTime`) caused when Watch 4S sends a 0-minute sleep stage, so every night's sleep syncs reliably to Android Health Connect. |
| **Empty BLE Sync Wipe Guard** *(always included)* | Prevents stock Haylou Fun from wiping today's Steps, Calories, Distance, and Exercise Time to `0` if a BLE health sync times out (e.g., while transferring a cycling GPS track), and preserves Watch 4S's stock `BLE 0x10` step sync alongside `BLE 0x59`. |
| **HRV & Standing Hours** (`--hrv-active`) | Computes **30-minute HRV** from Watch 4S's 24/7 PPG Stress & quiet HR readings, and powers the **12-hour Active / Standing Hours** bar chart (30-day backfill + live sync). |
| **Hourly Charts (`BLE 0x59`)** (`--hourly-charts`) | Pulls Watch 4S's built-in 30-minute hardware step history and unhides the **Day (`D`) hourly bar charts** for Steps, Calories, and Exercise across Home and Daily Activities. |
| **Night Raise-to-Wake Off** (`--night-raise-to-wake`) | Unhides **Device Settings → DND mode** and wires it **only** to Watch 4S's wrist-wake schedule (default off `23:00–07:00`), so your watch screen won't light up in bed while calls and notifications still come through. |
| **Cycling Fixes** (`--cycling-fixes`) | Removes fake handlebar-vibration steps counted during bike rides (using exact 30-min `0x59` overlap while keeping bike distance, calories, and non-zero step rows intact), calculates true moving time & average speed on synced GPS rides without breaking GPS tracks for Strava, and adds live GPS auto-pause/auto-resume (`<3.6 km/h` / `>=5.4 km/h`) for phone-started rides. |
| **XOSS G+ Gen2 Companion** (`--xoss-companion`) | Pairs with [`xoss-fit-merger/`](xoss-fit-merger/README.md) (v2.0) to pull **XOSS G+ Gen2** `.fit` rides directly over BLE (no XOSS app needed), merge lossless **Watch 4S** heart rate, back up HR to `Downloads/XOSS_Merged/hr_backups/`, and upload via the built-in **\$0 Free Strava Web Uploader** (no Strava API subscription required). Suppresses Strava duplicates for Watch 4S **`Spinning`** (`type=18`) only while watch-only Outdoor cycling, runs, and walks keep auto-syncing to Strava. |
| **VoIP Call Alerts + Wrist Reject** (`--voip-calls`) | Rings your Watch 4S with the real caller's name for incoming **WhatsApp, WhatsApp Business, Messenger, Instagram, Telegram, Viber, and Discord** calls, stops ringing when answered/missed, and declines the call when you tap Reject on the watch. |

---

## Command-Line Tools (Optional / Advanced)

If you prefer the command line over the browser UI:

```bash
# 1. Patch Haylou Fun v4.0.8 with every module (recommended):
python scripts/patch_and_build_apk.py --src /path/to/haylou-fun-v4-0-8.apk --all

# Custom default Night Raise-to-Wake off hours (default is 23:00-07:00):
python scripts/patch_and_build_apk.py --src /path/to/haylou-fun-v4-0-8.apk --all --night-hours 22:30-06:30

# Watchface sideloading only (no health/BLE mods):
python scripts/patch_and_build_apk.py --src /path/to/haylou-fun-v4-0-8.apk --noclock

# Install patched APK via USB:
adb install -r haylou-fun-v4-0-8-full-health.apk
```

Standalone watchface CLI scripts:

```bash
# Pure 466x466 image (no clock, no date, no widgets) + push over USB:
python scripts/watchface_bin_maker.py "path/to/artwork.png" --push

# Custom digital clock + font + color + push over USB:
python scripts/watchface_bin_maker.py "path/to/artwork.png" \
  --with-clock --clock-pos 233 120 \
  --font "C:\Windows\Fonts\impact.ttf" --font-size 64 --font-color "#00FFCC" \
  --push

# Ben 10 Omnitrix generator (alien_force | os | omniverse | 5yl):
python scripts/omnitrix_watchface_maker.py --style alien_force --color green --push
python scripts/omnitrix_watchface_maker.py --style omniverse --hex "#00E5FF" --push

# Haylou RS5 (LS19, 410x502) CLI — compile any Studio config.json (auto-adapting Watch 4S configs), push via ADB to cache/dial/rect_410x502/ls19plate.bin, or inspect a .bin:
python scripts/rs5_compiler.py --compile presets/my_dial/config.json -o my_dial_rs5.bin --save-preview preview_rs5.png --push
python scripts/rs5_compiler.py my_dial_rs5.bin --push
```

On Windows, you can also drag & drop any image straight onto **`make_and_push_noclock.bat`**.

---

## Firmware Research Tools (Offline, Advanced)

Pure-Python tools for studying **your own** Watch 4S OTA file (for example `V24.28.001.1.1.1.1.38.ufw`). No firmware is included in this repo. Keep your dumps in `firmware_work/`, which is git-ignored.

```bash
# Decrypt the .ufw (JieLi SFC XOR, CRC16-verified) and dump app.bin, cfg_tool.bin, isd_config.ini, GATT DB:
python scripts/jieli_fw_unpacker.py firmware.ufw --out firmware_work/unpacked --inspect

# Integrity audit: CRC16-only vs signed, per-part CRC status:
python scripts/jieli_fw_repacker.py audit firmware.ufw

# Prove the toolchain is lossless: repack unchanged app.bin -> byte-identical .ufw:
python scripts/jieli_fw_repacker.py repack firmware.ufw --app firmware_work/unpacked/app.bin -o roundtrip.ufw

# Map & audit every localized UI label (412 rows x 26 languages) with edit safety & anomaly checks:
python scripts/fw_string_table.py firmware_work/unpacked/app.bin --audit --csv firmware_work/ui_strings.csv

# Validate a localization edit plan offline (dry-run only; blocks suffix aliases & overflows):
python scripts/fw_string_table.py firmware_work/unpacked/app.bin --plan edits.json

# Cross-reference Watch 4S App* handlers against Haylou Fun's FE EA BLE opcodes (read-only):
python scripts/fw_ble_catalog.py firmware_work/unpacked/app.bin --apk haylou-fun-v4-0-8.apk --json firmware_work/ble_catalog.json

# List the 41 tone events and their pointer slots:
python scripts/jieli_fw_repacker.py list-tones firmware.ufw
```

> **Brick warning:** analysis is safe, flashing is not. The repacker can also build modified images (`patch-string` for whole-string, same-or-shorter label edits; `swap-tone` for tone routing). **None of these edits has been tested on a physical watch, and no recovery path is confirmed yet.** The charging cable exposes no USB data, and the UART/USB pads are unverified. A bad flash may be unrecoverable. Read [`docs/firmware_teardown.md`](docs/firmware_teardown.md) §7–§8 (safe-modification tiers, recovery evidence, string-table constraints) before building anything you intend to flash.

---

## Troubleshooting & FAQ

- **Can this brick or damage my Watch 4S?**
  **No.** Custom dials only go into the watch's normal cloud watchface slot. Watch firmware and bootloaders are never touched. *(The only exception is if you build and flash your own modified firmware with the research tools above. That is a separate, unsupported, at-your-own-risk path.)* If you ever want to go back, just switch to any built-in watchface on the watch itself.
- **Phone says *"App not installed as package conflicts with an existing package"*?**
  That happens the first time you replace the Google Play Store version with your self-signed patched APK. Uninstall Play Store Haylou Fun first, install the patched APK, and sign back into your Haylou account. *(Keep the generated `keystore/debug.keystore` file safe so future rebuilds upgrade in-place without uninstalling!)*
- **Watchface sync fails at 0% with "Error Code 3"?**
  1. Click **Check `.bin`** in Studio and make sure the file is under **960 KB**.
  2. Make sure your phone is running the latest patched APK built from `scripts/patch_and_build_apk.py` (which fixes the watch free-space check when sideloading larger dials).
- **Phone is not detected when clicking *Save & Push* or *Install via USB*?**
  Make sure **USB Debugging** is enabled on your phone, the phone screen is **unlocked**, you tapped **Allow** on the USB debugging popup, and running `adb devices` in a terminal shows your phone as `device` (not `unauthorized`).
- **Google Play Store overwrote my patched Haylou Fun?**
  Open **Play Store → Haylou Fun → `⋮` → uncheck `Enable auto update`**, then reinstall your patched APK.
- **Why did my older Strava rides look blocky on the speed graph?**
  Strava on Android receives Watch 4S rides through **Haylou Cloud** (Strava does not read workout routes from Android Health Connect). Stock Watch 4S uploads omitted `speedList` and HR summary fields; rides synced **after** installing the latest patched APK now include both `speedList` (10-second GPS speed stream) and Avg/Max HR before Cloud upload.
  With an APK built from the current scripts, every other GPS activity carries the same speed stream, and runs, walks and hikes also carry a 10-second pace stream (`paceList`). Workouts already on Strava do not change.

---

## Documentation & Specs

| Document | Contents |
| :--- | :--- |
| [`docs/apk_patcher_guide.md`](docs/apk_patcher_guide.md) | Technical breakdown of every APK patcher module, pure-Python signing, wireless install, and safety notes |
| [`xoss-fit-merger/README.md`](xoss-fit-merger/README.md) | XOSS G+ Gen2 + Watch 4S phone-only `.fit` HR merger companion app, 1-tap Strava upload, and HR backup/restore guide |
| [`docs/protocol_specs.md`](docs/protocol_specs.md) | Complete LS26 `.bin` container spec (verified across 210+ official dials), opcodes (`01 00`–`01 2e`), and ARGB565-RLE codec |
| [`docs/hardware_architecture.md`](docs/hardware_architecture.md) | Haylou Watch 4S (`JL7012A7`) hardware teardown and comparison against Realtek-based models |
| [`docs/firmware_teardown.md`](docs/firmware_teardown.md) | Full `JL7012A7` OTA firmware reverse engineering: cracked SFC flash crypto, silicon BOM, 16 MB NOR partitions, 40-thread RTOS table, BLE GATT ATT DB, `FE EA` framing, safe-modification map & recovery evidence (§7), and the localized UI string table (§8) |
| [`docs/haylou_watch4s_customizer_guide.md`](docs/haylou_watch4s_customizer_guide.md) | End-to-end watchface customization workflow and zero-brick safety analysis |
| [`CHANGELOG.md`](CHANGELOG.md) | Release history |

---

## Project Layout

```text
haylou-watch-studio/
├── launch_studio.bat                  # Windows one-click launcher for Watch 4S Studio
├── launch_studio.sh                   # macOS / Linux launcher for Watch 4S Studio
├── make_and_push_noclock.bat          # Drag & drop image → pure-image .bin + USB push
├── requirements.txt                   # Pillow>=10.2.0,<12 · cryptography>=41.0.0
├── pyproject.toml                     # Project metadata
├── studio/
│   ├── server.py                      # Local HTTP API, .bin compiler, APK patcher & Wi-Fi server
│   ├── index.html                     # Multi-layer dark-mode Watch 4S Studio & APK Patcher UI
│   └── assets/
│       ├── alien_force_holograms/     # Built-in Alien Force · 5 Holograms artwork
│       ├── pipboy_3000/               # Built-in Pip-Boy 3000 · 4 Themes artwork
│       ├── rpg_boss_battle/           # Built-in 16-Bit RPG Boss Battle sprites & arenas
│       └── xray_caseback/             # Built-in X-Ray Caseback Peeler layers & tourbillon
├── scripts/
│   ├── watchface_compiler.py          # Unified multi-layer LS26/LS19 .bin compiler & preview engine
│   ├── rs5_compiler.py                # Haylou RS5 (LS19, 410×502) RLE/CRC32 compiler, adapter & CLI inspector
│   ├── watchface_bin_maker.py         # Standalone digital / pure-image .bin CLI & RLE encoder
│   ├── amazfit_unpacker.py            # Amazfit UIHH QuickLZ .bin watchface importer
│   ├── omnitrix_watchface_maker.py    # Ben 10 Omnitrix procedural generator
│   ├── watchface_image_prepper.py     # 466×466 cropper & round bezel previewer
│   ├── patch_and_build_apk.py         # Modular pure-Python Haylou Fun v4.0.8 APK patcher
│   ├── dex_patcher_lib.py             # Pure-Python DEX parser & Dalvik bytecode assembler
│   ├── apk_signer.py                  # Pure-Python 4-byte/4KB zipalign + v2/v3 APK signer
│   ├── jieli_fw_unpacker.py           # Pure-Python JL701N .ufw/SFC firmware decrypter & GATT inspector
│   ├── jieli_fw_repacker.py           # .ufw integrity audit, lossless repack, whole-string patch & tone routing
│   ├── fw_string_table.py             # Read-only 26-language UI string table mapper, safety auditor & dry-run planner
│   ├── fw_ble_catalog.py              # Offline Watch 4S App* handler & CRREPA FE EA BLE opcode cross-referencer
│   └── install_to_phone.bat           # One-click ADB APK installer
├── tests/
│   └── test_watch4s.py                # Automated compiler, DEX/APK signer & security tests
├── xoss-fit-merger/
│   ├── app/src/main/java/.../pulse/   # VeloPulse 5-page Biometrics, Health Connect, Notifications & Live BLE HR
│   ├── app/src/main/java/.../dials/   # PC-less Watch 4S Studio: ARGB565-RLE compiler, 6-point validator & DialBridgeProvider
│   ├── app/src/main/assets/dials/     # All 23 compiled Watch 4S Studio templates (.bin + circular WebP previews)
│   ├── src/                           # XOSS G+ Gen2 BLE YMODEM client, binary FIT HR injector, Free Strava WebView
│   ├── app/src/test/                  # Pure-JVM unit tests (FIT, HR alignment, Pulse scoring, Watch 4S compiler/validator)
│   └── README.md                      # VeloPulse & XOSS G+ Gen2 companion guide
├── openvitals/
│   ├── server.py                      # Local desktop biometrics dashboard server
│   └── index.html                     # OpenVitals web UI
├── docs/
│   ├── apk_patcher_guide.md
│   ├── firmware_teardown.md
│   ├── protocol_specs.md
│   ├── hardware_architecture.md
│   ├── haylou_watch4s_customizer_guide.md
│   └── screenshots/
└── samples/
```

---

## Disclaimer & License

This is an independent community project not affiliated with Dongguan Liesheng Electronic Co., Ltd. (Haylou). No proprietary APKs, firmware, or copyrighted assets are included in this repository. Ben 10 / Omnitrix and Fallout / Pip-Boy are trademarks of their respective owners and are referenced descriptively for fan-made dial templates only.

Licensed under the [MIT License](LICENSE).
