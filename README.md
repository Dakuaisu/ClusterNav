<div align="center">

<img src="docs/images/icon.webp" alt="ClusterNav app icon" width="112">

# ClusterNav

**Turn-by-turn navigation on the dashboard your motorcycle already has.**

An unofficial iPhone app that finds a route with Apple Maps, guides you along it, and sends the turn arrow, distance and arrival time to your bike over Bluetooth.<br>Made for the 2026 Bajaj Pulsar N250, with experimental support for seven other makes.

[![Download the latest release](https://img.shields.io/github/v/release/Dakuaisu/ClusterNav?include_prereleases&style=for-the-badge&label=Download&labelColor=17357f&color=2e5ec4)](https://github.com/Dakuaisu/ClusterNav/releases) [![iOS 17 or later](https://img.shields.io/badge/iOS-17%2B-2e5ec4?style=for-the-badge&labelColor=17357f&logo=apple&logoColor=white)](#install) [![Swift 6](https://img.shields.io/badge/Swift-6-2e5ec4?style=for-the-badge&labelColor=17357f&logo=swift&logoColor=white)](#how-it-works) [![Licence: non-commercial use only](https://img.shields.io/badge/Licence-Non--commercial-2e5ec4?style=for-the-badge&labelColor=17357f)](LICENSE.md)

[Features](#features)&emsp;[Dashboards](#dashboards)&emsp;[Install](#install)&emsp;[User guide](docs/user-guide.md)&emsp;[How it works](#how-it-works)&emsp;[Limits](#limits)

<img src="docs/images/hero.webp" alt="Three ClusterNav screens: choosing between three routes to a lake, the map with the next turn in 110 m, and the black cockpit view with a large turn arrow" width="100%">

<sub>The app in the iPhone simulator, with sample places, rides and friends and a simulated bike connection.</sub>

</div>

> [!WARNING]
> **This is a development build, not a road-validated release.** Parked checks on the owner's bike and feedback from rides have shaped it, but they don't prove that it is reliable on the road. Don't rely on it as your only navigation. The [support matrix](docs/support-matrix.md) lists the evidence and limits feature by feature.

ClusterNav is not affiliated with or endorsed by Bajaj Auto, Suzuki, TVS, Royal Enfield, Kawasaki, Honda, Hero, MV Agusta or Apple.

## Features

### On the road

<p align="center">
<img src="docs/images/hairpin.webp" alt="Navigating screen with a yellow warning: hairpin left, 30 m" width="31%">&nbsp;
<img src="docs/images/group-ride.webp" alt="Map with three friends as coloured arrows and their distances ahead and behind" width="31%">&nbsp;
<img src="docs/images/lock-screen.webp" alt="Lock Screen with a card showing a left turn in 270 m, the arrival time and a road blocked button" width="31%">
</p>

- **Sharp bends, before you reach them.** The next bend shows in yellow when your speed would need a strong lean, and the sharpest are spoken. Only as good as the line on the map.
- **Friends on the same map.** See how far ahead or behind they are, send one-tap messages, share a route and set a meeting point. A friend without the app can join from a browser. End-to-end encrypted: the [small relay](relay/README.md) that passes it on can't read it.
- **The next turn on the Lock Screen.** The turn, the arrival time and the bike's connection, with a button for a blocked road. The turn is in the Dynamic Island too.

### Before and after the ride

<p align="center">
<img src="docs/images/where-to.webp" alt="Map with the Where to panel: search, Home, Work, Just ride and ride plans" width="31%">&nbsp;
<img src="docs/images/gpx-climb.webp" alt="Preview of a saved GPX route with its climb chart" width="31%">&nbsp;
<img src="docs/images/ride-recap.webp" alt="Ride recap with the ridden route on a map, distance, time and speeds" width="31%">
</p>

- **Any way you know the place.** Search, Home and Work, favourites, a long press on the map, coordinates, plus codes, links from other map apps, the Share sheet and Siri.
- **Your own GPX routes.** Ride a line in either direction, with its climb and the places along it. You can start one without a connection.
- **Your rides, if you record them.** Off until you turn it on, and kept on the phone. Shows the map with speed and elevation charts, and exports GPX or a picture to share.

### Also in the app

| Feature | What it does |
| --- | --- |
| **Guidance** | The app's own engine follows the route, finds a new one when you leave it, and handles roundabout exits for left- and right-hand traffic. A position 5 s old or older, or worse than 50 m, pauses the arrows everywhere. |
| **Voice** | Detailed, Concise or Essential directions in English or Spanish, with adjustable headset wake. |
| **Group alerts** | Mark hazards for friends in the app and opt into spoken arrivals. |
| **Road alerts** | Import local hazard data for mapped speed breakers. Camera warnings are off by default. |
| **Routes** | Up to three alternatives, Fast/Flowing/Twisty route styles, and options to avoid tolls and highways. On the ride it looks for faster routes, warns about traffic and finds a way round a blocked road. |
| **Round trips** | Find a route back to the start by distance and direction, worked out on the phone from a downloaded offline map; optionally keep it as a GPX route. Not yet tried on the road. |
| **Weather** | Optional forecasts along the route, off until enabled. Not yet tried on the road. |
| **CarPlay** | Optional interface requiring Apple's navigation entitlement and a matching profile. **Never run on a CarPlay screen.** |
| **Crash detection** | Optional experimental aid and local rehearsal; it sends nothing by itself, and group help is not emergency dispatch. **Never tried on a ride. Thresholds are estimates.** |
| **Apple Watch** | Optional companion build for turn cues and a crash-alert action. **Never run on a watch.** |
| **Stops** | Up to eight in a trip, with fuel, food and rest places ranked by the minutes they add. Save a trip as a plan and share it with a friend. |
| **No signal** | The routes of the current ride stay on the phone. In a GPS gap, directions pause everywhere until there is a good position again. Where an offline map is installed, the phone also finds new routes by itself and draws its own map. |
| **Handlebar buttons** | A Bluetooth keyboard-style remote repeats a direction, skips a stop, reports a blocked road, or re-centres and zooms the map, with the app open. |
| **Just ride** | No destination needed: speed, time, distance, altitude, the map and your group. |
| **Parked bike** | Saves where the bike was when it disconnected, with walking directions back to it. |
| **Garage and documents** | Track service and fuel (due dates start once you record a service), and keep sealed copies of documents on this phone. |
| **Widgets and Siri** | Start for home, work or a favourite from the Home Screen or by voice. |
| **Private by default** | Ride history, GPS tracks and ride recovery are opt-in, stay on the phone and are left out of backups. See the [privacy policy](docs/privacy.html). |

The [user guide](docs/user-guide.md) explains all of it, with what hasn't been tried on the road yet.

## Dashboards

**Tested on the bike:** the one-colour dashboard of the 2026 Bajaj Pulsar N250, checked while parked and with feedback from rides.

**Same messages, never tried:** Bajaj's colour dashboards (NS400Z and others). The app does not mark them, because they share the N250's profile.

**Experimental:** the dashboards below. The messages follow what others have published, and nobody has confirmed them with this app on a bike. [How each one was worked out, and why others are missing](docs/protocol/provenance.md#other-dashboards-experimental).

| Dashboard | Bikes |
| --- | --- |
| **Suzuki** Ride Connect | Gixxer, V-Strom SX, Avenis, Access and Burgman, but not the colour TFT ones |
| **TVS** SmartXonnect | Ntorq 125, Jupiter 125, Raider 125, Apache RTR 160 2V (2025) |
| **Royal Enfield** Tripper Pod | Those with the Pod, not the Tripper Dash |
| **Kawasaki** Rideology | Z900 (2025 or later), Z1100, ZX-10R (2026) |
| **Honda** RoadSync | Reported by others on the ADV350 and PCX |
| **Hero** | Xpulse 210 |
| **MV Agusta** | Reported by one other app on a Brutale 800 |

**A display you build yourself:** [Open HUD](hud/README.md) is this project's own small protocol for an ESP32 board with a round screen, with reference firmware. It connects in place of the bike's dashboard. **The firmware has been compiled and never run on a board.**

The phone's screen, voice and Lock Screen work with any bike, or none. Have one of these bikes, or one that isn't listed? [Tell us how it went](docs/dashboard-validation.md): the app makes both reports the form asks for.

## Install

ClusterNav isn't on the App Store. There are three ways to run it:

| Way | You need |
| --- | --- |
| [Install without a Mac](#install-without-a-mac) | An iPhone, a free Apple ID and a computer with Windows, macOS or Linux |
| [Build it with Xcode](#build-it-with-xcode) | An iPhone and a Mac with Xcode 26 or later |
| [Try it in the simulator](#try-it-in-the-simulator) | A Mac with Xcode 26 or later, and no iPhone |

### Install without a Mac

Every release has an `.ipa` that nobody has signed. A sideloading tool signs it with your own Apple ID and installs it. You need iOS 17 or later and, at least the first time, a computer with Windows, macOS or, for SideStore, Linux.

1. Download the `.ipa` from the [Releases page](https://github.com/Dakuaisu/ClusterNav/releases).
2. Install it with [SideStore](https://docs.sidestore.io/docs/installation/prerequisites), [AltStore Classic](https://faq.altstore.io) or [Sideloadly](https://sideloadly.io). If the tool asks about app extensions, keep them: they are the widgets, the Lock Screen directions and the Share sheet entry.
3. On the iPhone, turn on **Settings → Privacy & Security → Developer Mode**, and trust your Apple ID under **Settings → General → VPN & Device Management** if iOS asks for it.

With a free Apple ID, Apple lets the app run for **7 days** before the tool has to refresh it, allows three such apps at a time, and ten app IDs a week, of which ClusterNav uses three. Refresh it before a long ride.

<details>
<summary><b>Newer builds, checking the download, and what doesn't work</b></summary>

- **Newer builds.** Every push to `main` is built too. Sign in to GitHub, open the newest green run of [Unsigned IPA](https://github.com/Dakuaisu/ClusterNav/actions/workflows/build-unsigned-ipa.yml), download one of the **ClusterNav-unsigned** files at the bottom and unzip it. Those are kept for 14 days.
- **Checking the download.** The SHA-256 of the `.ipa` should match the `.sha256` file beside it: `certutil -hashfile <file> SHA256` on Windows, `sha256sum` on Linux, `shasum -a 256` on a Mac.
- **Group rides don't work in v1.0**, which has no [relay](relay/README.md) built in. Newer builds have it.
- **Widgets may show no parked bike** and no Home or Work button. The tools rename the storage that the app shares with its widgets. The app looks for the new name, but this has **not been tried on a phone yet**. Everything else works without it.

</details>

### Build it with Xcode

You need macOS with Xcode 26 or later, and [XcodeGen](https://github.com/yonaskolb/XcodeGen), which the first command installs.

```sh
brew install xcodegen
cp Config/Local.example.xcconfig Config/Local.xcconfig   # then set your team and bundle ID in it
xcodegen generate
open ClusterNav.xcodeproj
```

In `Config/Local.xcconfig`, set `N250_DEVELOPMENT_TEAM` to your Xcode team ID and `N250_BUNDLE_ID` to a unique bundle identifier. The file is ignored by version control; never commit signing values or API keys. A free Personal Team works, the widgets and the Share sheet included; the [setup guide](docs/setup.md) says what it registers. Then choose your iPhone in Xcode and run.

The [setup guide](docs/setup.md) covers the first launch of Xcode, Developer Mode, trusting the certificate, and the 7-day expiry of free installs.

### Try it in the simulator

No bike, iPhone or API key needed, and no route is requested. It shows how the app works, not what a dashboard does.

1. Generate and open the project as above; the `Local.xcconfig` step isn't needed. Xcode must have an iOS simulator installed.
2. Select the **ClusterNav** scheme and an iPhone simulator, then run the app.
3. Open **Ride settings → Advanced and diagnostics** and turn on **Simulation mode**.
4. On the Ride tab, tap **Coordinates**, enter `12.9716, 77.5946`, confirm the destination, then tap **Start**.
5. Watch the turn and its distance count down. Tap the red stop button and confirm **End ride** to go back.

**Diagnostics**, on the same page, has the bench tools.

## How it works

```mermaid
flowchart LR
    A["Apple Maps routes<br>Core Location fixes"] --> B["Platform adapters"]
    B --> C["RideCore<br>guidance engine"]
    C --> D["Session coordinator<br>and ride health"]
    D --> E["Frame encoder<br>and write scheduler"]
    E -- "Bluetooth LE" --> F["Bike dashboard"]
    D --> G["Turn card, voice,<br>Live Activity"]
```

Apple Maps supplies the routes and the iPhone its position. The guidance engine works out where you are on the route and what comes next. A single ride-health check then decides whether the phone, the Lock Screen or the dashboard may show a turn at all, so an old position never becomes a direction. On the N250, each update is a 48-byte Bluetooth message.

Routes use **Apple's car profile**, because MapKit has none for motorcycles. The optional Google adapter is left out of the default build; see [feasibility](docs/feasibility.md) and the [cost model](docs/cost-model.md).

<details>
<summary><b>What each part does</b></summary>

| Part | Design |
| --- | --- |
| [SwiftUI app and platform adapters](ClusterNav/) | MapKit supplies route candidates and Core Location supplies position samples. The adapters turn those results into plain Swift values that can also come from test doubles. A new route is prepared before it replaces the active one. |
| [RideCore](Packages/RideCore/) | A standalone Swift package snaps position to route geometry, tracks progress, detects off-route movement, and produces typed navigation snapshots. An injected clock supports repeatable fixture replay and stale-state tests. |
| [Dashboard protocols](docs/protocol/) | RideCore encodes guidance and status frames and schedules writes. The CoreBluetooth adapter handles the physical link; the parked console and manual checklist let a tester compare write outcomes with what the dashboard actually shows. |
| [Share extension](ClusterNavShare/) and [widgets](ClusterNavWidgets/) | The share extension imports destinations. The widget extension has the Home Screen widgets and the Live Activity on the Lock Screen and in the Dynamic Island. |

</details>

<details>
<summary><b>Project layout</b></summary>

```text
ClusterNav/            SwiftUI app: screens, app model, MapKit and CoreBluetooth adapters, persistence
ClusterNavShare/       Share extension that imports destinations from other apps
ClusterNavWidgets/     Widgets, and the Live Activity for the Lock Screen and Dynamic Island
Shared/                Types shared between the app and its extensions
Packages/RideCore/     Standalone guidance engine, session logic and dashboard protocols (no UIKit)
ClusterNavTests/       App unit tests on virtual time with scripted providers
ClusterNavUITests/     Simulator UI tests
hud/                   Open HUD: an open protocol, decoder and reference firmware for a display you build (MIT)
relay/                 Cloudflare Worker that passes encrypted group ride messages, and the page for joining from a browser
MapAssets/             Fonts, icons and styles of the offline map
docs/                  User guide, setup, support matrix, troubleshooting, protocol provenance
scripts/               Test entry points, the protocol oracle, and what makes the offline packs and the map style
project.yml            XcodeGen project definition (the .xcodeproj is generated, not committed)
```

The project builds with Swift 6 and complete strict-concurrency checking. RideCore targets macOS 14 and iOS 17, so its tests run without a simulator.

</details>

<details>
<summary><b>Tests</b></summary>

```sh
scripts/test.sh core   # RideCore package tests; works with Command Line Tools alone
scripts/test.sh app    # app unit tests and UI tests on an iPhone simulator
scripts/test.sh smoke  # one short simulator flow; reports a runner failure separately from an app failure
scripts/test.sh relay  # the group ride relay; needs Node.js
scripts/test.sh hud    # the Open HUD decoder against its golden vectors; needs cc and python3
scripts/test.sh packs  # the scripts that make offline packs; needs Node.js
scripts/test.sh all    # core, relay and app
```

| Suite | Covers |
| --- | --- |
| RideCore (615 tests) | Frame encoding against golden vectors from the upstream protocol, write scheduling, route matching, rerouting, roundabouts, ride health, and deterministic replays of route fixtures. |
| App unit tests (1,305 tests) | The app model on virtual time: route transactions, stops, recovery, history, GPS recaps, voice, and the Apple provider adapter with scripted locations and directions. |
| Relay (113 tests) | The relay itself, and the page for joining from a browser: its codec and keys against vectors shared with the app, the list of riders, sending, positions, notes and working offline. |
| Open HUD | The C decoder and the app's frames against the protocol's golden vectors. |
| Offline packs (9 tests) | The scripts that cut, list and check the regions. |
| Smoke test | One independent flow: enter a destination, check the pin, start a simulated ride, see a turn, end the ride. |
| UI tests | Destination entry, favourites, stops, start and stop in simulation mode, the first launch, the largest text size, settings, the bench tools and the Pre-Ride Ready panel. One uses live Apple Maps and is skipped unless you [ask for it](docs/setup.md#live-apple-test-in-the-simulator-optional-uses-the-network). |

None of these validates road safety or that a real dashboard works. The [support matrix](docs/support-matrix.md#software-checks-and-open-device-questions) has the latest results.

</details>

## Limits

- Directions with the phone locked or the app in the background, and rides of many hours, haven't been verified on a real phone.
- Right-hand traffic is new. It has been checked against real Apple Maps routes, but not ridden.
- The screens and Siri's answers are in English only.
- iOS doesn't let this app answer phone calls or read caller names.

The user guide has [the full list](docs/user-guide.md#limits).

## Documentation

| Document | What it covers |
| --- | --- |
| [User guide](docs/user-guide.md) | Every feature, how to use it, and what hasn't been tried yet. |
| [Setup and device installation](docs/setup.md) | Xcode setup, simulator tests, signing and installing on an iPhone. |
| [Offline packs](scripts/packs/README.md) | How the downloadable maps and routing data are made, hosted and licensed. |
| [What offline routes cost](docs/offline-measurements.md) | Sizes and build times of the routing tiles, the maps and the library that finds routes on the phone. |
| [Contributing](CONTRIBUTING.md) | How to test a change, what needs an issue first, and the licence of contributions. |
| [Troubleshooting](docs/troubleshooting.md) | Build, test, pairing and dashboard problems, by symptom. |
| [Support matrix](docs/support-matrix.md) | What has been verified, how, and what is still open. |
| [Group ride relay](relay/README.md) | The small server that passes group ride messages on, its limits, and how to run your own. |
| [Browser client checks](docs/browser-client-checks.md) | What to try in real browsers before a relay with the join page goes live. |
| [Open HUD](hud/README.md) | An open protocol, decoder and reference firmware for a handlebar display you build. MIT. |
| [Dashboard reports](docs/dashboard-validation.md) | How to check a dashboard on your bike, and how a report is judged. |
| [Protocol provenance](docs/protocol/provenance.md) | Where the dashboard messages come from and how they are checked. |
| [Privacy policy](docs/privacy.html) | What stays on the phone, what leaves it and when. |
| [App Store listing](docs/app-store/README.md) and [review notes](docs/app-review-notes.md) | Texts, screenshots and answers for App Store Connect, and how to try the app without a motorcycle. |
| [Android plan](docs/android.md) | How the first Android app is meant to work. Nothing has been written yet. |
| [Releasing](docs/release.md) | The owner's steps to TestFlight and the App Store. |
| [Google feasibility](docs/feasibility.md) and [cost model](docs/cost-model.md) | Why the Google Navigation adapter is disabled. |

## Acknowledgements and licence

The frame and status encoders for the Bajaj dashboard are a Swift port of [Ride Relay](https://github.com/manov-ik/ride-relay) by Mano K, used under the MIT licence. The packets for other dashboards follow several open projects. Offline maps use OpenStreetMap data with [Valhalla](https://github.com/valhalla/valhalla), [MapLibre Native](https://github.com/maplibre/maplibre-native) and [Protomaps](https://protomaps.com). See [third-party notices](THIRD_PARTY_NOTICES.md).

[@K3rrs0nix](https://github.com/K3rrs0nix/ClusterNav) confirmed the phone status packet on a Pulsar N250 UG 2026, found the Swift 6.3 compiler crash, and showed in their fork that right-hand traffic, Spanish directions and an unsigned build were possible. The code here was written separately.

ClusterNav's own code and the app are under the [PolyForm Noncommercial License 1.0.0](LICENSE.md): you may use, change and share them for any non-commercial purpose, such as your own rides, hobby projects, study or research, as long as the licence and its copyright line stay with every copy. **Commercial use is not allowed**; [ask first](https://github.com/Dakuaisu/ClusterNav/issues). The parts that come from other projects keep their own licences. The Open HUD specification, test vectors, decoder and firmware in [hud/](hud/) are the exception: they are under the [MIT licence](hud/LICENSE), so anyone may build a display for it.

The app was first published as N250 Ride. The `n250ride://` URL scheme, the bundle identifiers and the `N250_` build settings keep their original names so existing installs, links and local configuration continue to work.
