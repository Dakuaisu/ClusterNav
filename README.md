<div align="center">

# ClusterNav

**Turn-by-turn navigation on the instrument cluster your motorcycle already has.**

An unofficial iPhone app that plans a route with Apple Maps, tracks the ride with its own guidance engine, and sends turn arrows, distance and arrival time to the 2026 Bajaj Pulsar N250's dashboard over Bluetooth Low Energy.

![Swift 6](https://img.shields.io/badge/Swift-6-F05138?logo=swift&logoColor=white)
![iOS 17+](https://img.shields.io/badge/iOS-17%2B-000000?logo=apple&logoColor=white)
![Xcode 26+](https://img.shields.io/badge/Xcode-26%2B-147EFB?logo=xcode&logoColor=white)
![Strict concurrency](https://img.shields.io/badge/concurrency-strict-2EA44F)
![Status](https://img.shields.io/badge/status-development%20build-orange)
[![Licence: non-commercial use only](https://img.shields.io/badge/licence-non--commercial-blue)](LICENSE.md)

<br>

<img src="docs/images/where-to.png" alt="Destination picker with search, Home and Work shortcuts" width="250">&nbsp;&nbsp;
<img src="docs/images/route-preview.png" alt="Route preview with the Start button and the Pre-Ride Ready panel" width="250">&nbsp;&nbsp;
<img src="docs/images/navigating.png" alt="Navigating screen with the next turn, distance and arrival time" width="250">

<sub>Simulator screenshots in simulation mode, with no bike connected.</sub>

</div>

---

> [!WARNING]
> **Development status.** This is a development build, not a road-validated release. Parked bench checks and the owner's ride feedback have shaped roundabout exits, spoken directions and dashboard updates, but they do not establish end-to-end navigation reliability. Don't rely on this build as your sole navigation aid. The [support matrix](docs/support-matrix.md) lists the evidence and limits feature by feature.

ClusterNav is not affiliated with or endorsed by Bajaj Auto, Suzuki, TVS, Royal Enfield, Kawasaki, Honda, Hero, MV Agusta or Apple.

## Contents

- [Features](#features)
- [How it works](#how-it-works)
- [Try it in the simulator](#try-it-in-the-simulator)
- [Install on an iPhone](#install-on-an-iphone)
- [Install without a Mac](#install-without-a-mac)
- [Using the app](#using-the-app)
- [Project layout](#project-layout)
- [Testing](#testing)
- [Current limits](#current-limits)
- [Documentation](#documentation)
- [Acknowledgements and licence](#acknowledgements-and-licence)

## Features

| | |
| --- | --- |
| **Dashboard guidance** | Turn arrows, distance to the turn, remaining distance and arrival time on the N250's existing cluster, sent as 48-byte frames over BLE. |
| **Other dashboards (experimental)** | Some Suzuki, TVS, Royal Enfield Tripper Pod, Kawasaki, Honda, Hero Xpulse 210 and MV Agusta dashboards. The packets follow published projects but have never been tried on a bike with this app. [Which models, and why others are missing](docs/protocol/provenance.md#other-dashboards-experimental). |
| **On-phone guidance engine** | Snaps GPS to the route, tracks progress, detects off-route riding, reroutes, and handles roundabout exits and arrival. |
| **Stale data is never shown as a direction** | One ride-health evaluator decides whether any surface may show a turn. A position older than 5 s or worse than 50 m pauses the arrows on the phone, the dashboard and the Lock Screen. In a short GPS gap the phone alone may show an estimate, marked as one. |
| **The turn after next** | When two turns come within 150 m of each other, the phone shows **Then** with the second one and says both together. |
| **Just ride** | No destination needed: live speed, time, distance, altitude, the map and your group, with an optional GPS recording. Distance, time and recording also show on the Lock Screen and in the Dynamic Island. |
| **Route choice** | Up to three Apple Maps alternatives from one request, selectable in a list or by tapping the line on the map, with avoid-tolls and avoid-highways options. |
| **Traffic delays** | The same check keeps the arrival time up to date with traffic on your own road, and says so once the way ahead has become five minutes slower. |
| **Road blocked** | One button finds a way round the next 500 m or 2 km, and every later route of the ride stays off that stretch. |
| **Sharp bends** | Shows a bend ahead when your speed would need a strong lean, and says the sharpest aloud. Only as good as the line on the map. |
| **Twisty routes** | A **Twistiest** tag when one route clearly is, and a button to look for one. |
| **Faster routes** | About every five minutes Apple Maps is asked whether another way is now quicker. If one saves enough time the phone says so and switches after about 30 seconds unless you tap **Cancel**. A setting makes it ask instead. |
| **Spoken directions** | Detailed or concise prompts in English or Spanish through the helmet, earphones or speaker, with repeat, and a hold when a headset disconnects. |
| **Left- and right-hand traffic** | Roundabouts and U-turns follow the side set by the iPhone's region, or the one you pick. |
| **Destinations from anywhere** | Search, Home and Work shortcuts, favourites and recents, a map long-press, coordinates or plus codes, pasted map links, the share extension, and Siri previews for Home, Work and favourites. |
| **Several stops per trip** | Up to eight stops, reordered or removed before the ride. Each leg ends at its stop; continuing calculates a fresh route from where the rider is. Fuel and rest stops along the route can be suggested, ranked by the minutes they add. |
| **GPX routes** | Import a GPX track and ride along its line in either direction. Turns are worked out from its shape; Apple Maps gives directions to the line when the rider is away from it, and it can be started without a connection. Shows the climb when the file has heights. Share a saved route with one tap. |
| **Riding without signal** | The routes of the current ride, later legs included, stay on the phone until it ends. Off the route with no signal, the phone points the way back and gets a new route as soon as it can. Recorded rides can be saved as routes and ridden with no connection. |
| **Parked bike** | Saves where the bike was when it disconnects, with walking directions back to it. |
| **Parked route rehearsal** | Step through every turn of the planned route before leaving and hear each cue through the selected headset. |
| **Ride plans** | Save a destination, its stops and the toll and highway choices together; the route is calculated fresh each time. Share a plan and a friend gets the same stops. |
| **Group rides** | See friends as arrows on the map with how far ahead or behind they are, send one-tap messages, share a route, mark a lead and a sweep, and set a meeting point. End-to-end encrypted, through [your own small relay](relay/README.md). |
| **Hot phone** | When iOS reports that the phone is overheating, map animation and Lock Screen updates are reduced until it cools down. |
| **Widgets** | When you left your bike, and one tap to Home, Work, your group or **Just ride**, on the Home Screen and Lock Screen. |
| **Live Activity** | The current turn on the Lock Screen and Dynamic Island on supported devices, with buttons for a blocked road and for skipping the next stop. |
| **Private by default** | Ride history, GPS recaps with GPX export, and ride recovery are each opt-in, stored on the phone only, and excluded from backups. The latest parked spot is saved by default on the phone only; turn it off or forget it on the Bike tab. A GPX export can leave out everything within 500 m of the start and end, with a preview of what will be shared. See the [privacy policy](docs/privacy.html). |
| **Parked bench tools** | A simulation mode, a step-by-step bike compatibility check, a manual checklist and a Bluetooth console for inspecting what the cluster actually does. |

## How it works

```mermaid
flowchart LR
    A["Apple Maps routes<br>Core Location fixes"] --> B["Platform adapters"]
    B --> C["RideCore<br>guidance engine"]
    C --> D["Session coordinator<br>and ride health"]
    D --> E["Frame encoder<br>and write scheduler"]
    E -- "Bluetooth LE" --> F["N250 instrument cluster"]
    D --> G["Turn card, voice,<br>Live Activity"]
```

| Layer | Design |
| --- | --- |
| [SwiftUI app and platform adapters](ClusterNav/) | MapKit supplies route candidates and Core Location supplies position samples. The adapters turn those results into plain Swift values that can also come from test doubles. A new route is prepared before it replaces the active one. |
| [RideCore](Packages/RideCore/) | A standalone Swift package snaps position to route geometry, tracks progress, detects off-route movement, and produces typed navigation snapshots. An injected clock supports repeatable fixture replay and stale-state tests. |
| [Cluster protocol](docs/protocol/) | RideCore encodes guidance and status frames and schedules writes. The CoreBluetooth adapter handles the physical link; the parked console and manual checklist let a tester compare write outcomes with what the cluster actually shows. |
| [Share extension](ClusterNavShare/) and [Live Activity](ClusterNavWidgets/) | The share extension imports destinations. The widget extension presents current guidance on supported Lock Screen and Dynamic Island surfaces. |

Live routing uses **MapKit's car profile**; MapKit has no motorcycle profile. The optional Google adapter is excluded from the default build; see [feasibility](docs/feasibility.md) and the [cost model](docs/cost-model.md).

## Try it in the simulator

Simulation needs no bike, API key or live route request. It demonstrates the app flow, not physical dashboard behaviour.

**Requirements:** macOS with Xcode 26 or later, an installed iOS simulator runtime, and [XcodeGen](https://github.com/yonaskolb/XcodeGen).

```sh
brew install xcodegen
xcodegen generate
open ClusterNav.xcodeproj
```

1. Select the **ClusterNav** scheme and an iPhone simulator, then run the app.
2. Open **Ride settings → Advanced** and enable **Simulation mode**.
3. On the Ride tab, tap **Coords**, enter `12.9716, 77.5946`, confirm the destination, then tap **Start**.
4. Watch the turn card and distance update on the synthetic route. Tap the red stop button and confirm **End ride** to return to the picker.

**Show Diagnostics tab**, in the same settings section, reveals the bench tools.

## Install on an iPhone

```sh
cp Config/Local.example.xcconfig Config/Local.xcconfig
```

Set `N250_DEVELOPMENT_TEAM` to your Xcode team ID and `N250_BUNDLE_ID` to a unique bundle identifier in that file, then run `xcodegen generate`, open the project, choose your iPhone and run. `Config/Local.xcconfig` is ignored by version control; never commit signing values or API keys.

The [setup guide](docs/setup.md) covers Xcode first-launch setup, Developer Mode, trusting the certificate, and the 7-day expiry of free Personal Team installs. For the first pairing, close the bike maker's own app, disconnect other phones, and use **Bike → Scan for bike** while parked.

## Install without a Mac

Every push to `main` builds an `.ipa` that nobody has signed. A sideloading tool signs it with your own Apple ID and installs it. You need an iPhone with iOS 17 or later and, at least the first time, a computer with Windows, macOS or, for SideStore, Linux.

1. Get the `.ipa`: from the [Releases page](https://github.com/Dakuaisu/ClusterNav/releases) when there is a release. Otherwise sign in to GitHub, open the newest green run of [Unsigned IPA](https://github.com/Dakuaisu/ClusterNav/actions/workflows/build-unsigned-ipa.yml), download one of the **ClusterNav-unsigned** files at the bottom and unzip it. Those are kept for 14 days.
2. Install it with [SideStore](https://docs.sidestore.io/docs/installation/prerequisites), [AltStore Classic](https://faq.altstore.io) or [Sideloadly](https://sideloadly.io). If the tool asks about app extensions, keep them: they are the widgets, the Lock Screen directions and the Share sheet entry.
3. On the iPhone, turn on **Settings → Privacy & Security → Developer Mode**, and trust your Apple ID under **Settings → General → VPN & Device Management** if iOS asks for it.

With a free Apple ID, Apple lets the app run for **7 days** before the tool has to refresh it, allows three such apps at a time, and ten app IDs a week, of which ClusterNav uses three. Refresh it before a long ride.

- **Group rides don't work** in these builds, because everyone would need [the same relay](relay/README.md) built in.
- The tools rename the storage that the app shares with its widgets. The app looks for the new name, but this has **not been tried on a phone yet**; if it fails, the widgets show no parked bike and no Home or Work button. Everything else works without it.
- The SHA-256 of the `.ipa` should match the `.sha256` file beside it: `certutil -hashfile <file> SHA256` on Windows, `sha256sum` on Linux, `shasum -a 256` on a Mac.

## Using the app

- **Pre-Ride Ready.** While parked, check **Route**, **Position**, **Bike** and **Helmet audio** in the route preview. **Start** checks your current position in live mode. Bike connection and spoken directions do not block starting.
- **Route alternatives.** In a live preview, the routes are drawn on the map behind the panel. Pick one in the list, or tap its line or time-and-distance label, then tap **Start**.
- **Faster routes.** Offered when at least ten minutes are left and it saves two minutes or more (up to five on long rides), early enough to take the turn. Without a tap the ride switches to it after about 30 seconds, or sooner when the turn-off is near, but not while GPS is lost. After **Cancel**, nothing is offered for a quarter of an hour. Turn off **Ride settings → Switch unless I cancel** to change only when you tap **Switch**; an unanswered offer then goes away after a minute. It needs a connection, doesn't apply to GPX routes, and can be turned off altogether with **Look for faster routes**. Not yet tried on the road.
- **Traffic.** The 5-minute check compares only the road still ahead, so a break doesn't count as a delay, and a jam that grows slowly does. Nothing is said when Apple's answers don't include the road you are on. Turn it off with **Warn about traffic delays**. It doesn't apply to GPX routes.
- **Missed turns.** Above 20 km/h a new route that carries on is preferred to one that turns you round, if it takes less than two minutes longer.
- **Road blocked.** Tap the no-entry button while riding and choose how much to avoid. Crossing the road at a junction is still allowed. If every route uses it, places on either side are tried, up to 2.5 km away; if that fails too, you are told and the route stays. On a divided road there is often no way round until you turn back. The same button has **The road is open again**. On a GPX route you rejoin the line past the blocked part. Not yet tried on the road.
- **Sharp bends.** Based on your speed and the bend's radius, early enough to brake gently; spoken at most every 20 seconds. Bends the map doesn't show are missed, so no warning doesn't mean the road is clear. Turn it off in **Ride settings**.
- **Twisty routes.** **Look for a twistier route** in the preview asks once more without highways, up to 60% longer than the quickest. If you start a slower route on purpose, a faster one is only offered when it saves at least two minutes more than you gave up. A missed turn still leads to the quickest route.
- **Shorter order of stops.** With two or more stops, **Find a shorter order** compares your order with the shortest one by road and shows the saving; nothing changes until you tap **Use this order**.
- **Voice.** The best English voice installed is used, a woman's where there is one, or a Spanish one when the iPhone's language is Spanish. Directions are spoken in the voice's own language; the screens and Siri's answers are in English only. **Ride settings → Voice** lists the others and plays a sample. Apps can't download voices: get an Enhanced or Premium one in the iPhone's Settings under **Accessibility → Spoken Content → Voices**. A short chime wakes a headset that has been quiet for a few seconds; turn it off with **Chime before directions**.
- **Driving side.** Decides which way round roundabouts go and the side of U-turns. **Auto** follows the region set in the iPhone's settings, not where you are, so choose a side under **Ride settings → Driving side** when you ride in a country that drives on the other one. A change also applies to the ride in progress.
- **Map zoom.** On a ride the map is closer in slow streets and before a turn, and further away with more road ahead when fast. Moving the map stops it until you tap the arrow button. Turn it off with **Zoom the map with speed**.
- **Cockpit.** While riding, tap the gauge button for a black, high-contrast view of the next turn; tap the map button to go back. The screen stays awake while riding unless Energy saving is on.
- **Siri.** "Ride home in ClusterNav" or "Ride to" Home, Work or a favourite finds the fastest route and starts. "Ride somewhere in ClusterNav" asks where to and only shows the route, because a name can be misheard or match another place. "Just ride", "Road blocked", "Find fuel", "End ride", "Ride status", "Skip the next stop" and "Message my group" work too, each followed by "in ClusterNav". The ones for use during a ride answer without opening the app. iOS allows ten such phrases for one app; previewing a route and finding the parked bike are still there as actions in the Shortcuts app. Not yet tried with a headset on the road.
- **Lock Screen buttons.** During a ride the Live Activity has a no-entry button for a blocked road (the next 500 m) and, with a stop ahead, one to skip it. The answer is spoken. iOS ignores these buttons on a locked phone until Face ID or the passcode has unlocked it; Siri's "Road blocked" and "Skip the next stop" don't need that. Not yet tried on a phone.
- **Rehearse the route.** In the route preview, open **Rehearse this route** to step through each turn and tap **Hear it**. The cue plays on the audio output in use, so it also checks the headset.
- **Just ride.** Tap **Just ride** on the Ride tab. The dashboard shows no arrows. If recording is off you are asked about it first; afterwards the ride opens in History. If the app is closed during one, what was recorded is kept as an incomplete track, but the ride can't be resumed.
- **Places without a name.** Hold a finger on the map to pick any point; its name is looked up when there is a connection. With a route open, holding offers **Add as a stop** or **Ride here instead**. It does nothing during a ride.
- **Stops on the way.** Add stops when confirming a destination or with **Add stops** in a live preview. A stop added during a ride comes next. **Fuel, food or rest on the way** suggests places from Apple Maps, least added time first; during a ride, **Fuel, food or rest ahead** in the ride details does the same for the next 30 km. Not yet tried against live Apple Maps results.
- **GPX routes.** Tap **Import a GPX file** on the Ride tab, or open a `.gpx` file from Files. Tap the saved route to preview it; if you are away from its beginning, **Join at the nearest point** skips the part before you; its menu has **Ride it in reverse**, **Rename** and **Remove**. The share button beside it sends the whole line as a GPX file; the menu can leave out everything within 500 m of either end, for routes that begin at home. At the end of the route, **Ride back the same way** previews it in reverse. Pins in the file within 2 km of the route, such as passes, viewpoints and fuel stops, show on the map and are listed in the preview; import older files again to get them. Files with only a few points far apart are refused because they don't show which roads to take. There are no road names. Without a connection, start anyway: the phone shows how far away the route is and in which direction, and turns begin when you reach it. Not yet tried on the road.
- **Riding without signal.** Start with signal: with stops, the later legs are then calculated ahead, so **Continue** works at a stop without any. A new Apple Maps destination always needs a connection. For places you ride to often, open a recorded ride in **History** and tap **Save as a route to ride again**, with or without its first and last 500 m; if no route can be found to a place, your own routes that lead there are offered. Turn on **Offer to resume interrupted rides** to also carry on after the app was closed with no signal. The map picture itself may be blank where it wasn't loaded before; Apple's terms don't allow an app to download it in advance. Not yet tried on the road.
- **Gaps in GPS.** In a tunnel or underpass the phone estimates the distance to the next turn from your last speed, for up to about a minute, or three with no turn near. It is marked **Estimated, no GPS**, gives one early warning and never says "now". The dashboard and Lock Screen pause as before, because they can't show that a distance is a guess. Slow traffic makes the estimate run ahead of you. Not yet tried on the road.
- **Group ride.** [Set up the relay](relay/README.md) once. Then tap the people button on the map, enter your name, and start a group; friends scan the QR code or open the link, and everyone needs ClusterNav built with the same relay. Coloured arrows at the edge of the map point to friends outside it. Everyone with the link sees your live position until you leave, end your ride, or 12 hours pass. Needs mobile data, and is not a way to call emergency services.
- **Group routes and roles.** **Share my route with the group** offers your destination and stops (not GPX lines); friends tap **Follow** to use them. Pick Lead or Sweep under **My place**, and how far apart is worth a warning.
- **Parked bike.** The Bike tab shows the last saved spot. It is saved when the bike disconnects during a ride or with the app open. A link lost on the move saves where you next stop, and a spot you saved yourself at the same stop is kept; use **Save where it's parked** otherwise.
- **Other dashboards.** Scan on the Bike tab as usual; the kind of dashboard is shown and marked experimental. A Tripper Pod shows a six-digit code the first time, which you type in. A TVS needs its model picked first. For a Honda, delete the phone pairing on its dashboard first; RoadSync has to be paired again to go back. A Hero keeps its last arrow if the phone stops. Run **Check this bike** while parked. If your bike isn't known, **My dashboard isn't supported** reads its list of Bluetooth services, without sending anything, into a report you can share.
- **Favourites.** Use the menu beside a favourite to rename or remove it, or to set it as Home or Work.
- **Ride plans.** In the route preview, tap **Save as a ride plan**. Plans appear on the Ride tab; using one sets Avoid tolls and Avoid highways to the plan's choices and asks for a fresh route. The share button sends the places and choices as a file. A friend opens it in ClusterNav and finds it in their own plans; other apps see its places as a GPX route.
- **History.** On the **History** tab, tap the gear to open **History settings** and turn on **Keep ride history** or **Record GPS tracks** before a new ride. Both are off by default and work independently. A ride ended within a minute is not kept. One list groups rides by day, newest first, whether a ride has a summary, a track or both.
- **Finding rides.** Search History by destination or date, or show only routes, group rides or free rides. **All time** adds up everything since this was introduced, including rides whose summaries have been removed because of their age. Destinations are kept by name; turn off **Remember destinations** in History settings to leave them out and remove those saved.
- **Ride details.** Open a ride with a track and tap **Export GPX** to preview and share it. The default preview hides at least 500 m around each endpoint, with a wider trim for uncertain GPS fixes. Deleting a track doesn't delete exported copies.
- **Ride picture.** In a ride with a track, **Share as a picture** makes an image with the date, totals and the shape of the route. It leaves out the start and end unless you say otherwise, and has no map or place names.
- **Diagnostic log.** If something goes wrong on a ride, **Ride settings → Share diagnostic log** saves the app's recent events as a text file, without locations, road names or people. Share it before closing the app.
- **Deletion and retention.** Delete summaries and tracks separately. Summaries contain no positions, only the name of the destination unless that is turned off, and are kept for up to 30 days, with a maximum of 100 rides. Tracks have a separate cap of 100 recordings and 20,000 points per recording.

## Project layout

```text
ClusterNav/            SwiftUI app: screens, app model, MapKit and CoreBluetooth adapters, persistence
ClusterNavShare/       Share extension that imports destinations from other apps
relay/                 Cloudflare Worker that passes encrypted group ride messages
ClusterNavWidgets/     Live Activity for the Lock Screen and Dynamic Island
Shared/                Types shared between the app and its extensions
Packages/RideCore/     Standalone guidance engine, session logic and cluster protocol (no UIKit)
ClusterNavTests/       App unit tests on virtual time with scripted providers
ClusterNavUITests/     Simulator UI tests
docs/                  Setup, support matrix, troubleshooting, protocol provenance
scripts/               Test entry points and the protocol oracle
project.yml            XcodeGen project definition (the .xcodeproj is generated, not committed)
```

The project builds with Swift 6 and complete strict-concurrency checking. RideCore targets macOS 14 and iOS 17, so its tests run without a simulator.

## Testing

```sh
scripts/test.sh core   # RideCore package tests; works with Command Line Tools alone
scripts/test.sh app    # app unit tests and UI tests on an iPhone simulator
scripts/test.sh smoke  # one short simulator flow; reports a runner failure separately from an app failure
scripts/test.sh all
```

| Suite | Covers |
| --- | --- |
| RideCore (335 tests) | Frame encoding against golden vectors from the upstream protocol, write scheduling, route matching, rerouting, roundabouts, ride health, and deterministic replays of route fixtures. |
| App unit tests (396 tests) | The app model on virtual time: route transactions, stops, recovery, history, GPS recaps, voice, and the Apple provider adapter with scripted locations and directions. |
| Smoke test | One independent flow: enter a destination, check the pin, start a simulated ride, see a turn, end the ride. |
| UI tests | Destination entry, confirmation, start and stop in simulation mode, settings, the bench tools and the Pre-Ride Ready panel. |

Neither suite validates road safety or physical-cluster compatibility. Four UI tests currently fail; the [support matrix](docs/support-matrix.md#software-checks-and-open-device-questions) says which.

## Current limits

- Locked-screen and background operation on a physical device remain unverified. Declared background modes and simulator behaviour are not proof of reliability on the road.
- Road reliability is not validated and six-hour endurance has not been verified. Do bike checks while parked.
- Cluster timeout after disconnection remains unverified on the N250. The phone's battery is shown on one-colour Bajaj dashboards only; the signal bars beside it are always four, because iOS doesn't tell apps the signal strength.
- A bike that goes out of reach is reconnected by iOS when it is back in range, until you tap **Bike → Disconnect**. After about 100 failed connections in a row the app gives up until you open it again, start a ride or tap **Connect**.
- Real helmet or earphone voice output and sharing from another app's Share sheet still need device testing.
- ETA is Apple's route time scaled by remaining distance. It is refreshed about every five minutes when Apple's answers include the road you are on, but not on GPX routes or without a connection.
- Right-hand traffic is new and has been checked against real Apple Maps routes, but not ridden. With the wrong driving side set, roundabout exits can point the wrong way.
- Turns are read from Apple's instructions in English and Spanish. In any other phone language they are worked out from the shape of the route alone, which leaves out more of them.
- iOS does not let this app answer phone calls or read caller names.

## Documentation

| Document | What it covers |
| --- | --- |
| [Setup and device installation](docs/setup.md) | Xcode setup, simulator tests, signing and installing on an iPhone. |
| [Support matrix](docs/support-matrix.md) | What has been verified, how, and what is still open. |
| [Troubleshooting](docs/troubleshooting.md) | Build, test, pairing and dashboard problems, by symptom. |
| [Privacy policy](docs/privacy.html) | What stays on the phone, what leaves it and when. |
| [App Review notes](docs/app-review-notes.md) | How to try the app without a motorcycle, for App Store review. |
| [Protocol provenance](docs/protocol/provenance.md) | Where the cluster protocol encoders come from and how they are checked. |
| [Google feasibility](docs/feasibility.md) and [cost model](docs/cost-model.md) | Why the Google Navigation adapter is disabled. |

## Acknowledgements and licence

The cluster frame and status encoders in RideCore are a Swift port of [Ride Relay](https://github.com/manov-ik/ride-relay) by Mano K, used under the MIT licence. The packets for other dashboards follow several open projects; see [third-party notices](THIRD_PARTY_NOTICES.md).

[@K3rrs0nix](https://github.com/K3rrs0nix/ClusterNav) confirmed the phone status packet on a Pulsar N250 UG 2026, found the Swift 6.3 compiler crash, and showed in their fork that right-hand traffic, Spanish directions and an unsigned build were possible. The code here was written separately.

ClusterNav's own code and the app are under the [PolyForm Noncommercial License 1.0.0](LICENSE.md): you may use, change and share them for any non-commercial purpose, such as your own rides, hobby projects, study or research, as long as the licence and its copyright line stay with every copy. **Commercial use is not allowed**; [ask first](https://github.com/Dakuaisu/ClusterNav/issues). The parts that come from other projects keep their own licences.

The app was first published as N250 Ride. The `n250ride://` URL scheme, the bundle identifiers and the `N250_` build settings keep their original names so existing installs, links and local configuration continue to work.
