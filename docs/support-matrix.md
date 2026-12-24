# Support matrix: Apple MapKit build (last updated 2026-11-21)

## Parked N250 bench

The manual checklist for app **1.0 (1)** with the **`legacy55`** status profile records **52/52 items tried, not 52 passes**. These observations apply to the tested cluster and setup, not to other profiles or road use. Source: the owner's manual-checklist report; the exported report is **not stored in this repository**, so this table cannot be re-checked from the repository alone.

| Area | Observation and limit |
| --- | --- |
| iPhone Bluetooth and status | The iPhone connected to the N250 and sent test cues. Battery appeared; signal values 0, 2, and 4 worked in the test, but 7 did not. These were test values, not measurements of iPhone reception. |
| Basic navigation | Start, turns, U-turn, straight at **1.5 km**, metre and kilometre units, destination reached, and stop clearing were observed. Cluster timeout after disconnection remains unverified. |
| Close turn and ETA/ETD | The close-turn cue did **not** blink. The ETA/ETD toggle attempt showed **12.6 km only**; it did not demonstrate time switching. |
| GPS and rerouting probes | GPS status 3 also showed **NO GPS**. In a later parked test, solid icon 66 explicitly showed **REROUTING** and a circular bar, plus a bar on the RPM side. Live rerouting on the bike remains untested. The unlisted 77, 83, and 87 probes showed no direction. |
| Roundabouts and other icons | The checklist log records counterclockwise circulation for 78 and clockwise for 85. The export does not establish exact exit-angle calibration. Most listed arrows appeared as expected; 84 and 89 did not show the expected ferry indicators. |
| Calls | Synthetic incoming, number, and answered states were observed; the outgoing probe showed nothing. A real incoming call appeared, and accept/reject with the cluster's Mode button was observed. That is not evidence that the app can answer calls or access caller names. |
| Real vs. synthetic alerts | Real missed-call, SMS, and WhatsApp indicators worked. The latest synthetic alert attempts reported missing channels (0310 and 0410), so those attempts did not write. Earlier writes were acknowledged but no alert was observed on the display. A write acknowledgement alone does not prove display. |

## Earlier owner observations (2026-11-12 and 2026-11-13)

Kept as recorded at the time. Where the parked bench above differs, the bench is newer.

| Area | Status | Evidence |
| --- | --- | --- |
| Install on owner's iPhone | Installed 2026-11-12 (iPhone17,3, iOS 27.0.1, free Personal Team signing, expires after 7 days). First launch pending the owner trusting the developer certificate | task-progress.md |
| iPhone ↔ N250 Bluetooth link | **Unverified** (owner reports N160/NS200 work; not this N250, not from iPhone) | task 20 / task 9 |
| N250 status profile | **legacy55**: battery and signal bars shown (parked bench above; @K3rrs0nix reports the same on a Pulsar N250 UG 2026). Sent by default to one-colour Bajaj dashboards since 2026-12-24, with a switch on the Bike tab. Signal bars are a fixed placeholder (4) - iOS gives apps no signal strength | [provenance](protocol/provenance.md#phone-status-packet), OtherDashboardTests |
| Turn arrows on N250 (parked) | Owner-observed 2026-11-12: test arrows display correctly | task-09-15-procedures.md |
| Roundabout display | Owner bench 2026-11-12: value = angle on a fixed picture, 1/8 turn per step. Glyph 85 sweeps clockwise 1 sharp left → 7 sharp right; glyph 78 anticlockwise 1 right → 6 sharp left. Clockwise (India) roundabouts use 85. The shipping Apple build derives the exit from step text and geometry; unknown/undrawable directions clear the dashboard. Diagnostics samples to be confirmed on the bike | task-09-15-procedures.md |
| Stop frame clears N250 display; cluster timeout after disconnect | **Unverified** | task 9 |
| Live Apple guidance on the road | **Not yet ridden** - on-device route request, locked-screen location and real GPS untested | task 15/17 |
| Console bench results | Owner 2026-11-13: GPS flag 0 shows **NO GPS**; GPS flag 2 shows the arrow only; frame types 2 and 3 and the text field show nothing. Missed-call (0310), SMS and WhatsApp (0410) packets are acknowledged but **not displayed** | owner report 2026-11-13 |

## Other dashboards

| Dashboard | Status |
| --- | --- |
| Suzuki Ride Connect (Gixxer, V-Strom SX, Avenis, Access, Burgman; not the colour TFT ones) | **Experimental, never tried on a bike.** Packets compared with a published project |
| TVS Ntorq 125, Jupiter 125, Raider 125, Apache RTR 160 2V 2025 (not models that ask for TVS's own key) | **Experimental, never tried on a bike.** Packets compared with a published project |
| Royal Enfield Tripper Pod (not the Tripper Dash) | **Experimental, never tried on a bike.** Packets compared with a published project; pairing tested with a scripted Pod only |
| Kawasaki with Rideology turn-by-turn (Z900 2025+, Z1100, ZX-10R 2026) | **Experimental, never tried on a bike with this app.** Others report it on a Z900, one from an iPhone |
| Hero Xpulse 210 | **Experimental, never tried on a bike with this app.** Two riders report it working, a third bike shows no navigation even from Hero's app. Keeps its last arrow if the link stops. No roundabouts |
| Honda RoadSync (reported by others on ADV350 and PCX) | **Experimental, never tried on a bike with this app.** Replaces the RoadSync pairing. No roundabouts |
| MV Agusta | **Experimental, never tried on a bike with this app.** One other app reports it on a Brutale 800 |
| Bajaj colour dashboards (NS400Z and others) | Same packets as the N250 without blinking arrows and without the phone's battery; **not tried** |
| KTM and others | Not supported; see [provenance](protocol/provenance.md) |

## Software checks and open device questions

Unit tests, simulator runs, and route replays do not establish real-device background reliability or road safety.

Latest test run (2026-11-21): 179 core tests and 154 app unit tests passed, and the simulator smoke flow passed. The UI results that follow are from before the latest features and were not rerun. All 18 simulator UI tests passed, two of them (`testCustomStatusControlsEnableWithToggle`, `testSaveUseAndDeleteFavourite`) only on a rerun after a switch tap did not register; the live Apple route test was skipped.

| Area | Status | Evidence |
| --- | --- | --- |
| Packet encoding (TBT 48-byte, status 55/89-byte) | Verified against pinned Ride Relay encoder, byte-for-byte | 99 + 28 golden vectors, `scripts/test.sh core` |
| Session safety (stale/stop/reroute/reconnect clearing, old-route rejection) | Verified in unit tests on a virtual clock | RideCore tests |
| Route request limits / no autonomous provider retry / Bluetooth cannot request routes | Gate behavior tested in RideCore; the app regression that cycles a fake bike link during preview and navigation is compile-checked | RideCore tests, RouteTransactionTests |
| Plus-code and coordinate parsing | Verified against 420 Open Location Code reference vectors | RideCore tests |
| Diagnostics exclude keys, coordinates, road text | Verified with sentinel values | RideCore tests |
| iOS app build | Verified: simulator and generic-device (arm64, unsigned) builds succeed, Xcode 27.2, Swift 6 strict concurrency, no warnings in app code | task-11-14-app-tests.txt |
| Simulation UI flow (paste → confirm → start → stop, favourites, short-code rejection) | Covered by simulator UI tests; earlier screenshots small/large, light/dark, largest text size | [SimulationUITests](../ClusterNavUITests/SimulationUITests.swift), task-01-tests.xcresult, task-14-screens/ |
| Pre-Ride Ready | Route preview shows Route, Position, Bike, and Helmet audio. In live mode, Start checks current position; Bluetooth and spoken directions are informational, not start requirements. Not a road-readiness guarantee. | Ready panel simulator test passed |
| Google SDK adapter | Excluded from the current build (owner chose Apple MapKit 2026-11-12); code kept behind `canImport`, compiled and fixture-tested against SDK 11.3.0 before exclusion | task-11-14-app-tests.txt |
| Google eligibility (GATE-1) | **Open**: policy says commercial applications only | [Feasibility](feasibility.md) |
| Zero-spend boundary (GATE-2) | **Open**: no hard cap proven | [Cost model](cost-model.md) |
| Locked-screen background operation | **Unverified** - background modes declared (Bluetooth, location, audio) | task 15 |
| Road use / six-hour endurance | Owner ride feedback exists. Road reliability is not validated, and six-hour endurance has not been verified. | Owner feedback |
| Caller name on dashboard | The app cannot read real caller names. A synthetic caller label displayed in the parked test; real caller-name display is not confirmed. | Parked checklist and earlier owner observations |
| Apple MapKit routing | Live provider. Terms checked (DPLA §3.3.3(F)(iii) notice shown). **Car-profile** routes only (no motorcycle profile in MapKit) | task-19-apple-terms-and-api.md |
| Guidance engine (snapping, progress, off-route/reroute throttle, GPS gaps, arrival, ETA) | Verified in unit tests and by replaying 4 real Apple Maps Bengaluru routes at 10 m spacing: all reach arrival, no false reroutes (incl. a U-turn route) | task-19-real-route-check.txt |
| Maneuver classification from Apple steps | 45/45 maneuvers on 4 real routes classified (turns, keeps, U-turns, a roundabout with direction). Uses English instruction text: other phone languages fall back to geometry with stricter suppression | task-19-real-route-check.txt |
| ETA during ride | Apple's route time scaled by remaining distance; refreshed about every five minutes when Apple's answers include the road being ridden | GuidanceEngine |
| Place search (Apple Maps) | Verified live in simulator: "Orion Mall" → suggestions → resolved; Bengaluru landmarks checked on Mac (Cubbon Park, Orion Mall, Lalbagh, Bangalore Palace). Result shown on an Apple map (terms Att. 6 §2.4) | live-apple-route.xcresult |
| Alternative routes | Verified live: 3 Apple routes returned in ~2 s from one request; switching sends no request (unit-tested with spy) | live-apple-route.xcresult, AppModelProviderTests |
| Live guidance with moving location (simulator) | A simulated ride along an Apple route counted down from 210 m to 90 m and produced a close-turn frame below 100 m. This was frame generation, not observed cluster blinking. | ui-redesign-screens/6*, 7* |
| Custom status packet (Diagnostics) | Volume/battery/signal/raw-byte overrides encoded and sent (unit-tested); effect on N250 **not yet observed** | CustomStatusTests |
| Spoken directions | Planner unit-tested (stages ~1 km / 300 m / now, reroute, GPS lost, arrival); speech runs in simulator rides. Real helmet/earphone audio **not yet heard on device** | VoicePromptTests |
| Avoid tolls / highways | Passed to Apple Maps on first requests and reroutes; the adapter regression checks both flags at the directions-client boundary | AppleProviderAdapterTests |
| Live Activity (Lock Screen, Dynamic Island) | Simulator observation: compact island showed arrow and distance during a moving simulated ride. Physical-device background behavior remains open. | ui-redesign-screens/8-dynamic-island.png |
| Share → ClusterNav, paste link, `n250ride://` | Link parser tested on Apple/Google/WhatsApp/geo/plus-code forms; cross-process hand-off verified (test runner wrote, app opened confirmation). Real Share sheet from Google Maps **not yet tried on device**; Google short links expanded by following their redirect | MapLinkTests, SimulationUITests |
| Home / Work / recents | One-tap Home goes straight to route options; recents deduplicated within 75 m (tested) | SavedPlacesTests, AppModelProviderTests |
| Siri actions | Rides to Home, Work and favourites, which start by themselves; looked-up places, which only show the route; Just ride, road blocked, fuel, end ride, ride status, skip stop and group message. Unit-tested up to the app model; not tried with Siri on a phone. | SavedPlaceShortcutTests (app behavior, not Siri invocation) |
| Bluetooth console | Parked test tool. Console writes and display observations are separate pieces of evidence; see the bench results above. | Manual checklist and console observations |
| Dashboard uses Apple notifications (ANCS) | Owner: "Share System Notifications" is on for the bike in iOS Bluetooth settings | owner report 2026-11-12 |
| Incoming call stays on the dashboard | A real call appeared, then vanished within seconds: the app's 5 s status packet says "no call". Status packets pause while iOS reports a call (CallKit, state only) and for at least 15 s from the first ring; navigation, dashboard arrows and voice continue throughout. **Not yet re-tested on the bike** | owner report 2026-11-13 |
| Ride health (phone, Live Activity) | The app suppresses guidance when the last GPS measurement is at least 5 s old or its accuracy is worse than 50 m. Physical Lock Screen behavior remains unverified. | RideHealthTests, RouteTransactionTests, AppReplayTests |
| Long-straight guidance | A synthetic 4.2 km replay produced uninterrupted guidance through the transition to a turn. A separate replay reproduced and fixed an unnecessary reroute when a fix was close to the boundary of the route-matching window. Neither replay establishes the cause of the reported road blanking. | [CoreReplayTests](../Packages/RideCore/Tests/RideCoreTests/CoreReplayTests.swift) |
| Route changes are transactional | A route is prepared without touching the active one and committed only on Start or an accepted reroute; Start checks a current fix within 100 m of the route start; previews expire after 2 min; one calculation at a time with a 30 s limit | RouteTransactionTests, AppleProviderAdapterTests |
| Manual recalculate / cancel / retry | Implemented; a failed reroute keeps the old route, which guides again only on a fresh on-route fix. While an authorised recalculation runs and the rider is off the route, the dashboard is sent icon 66 (shown as **REROUTING** on the parked bench); a recalculation requested while on the route keeps the current turn. **Not observed live on the bike.** Not available in simulation (it never contacts Apple) | RouteTransactionTests |
| Write timeouts | An acknowledged write that times out stalls the link and forces a reconnect (clear first on the new link); late answers are credited to nothing; only the latest clear can be acknowledged | LinkTests, ClearDeliveryTests |
| Voice: styles, repeat, holds | Detailed/Concise, Repeat; directions keep speaking through phone calls. Other audio interruptions and a lost headset pause speech; a still-current turn cue can be spoken again when audio returns. **Real helmet/earphone behaviour not yet heard** | VoiceAdapterTests, VoicePolicyTests, VoiceCutoffTests |
| Bike check wizard | Parked, ordered checks with the rider's visual answers stored per bike and tied to calibration/status profile. **Not yet run on the N250** | BikeSetupTests, testBikeCheckWaitsForTheBikeAndTheRider |
| Gaps in GPS | Phone-only estimate of the next turn from the last speed on the route. Unit-tested; **not tried in a real tunnel** | GuidanceEstimateTests, EstimateTests |
| Tunnel, wrong exit and lost signal together | One scripted ride through the app and the real Apple provider, with fake positions, directions and network: estimate in the tunnel, no old turn after it, a new route and the group back when signal returns. **Not ridden** | AppReplayTests |
| Pins in GPX files | Up to 100 within 2 km of the route, on the map and in the preview. Tested with made-up files; **not tried with exports from other apps** | RouteLineTests, NextFeaturesTests |
| Just ride on the Lock Screen | Distance, a clock that runs by itself and whether it is recording; marked as out of date 3 minutes after the last update. **Not seen on a phone** | NextFeaturesTests |
| Just ride | Records and shows speed, time, distance and altitude without a route; nothing is sent to the dashboard. Unit-tested and seen on a Mac without GPS; **not ridden** | NextFeaturesTests |
| Turn after the next | Shown and spoken when it follows within 150 m; phone only | FollowingTurnTests |
| Hot phone | Reacts to iOS's own heat report (serious or critical); **not seen on a hot phone** | NextFeaturesTests |
| Lock Screen buttons | Road blocked and skip stop in the Live Activity and Dynamic Island. The actions are unit-tested and the Lock Screen layout was drawn on a Mac; **not tapped on a phone** | LockScreenActionTests |
| Sharing routes and plans | Written as GPX files and read back in tests; **not sent to another phone** | GPXExportTests, SharingTests |
| App Store | The app has a privacy manifest. **It has no icon yet and hasn't been submitted** | AppReviewTests |
| Widgets | Parked bike and quick ride. Shared storage is signed into the build; links are tested. **Not placed on a Home Screen or Lock Screen** | NextFeaturesTests |
| Ride picture, diagnostic log | Rendered and exported in tests; **sharing to another app not tried** | NextFeaturesTests, DiagnosticsTests |
| Riding without signal | Current and later legs held for the ride only and deleted when it ends (Apple Maps terms, Att. 6 §2.5); off-route guidance back to the line with automatic retries; recorded rides as routes. Tested with scripted directions and connections; **not tried with a real loss of signal** | OfflineRideTests, OfflineProviderTests |
| Reconnecting | Group connection: replaced within seconds of a network change, messages kept while offline (tested with a scripted relay). Bike: standing iOS connection request, **not verified with the N250** | GroupConnectionTests |
| Ride recovery | Opt-in; stores destination, stops, leg, preferences and the routes of the current ride. Entries expire after 24 h and are removed the next time the app checks for recovery. Resume needs a new fix after the tap, a new route (or the held one without signal) and Start | RecoveryFlowTests, RecoveryTests |
| Waiting destinations | Shares and links go to a local inbox (10 items, 7 days); during a ride they queue; add as stop or replace (transactional). The Share extension can hand off up to 10 pending shares via a named pasteboard, which is **not durable** | InboxFlowTests |
| Several stops per trip | Up to eight. Each leg ends at its stop (session ended, dashboard cleared); Continue calculates the next leg from where the rider is; skip and add are new routes committed only on success. Records with a single stop still load | StopFlowTests, ItineraryTests |
| GPX routes | Up to 30 imported lines, ridden either way. Turns and roundabouts come from the shape of the line, without road names; off the line, Apple Maps directions lead to a point ahead on it. The same is done across a break in the recording, once the rider leaves the straight line drawn over it. Tested with synthetic lines and scripted directions; **not tried with a real GPX file or on the road** Can be started offline: guidance begins where the rider meets the line (scripted test only). | RouteLineTests, SavedThingsTests, AppleProviderAdapterTests |
| Group rides | Up to 16 riders through the owner's Cloudflare relay, AES-GCM encrypted. Sharing starts on joining and stops on leaving, ending the ride or after 12 h. Three clients exchanged positions, notes and a meeting point through the relay running locally, and recovered when it was restarted. **Not deployed to Cloudflare, not tried between phones, on mobile data or with the phone locked** Destination and stops can be shared; warnings when apart need 15 s of separation. | GroupRideTests, GroupRideFlowTests, relay/test |
| Parked bike | Saves the latest position when the bike link is lost (on by default, phone only). Tested with a scripted link and position; **not verified on a phone, including in the background** A link lost at speed waits for the next stop. | SavedThingsTests |
| Ride summaries | The **History** tab groups rides in one list by day, newest first. Tap the gear to open **History settings** and use **Keep ride history** and **Record GPS tracks** to opt in independently for new rides. Summaries are stored locally without positions or place names and can be deleted independently of tracks. Summary limit: 100 rides, up to 30 days. | HistoryFlowTests, RideAccumulatorTests (summary storage) |
| GPS tracks | Separate local opt-in. Records only accepted GPS fixes, not the planned route. Gaps aren't connected and distance is estimated within segments. Tracks can be deleted without deleting summaries. Track limits: newest 100 recordings and 20,000 points per track. Hitting the point cap leaves an incomplete recording. Open a ride with a track and tap **Export GPX** in its details. GPX contains stored coordinates without added rounding, timestamps and horizontal accuracy. Exported copies survive local deletion. | RideTrackTests; physical-device background recording remains unverified |
| Energy saving / scheduling | Work is scheduled at real deadlines instead of every 200 ms (no wakes when idle); Energy saving reduces Lock Screen updates and map animation only. **No battery measurement yet** | RouteTransactionTests.idleAppSchedulesNoWakes |
| Roundabout exits (rework 2026-11-14) | Owner ride: exits announced as "slight left" for straight and left exits, and "Now" heard while already on large circles. Cause: Apple's roundabout step ends where the route leaves the ring, so the app measured along the ring. Now the ring is found in the route line, the exit angle is the heading change from the road in to the road out, Apple's "continue"/"turn left/right" wording wins, the exit number is spoken, and the countdown ends at the ring entry. Checked against 19 real Apple Maps roundabouts (Delhi, Chandigarh) and synthetic rings. **Not yet ridden** | RoundaboutTests |
| Voice cut off mid-instruction | Owner ride. Cause: turn prompts expired 5 s after the fix they were planned from (prompts take 2.5-7.4 s). Now a started prompt finishes unless GPS is lost, the route changes, a hold starts, the ride ends, or the next maneuver's prompt is ready (which replaces it) | VoiceCutoffTests |
| Destination import | A link is read only for the destination it states. Directions links use the stated destination (never the origin, a waypoint or the map centre) and are rejected when it is a name the app can't place; a search link's centre is not a place; a mistyped coordinate such as `112.9716, 77.5946` is rejected, not shortened | MapLinkTests |
| Final spoken cue | A turn cue that couldn't start (audio unavailable) or was cut by an interruption is spoken again when audio returns, worded for the current distance, if it is still the next maneuver. **Not heard on a device** | VoiceCutoffTests |
| Completed ride after a failed final write | The ride's ending is kept separately, so a relaunch shows it as completed with the last saved totals, not interrupted | ReviewRegressionTests |
| Roundabouts with wording the app can't read | With another phone language, a ring in the route line is recognised from its shape and its exit direction measured, where every exit used to become "turn left". A rounded corner is not treated as a ring. Synthetic rings only; **no real non-English route checked** | BoundaryReplayTests |
| Parked route rehearsal | Lists every maneuver of the previewed route with the cue the rider will hear and plays it on the selected output. Seen in the simulator with the synthetic route; **live routes and headset audio untested** | BoundaryReplayTests, AppleProviderAdapterTests |
| Fuel and rest stops along the route | Searches Apple Maps around up to four points inside the route, keeps the five places nearest the line (within 1.5 km) and ranks them by added travel time from Apple's estimates; choosing one plans the ride again through it. Model and ranking tested with a scripted finder; **the Apple Maps search, the estimates and the screen have not been run live** Also during a ride, for the next 30 km; on a saved line the detour time is an estimate from its distance. | StopSuggestionTests, BoundaryReplayTests |
| Privacy-preserving GPX export | Optional (on by default): uses accurate endpoint fixes and widens the 500 m trim for reported uncertainty. The preview and GPX use one snapshot of the track. **Export screen not seen with a real recap** | RideTrackTests |
| Ride plans | Destination, stops and toll/highway choices saved together (20 plans); using one sets those route choices and requests a fresh route. Seen in the simulator | RidePlanTests |
| Release gate | Eight parked checks on a real N250 (GPS stale, Bluetooth drop, phone lock, ride end; each recorded once for what the app reports and once for what the display shows) head the manual checklist and its report. **0/8 recorded** | ManualChecklistTests |
