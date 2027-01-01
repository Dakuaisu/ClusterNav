# Setup

## Requirements (verified 2026-11-11)
- macOS with Xcode 26 or later (Xcode 27.2 installed here). Google Navigation SDK **11.3.0** needs Xcode 26+ and iOS 17+.
- Homebrew `xcodegen` (2.46 used). Homebrew `openjdk` only if you regenerate protocol vectors.
- iPhone on iOS 17 or later for device use.

## 1. Xcode (once)
```sh
sudo xcode-select -s /Applications/Xcode.app
sudo xcodebuild -license accept
sudo xcodebuild -runFirstLaunch
```
`xcode-select -s` is required first: while the active developer directory is the Command Line Tools,
`sudo xcodebuild` refuses to run.

## 2. Build and test (Apple Maps, no key)
```sh
scripts/bootstrap-xcode.sh
```
This installs the iOS simulator platform if missing, generates `ClusterNav.xcodeproj` and runs
`scripts/test.sh core` and `scripts/test.sh app`. The default build uses Apple Maps and needs no API key or
billing; the Google packages are commented out in `project.yml` (see section 4). Simulation mode is a separate
switch under Ride settings > Advanced and diagnostics that replays a synthetic route without any route request. Result bundles go to
`.omo/evidence/n250-ios-navigation/`.

The optional route-weather service defaults to `N250_WEATHER_HOST = api.open-meteo.com` in `Config/App.xcconfig`.
Override it with a host name in `Config/Local.xcconfig`, or set it empty to disable weather in that build; regenerate
with `xcodegen generate`. The app makes no weather request until the rider enables it in Ride settings. Before release,
ask Open-Meteo in writing whether a free app without ads is non-commercial under its terms.

Individually:
```sh
scripts/test.sh core                                  # RideCore
SIMULATOR_UDID=<udid> scripts/test.sh app             # app + UI tests on a simulator
```

## 3. Install on your iPhone (free signing)
1. `cp Config/Local.example.xcconfig Config/Local.xcconfig` and set `N250_DEVELOPMENT_TEAM` (your Personal Team
   ID from Xcode > Settings > Accounts) and a unique `N250_BUNDLE_ID`.
   A free Personal Team is enough, for the widgets, the Share sheet and the App Group they share with the app too. Xcode
   registers three App IDs, `<bundle id>`, `<bundle id>.widgets` and `<bundle id>.share`, and the group `group.<bundle id>`.
   Apple allows such a team ten App IDs, which expire after seven days, three devices, and three apps on each. The
   `com.n250ride.app` in the repository can belong to one team only, so choose your own. A Personal Team can't manage
   identifiers on Apple's website, so a mistyped one takes a place for seven days. The simulator needs no team.
2. Run `xcodegen generate`, open `ClusterNav.xcodeproj`, select the **ClusterNav** scheme and your iPhone, then Run.
3. On the phone: enable Settings > Privacy & Security > Developer Mode (restart), and after the first install
   Settings > General > VPN & Device Management > trust your developer certificate.
   Command-line alternative once the team is set: `xcodebuild build -project ClusterNav.xcodeproj -scheme ClusterNav -destination id=<UDID> -allowProvisioningUpdates`
   then `xcrun devicectl device install app --device <UDID> <path to Debug-iphoneos/ClusterNav.app>`.
4. Free Personal Team installs **expire after 7 days**; reconnect and Run again to renew.

Without a Mac, see [Install without a Mac](../README.md#install-without-a-mac). Pushing a tag like `v1.1` also attaches
that build to a GitHub release. It is a Debug build, signed only to carry the App Group's name.

The app uses **Apple Maps** car routing (no key, no billing). On first use it shows Apple's required notice
("YOUR USE OF THIS REAL TIME ROUTE GUIDANCE APPLICATION IS AT YOUR SOLE RISK …"). Ride settings → Advanced and diagnostics → Simulation mode
replays a synthetic route instead, with no route requests.

The first build downloads the routing library, 22 MB, that finds routes on the phone. To build without it, comment out
`ValhallaMobile`, `ValhallaModels`, `AnyCodable` and `LightSwiftUntar` under `packages` in `project.yml` and the two
dependencies of the app that name them. The app then has no routes of its own without signal, and one test,
`theDefaultBuildCanRouteOnThePhone`, fails on purpose.

It also downloads MapLibre Native, 166.5 MB, because the package carries its debug symbols. To build without it, comment out
the `MapLibre` package and dependency in `project.yml`; the offline map is then left out.

### Optional CarPlay signing

**Never run on a CarPlay screen.** The ordinary build uses `ClusterNav/ClusterNav.entitlements` and does not include the CarPlay navigation entitlement. After Apple grants that entitlement, create a matching provisioning profile and set `N250_CODE_SIGN_STYLE = Manual`, `N250_APP_PROFILE` to the profile name, and `N250_APP_ENTITLEMENTS = Config/Entitlements/ClusterNav-CarPlay.entitlements` in `Config/Local.xcconfig`. Regenerate with `xcodegen generate`. The entitlement override applies to the iPhone device build, not the simulator; extensions keep their existing signing settings. An entitlement grant, profile, installation and vehicle connection have not been verified here.

### Optional Apple Watch build

**Never run on a watch.** The ordinary `project.yml` and sideload build do not include the companion. To generate the separate watch-enabled project, use `xcodegen generate --spec project-watch.yml`; build the `ClusterNav` scheme for a generic iOS destination without forcing `-sdk iphonesimulator`. The watch target requires watchOS 10 or later and derives its bundle ID as `$(N250_BUNDLE_ID).watchkitapp`. Regenerate with `xcodegen generate --spec project.yml` to return to the ordinary project; `scripts/test.sh app` also generates that default spec.

An unsigned product has been inspected for its watch plist and `Watch/` embedding, but installation, signing and pairing have not been tried. A watch app may require a fourth App ID, and sideloading tools may omit it.

## 4. Optional: Google navigation (only after GATE-1 and GATE-2 pass)
Re-enable the commented Google packages and dependencies in `project.yml`, set `N250_NAV_PROVIDER = google`,
then follow the steps below. The Google adapter code is kept behind `#if canImport(GoogleNavigation)` and
must be rebuilt and re-tested when enabled.
Do not do this until Google has confirmed eligibility and you accept the billing exposure in
[cost-model.md](cost-model.md).
1. In a **dedicated** Google Cloud project, enable only the Navigation SDK. Create an API key restricted to
   **iOS apps** with your bundle ID and to the Navigation SDK API only.
2. Set quotas/alerts as described in cost-model.md. Alerts do **not** stop charges.
3. In `Config/Local.xcconfig`: `N250_GOOGLE_API_KEY = …` and `N250_LIVE_NAVIGATION_AUTHORIZED = YES`.
4. Regenerate and run. Accept Google's terms dialog in the app.
5. Rotate the key in the Cloud console if it is ever exposed; never commit `Config/Local.xcconfig`.

Local limits (20 destinations/day, 600/month) are counted on the phone before each request. They reset on
reinstall and cannot see other usage on your billing account; they are not a zero-charge guarantee.

## 5. Bike pairing
Close the bike maker's own app and disconnect other phones. Bike tab > Scan > pick your bike. Bajaj's one-colour
dashboards get the phone's battery level and network in the `legacy55` layout; turn it off with **Phone battery and
network on the dashboard** on the Bike tab. Colour Bajaj dashboards get none until you pick a layout with **Status packet** in Diagnostics, while
parked. `N250_STATUS_PROFILE` changes the build's default.

## Regenerating protocol vectors
```sh
brew install openjdk
scripts/oracle/generate-vectors.sh --check
```

## Live Apple test in the simulator (optional, uses the network)
```sh
U=<simulator udid>
xcrun simctl privacy $U grant location-always <bundle id>
xcrun simctl location $U start --speed=2 --interval=1 12.9757,77.6050 12.9762,77.6030 12.9770,77.6000 12.9790,77.5960 12.9830,77.5930 12.9900,77.5900
TEST_RUNNER_N250_LIVE=1 xcodebuild test -project ClusterNav.xcodeproj -scheme ClusterNav \
  -destination "platform=iOS Simulator,id=$U" -only-testing:ClusterNavUITests/LiveAppleRouteUITests
```
Normal test runs skip this test, so they never contact Apple. The position has to move: `location $U set` sends it
only once, and **Start** refuses a position that is more than a few seconds old. If the app says that the location is
unavailable, grant the permission again and start the movement anew.
