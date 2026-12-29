# Android owner testing checklist

Everything in this Android port was built and unit-tested on a computer without a real Android phone or motorcycle attached. Work through these three phases in order, starting indoors.

## Phase 1: At home (no motorcycle needed)

1. **Install the app**
   - Plug in your Android phone (USB debugging on) and run:
     `adb install -r android/app/build/outputs/apk/debug/app-debug.apk`
   - *Should happen:* ClusterNav installs and opens to the 2-page onboarding screen.
2. **Onboarding and tabs**
   - Tap **Next** then **Get started**.
   - *Should happen:* Bottom bar shows **Ride**, **History** and **Bike**. **Diagnostics** stays hidden until enabled in Settings.
3. **Simulation demo**
   - On the **Ride** tab, tap **Run simulation demo**.
   - *Should happen:* Screen switches to dark active guidance, shows arrows, distances, speed, **Details → Open Cockpit HUD** switches to pure black, and spoken cues play (if TTS is installed and enabled).
4. **Google Maps mode disclosure**
   - Switch **Ride** mode to **Google Maps** and tap **Allow notification access**.
   - *Should happen:* A prominent disclosure screen explains that only `com.google.android.apps.maps` is read on-device. Agreeing opens Android's Notification Access settings.
5. **Google Maps live test (at home)**
   - Start navigation in Google Maps on the phone, return to ClusterNav's **Google Maps** tab, and optionally enable capture in **Settings → Show Diagnostics tab → Diagnostics**.
   - *Should happen:* ClusterNav displays the parsed turn arrow, distance, road name and ETA; dismissing Google Maps clears the status immediately.
   - *Send back:* If Google Maps phrasing fails to parse, send the exported JSONL notification capture (remove any private road names first).
6. **Offline maps download**
   - Open **Settings → Offline maps**, wait for the list (`in-ncr`, `in-uk`), and download a region on Wi-Fi.
   - Test **Stop** mid-download and **Resume** (checks Range resume).
   - *Should happen:* Download completes, verifies SHA-256 and PMTiles header, unpacks routing tiles, and displays the map with the `Offline map · © OpenStreetMap` credit pill.

## Phase 2: Parked with your Bajaj Pulsar N250

1. **Enable Diagnostics tab**
   - Open **Settings → Show Diagnostics tab**.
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
   - Test **Just ride**, opt-in **Record ride history** + **Share as a picture**, **Handlebar buttons** learning mode, and (only if built with a relay host) **Group ride** with a second phone.

## What to send back if anything misbehaves

- Phone model, Android version, and ClusterNav build commit.
- Which dashboard was connected (exact name shown on **Bike**).
- What you expected vs what appeared on the phone and cluster.
- Exported **Diagnostic log** (`Settings → Share diagnostic log` — contains no locations, road names or contacts).
- If testing Google Maps mode, the scrubbed JSONL capture file.
- For an unsupported dashboard, use **Bike → Report an unsupported dashboard** (read-only GATT scan; serial numbers stripped).
