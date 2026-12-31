# Google Play preparation notes

Draft submission notes for the Android build of ClusterNav (`com.clusternav.android`). This build is **not yet signed or published**. Smoke checks have been run on a **Samsung Galaxy Tab A9 (`SM-X115`, Android 16 / API 36, `arm64-v8a`)** with the `in-ncr` and `in-uk` offline packs, but **neither an Android phone nor a motorcycle** (no real dashboard, handlebar remote, or road ride) has been tried.

## Store listing (British English)

- **App name:** ClusterNav
- **Short description:** Turn-by-turn navigation for motorcycle dashboards. Offline maps or Google Maps.
- **Full description:**
  ClusterNav sends clean turn-by-turn directions from your Android phone to a compatible motorcycle dashboard over Bluetooth LE.

  Designed first for the Bajaj Pulsar N250 monochrome LCD cluster (the protocol was verified on iPhone; this Android build has been smoke-checked on a Samsung Galaxy Tab A9 tablet, and has not yet been tested on an Android phone or a real motorcycle). Experimental profiles are also included for Suzuki Ride Connect, TVS Ntorq/Jupiter/Raider, TVS Apache RTR 160 2V (2025), Royal Enfield Tripper Pod, Kawasaki Rideology BLE5, Hero Xpulse 210, Honda RoadSync, MV Agusta, and the project's Open HUD display. Experimental profiles are clearly labelled and have not all been tried on real motorcycles.

  Two ways to navigate:
  - **ClusterNav navigation:** Downloadable offline vector maps (Protomaps / OpenStreetMap) and on-device motorcycle routing (Valhalla). No paid map keys, no tracking, no accounts.
  - **Google Maps mode:** Opt-in Notification Access reads live navigation notifications from Google Maps (`com.google.android.apps.maps` only) **only while Google Maps mode is active**, recognises turn arrows locally, and forwards the turn arrow, distance, road name and ETA to the cluster (the Google Maps mode phone screen omits the ETA).

  Also includes English and Spanish spoken directions, route styles (Fast, Flowing, Twisty, Prefer paved), round trips, opt-in Open-Meteo route weather, sharp bend warnings, route rehearsal, GPX import and privacy-trimmed export, Free Ride mode, optional local ride history and GPS tracks, parked bike saver, handlebar remote bindings, encrypted group rides with hazard pins (when configured with a relay address), offline road hazard packs, non-automated crash detection rehearsal and emergency actions, Garage service/fuel logs, biometric-encrypted Document Vault, Android Auto navigation templates (pure AndroidX, untested on a vehicle), and an optional Wear OS companion built separately with `-PwatchCompanion=true` (default builds contain no Google Play Services).

  No accounts. No ads. No analytics. No tracking.

## Data safety form answers

- **Does your app collect or share any of the required user data types?** No data is collected or sold by the developer.
- **Is data encrypted in transit?** Yes (HTTPS for offline map catalogue/downloads and short-link expansion; WSS + end-to-end AES-256-GCM for optional group rides).
- **Can users request that data be deleted?** All data lives on the device and can be deleted inside the app or by uninstalling it.
- **Optional external traffic disclosures:**
  - Opening Offline Maps contacts GitHub to fetch the public region list and selected map/routing packs.
  - Expanding a shortened map link contacts Google or Apple with no cookies.
  - Optional Android `Geocoder` lookups use the phone's configured geocoding provider.
  - Optional route weather (off by default) sends route points rounded to two decimal places to Open-Meteo (`api.open-meteo.com`). No weather requests are sent offline or in Simulation mode.
  - Optional group rides connect to the build's configured Cloudflare relay (`RELAY_HOST`); payloads are end-to-end encrypted.
  - Optional Android Auto support uses pure AndroidX `androidx.car.app:1.8.0` (untested on a vehicle). Default `:app` builds contain zero Google Play Services SDK dependencies; Wear OS (`:wear` + `play-services-wearable`) is opt-in via `-PwatchCompanion=true` and untested on a watch.

## Sensitive permission justifications

### Foreground services (`connectedDevice`, `location`, `dataSync`)
- `RideForegroundService` (`connectedDevice`, `location`) keeps the Bluetooth LE link to the motorcycle dashboard and active GPS turn-by-turn guidance alive while the rider's phone is locked in a pocket or mounted on the handlebars. On Android 14+ (API 34+), the service computes its foreground service type bitmask dynamically from the permissions the rider has actually granted, and refuses to start without a permitted type. In ClusterNav navigation mode the ongoing notification shows live turns and Road blocked / Skip stop actions; in Google Maps mode it shows Google Maps mode status while Google Maps keeps its own turn notification.
- `PackDownloadWorker` via WorkManager `SystemForegroundService` (`dataSync`) keeps large offline map and routing pack downloads running cleanly in the background with Range resume and a progress notification.

### Notification Listener Service (`BIND_NOTIFICATION_LISTENER_SERVICE`)
Used exclusively when the rider chooses **Google Maps mode**. Before opening Android Settings, `NotificationAccessConsentScreen` presents a prominent in-app disclosure explaining that ClusterNav reads only `com.google.android.apps.maps` notifications on-device **only while Google Maps mode is active** (incoming posts are ignored without extracting content while stopped; removals are still tracked so a stopped turn isn't revived) to mirror turn arrows, distances, road names and ETAs onto the connected motorcycle dashboard (the Google Maps mode phone screen omits ETA), using clean-room 24×24 geometric shape matching plus any icon labels the owner assigns on the phone or imports from a `.json`/`.zip` turn-names file, and clears the dashboard whenever a notification is removed, cannot be parsed, stays unchanged for three minutes, or the rider moves past the shown turn. Notification text is never transmitted off the phone. Optional local diagnostic capture (saving `capture.jsonl`, turn-icon PNGs and owner-assigned labels under `noBackupFilesDir`, excluded from backups) is off by default; tapping **Delete capture & names** removes the capture entries, PNGs and saved turn labels together.

### Location (`ACCESS_FINE_LOCATION`, `ACCESS_BACKGROUND_LOCATION`)
- Fine location is used for active turn-by-turn navigation, Free Ride metrics, sharp bend warnings, optional local ride recording, Google Maps moved-past-turn checks, and optional group rides.
- Background location is requested only if the rider enables saving their parked bike location while the screen is locked; it records a single spot when the Bluetooth dashboard disconnects after stopping.

### Bluetooth (`BLUETOOTH_SCAN` with `neverForLocation`, `BLUETOOTH_CONNECT`)
Used strictly to discover and maintain the connection to the rider's motorcycle dashboard or Open HUD display.

## Reviewer walkthrough

1. Complete the 3-page onboarding walkthrough (bike overview, two navigation modes, permission explanation — no sign-in required).
2. On the **Ride** tab, switch between **ClusterNav** and **Google Maps** modes.
3. Without downloading a large map pack, tap **Run simulation demo** to exercise live turn arrows, voice prompts, Cockpit HUD and the Ride Health banner.
4. For **Google Maps mode**, tap **Allow notification access** to inspect the prominent disclosure screen before Android's Notification Access settings.
5. Open **Settings → Offline maps** to inspect the downloadable region catalogue (currently Delhi NCR and Uttarakhand), **Settings → Route style / Route weather / Road alerts / Crash safety** (local rehearsal only), **Bike → Garage** and **Document Vault**, and **Settings → Show Diagnostics tab** to unlock the parked bench arrow test screen, Bluetooth console, manual checklist (10 sections), and optional Google Maps notification capture and on-phone icon naming card.
