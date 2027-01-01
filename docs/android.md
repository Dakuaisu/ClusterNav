# Android app: architecture and decisions

On 2026-12-29 it was decided to start Android with Google Maps notification reading. On 2026-12-30 it was decided to port the whole iPhone app to Android as a native Kotlin app in `android/` on the `android` branch, with Google Maps mode as one of two navigation sources alongside our own offline-capable navigation.

The full feature-by-feature scope is tracked in [android-parity.md](android-parity.md).

## SDK and architecture decisions

- **Minimum Android version: API 29 (Android 10).** Covers modern foreground service types (`connectedDevice`, `location`), system dark theme, hardware-backed Android Keystore RSA/AES, Jetpack Compose, Jetpack Glance, MapLibre Android, and `io.github.rallista:valhalla-mobile:0.6.6`, while remaining usable on older and budget phones commonly mounted on motorcycles.
- **Compile SDK: API 37.2; Target SDK: API 37 (Android 17).** The latest stable Jetpack Compose, AndroidX Core and OkHttp AARs require compiling against API 37.2 headers, and `targetSdk = 37` matches the `:app` and `:wear` Gradle builds.
- **Application ID: `com.clusternav.android`.** Retains the `n250ride://` URL scheme and `https://<relayHost>/join#<secret>` invitation links for interoperability with the iPhone app and browser client.
- **Three Gradle modules:**
  - `android/core`: pure Kotlin for the JVM with zero Android imports (counterpart of `Packages/RideCore`). Clocks and timers are injected so tests replay time deterministically.
  - `android/app`: Jetpack Compose with Material 3, coroutines and `Flow`, Bluetooth LE (`BluetoothGatt` + `BluetoothGattServer` for Tripper Pod), `LocationManager` GPS (no Google Play Services dependency), `TextToSpeech`, `NotificationListenerService`, MapLibre Android, Valhalla 3.9.2, WorkManager, Glance widgets, and OkHttp WebSocket for group rides.
  - `android/wear`: optional Wear OS companion app (gated by `-PwatchCompanion=true`; the default `:app` build excludes Play Services completely and has not been tried on a watch or on the road).
- **Shared assets and vectors without copying:**
  - `android/core` unit tests read `Packages/RideCore/Tests/RideCoreTests/Resources`, `relay/test/vectors` and `hud/vectors` directly in place.
  - `android/app` mounts `MapAssets/` directly into build-time assets via Gradle so `ride-light.json`, `ride-dark.json`, fonts and sprites stay in a single place.
- **No relay address or signing secrets in git:** `relayHost` is read from `android/local.properties` (ignored by git). Without it, group rides are hidden, matching the iPhone build.

## Two navigation sources behind one interface

Both sources implement `NavigationSource` and feed the same `SessionCoordinator` and `ClusterWritePump` safety gates:

1. **Google Maps mode.** A `NotificationListenerService` reads only active ongoing notifications posted by Google Maps (`com.google.android.apps.maps`).
   - **Documented and published formats used:** Android standard notification extras (`Notification.EXTRA_TITLE`, `EXTRA_TEXT`, `EXTRA_SUB_TEXT`, `EXTRA_BIG_TEXT`, `EXTRA_TITLE_BIG`, `EXTRA_SUMMARY_TEXT`, `EXTRA_TEXT_LINES`), Android 16 Live Updates / `Notification.ProgressStyle` (`shortCriticalText`, `FLAG_PROMOTED_ONGOING`, progress/tracker icon), `Notification.getLargeIcon()`, English turn/distance/ETA wording patterns, and bullet/middot-separated trip summary lines.
   - **Turn icon shape recognition (clean-room):** When Google Maps puts only the distance and road in text and shows the turn in `Notification.getLargeIcon()` (or `ProgressStyle.progressTrackerIcon`), ClusterNav normalises the icon to a 24×24 single-colour shape and compares it against its own geometric archetypes plus any icons the owner named on the phone. No external or AGPL icon tables (such as Gadgetbridge) are used. An unknown picture clears the dashboard rather than guessing an arrow.
   - **Freshness and clear rules (2-second polling):** Google Maps updates its notification only when the displayed text changes, so on long straights and at red lights the text stays still. While Google Maps mode is running, ClusterNav polls active notifications every two seconds and keeps an unchanged turn current on the dashboard. It clears the dashboard when: (1) the navigation notification is removed, (2) Notification Access is revoked or the listener disconnects, (3) the notification stays unchanged for three minutes (180 s), or (4) GPS position moves further than the shown distance (plus rounding margin and GPS accuracy) allows.
   - **Diagnostics capture & naming (off by default):** Because real Google Maps notifications vary across releases, Diagnostics and Google Maps mode include an opt-in switch (off by default) that saves notification extras and icon PNGs locally under `noBackupFilesDir/google-maps-capture/`. Owners can name captured icons right on the phone (taking effect immediately) and export a `.zip` containing `capture.jsonl`, `icon-labels.json` and `icons/*.png`.
2. **Our own navigation.** Uses MapLibre Android for rendering local `.pmtiles` packs and `io.github.rallista:valhalla-mobile:0.6.6` (Valhalla 3.9.2) for on-device motorcycle routing over loose `.gph` tiles downloaded from `https://dakuaisu.github.io/clusternav-maps/v1/catalog.json` (Delhi NCR and Uttarakhand). No paid service, API key, or public tile server is used. Outside downloaded regions, the app offers Google Maps mode or downloading a region. Places come from shared Google Maps links, `geo:` links, coordinates, Plus Codes, long-pressing the map, favourites, and Android's built-in `Geocoder` where the phone provides one.

## What cannot match the iPhone app

Because Apple Maps is unavailable on Android and this app uses no paid map/POI services:

- No live traffic delay warnings in our own navigation (use Google Maps mode for live traffic).
- No automatic 5-minute faster-route checks in our own navigation.
- No online POI search for fuel, food and rest stops ranked by added travel time.
- No online basemap tiles or routing outside downloaded offline map packs (the app offers Google Maps mode instead).
- Place search by name uses Android's `Geocoder` when present on the phone, which may require a network connection and varies by device vendor.
- Siri phrases become Android App Shortcuts, and Dynamic Island becomes an ongoing Lock Screen notification.

## What Google Play asks for

- Reading navigation notifications is a core purpose of Google Maps mode, and the listing says so clearly.
- A prominent disclosure and consent screen explains what is read and why before opening Android's Notification Access settings.
- Only notifications from Google Maps are inspected. Nothing from them is kept (unless the owner turns on the local diagnostics switch), sold, or sent anywhere except to the motorcycle dashboard.
- Foreground services declare `connectedDevice` and `location` types explicitly (`RideForegroundService`, passing only types whose runtime permissions are currently granted), plus `dataSync` via WorkManager's `SystemForegroundService` for long offline map and routing pack downloads (`PackDownloadWorker`).
- Debug builds default to single-ABI `arm64-v8a` (`-Pabi=arm64-v8a`; pass `-Pabi=all` or another ABI list for emulators) to keep test APKs compact; release bundles (`:app:bundleRelease`) stay multi-ABI (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`).
- Updated privacy policy ([privacy.html](privacy.html)), Data Safety answers, and Play listing text are in [google-play/README.md](google-play/README.md).

## Risks

- **Google Maps updates can change notification formatting.** Android's live/promoted notification templates and Google Maps releases can shift text between extras. The local diagnostics switch lets the owner capture real samples to add regression tests and update the parser quickly.
- **Languages.** Google Maps notifications are parsed in English first. Spoken voice in our own navigation supports English and Spanish, matching the iPhone app.
- **Phone-maker battery optimisations** can stop background services and cut Bluetooth links. The owner testing guide covers checking battery settings on the phone.
- **Google Play review** scrutinises `NotificationListenerService`, `connectedDevice` and `location` foreground services, and background location (requested only when enabling locked-phone parked-bike saving).
