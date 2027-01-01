# Troubleshooting

| Symptom | Cause / fix |
| --- | --- |
| `scripts/test.sh app` or `smoke` says no available iPhone simulator | Check that full Xcode is selected and that an iOS simulator runtime and an iPhone simulator are available. See [Setup](setup.md). |
| `swift test` fails with "Unknown error parsing property list" or "no such module 'Testing'" | Command Line Tools only. Use `scripts/test.sh core`, which adds the needed flags. |
| App shows "Simulation" | Simulation mode is switched on in Ride settings > Advanced and diagnostics (or the build has no live provider). The default Apple Maps build needs no key: turn Simulation mode off between rides to use live routes. |
| "Live navigation is off: …" | The route gate is disabled by configuration; no request was sent. |
| "Daily/Monthly limit reached" | Local limit hit (20/day, 600/month). Resets at local midnight / month start. |
| "No two-wheeler route found" | Only in a Google build (disabled by default). Google returned no two-wheeler route; the app never falls back to car routing. |
| Bike not in scan list | Close the official app, turn off Bluetooth on other phones, ignition on, scan again (10 s). The scan only lists devices with a name. |
| "Connection failed: serviceNotFound" | The selected device is not the cluster, or the cluster firmware differs. Capture the service list with a BLE inspector (task 20). |
| "writeLengthTooSmall" | The cluster accepts less than a 48-byte frame. Frames are never split; report the value. |
| Dashboard shows an old arrow after the phone disconnected | A manual disconnect, forget or switch tries to clear a ready link before closing it, waiting at most one second. After an unexpected link loss the phone cannot clear it; the cluster's timeout is unverified. On reconnect the app requests a clear first. |
| Bike stayed disconnected after a long stop | The app leaves a connection request with iOS, which connects when the bike is in range. If it doesn't, open the app with the ignition on, or tap **Bike → Connect** while parked. If you want to use the official Bajaj app, tap **Disconnect** first. |
| Dashboard clear requested with "guidance is stale" / "GPS lost" | The newest genuine GPS measurement is 5 s old or more (a quiet GPS, a tunnel, or the phone suspended). Directions resume with the next real fix; re-sent old positions never count. |
| Ride footer says "sent, not acknowledged" or "delivery uncertain" | The bike's Bluetooth didn't confirm the write. Only you can see what the dashboard shows; after a timed-out write the app reconnects and clears first. |
| Arrow missing for a ramp/unknown maneuver | Deliberate: unclassifiable maneuvers clear the dashboard instead of guessing. |
| Return to the official Bajaj app | Stop navigation, Diagnostics > Forget paired bike, then optionally iOS Settings > Bluetooth > Forget This Device. Nothing on the bike was changed. |
| Xcode can't register the bundle identifier | Another team already has it. Set your own `N250_BUNDLE_ID` in `Config/Local.xcconfig`, then run `xcodegen generate`. |
| Xcode says that signing needs a development team | Set `N250_DEVELOPMENT_TEAM` in `Config/Local.xcconfig`, then run `xcodegen generate`. |
| Xcode says that the team has reached its limit of App IDs | A free team gets ten in seven days, and each bundle ID you try takes three. Keep one, or wait. |
| A handlebar remote does nothing | It must be paired as a keyboard in the iPhone's Settings, ClusterNav must be on the screen with the phone unlocked, and a ride must be on. Ride settings > Handlebar buttons shows the last key it received. |
| Ride settings has no Offline maps | This build names no server for them: `N250_PACK_HOST` is empty. See [Offline packs](../scripts/packs/README.md). |
| A download says Waiting for Wi-Fi | Downloads wait for Wi-Fi unless **Use mobile data** is on, and always while Low Data Mode is on. |
| Free-signed app stops opening | Personal Team builds expire after 7 days. Reconnect and Run from Xcode, or refresh it in the tool that installed it. |
| Widgets of a sideloaded app show no parked bike or no Home button | The tool didn't give the app and its extensions a shared App Group. Install the `.ipa` again and keep its app extensions. After sharing a place, open the app right away then, because iOS can lose it at any time until you do. The rest of the app is not affected. |

## FPS and frame interval numbers over the map

ClusterNav doesn't draw these. They are Apple's Graphics HUD, which iOS shows in apps installed from Xcode. Turn it off on the iPhone under **Settings → Developer → Graphics HUD**.
