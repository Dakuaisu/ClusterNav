# App Review notes

Paste the text below into **App Review Information → Notes** in App Store Connect.

```text
ClusterNav gives turn-by-turn directions for motorcycle rides. Everything works with only an iPhone. Showing the arrows on a motorcycle's own dashboard over Bluetooth is optional. There are no accounts, purchases or subscriptions.

TRY A RIDE WITHOUT MOVING (about 5 minutes)
1. Open the app and tap Continue twice. Any answer to the location question is fine for this test.
2. On the Ride tab, tap the gear at the top right. Under Advanced, turn on Simulation mode, then tap Done.
3. Drag the panel up. Swipe the row of buttons that starts with Home and Work to the left and tap Coords. Enter 12.9716, 77.5946 and tap Use, then Use this destination.
4. Tap Start. A made-up ride begins and lasts just under 5 minutes.
   - Directions: the card counts down to each turn: left, right, a roundabout, slight left, a U-turn and the arrival.
   - Voice: turn the volume up. Turns are spoken as they come closer.
   - Live Activity: lock the phone or go to the Home Screen. The next turn counts down on the Lock Screen and in the Dynamic Island for about 30 seconds. Then iOS pauses the app, because a made-up ride uses no GPS, and it shows "Guidance paused". Open the app to carry on. Real-device background behaviour is unverified.
   - "Bike not connected" is normal without a motorcycle.
5. Tap the red stop button, then End ride. Turn Simulation mode off again under Advanced.

A REAL ROUTE
With Simulation mode off, allow location, search for a place, tap Get routes, accept the notice about Apple's routes, then tap Start. Starting needs a GPS position, so it works best near a window or outdoors.
Weather along the route is off by default. Enabling it in Ride settings sends rounded route points to Open-Meteo; it does not run in Simulation mode.
Round trip in live mode finds a loop by distance and direction with GPS and a connection; a saved-route ride cannot be shared with a group as a plan.
Ride settings offers Fast, Flowing and Twisty route styles. Apple Maps does not offer the paved-road preference.
The optional CarPlay interface needs Apple's navigation entitlement and a matching profile. Never run on a CarPlay screen.
Crash detection is optional and off by default. Rehearsal sends nothing. Never tried on a ride. Thresholds are estimates.
The optional watch companion is separate. Never run on a watch; pairing and haptics are unverified.

BACKGROUND MODES
- Location: supports directions with the phone locked during a ride; real-device behaviour is unverified.
- Always Allow: never asked for by itself. "Save with the phone locked too", under Parked bike on the Bike tab, asks for it, to save one position when the motorcycle is switched off while the phone is locked. Everything else works with While Using.
- Audio: spoken directions.
- Bluetooth (central): keeps the motorcycle's dashboard up to date during the ride.
- Bluetooth (peripheral): one kind of dashboard, Royal Enfield's Tripper Pod, answers by writing to a service on the iPhone over the connection the app has made. iOS refuses those answers while the phone is locked unless this mode is declared. The service is offered only once the user has chosen such a motorcycle, and the app never advertises.

BLUETOOTH
iOS asks for it only when the user looks for a motorcycle on the Bike tab. Without one there is nothing to connect to, and no other feature depends on it.

GROUP RIDES
These need two phones with the app. One starts a group with the people button on the map, the other opens the invitation. Messages are end-to-end encrypted and pass through our own relay. It keeps each rider's latest messages in memory, still encrypted, only while that rider is connected, and writes nothing to disk. The key is in the part of the invitation after the #, which is never sent to the relay.
```

The text and answers for all the other fields are in [App Store listing](app-store/README.md).
