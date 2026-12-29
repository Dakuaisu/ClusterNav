# Prompt for the Android port

For a coding agent on a Windows computer, in a clone of this repository made with
`git clone -c core.autocrlf=false https://github.com/Dakuaisu/ClusterNav.git`. Start it with: "Read
docs/android-port-prompt.md and do all of it."

## The task

Port the whole ClusterNav app to Android as a native Kotlin app. Work through every stage below, one after the other, until
the app is complete. **Don't stop between stages for testing or approval.** The owner tests on a phone and a motorcycle once
everything is finished, and faults are fixed after that.

ClusterNav shows turn-by-turn directions on a motorcycle's own dashboard over Bluetooth. The iPhone app (Swift, SwiftUI) is
the reference for behaviour. The owner's motorcycle is a Bajaj Pulsar N250.

## Read first

- `README.md`, `docs/user-guide.md` (every feature) and `docs/android.md` (the decision about Google Maps)
- `docs/protocol/provenance.md`, `docs/protocol/group-ride.md`, `docs/support-matrix.md`
- `docs/privacy.html`, `scripts/packs/README.md`, `THIRD_PARTY_NOTICES.md`, `LICENSE.md`
- `Packages/RideCore`, the logic without a user interface, with its tests; then `ClusterNav`, `ClusterNavShare`,
  `ClusterNavWidgets` and `Shared`

Then write `docs/android-parity.md`: a row for each feature of the iPhone app with its Swift source, the Android equivalent,
the stage and the status. It decides what "the whole app" means. Keep it current and leave nothing out silently.

## Setting up

- The iPhone app can't be built or run on Windows. Learn its behaviour from the code and the tests. Don't change Swift files.
- Install what is missing from official sources without asking: a JDK, the Android command-line tools, platform tools, one
  platform and its build tools. Install an emulator image only if at least 30 GB stay free. Buy nothing and create no accounts.
- `git config core.autocrlf` has to be `false`: the test vectors must stay the same byte for byte.
- Work on a branch named `android`, with the app in `android/`. Another session works on `main`.
- Look up versions, APIs and Android's rules in the official documentation. Don't rely on memory.

## Architecture

- Kotlin, Jetpack Compose with Material 3, coroutines and Flow. Choose the minimum Android version and write down why.
- `android/core`: plain Kotlin for the JVM, no Android imports, the counterpart of RideCore. Clocks and timers are passed in,
  so that tests can replay time.
- `android/app`: Bluetooth, location, maps, storage, notifications and screens.
- Port the logic with every edge case that the Swift tests name, and port those tests. Write idiomatic Kotlin, not Swift line
  by line.
- Read the shared vectors where they are, without copying them: `Packages/RideCore/Tests/RideCoreTests/Resources`,
  `relay/test/vectors` and `hud/vectors`.

## Where directions come from

There is no Apple Maps on Android. Build two sources behind one interface.

**Google Maps mode.** A `NotificationListenerService` reads the navigation notification of Google Maps and sends the turn, the
distance, the road and the arrival time to the dashboard, as `docs/android.md` says. It looks only at notifications of
navigation apps. When the notification goes or isn't understood, the dashboard is cleared. An old arrow never stays and a turn
is never guessed. English comes first. Real notifications can't be recorded before the owner tests, so build the parser from
documented and published formats, say which, and add a diagnostics switch, off by default, that saves notifications on the
phone for the owner to share by hand.

**Our own navigation.** MapLibre Android draws the map and `io.github.rallista:valhalla-mobile` 0.6.6 finds routes. It holds
Valhalla 3.9.2, which the tiles need. The downloads are those of the iPhone app, listed in
`https://dakuaisu.github.io/clusternav-maps/v1/catalog.json`: Delhi NCR and Uttarakhand. `OfflinePackStore.swift` and
`PackDownloader.swift` have the rules for checking, resuming and removing them, and for starting again when an address of
GitHub has expired. The styles, fonts and sprites are in `MapAssets`.

Outside the downloaded regions, offer Google Maps mode. Places come from shared Google Maps links, `geo:` links, a long press
on the map and favourites, and from Android's own `Geocoder` where a phone has one. Use no paid service, API key or public tile
server. List what can't match the iPhone app because it needs Apple Maps, such as live traffic and faster routes.

## Stages

Each ends with passing tests, an APK that builds, and commits. Then go straight on to the next.

1. **Dashboard connection.** The Bajaj protocol in `core`, checked against the golden vectors. Scanning, pairing and connecting,
   and a bench screen that sends test arrows while parked.
2. **Google Maps mode**, with a foreground service that keeps the dashboard connected while the phone is locked.
3. **The other dashboards** in `RideCore/Drivers`, marked experimental exactly as on the iPhone. Reconnecting, bike setup, phone
   status on the dashboard, diagnostics and dashboard reports.
4. **Our own navigation.** Downloads, map, preview and choice of routes, guidance, rerouting, stops, voice in the languages of
   the iPhone app, recovery of an interrupted ride, and simulation mode.
5. **Places and rides.** Favourites, Home and Work, recent places, GPX and saved routes, free ride, history and recap, parked
   spot, handlebar buttons.
6. **Group rides** that work with the iPhone app, the browser page and the existing relay, protocol 2, checked against the shared
   vectors. Don't change or deploy the relay. Its address is read from `relayHost` in `android/local.properties`, which git
   ignores. Without one, group rides are hidden, as on the iPhone.
7. **Around the app.** An ongoing notification for the Lock Screen, widgets, app shortcuts, opening shared places and GPX files.
   Onboarding, accessibility, large text and the dark theme.
8. **Ready for Google Play.** The consent screen for notification access, explanations for permissions, the privacy policy for
   both apps, data safety answers, texts for the listing and an unsigned release bundle. Don't publish.
9. **Go through it all once more.** Compare every row of the parity table with the Swift source, fix what is missing, and run
   every test again.

## Rules that don't bend

- Never show an old or guessed instruction as current. When a position or a message is stale, say so and clear the dashboard as
  the iPhone app does.
- Dashboard code comes only from the sources in `provenance.md`. No manufacturer's secrets. KTM stays out.
- No accounts, analytics or tracking. The privacy promises of the iPhone app hold here too.
- Don't say that something works on a motorcycle or a phone unless it was tried there. The rest is "not yet tried".
- Keep the licence notices of everything that is used, and credit OpenStreetMap wherever its data is shown.
- No placeholders, stubs or switched-off tests. Don't weaken a test to make it pass.
- No code comments, except for a reason that the code can't show. British English in texts.

## How to work

- Make ordinary decisions yourself and write the important ones into `docs/android.md`. When something is blocked, note it, do
  everything that doesn't depend on it, and return to it later.
- Commit one feature at a time with a professional message and no co-author trailer. The author is the one in the existing
  history, with its noreply address.
- The repository is public. Never commit keys, signing files, the relay's address, identifiers of a phone, or paths of this
  computer.
- Don't push, publish, spend money or delete what you didn't make. Ask for those at the end.
- Test as far as this computer allows: unit tests for `core`, a scripted dashboard in place of Bluetooth, replayed rides, and
  the screens in an emulator if there is one. If a phone is connected with `adb`, use it as well.

## At the end

1. A debug APK that can be installed, and the command that installs it.
2. `docs/android-testing.md`: one list for the owner, in plain English. At home first, then parked with the motorcycle, then on a
   short familiar road. Each line says what to do, what should happen, and what to send back if it doesn't.
3. A short report: what is finished, what differs from the iPhone app and why, and what has never been tried on a real phone or
   motorcycle.
