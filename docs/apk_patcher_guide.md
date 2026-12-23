# Haylou Fun v4.0.8 Pure-Python APK Patcher Guide

`scripts/patch_and_build_apk.py` is a modular, **zero-Java** DEX bytecode patcher and APK signer for **Haylou Fun v4.0.8** supporting **Haylou Watch 4S (`LS26`)** watchface sideloading & health/BLE fixes plus **Haylou RS5 (`LS19`)** watchface sideloading.

It uses:
- [`scripts/dex_patcher_lib.py`](../scripts/dex_patcher_lib.py) — pure-Python DEX reader, method inspector, and Dalvik bytecode assembler.
- [`scripts/apk_signer.py`](../scripts/apk_signer.py) — pure-Python 4-byte / 4 KB page alignment and APK Signature Scheme v2 & v3 signing via `cryptography` (auto-generates a local RSA-2048 debug keystore at `keystore/debug.keystore` if none exists).

No JDK, `keytool`, `zipalign`, or Android SDK Build-Tools are required.

---

## Usage

```bash
# Apply all verified Watch 4S patches (default):
python scripts/patch_and_build_apk.py --src /path/to/haylou-fun-v4-0-8.apk --all

# Custom Night Raise-to-Wake off window (default: 23:00-07:00):
python scripts/patch_and_build_apk.py --src /path/to/haylou-fun-v4-0-8.apk --all --night-hours 22:30-06:30

# Apply only selected modules:
python scripts/patch_and_build_apk.py --src /path/to/haylou-fun-v4-0-8.apk --noclock --unlock-cards --rhr --voip-calls

# Capture mode (saves downloaded cloud .bin files to external cache instead of sideloading):
python scripts/patch_and_build_apk.py --src /path/to/haylou-fun-v4-0-8.apk --noclock --mode capture
```

### Output Files
- `--all` (or health patches): `haylou-fun-v4-0-8-full-health.apk`
- `--noclock` only: `haylou-fun-v4-0-8-noclock.apk`
- Custom output path: pass `--out /path/to/custom.apk`

---

## Modular Patch Reference

### 1. `--noclock` (Watchface Sideloading + FB Signature Bypass)
- **`classes.dex`**: Patches `Lcom/crrepa/f/a2;->a(CRPWatchFaceLayoutInfo;)[B` so photo-dial layout command `0xB0` suppresses default clock digits and widgets (Watch 4S).
- **`classes3.dex`**: Overrides `FacebookSdk.getApplicationSignature(Context)` to return Haylou's release key hash (`UHVvEzDXInBYrb0oGpukqdW1VV4=`) so Facebook login works on debug-signed builds.
- **`classes6.dex`**:
  - **Watch 4S (`LS26`)**: Redirects `ls25plate.bin` to `Context.getExternalCacheDir()` (`/sdcard/Android/data/com.yingsheng.hayloufun/cache/ls25plate.bin`), installs a try/catch-wrapped VeloPulse dial bridge (`pullStagedDialFromVeloPulse`) that pulls any validated dial staged at `content://com.yingsheng.hayloufun.hr.dial/ls25plate.bin` (`10 KB–960 KB`) before flashing, and checks watch free space against the sideloaded `.bin` size (`+ 4 KB` sector margin) so Watch 4S Studio and VeloPulse dials stream cleanly through Dial Center with automatic oldest-dial cleanup when all 3 slots are full.
  - **Haylou RS5 (`LS19`)**: NOPs `FileUtils.deleteAllInDir("<externalCacheDir>/dial")` in `Lcom/liesheng/module_device/dial/helper/d;->f(WatchFaceInfo)V` (`+0x5b`, in `sideload` mode) so opening RS5 DIY Watchface does not wipe `cache/dial/rect_410x502/ls19plate.bin`.
- **`classes7.dex` (Haylou RS5 / `LS19` YouCy / UTE Hook)**:
  - Relocates `UteWatchControlHelper$sendBinFile$1.invokeSuspend` to unused dead host `QQEmotion.setEmotions` and intercepts outgoing `SendPlateCmd` (`Lrd/y;`) bytes: in `sideload` mode, overrides the BLE payload with `/sdcard/Android/data/com.yingsheng.hayloufun/cache/dial/rect_410x502/ls19plate.bin` when present (`> 24` bytes, falling back to stock bytes when absent); in `capture` mode, dumps official cloud/DIY RS5 `.bin` files to that path while installing normally.
  - Bypasses the duplicate-dial `ResultFailureException(9)` check in `UteWatchControlHelper$sendPlate$4.invokeSuspend` (`+0x0c`) in `sideload` mode so re-tapping any free cloud dial (or DIY Watchface sync) triggers transfer.

### 2. `--unlock-cards` (Hidden WatchConfig Features)
Patches `Lcom/yingsheng/protocol/config/WatchConfig;` getters in `classes7.dex` to return `true` for hardware-verified Watch 4S features:
- `isSupportPai()` — Vitality Score / PAI
- `isSupportVo2Max()` — VO2 Max
- `isSupportHrv()` — Heart Rate Variability
- `isSupportActiveByHour()` — Active / Standing Hours
- `isSupportHeartWarning()` — High/Low Heart Rate Alert (`BLE 0x87 02`)
- `isSupportSleepNap()` — Daytime Sleep Naps (`BLE 0xBC 01`)

> Note: `isSupportQuickReplyMsg` and `isSupportWhatsAppQuickReplyMsg` are intentionally kept at stock behavior because Watch 4S (`LS26`) firmware silently ignores Quick Reply BLE commands (`0xB9 0x19` / `0xBB 0x21`).

### 3. `--rhr` (Resting Heart Rate Card)
Adds a 3rd **Resting Heart Rate** card alongside Heart Rate Range and Average Heart Rate in Heart Rate Details (`Day`, `Week`, `Month`, and `Year` tabs), computed cleanly from the lowest sustained quiet HR window without breaking Compose recomposition state.

### 4. `--vitality-vo2` (Vitality Score / PAI + VO2 Max Engine)
Adds on-device calculation engines in `classes6.dex` that compute daily PAI (Personal Activity Intelligence) and VO2 Max from Watch 4S heart rate records — backfilling up to 30 days on Home launch and updating live on every BLE HR sync.

### 5. `--workout-analytics` (Training Effect, EPOC, HR Stats, GPS Speed & Pace Charts)
Computes the workout metrics Watch 4S leaves blank in `SportDetailActivity` (runs live before Haylou Cloud upload + 30-day backfill on Home launch):
- **HR Summary Stats**: Populates missing `SportTable.avrHeartRate`, `maxHeartRate`, and `minHeartRate` directly from the workout's `heartrate[]` samples (45–225 bpm).
- **GPS Speed Stream for every GPS activity (`speedArray` / `speedList`)**: Computes smoothed 10-second moving GPS speed samples in native `(int)(km/h * 100)` units (spike-rejected `> 90 km/h`, or `> 36 km/h` for sports with a pace chart, skipping `> 30s` stop gaps) from `SportTable.points`, unlocking Haylou Fun's native **Speed Line Chart** & **Fastest Speed** metric for rides and supplying `speedList` to Haylou Cloud.
- **Pace Stream (`spaceArray` / `paceList`)**: Every sport that has a pace chart in Haylou Fun (runs, walks, hikes; decided by the app's own `y7.b.b(type, PACE_CHART)` rule) also gets pace in native seconds per km (capped at 30:00 /km below 2 km/h) for Haylou Fun's **Pace Chart** and Haylou Cloud. Pace reported by the watch is never overwritten; missing or all-zero series are filled.
- **Training Analytics**: Computes **Aerobic & Anaerobic Training Effect (`0.2–5.0`)**, **Exercise Load / EPOC**, **Recovery Time (minutes)**, and **Per-Workout VO2 Max**.

### 5b. Health Connect Sleep Zero-Duration Stage Fix *(always applied on `classes6.dex`)*
Patches `HealthConnectManager$insertSleep$1.invokeSuspend` in-place to skip zero-duration or clamped-overflow sleep stages (`stageEnd <= stageStart`) before constructing `SleepSessionRecord$Stage`, preventing `IllegalArgumentException: startTime must be before endTime` when Watch 4S emits a 0-minute stage.

### 5c. Empty BLE Sync Local DB Wipe Guard *(always applied on `classes6.dex`)*
Patches `Lcom/liesheng/haylou/db/b;->invoke(Ljava/lang/Object;)Ljava/lang/Object;` in-place (`+0x0061 -> goto/16 +0x0190`) so an empty BLE health sync list `[]` (such as a 10-second BLE timeout while Watch 4S transfers a multi-KB cycling GPS track) still clears UI refresh spinners via `HealthEmptyEvent` / `MutableSharedFlow`, but **never** executes `StepDataDao` / `HeartRateDataDao` / `Spo2Dao` / `StressDao` `.deleteForGeRecordData(...)` to wipe today's local Daily Activities row to `0`.

### 6. `--hrv-active` (Stress-Derived HRV & Standing Hours)
- **HRV Engine**: Derives 30-minute HRV values (`HrvTable`) from Watch 4S's 24/7 PPG Stress and quiet HR readings.
- **Active Hours Engine**: Populates `StepDataTable.activeItems[24]` for the 12-hour Active / Standing Hours tracker (30-day backfill + live refresh).

### 7. `--hourly-charts` (Native BLE `0x59` Step Histograms)
Unlocks Watch 4S's native 30-minute hardware step histograms (`BLE 0x59` `queryStepsCategory`) while preserving stock `CRPBleConnection.syncStep()` (`this.c.g()` -> `BLE 0x10` today's `CRPStepInfo`), populates hourly Steps, Calories & Exercise arrays, and unhides the **Day (`D`)** tabs and hourly bar charts across Daily Activities, Steps, Calories, and Home mini cards.

### 8. `--night-raise-to-wake` (Scheduled Wrist-Wake Off at Night)
Unhides **Device Settings → Do Not Disturb mode** and wires it exclusively to Watch 4S's **Raise-to-Wake schedule** (`BLE 0x72` `sendQuickViewTime`). Default window is `23:00–07:00` off (`07:00–23:00` active), keeping incoming calls and notifications enabled overnight while preventing accidental screen wakeups.

### 9. `--cycling-fixes` (Cycling Accuracy & Strava Compatibility)
Three targeted fixes for Watch 4S cycling workouts:
1. **Phantom Step Removal**: Strips handlebar-vibration steps during cycling windows using exact `0x59` 30-minute hardware overlap (persisted across midnight in local-only `SportTable.sportcounter`), clamping fresh `StepDataTable.baseSteps = -1 -> 0`, waiting for exact `0x59` overlap on today's row instead of blindly guessing `duration / 2`, flooring non-zero days at `>= 1` step so Room's `WHERE TOTAL_STEPS > 0` queries never hide today's card, and preserving bike distance and calories.
2. **True Moving Time & Speed**: Recomputes true moving time and moving average speed across deduplicated `>30s` GPS stops while keeping `SportTable.points` intact so Strava's velocity curve stays smooth.
3. **Live GPS Auto-Pause / Auto-Resume**: Automatically pauses phone-started cycling when speed drops below `3.6 km/h` for 5 seconds and resumes at `>= 5.4 km/h`.

### 10. `--voip-calls` (VoIP Incoming Call Alerts + Wrist Reject)
Intercepts incoming call notifications from **WhatsApp, WhatsApp Business, Messenger, Instagram, Telegram, Viber, and Discord**, rings the Watch 4S with the real caller name over `BLE 0x41`, stops ringing automatically when answered/missed, and triggers the VoIP app's **Decline** action when rejected from the watch.

### 11. `--xoss-companion` (XOSS G+ Gen2 Companion Integration)
Hooks `CommonUtil.z` (pre-upload workout insert) and `SportRecordWidgetDataLoader.f` (Home refresh, 30-day scan) via `TestBleEventActivity$Companion.isDebugOta$annotations()` (swapped into `FcWatchControl._connectDevice`, `412w`):
- **Indoor Cycle (`Spinning`, `type == 18`) Strava Duplicate Gate:** Marks `SportTable.isUpdate = true` **only** for `type == 18` (`Spinning`) so Watch 4S rides paired with an XOSS G+ Gen2 bike computer do not upload duplicates to Strava, while watch-only **Outdoor cycle (`type == 2`)**, **walks**, and **runs** continue auto-syncing to Strava untouched.
- **Lossless HR Sidecar Broadcast:** Sends explicit broadcasts (`com.yingsheng.hayloufun.hr.sport` to `com.yingsheng.hayloufun.hr`, `FLAG_INCLUDE_STOPPED_PACKAGES`) containing raw `startTime`, `endTime`, `duration`, `type`, `hearrateInterval`, and `heartrate[]` for all cycling rides (`mainType == 2`) to the companion app in [`xoss-fit-merger/`](../xoss-fit-merger/README.md).

---

## Installing the Patched APK

### Option A: USB (ADB)
```bash
adb install -r haylou-fun-v4-0-8-full-health.apk
```
*(If upgrading from the Google Play Store release for the first time, Android requires uninstalling the Play Store build first due to the different signing key; log back into your Haylou account afterward to restore cloud-synced data.)*

### Option B: Wireless (Local Wi-Fi / Tailscale)
```bash
python -m http.server 8080 --directory .
```
Open `http://<YOUR_PC_IP>:8080/haylou-fun-v4-0-8-full-health.apk` in your phone's browser and install.

> [!IMPORTANT]
> Disable **Enable auto update** for **Haylou Fun** in the Google Play Store so Play Store does not overwrite your patched build.
