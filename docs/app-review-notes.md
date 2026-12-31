# App Review notes

Paste the text below into **App Review Information → Notes** in App Store Connect.

```text
ClusterNav gives turn-by-turn directions for motorcycle rides. Everything works with only an iPhone. Showing the arrows on a motorcycle's own dashboard over Bluetooth is optional. There are no accounts, purchases or subscriptions.

VIDEO OF A REAL RIDE (phone locked, voice, Lock Screen, arrow on the dashboard)
[OWNER: LINK TO THE VIDEO]

TRY A RIDE WITHOUT MOVING (about 5 minutes)
1. Open the app and tap Continue twice. Any answer to the location question is fine.
2. On the Ride tab, tap the gear at the top right. Under Advanced, turn on Simulation mode, then tap Done.
3. Drag the panel up. Swipe the row of buttons that starts with Home and Work to the left and tap Coords. Enter 12.9716, 77.5946 and tap Use, then Use this destination.
4. Tap Start. A made-up ride begins and lasts just under 5 minutes.
   - Directions: the card counts down to each turn: left, right, a roundabout, slight left, a U-turn and the arrival.
   - Voice: turn the volume up. Turns are spoken as they come closer.
   - Live Activity: lock the phone or go to the Home Screen. The next turn counts down on the Lock Screen and in the Dynamic Island for about 30 seconds. Then iOS pauses the app, because a made-up ride uses no GPS, and it shows "Guidance paused". Open the app to carry on.
5. Tap the red stop button, then End ride. Turn Simulation mode off again under Advanced.

WITHOUT A MOTORCYCLE
All of these are normal:
- Ride tab, before a ride: an orange "No bike" chip.
- Before Start, under Pre-Ride Ready: "Bike: Disconnected".
- During the ride: "Bike not connected - follow the phone." and an orange bike symbol.
- Lock Screen: "Disconnected".
- Bike tab: "Bike not connected" and a Scan for bike button, or that Bluetooth is off or not allowed.

A REAL ROUTE
With Simulation mode off: allow location, search for a place, tap Get routes, accept the notice about Apple's routes, tap Start. It needs a GPS position, so try it near a window or outdoors.
Opt-in: weather, crash alerts.

BACKGROUND MODES
A made-up ride is paused in the background, so these show only on a real ride, as in the video.
- Location: directions continue with the phone locked during a ride the user has started.
- Audio: spoken directions with the phone locked.
- Bluetooth (central): keeps the motorcycle's dashboard up to date during the ride.
- Bluetooth (peripheral): one kind of dashboard, Royal Enfield's Tripper Pod, answers by writing to a service on the iPhone over the connection the app has made. iOS refuses those answers while the phone is locked unless this mode is declared. The service is offered only once the user has chosen such a motorcycle, and the app never advertises.

LOCATION "ALWAYS"
Never asked for by itself. "Save with the phone locked too", under Parked bike on the Bike tab, asks for it, to save one position when the motorcycle is switched off while the phone is locked. Everything else works with While Using.

BLUETOOTH
iOS asks for it only when the user looks for a motorcycle on the Bike tab. No other feature depends on it. A display that a rider has built to this project's published Open HUD protocol connects in the same way.
Face ID opens the document vault under Bike > Garage > Documents.
Speed camera warnings are off unless the user turns them on.

TOOLS FOR CHECKING A DASHBOARD
Ride settings (the gear) > Advanced > Show Diagnostics tab adds a tab with test frames, a Bluetooth console and a checklist, for a parked motorcycle. They send nothing without one.

HANDLEBAR REMOTES: optional. During a ride a Bluetooth keyboard-style remote can repeat a direction (press N). No media or volume keys are used.

OFFLINE ROUTES AND MAPS
Two libraries (Valhalla, MapLibre) run on the phone. They use no network.

GROUP RIDES
Use two phones with the app. Start a group with the map's people button and open the invitation on the other phone. The relay holds only the latest encrypted messages in memory while each rider is connected. It never gets the key after the invitation's #.
```

Before pasting, replace the line in square brackets with the link to the video. The text must stay under 4,000 bytes; `scripts/release.sh check` counts it. The same text goes into TestFlight's Beta App Review notes.

The text and answers for all the other fields are in [App Store listing](app-store/README.md).
