# Android parity checklist

Every feature of the iPhone app (`ClusterNav`, `RideCore`, `ClusterNavShare`, `ClusterNavWidgets` and `Shared`) mapped to its Android equivalent. This table defines what "the whole app" means for the Android port. Items that depend on Apple Maps and cannot match on Android are listed in the final section.

Status values: `Pending`, `In progress`, `Done (unit tested)`, `Done (build checked)`, `Not yet tried on phone`, `Not yet tried on bike`, `Differs (see notes)`.

## Protocol, link and dashboards

| Feature | Swift source | Android equivalent | Stage | Status |
| --- | --- | --- | --- | --- |
| Monotonic and wall clock abstraction | `Packages/RideCore/Sources/RideCore/Domain/Clock.swift` | `android/core/.../domain/Clock.kt` | 1 | Done (unit tested) |
| Hex formatting and parsing | `Packages/RideCore/Sources/RideCore/Protocol/HexBytes.swift` | `android/core/.../protocol/HexBytes.kt` | 1 | Done (unit tested) |
| Bajaj icons, manoeuvres, blink rule, roundabout calibration (`n250`) | `Packages/RideCore/Sources/RideCore/Protocol/ClusterIcon.swift` | `android/core/.../protocol/ClusterIcon.kt` | 1 | Done (unit tested) |
| Bajaj 48-byte TBT frame encoder and summary decoder (golden vectors) | `Packages/RideCore/Sources/RideCore/Protocol/TbtFrame.swift` | `android/core/.../protocol/TbtFrame.kt` | 1 | Done (unit tested) |
| Bajaj general status encoder (`legacy55`, `v2_89`), heartbeat, byte overrides | `Packages/RideCore/Sources/RideCore/Protocol/GeneralStatus.swift` | `android/core/.../protocol/GeneralStatus.kt` | 1 | Done (unit tested) |
| Bajaj phone alert/missed-call bench packets (`0310`, `0410`) | `Packages/RideCore/Sources/RideCore/Protocol/PhonePackets.swift` | `android/core/.../protocol/PhonePackets.kt` | 1 | Done (unit tested) |
| Bike link states, Bajaj GATT UUIDs, profile validation, reconnect policy | `Packages/RideCore/Sources/RideCore/Domain/BikeLink.swift` | `android/core/.../domain/BikeLink.kt` | 1 | Done (unit tested) |
| Navigation session/generation state machine | `Packages/RideCore/Sources/RideCore/Domain/Navigation.swift` | `android/core/.../domain/Navigation.kt` | 1 | Done (unit tested) |
| Epoch-based link lifecycle | `Packages/RideCore/Sources/RideCore/Link/BikeLinkLifecycle.swift` | `android/core/.../link/BikeLinkLifecycle.kt` | 1 | Done (unit tested) |
| Write pump (priority, atomic units, timeout stall, clear tracking, auto-retry) | `Packages/RideCore/Sources/RideCore/Link/ClusterWritePump.swift` | `android/core/.../link/ClusterWritePump.kt` | 1 | Done (unit tested) |
| Console vs pump write completion router | `Packages/RideCore/Sources/RideCore/Link/WriteCompletionRouter.kt` | `android/core/.../link/WriteCompletionRouter.kt` | 1 | Done (unit tested) |
| Session coordinator (freshness 5 s, resend, status cadence, diagnostic holds) | `Packages/RideCore/Sources/RideCore/Session/SessionCoordinator.swift` | `android/core/.../session/SessionCoordinator.kt` | 1, 3 | Done (unit tested) |
| Bluetooth LE scan, pair/bond, connect, GATT queue, scripted transport | `ClusterNav/Bluetooth/BikeLink.swift` | `android/app/.../ble/AndroidBleLink.kt`, `ScriptedBikeTransport.kt` | 1, 3 | Not yet tried on bike |
| Bench screen (parked test arrows, roundabout probe, recent frames) | `ClusterNav/Features/DiagnosticsView.swift` | `android/app/.../ui/diagnostics/DiagnosticsScreen.kt` | 1, 3 | Not yet tried on phone |
| Unified navigation source interface | Android architecture | `android/core/.../navigation/NavigationSource.kt` | 2 | Done (unit tested) |
| Google Maps notification listener (`com.google.android.apps.maps` only, clear on removal/unknown) | Android-only (`docs/android.md`) | `android/app/.../googlemaps/ClusterNotificationListener.kt`, `android/core/.../googlemaps/GoogleMapsNotificationParser.kt` | 2 | Not yet tried on phone |
| Opt-in notification capture diagnostics (off by default, local JSONL share) | Android-only (`docs/android-port-prompt.md`) | `android/core/.../diagnostics/NotificationCapture.kt`, Diagnostics toggle | 2 | Not yet tried on phone |
| Foreground service keeping BLE and guidance alive while locked | `Info.plist` background modes | `android/app/.../service/RideForegroundService.kt` | 2, 7 | Not yet tried on phone |
| Driver interface, profiles, experimental flags, TVS model selection | `Packages/RideCore/Sources/RideCore/Drivers/ClusterDriver.swift`, `ClusterSession.swift` | `android/core/.../drivers/ClusterDriver.kt`, `ClusterSession.kt` | 3 | Done (unit tested) |
| Suzuki Ride Connect driver (experimental, reject TFT `SC...`) | `Packages/RideCore/Sources/RideCore/Drivers/SuzukiDriver.swift` | `android/core/.../drivers/SuzukiDriver.kt` | 3 | Done (unit tested; not yet tried on bike) |
| TVS Ntorq / Jupiter / Raider driver (experimental, reject `IQUBE`, auth refusal) | `Packages/RideCore/Sources/RideCore/Drivers/NtorqDriver.swift` | `android/core/.../drivers/NtorqDriver.kt` | 3 | Done (unit tested; not yet tried on bike) |
| TVS Apache RTR 160 2V (2025) driver (experimental, XOR `0xEB`) | `Packages/RideCore/Sources/RideCore/Drivers/ApacheDriver.swift` | `android/core/.../drivers/ApacheDriver.kt` | 3 | Done (unit tested; not yet tried on bike) |
| Royal Enfield Tripper Pod driver and phone GATT server (experimental, 6-digit PIN) | `Packages/RideCore/Sources/RideCore/Drivers/TripperDriver.swift` | `android/core/.../drivers/TripperDriver.kt`, `android/app/.../ble/TripperGattServer.kt` | 3 | Not yet tried on bike |
| Kawasaki Rideology BLE5 driver and 10-query session (experimental) | `Packages/RideCore/Sources/RideCore/Drivers/KawasakiDriver.swift` | `android/core/.../drivers/KawasakiDriver.kt` | 3 | Done (unit tested; not yet tried on bike) |
| Hero Xpulse 210 driver and credit session (experimental, stale-arrow warning) | `Packages/RideCore/Sources/RideCore/Drivers/HeroDriver.swift` | `android/core/.../drivers/HeroDriver.kt` | 3 | Done (unit tested; not yet tried on bike) |
| Honda RoadSync driver, RSA-1024/AES-128 pairing, Keystore key, 6 buttons (experimental) | `Packages/RideCore/Sources/RideCore/Drivers/HondaDriver.swift` | `android/core/.../drivers/HondaDriver.kt`, `HondaKeyStore.kt` | 3 | Not yet tried on bike |
| MV Agusta driver (experimental) | `Packages/RideCore/Sources/RideCore/Drivers/MVAgustaDriver.swift` | `android/core/.../drivers/MVAgustaDriver.kt` | 3 | Done (unit tested; not yet tried on bike) |
| Open HUD driver, hello v1 check, arrows, fragmented road text, bend/help flags, buttons | `Packages/RideCore/Sources/RideCore/Drivers/OpenHUDDriver.swift` | `android/core/.../drivers/OpenHUDDriver.kt` | 3 | Done (unit tested; not yet tried on bike) |
| Bajaj mono vs colour cluster detection (`0910`/`0B10`; `0510` alone stays mono) | `ClusterNav/Bluetooth/BikeLink.swift` | `android/app/.../ble/AndroidBleLink.kt` | 3 | Not yet tried on bike |
| Phone status (battery, volume, network type bars, call-state pause >= 15 s) | `ClusterNav/Bluetooth/CallMonitor.swift` | `android/app/.../status/PhoneStatusProvider.kt` | 3 | Not yet tried on phone |
| Privacy-redacted diagnostic log (500 events, share/delete) | `Packages/RideCore/Sources/RideCore/Diagnostics/DiagnosticsLog.swift` | `android/core/.../diagnostics/DiagnosticsLog.kt` | 3 | Not yet tried on phone |
| Bike check 9-step wizard, capability report, post-ride 2-question road check | `ClusterNav/Features/BikeSetupView.swift`, `BikeSetupModel.swift` | `android/core/.../setup/BikeSetup.kt`, `android/app/.../ui/bike/BikeSetupScreen.kt` | 3 | Not yet tried on bike |
| Unsupported dashboard read-only GATT inspector (30 s scan, 20 s read, serial strip) | `ClusterNav/Features/DashboardReportView.swift`, `DashboardInspector.swift` | `android/core/.../setup/DashboardReport.kt`, `android/app/.../ui/bike/DashboardReportScreen.kt` | 3 | Not yet tried on phone |
| Bluetooth console (raw hex, firmware service blocklist, button watch, presets) | `ClusterNav/Features/BluetoothConsole.swift`, `BluetoothConsoleView.swift` | `android/core/.../setup/BluetoothConsoleModel.kt`, `android/app/.../ui/diagnostics/BluetoothConsoleScreen.kt` | 3 | Not yet tried on phone |
| Manual checklist (7 sections incl. 8-item release gate, exportable report) | `ClusterNav/Features/ManualChecklist.swift`, `ManualChecklistView.swift` | `android/core/.../setup/ManualChecklist.kt`, `android/app/.../ui/diagnostics/ManualChecklistScreen.kt` | 3 | Not yet tried on phone |
| Bike tab (hero status, scan list, experimental notes, TVS picker, Tripper PIN, Forget) | `ClusterNav/Features/BikeView.swift` | `android/app/.../ui/bike/BikeScreen.kt` | 1, 3 | Not yet tried on phone |

## Our own navigation, offline maps and guidance

| Feature | Swift source | Android equivalent | Stage | Status |
| --- | --- | --- | --- | --- |
| Pack catalogue, cells, Valhalla series check (`3.9`), PMTiles header, SHA-256 digest | `Packages/RideCore/Sources/RideCore/Packs/*` | `android/core/.../packs/*` | 4 | Done (unit tested) |
| Pure POSIX ustar `.tar` streaming unpacker (path traversal safe) | `Packages/RideCore/Sources/RideCore/Packs/TileArchive.swift` | `android/core/.../packs/TileArchive.kt` | 4 | Done (unit tested) |
| Offline pack store (atomic manifest, space check, single-build cutover, shared-tile removal, sweep) | `ClusterNav/Persistence/OfflinePackStore.swift`, `PackManifest.swift` | `android/app/.../packs/OfflinePackStore.kt`, `PackManifest.kt` | 4 | Done (unit tested; not yet tried on phone) |
| Pack downloader (background WorkManager, Range resume, GitHub expired-URL restart, Wi-Fi/Data Saver rules) | `ClusterNav/Navigation/PackDownloader.swift` | `android/app/.../packs/PackDownloader.kt` | 4 | Done (unit tested; not yet tried on phone) |
| Offline maps screen (region list, sizes, download/stop/update/remove, mobile data switch, OSM credit) | `ClusterNav/Features/OfflineMapsView.swift` | `android/app/.../ui/settings/OfflineMapsScreen.kt` | 4 | Not yet tried on phone |
| MapLibre offline map renderer (`MapAssets` styles, fonts, sprites, `pmtiles://file://`, OSM credit pill) | `ClusterNav/Navigation/OfflineMapView.swift`, `OfflineMapStyle.swift`, `OfflineMapScene.swift`, `OfflineMapController.kt` | `android/app/.../map/*` | 4 | Done (unit tested; not yet tried on phone) |
| Valhalla 3.9.2 on-device routing (`io.github.rallista:valhalla-mobile:0.6.6`, loose tiles, probe check) | `ClusterNav/Navigation/ValhallaEngine.swift`, `OnDeviceRouter.swift` | `android/app/.../navigation/ValhallaEngine.kt`, `OnDeviceRouter.kt` | 4 | Not yet tried on phone |
| Valhalla request builder (motorcycle profile, tolls/highways, heading, alternates <= 500 km, exclusions <= 50) | `ClusterNav/Navigation/OnDeviceRouteRequest.swift` | `android/core/.../routing/OnDeviceRouteRequest.kt` | 4 | Done (unit tested) |
| Valhalla response mapper (Polyline6, maneuver shift, roundabout merge, ASCII road filter, error codes) | `ClusterNav/Navigation/OnDeviceRouteMapper.swift` | `android/core/.../routing/OnDeviceRouteMapper.kt` | 4 | Done (unit tested) |
| Route preferences, request gate, blocked road, forward route, twistiness score | `Packages/RideCore/Sources/RideCore/Routing/*` | `android/core/.../routing/*` | 4 | Done (unit tested) |
| Driving side (Auto from locale region with 76 left-hand ISO codes, Left, Right) | `Packages/RideCore/Sources/RideCore/Guidance/DrivingSide.swift` | `android/core/.../guidance/DrivingSide.kt` | 4 | Done (unit tested) |
| Route polyline math and location admission (5 s max age, 50 m accuracy, clock skew guard) | `Packages/RideCore/Sources/RideCore/Guidance/RoutePolyline.swift`, `LocationAdmission.swift` | `android/core/.../guidance/RoutePolyline.kt`, `LocationAdmission.kt` | 4 | Done (unit tested) |
| Maneuver classifier, Spanish instructions and Spanish phrases | `Packages/RideCore/Sources/RideCore/Guidance/ManeuverClassifier.swift`, `SpanishInstruction.swift`, `SpanishPhrases.swift`, `SpeechLanguage.swift` | `android/core/.../guidance/*` | 4 | Done (unit tested) |
| Guidance engine (snapping, hairpins, off-route 3-fix/15 s reroute, roundabout entry/exit, arrival 25 m) | `Packages/RideCore/Sources/RideCore/Guidance/GuidanceEngine.swift` | `android/core/.../guidance/GuidanceEngine.kt` | 4 | Done (unit tested) |
| Following turn within 150 m ("Then ...") | `GuidanceEngine.swift` | `android/core/.../guidance/GuidanceEngine.kt`, HUD pill | 4 | Done (unit tested; not yet tried on phone) |
| Sharp bend warnings (0.3g/0.5g physics, hairpin detection, 20 s speech cooldown) | `Packages/RideCore/Sources/RideCore/Guidance/SharpBend.swift` | `android/core/.../guidance/SharpBend.kt` | 4 | Done (build checked; not yet tried on road) |
| GPS gap estimation (phone-only, "Estimated, no GPS", never on dashboard or Lock Screen) | `Packages/RideCore/Sources/RideCore/Guidance/GuidanceEstimate.swift` | `android/core/.../guidance/GuidanceEstimate.kt` | 4 | Done (build checked; not yet tried on road) |
| Speed-responsive follow camera with remote zoom bias | `Packages/RideCore/Sources/RideCore/Guidance/FollowCamera.swift` | `android/core/.../guidance/FollowCamera.kt` | 4 | Done (unit tested) |
| Ride health evaluator (priority order, direction eligibility) | `Packages/RideCore/Sources/RideCore/Session/RideHealth.swift` | `android/core/.../session/RideHealth.kt` | 4 | Done (unit tested) |
| Ride context and itinerary policy (up to 8 stops, add/skip/continue) | `Packages/RideCore/Sources/RideCore/Session/RideContext.swift`, `ItineraryPolicy.swift` | `android/core/.../session/RideContext.kt`, `ItineraryPolicy.kt` | 4 | Done (unit tested) |
| Opt-in interrupted ride recovery (24 h expiry, resume/discard) | `Packages/RideCore/Sources/RideCore/Session/RecoveryJournal.swift`, `ClusterNav/Persistence/RecoveryStore.swift` | `android/core/.../session/RecoveryJournal.kt`, `android/app/.../persistence/RecoveryStore.kt` | 4 | Done (unit tested; not yet tried on phone) |
| Simulation mode (~5-minute synthetic route) | `Packages/RideCore/Sources/RideCore/Navigation/FixtureNavigationSource.swift` | `android/core/.../navigation/FixtureNavigationSource.kt` | 4 | Not yet tried on phone |
| Route rehearsal (step-by-step preview and "Hear it") | `Packages/RideCore/Sources/RideCore/Guidance/RouteRehearsal.swift`, `ClusterNav/Features/RouteRehearsalView.swift` | `android/core/.../guidance/RouteRehearsal.kt`, `android/app/.../ui/ride/RouteRehearsalScreen.kt` | 4 | Not yet tried on phone |
| Voice planner and Android TTS (English/Spanish, Detailed/Concise, voice picker, wake chime, speaker fallback, interruption recovery) | `Packages/RideCore/Sources/RideCore/Guidance/VoicePromptPlanner.swift`, `ClusterNav/Navigation/VoiceGuide.swift`, `SpokenVoice.swift` | `android/core/.../guidance/VoicePromptPlanner.kt`, `android/app/.../voice/AndroidVoiceGuide.kt` | 4 | Done (unit tested; not yet tried on phone) |
| Persistent Ride screen, draggable planning panel, Pre-Ride Ready, route choices (up to 3, Twistiest, Avoid tolls/highways) | `ClusterNav/Features/RideView.swift`, `RidePanel.swift`, `MapTabView.swift` | `android/app/.../ui/ride/RideScreen.kt` | 4 | Not yet tried on phone |
| Active ride screen (always dark, turn banner, bend pill, metrics, 5 glove-sized buttons, road blocked 500 m/2 km/reopen, details sheet, at-stop view) | `ClusterNav/Features/ActiveRideView.swift`, `RideHealthView.swift` | `android/app/.../ui/ride/ActiveRideScreen.kt` | 4 | Not yet tried on phone |
| Full-screen pure-black Cockpit view | `ClusterNav/Features/ActiveRideView.swift` | `android/app/.../ui/ride/CockpitView.kt` | 4 | Not yet tried on phone |
| Android `LocationManager` GPS source (no Play Services dependency) | `ClusterNav/Navigation/PlatformClients.swift` | `android/app/.../location/AndroidLocationSource.kt` | 4 | Not yet tried on phone |
| Ride settings screen (voice, routes, offline maps, driving side, bends, zoom, energy saving, simulation, diagnostics tab, recovery, diagnostic log, licences, OSM credits) | `ClusterNav/Features/RideSettingsView.swift`, `VoicePickerView.swift`, `LicenceView.swift`, `MapCreditsView.swift` | `android/app/.../ui/settings/*` | 4 | Not yet tried on phone |

## Places, GPX, Free Ride, History, Parked Bike and Handlebar Buttons

| Feature | Swift source | Android equivalent | Stage | Status |
| --- | --- | --- | --- | --- |
| Coordinates, OLC Plus Codes (420 reference vectors), Favourites (25 m dedupe) | `Packages/RideCore/Sources/RideCore/Destinations/Destination.swift` | `android/core/.../destinations/Destination.kt` | 5 | Done (unit tested) |
| Map link parser (Google, Apple, WhatsApp, `geo:`, coords, Plus Codes, short-link detection) | `Packages/RideCore/Sources/RideCore/Destinations/MapLink.swift`, `SharedText.swift` | `android/core/.../destinations/MapLink.kt`, `SharedText.kt` | 5 | Done (unit tested) |
| Short link redirect expander (strict host allow-list, no cookies) | `ClusterNav/Navigation/PlaceSearch.swift` | `android/app/.../places/ShortLinkExpander.kt` | 5 | Not yet tried on phone |
| Place search and long-press reverse geocoding (Android `Geocoder` where available) | `ClusterNav/Navigation/PlaceSearch.swift` | `android/app/.../places/AndroidPlaceLookup.kt` | 5 | Not yet tried on phone |
| Home, Work, recent places (8 max, 75 m dedupe) | `Packages/RideCore/Sources/RideCore/Destinations/SavedPlaces.swift` | `android/core/.../destinations/SavedPlaces.kt`, `android/app/.../persistence/Stage5Stores.kt` | 5 | Done (unit tested) |
| Ride plans (up to 20, save/use/share/import) | `Packages/RideCore/Sources/RideCore/Destinations/RidePlan.swift` | `android/core/.../destinations/RidePlan.kt`, `android/app/.../persistence/Stage5Stores.kt` | 5 | Done (unit tested) |
| Destination confirmation sheet and Stops editor (up to 8, reorder, Held-Karp shorter order) | `ClusterNav/Features/DestinationView.swift`, `StopsEditor.swift`, `StopPlanner.swift` | `android/core/.../routing/StopPlanner.kt`, `android/app/.../ui/ride/DestinationAndStopsScreens.kt` | 5 | Done (unit tested; not yet tried on phone) |
| Waiting destinations inbox (10 items, 7 days, mid-ride queue add/replace) | `ClusterNav/Persistence/IncomingInbox.swift` | `android/app/.../persistence/Stage5Stores.kt` | 5 | Not yet tried on phone |
| GPX import, thinning, elevation profile, waypoints (100 within 2 km) | `Packages/RideCore/Sources/RideCore/Routing/GPXFile.swift`, `RouteWaypoint.swift` | `android/core/.../routing/GPXFile.kt`, `RouteWaypoint.kt` | 5 | Done (unit tested) |
| GPX route following (join, rejoin, gaps, reverse, offline start, geometry turns & rings) | `Packages/RideCore/Sources/RideCore/Routing/RouteLine.swift`, `ClusterNav/Persistence/RouteLibrary.swift` | `android/core/.../routing/RouteLine.kt`, `android/app/.../persistence/Stage5Stores.kt` | 5 | Done (unit tested) |
| GPX export and deterministic 500–750 m privacy endpoint trim | `Packages/RideCore/Sources/RideCore/Routing/GPXExport.swift` | `android/core/.../routing/GPXExport.kt` | 5 | Done (unit tested) |
| Just ride (free ride without destination: speed, time, distance, altitude, optional recording) | `ClusterNav/Features/FreeRideView.swift` | `android/app/.../ui/ride/FreeRideScreen.kt` | 5 | Not yet tried on phone |
| Ride history summaries (opt-in, >= 60 s, 30 d / 100 cap + Archive, Remember destinations) | `Packages/RideCore/Sources/RideCore/History/RideHistory.swift`, `ClusterNav/Persistence/RideHistoryStore.swift` | `android/core/.../history/RideHistory.kt`, `android/app/.../persistence/Stage5Stores.kt` | 5 | Done (unit tested; not yet tried on phone) |
| GPS tracks (separate opt-in, 100 tracks / 20 000 pts, segment gaps) | `ClusterNav/Persistence/RideTrackStore.swift` | `android/app/.../persistence/Stage5Stores.kt` | 5 | Not yet tried on phone |
| History tab, 30 d / All time metrics, search, filter pills, day grouping, recap detail | `ClusterNav/Features/RideRecapView.swift`, `RideRecapDetailView.swift`, `HistoryMetrics.swift` | `android/app/.../ui/history/HistoryScreen.kt` | 5 | Not yet tried on phone |
| Speed and elevation charts with scrubbing, multi-segment recap map | `ClusterNav/Features/RideRecapCharts.swift`, `RideRecapMap.swift` | `android/app/.../ui/history/HistoryScreen.kt` | 5 | Not yet tried on phone |
| Share as a picture (dark navy gradient PNG, glowing cyan route, privacy trim) | `ClusterNav/Features/RideRecapCardView.swift` | `android/app/.../ui/history/RideRecapCardRenderer.kt` | 5 | Not yet tried on phone |
| Save recorded ride as reusable route (with or without >= 500 m ends) | `ClusterNav/Features/RideRecapDetailView.swift` | `android/app/.../ui/history/HistoryScreen.kt` | 5 | Not yet tried on phone |
| Parked bike (auto-save on disconnect, stop wait > 3 m/s, manual save, walk-back intent, background opt-in) | `ClusterNav/Features/ParkedBikeSection.swift`, `ClusterNav/Persistence/ParkedBikeStore.swift` | `android/app/.../persistence/Stage5Stores.kt`, `android/app/.../ui/bike/ParkedBikeSection.kt` | 5 | Not yet tried on phone |
| Handlebar buttons (HID keyboard remotes + experimental dashboard buttons, recognizer, bindings, learning UI) | `Packages/RideCore/Sources/RideCore/Input/*`, `ClusterNav/Features/HandlebarButtonsView.swift`, `App/HandlebarCoordinator.swift` | `android/core/.../input/*`, `android/app/.../input/HandlebarCoordinator.kt`, `android/app/.../ui/settings/HandlebarButtonsScreen.kt` | 5 | Done (unit tested; not yet tried on hardware) |

## Group rides (protocol 2)

| Feature | Swift source | Android equivalent | Stage | Status |
| --- | --- | --- | --- | --- |
| Group invite, 16 B secret, base64url fragment, HKDF-SHA256 room and key | `Packages/RideCore/Sources/RideCore/Group/GroupInvite.swift` | `android/core/.../group/GroupInvite.kt` | 6 | Done (unit tested) |
| Group message v1 JSON codec, AES-256-GCM sealing, 2048 B cap, strict validation | `Packages/RideCore/Sources/RideCore/Group/GroupMessage.swift` | `android/core/.../group/GroupMessage.kt` | 6 | Done (unit tested) |
| Group roster (32 max, 25 s stale, 60 s stopped, notes/help dedupe & lifetime, LWW meet/plan, gap) | `Packages/RideCore/Sources/RideCore/Group/GroupRoster.swift` | `android/core/.../group/GroupRoster.kt` | 6 | Done (unit tested) |
| Relay protocol 2 frames (`relay <n>`, `got`, `keep`) | `Packages/RideCore/Sources/RideCore/Group/RelayFrame.swift` | `android/core/.../group/RelayFrame.kt` | 6 | Done (unit tested) |
| WebSocket transport (`wss://<relayHost>/v1/room/<room>`, backoff, network callback, 8192 B limit, hidden without `relayHost`) | `ClusterNav/Group/GroupTransport.swift` | `android/app/.../group/GroupTransport.kt` | 6 | Not yet tried on phone |
| Group ride controller (12 h lifetime, cadence 2/6/10 s, manual rejoin, Lead/Sweep separation alert, voice news) | `ClusterNav/Group/GroupRide.swift` | `android/app/.../group/GroupRideController.kt` | 6 | Not yet tried on phone |
| Group sheet, QR invite, 6 quick messages, meeting point, shared route follow, map friend/edge arrows | `ClusterNav/Features/GroupViews.swift`, `ClusterNav/Group/GroupMapLayer.swift` | `android/app/.../ui/group/GroupSheet.kt`, `OfflineMapView.kt` | 6 | Not yet tried on phone |

## Around the app

| Feature | Swift source | Android equivalent | Stage | Status |
| --- | --- | --- | --- | --- |
| Ongoing Lock Screen navigation notification (turn, arrival, bike status, Road blocked & Skip stop actions, Free Ride chronometer, paused when stale) | `ClusterNavWidgets/RideLiveActivityWidget.swift`, `Shared/RideActivityAttributes.swift`, `Shared/RideActionIntents.swift` | `android/app/.../service/RideNotificationBuilder.kt`, `RideActionReceiver.kt` | 7 | Not yet tried on phone |
| Home Screen widgets (Parked bike, Quick ride — privacy-minimal snapshot) | `ClusterNavWidgets/QuickWidgets.swift`, `Shared/WidgetSnapshot.swift` | `android/app/.../widgets/*` (Jetpack Glance) | 7 | Not yet tried on phone |
| App shortcuts (Home, Work, Just ride, Parked bike, Group ride) | Siri AppIntents | `android/app/src/main/res/xml/shortcuts.xml`, `MainActivity.kt` | 7 | Not yet tried on phone |
| Receiving shared places, `geo:`, `n250ride://`, group invites and `.gpx` files | `ClusterNavShare/ShareViewController.swift`, `Shared/ShareInbox.swift` | `MainActivity.kt` intent filters + `IncomingInbox` | 7 | Not yet tried on phone |
| Two-page onboarding walkthrough | `ClusterNav/Features/OnboardingView.swift` | `android/app/.../ui/onboarding/OnboardingScreen.kt` | 7 | Not yet tried on phone |
| TalkBack accessibility, large text scaling, reduce motion, dark theme, thermal energy saving | App-wide | Compose semantics, adaptive layouts, `RideTheme`, `PowerManager` thermal listener | 7 | Not yet tried on phone |

## Google Play readiness

| Feature | Swift source | Android equivalent | Stage | Status |
| --- | --- | --- | --- | --- |
| Prominent disclosure and consent screen before Notification Access settings | Android-only (`docs/android.md`) | `android/app/.../ui/googlemaps/NotificationAccessConsentScreen.kt` | 8 | Not yet tried on phone |
| Permission rationales (Location, Background Location, Bluetooth, Notifications) | `Info.plist` usage descriptions | In-app disclosure and rationale cards | 8 | Not yet tried on phone |
| Android backup exclusion rules matching iOS exclusions | `isExcludedFromBackup` | `res/xml/backup_rules.xml`, `res/xml/data_extraction_rules.xml` | 8 | Done (build checked) |
| Privacy policy covering both iPhone and Android | `docs/privacy.html` | Updated `docs/privacy.html` | 8 | Done |
| Play Store listing, Data Safety answers, FGS and Notification Listener justifications | `docs/app-store/README.md` | `docs/google-play/README.md` | 8 | Done |
| Third-party notices for Android dependencies | `THIRD_PARTY_NOTICES.md` | Updated `THIRD_PARTY_NOTICES.md` and in-app viewer | 8 | Done |
| Unsigned release bundle (`.aab`) with R8 rules | `build-unsigned-ipa.yml` | `android/app/build/outputs/bundle/release/app-release.aab` | 8 | Done (build checked) |
| Owner testing guide (home, parked bike, familiar road) | `docs/dashboard-validation.md` | `docs/android-testing.md` | 9 | Done |

## Differences because there is no Apple Maps on Android

| iPhone feature | Why it cannot match on Android | Android behaviour |
| --- | --- | --- |
| Online basemap and routing outside downloaded regions | Apple Maps/MapKit is iOS-only; Android avoids paid map keys and public tile servers | Offers **Google Maps mode** (reads Google Maps notifications) or downloading an offline region (currently Delhi NCR and Uttarakhand) |
| Live traffic delay warnings | Needs Apple Maps live traffic feeds | Unavailable in our own navigation; available in Google Maps itself when using Google Maps mode |
| Automatic 5-minute faster-route checks | Needs live traffic-aware re-routing | Unavailable in our own navigation; handled by Google Maps in Google Maps mode |
| Fuel, food and rest search along the route ranked by added travel time | Needs Apple Maps POI search and live ETA matrices | Not included without a paid POI service; riders can use Google Maps mode or add stops from places, favourites, coordinates or GPX waypoints |
| Place search autocomplete | Needs Apple Maps `MKLocalSearchCompleter` | Uses Android's built-in `Geocoder` where the phone provides one, plus pasted links, `geo:` URIs, coordinates, Plus Codes and long-press map selection |
| Siri voice phrases | iOS-only | Replaced by Android App Shortcuts (Home, Work, Just ride, Parked bike, Group ride) |
| Dynamic Island compact turn capsule | iOS hardware feature | Ongoing Lock Screen notification with public visibility and action buttons |
