# Android owner testing checklist

The Android port was unit-tested on a computer and smoke-checked on a **Samsung Galaxy Tab A9 (`SM-X115`, Android 16 / API 36, `arm64-v8a`)** with the `in-ncr` and `in-uk` offline packs installed (UI flows, ClusterNav and Google Maps screens, rotation, Bluetooth and GPS toggles, force-stop recovery, licences and diagnostics). **Neither an Android phone nor a motorcycle** (no real dashboard, no handlebar remote, and no road ride) has been tried yet. Work through these three phases in order, starting indoors.

## Phase 1: At home (no motorcycle needed)

1. **Build and install the app (`arm64-v8a` debug APK)**
   - Building and running unit tests requires **Java 21 or later**.
   - From `android/`, run the unit test suites:
     `./gradlew :core:test :app:testDebugUnitTest :wear:testDebugUnitTest`
   - From `android/`, build the single-ABI phone APK (debug defaults to `arm64-v8a`; pass `-Pabi=all` or `-Pabi=x86_64` for emulators):
     `./gradlew :app:assembleDebug -Pabi=arm64-v8a`
   - Plug in your Android phone (USB debugging on) and install:
     `adb install -r android/app/build/outputs/apk/debug/app-debug.apk`
   - *Should happen:* ClusterNav installs and opens to the 3-page onboarding screen.
2. **Onboarding, battery optimisation and tabs**
   - Tap **Next** → **Next** → **Get started** (grant Location when Android prompts).
   - *Should happen:* Bottom bar shows **Ride**, **History** and **Bike**. **Diagnostics** stays hidden until enabled in **Ride → Settings → Show Diagnostics tab**.
   - In Android **Settings → Apps → ClusterNav → Battery**, choose **Unrestricted** (or exempt from battery optimisation) so phone-maker power savers do not kill Bluetooth or 2-second Google Maps polling when locked.
3. **Simulation demo**
   - On the **Ride** tab, tap **Run simulation demo**.
   - *Should happen:* Screen switches to dark active guidance, shows arrows, distances, speed, **Details → Open Cockpit HUD** switches to pure black without the tab bar and keeps the screen on, and spoken cues play (if TTS is installed and enabled).
4. **Google Maps mode disclosure**
   - Switch **Ride** mode to **Google Maps** and tap **Allow notification access**.
   - *Should happen:* A prominent disclosure screen explains that only `com.google.android.apps.maps` is read on-device. Tapping **Agree and open Settings** opens Android's Notification Access settings; enable ClusterNav and return.
5. **First test at home: collect Google Maps turn icon pictures and name them**
   - In **Ride → Google Maps**, tap **Start Google Maps mode**.
   - Switch on **Capture Google Maps notifications** (off by default; saved locally under `noBackupFilesDir`).
   - Start a route in Google Maps (driving or walking/short trip around your area) so Google Maps posts active turn notifications with turn icons.
   - Return to **Ride → Google Maps** (or **Diagnostics** tab).
   - *Should happen:* Known phrasing/shapes appear as the parsed turn arrow, distance and road name on the phone (ETA is forwarded to the dashboard and omitted on the Google Maps mode phone screen); unknown turn pictures clear the dashboard rather than guessing and show up as thumbnails with sample title/text. Notifications are extracted only while Google Maps mode is active.
   - For each thumbnail labelled **Unknown icon**, tap **Name turn**, choose the matching manoeuvre (and roundabout exit **1–8** if applicable), then tap **Save**. The label takes effect immediately for Google Maps mode.
   - Dismissing Google Maps navigation clears the status immediately.
   - Tap **Share capture (.zip)** to export `capture.jsonl`, `icon-labels.json` and `icons/*.png` (remove any private road names from `capture.jsonl` before sending back).
6. **Offline maps download**
   - Open **Settings → Offline maps**, wait for the list (`in-ncr`, `in-uk`), and download a region on Wi-Fi.
   - Test **Stop** mid-download and **Resume** (checks Range resume and background `dataSync` foreground notification).
   - *Should happen:* Download completes, verifies SHA-256 and PMTiles header, unpacks routing tiles, runs the automatic routing self-check probe on every installed routing region on install, and displays the map with the `Offline map · © OpenStreetMap` credit pill. In Google Maps mode, Google Maps keeps its own turn notification while ClusterNav posts an ongoing status notification keeping the Bluetooth dashboard link open.

## Phase 2: Parked with your Bajaj Pulsar N250

1. **Enable Diagnostics tab**
   - Open **Ride → Settings → Show Diagnostics tab**.
2. **Bluetooth pairing and detection**
   - Turn on the N250 ignition. Open **Bike** tab and grant Bluetooth permissions. Scan and connect.
   - *Should happen:* Status reaches **Ready**; mono vs colour cluster is detected (`0910`/`0B10` only — `0510` alone stays mono).
3. **Parked bench arrow check**
   - Open **Diagnostics** and send left, right, straight, U-turn, roundabout exit tests and Clear.
   - *Should happen:* Each arrow appears cleanly on the LCD cluster; Clear removes the arrow immediately. Verify the **Bike check** 9-step wizard on **Bike**.
4. **Call-state pause check**
   - Have someone ring the phone while connected.
   - *Should happen:* Legacy 55-byte status heartbeats pause for the call (at least 15 seconds) without needing `READ_PHONE_STATE`.
5. **Google Maps parked check**
   - Start a short Google Maps route while parked.
   - *Should happen:* The first turn arrow appears on the N250 cluster; swiping Google Maps navigation away clears the cluster arrow within a second.
6. **Disconnect and parked bike**
   - Turn off ignition.
   - *Should happen:* Bike disconnects cleanly and saves the parked spot (when GPS fix is available).

## Phase 3: Short familiar road ride

1. **ClusterNav offline navigation**
   - Pick a short familiar destination inside a downloaded region. Compare route choice tags (**Fastest**, **Twistiest**, **Tolls**, **Highways**, **On this phone**), preview with **Rehearse**, then tap **Start ride**.
   - Lock the phone and place it in a mount or pocket.
   - *Should happen:* Ongoing Lock Screen notification updates with turns; voice cues play over Bluetooth intercom (with short wake chime after 3 s silence); N250 cluster blinks turns under 100 m and shows roundabout exits accurately.
2. **Reroute and Road blocked**
   - Intentionally miss one turn, then tap **Blocked → Block next 500 m** on a safe stretch (or from the Lock Screen action button).
   - *Should happen:* Cluster shows rerouting/clears cleanly until a fresh fix agrees; Valhalla calculates a new offline route avoiding the blocked stretch.
3. **GPS gap / tunnel check (if applicable)**
   - *Should happen:* Phone shows **Estimated, no GPS** in amber; the N250 dashboard and Lock Screen **never** show an estimated arrow.
4. **Optional features**
   - Test **Just ride**, opt-in **Record ride history** + **Share as a picture**, **Bike → Handlebar & dashboard buttons** learning mode, and (only if built with a relay host) **Group ride** with a second phone.
   - **Route styles & Round trips:** Open **Ride → Settings → Route style** (`Fast`, `Flowing`, `Twisty`, `Prefer paved`) and **Ride → Round trip**; confirm Valhalla 3.9.2 returns valid routes on an installed region.
   - **Route weather:** Enable **Ride → Settings → Route weather** while online with a planned route (disabled in Simulation mode and offline); confirm rounded Open-Meteo chips and attribution appear.
   - **Road alerts & Hazard packs:** Open **Ride → Settings → Road alerts → Hazard packs** and check import/toggle behaviour.
   - **Crash safety (local rehearsal only):** Open **Ride → Settings → Crash safety**, run the local rehearsal, confirm the countdown and alarm sound, and tap **I'm OK**. Never test crash detection on a real ride.
   - **Garage & Document Vault:** Open **Bike → Garage** to check service intervals/fuel logging and **Document Vault** to check biometric/device-credential lock, `FLAG_SECURE`, and RAM-only PDF rendering on API 30+.
   - **Android Auto (untested on a vehicle):** Test `ClusterNavCarAppService` with the Android Auto Desktop Head Unit (DHU) before any vehicle use; confirm disconnecting leaves the phone ride running.
   - **Optional Wear OS companion (untested on a watch):** Build with `-PwatchCompanion=true` (`:app:assembleDebug` + `:wear:assembleDebug`). The default `:app` build excludes Play Services completely.

## What to send back if anything misbehaves

- Phone model, Android version, and ClusterNav build commit.
- Which dashboard was connected (exact name shown on **Bike**).
- What you expected vs what appeared on the phone and cluster.
- Exported **Diagnostic log** (`Settings → Share diagnostic log` — contains no locations, road names or contacts).
- If testing Google Maps mode, the scrubbed `.zip` capture bundle (`capture.jsonl`, `icon-labels.json`, `icons/*.png`).
- For an unsupported dashboard, use **Bike → Report an unsupported dashboard** (read-only GATT scan; serial numbers stripped).
