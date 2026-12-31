# User guide

What the app can do and how to use it. To install it, see the [README](../README.md#install). If something doesn't work, see [troubleshooting](troubleshooting.md).

- [Your first ride](#your-first-ride)
- [Where to](#where-to)
- [Choosing a route](#choosing-a-route)
- [While riding](#while-riding)
- [Crash detection](#crash-detection)
- [CarPlay](#carplay)
- [Apple Watch](#apple-watch)
- [Without signal or GPS](#without-signal-or-gps)
- [Lock Screen, widgets and Siri](#lock-screen-widgets-and-siri)
- [GPX routes](#gpx-routes)
- [Just ride](#just-ride)
- [Group rides](#group-rides)
- [Your bike](#your-bike)
- [History](#history)
- [Privacy and problems](#privacy-and-problems)
- [Limits](#limits)

## Your first ride

1. While parked, close the bike maker's own app and disconnect other phones. Open **Bike → Scan for bike** and pick yours. Directions on the phone work without a bike too.
2. On the **Ride** tab, search for a place and confirm it.
3. Pick a route. In the preview, **Pre-Ride Ready** shows **Route**, **Position**, **Bike** and **Helmet audio**. Check them while parked.
4. Tap **Start**. It checks your current position first. A missing bike or spoken directions being off don't block it.

To look around without riding, turn on **Ride settings → Advanced → Simulation mode**.

## Where to

- **Ways to pick a place.** Search, the **Home** and **Work** shortcuts, favourites and recents, a long press on the map, coordinates or plus codes, a pasted map link, the Share sheet of another app, or Siri for Home, Work and favourites.
- **Places without a name.** Hold a finger on the map to pick any point; its name is looked up when there is a connection. With a route open, holding offers **Add as a stop** or **Ride here instead**. It does nothing during a ride.
- **Favourites.** Use the menu beside a favourite to rename or remove it, or to set it as Home or Work.
- **Stops on the way.** A trip can have up to eight. Add them when confirming a destination or with **Add stops** in a live preview, and reorder or remove them before the ride. Each leg ends at its stop; continuing calculates a fresh route from where you are. A stop added during a ride comes next.
- **Fuel, food or rest.** **Fuel, food or rest on the way** in the preview suggests places from Apple Maps, least added time first. During a ride, **Fuel, food or rest ahead** in the ride details does the same for the next 30 km. Not yet tried against live Apple Maps results.
- **Shorter order of stops.** With two or more stops, **Find a shorter order** compares your order with the shortest one by road and shows the saving; nothing changes until you tap **Use this order**.
- **Round trip.** In live mode, tap **Round trip**, choose 10–300 km and a compass direction, then **Find round trips**. It needs a current GPS position and a connection; Apple Maps calculates each leg in turn, so it may take a while or ask you to try later. Choose a result to preview it, then tap **Start**. Distances are estimates and can differ from what you asked for. Turn on **Keep this round trip**, or choose **Keep this round trip** from its GPX route menu later, to retain it; otherwise the next generated round trip replaces it. It can be exported as GPX, but a saved-route ride cannot be shared with a group as a ride plan. Not yet tried on the road.
- **Ride plans.** In the route preview, tap **Save as a ride plan** to keep the destination, its stops and route choices together. Plans appear on the Ride tab; using one restores its choices and asks for a fresh route. The share button sends the places and choices as a file. A friend opens it in ClusterNav and finds it in their own plans; other apps see its places as a GPX route.

## Choosing a route

- **Alternatives.** Apple Maps gives up to three from one request, drawn on the map behind the panel. Pick one in the list, or tap its line or time-and-distance label, then tap **Start**. **Avoid tolls** and **Avoid highways** look for routes again.
- **Route style.** Under **Ride settings → Routes**, **Fast** keeps the usual first route. **Flowing** selects the twistiest available alternative up to 60% longer than the quickest. **Twisty** does the same and, when highways are allowed, automatically looks once more without them; it keeps your own selection if you change it while searching. A **Twistiest** tag marks a clearly twistier route. You can also ask to **Look for a twistier route** yourself. Apple Maps does not support the paved-road preference, so it is hidden there; a provider that does offer it can only favour paved roads, not guarantee them. If you start a slower route on purpose, a faster one is only offered when it saves at least two minutes more than you gave up. A missed turn still leads to the quickest route.
- **Rehearse the route.** In the preview, open **Rehearse this route** to step through each turn and tap **Hear it**. The cue plays on the audio output in use, so it also checks the headset.

Routes are Apple's car routes, because Apple Maps has no motorcycle profile.

## While riding

- **Two turns close together.** When they come within 150 m of each other, the phone shows **Then** with the second one and says both together.
- **Old positions are never shown as directions.** A position older than 5 s or worse than 50 m pauses the arrows on the phone, the dashboard and the Lock Screen.
- **Cockpit.** Tap the gauge button for a black, high-contrast view of the next turn; tap the map button to go back. The screen stays awake while riding.
- **Map zoom.** The map is closer in slow streets and before a turn, and further away with more road ahead when fast. Moving the map stops it until you tap the arrow button. Turn it off with **Zoom the map with speed**.
- **Voice.** Directions are detailed or concise, through the helmet, earphones or speaker. The speaker button repeats the last one, and speech is held when a headset disconnects. The best English voice installed is used, a woman's where there is one, or a Spanish one when the iPhone's language is Spanish. Directions are spoken in the voice's own language; the screens and Siri's answers are in English only. **Ride settings → Voice** lists the others and plays a sample. Apps can't download voices: get an Enhanced or Premium one in the iPhone's Settings under **Accessibility → Spoken Content → Voices**. A short chime wakes a headset that has been quiet for a few seconds; turn it off with **Chime before directions**.
- **Driving side.** Decides which way round roundabouts go and the side of U-turns. **Auto** follows the region set in the iPhone's settings, not where you are, so choose a side under **Ride settings → Driving side** when you ride in a country that drives on the other one. A change also applies to the ride in progress.
- **Missed turns.** Off the route, the app finds a new one. Above 20 km/h a route that carries on is preferred to one that turns you round, if it takes less than two minutes longer.
- **Sharp bends.** The next bend is shown when your speed and the bend's radius would need a strong lean, early enough to brake gently. The sharpest are spoken, at most every 20 seconds. This comes from the line on the map: bends the map doesn't show are missed, so no warning doesn't mean the road is clear. Turn it off in **Ride settings**.
- **Faster routes.** About every five minutes Apple Maps is asked whether another way is now quicker. It is offered when at least ten minutes are left and it saves two minutes or more (up to five on long rides), early enough to take the turn. Without a tap the ride switches to it after about 30 seconds, or sooner when the turn-off is near, but not while GPS is lost. After **Cancel**, nothing is offered for a quarter of an hour. Turn off **Ride settings → Switch unless I cancel** to change only when you tap **Switch**; an unanswered offer then goes away after a minute. It needs a connection, doesn't apply to GPX routes, and can be turned off altogether with **Look for faster routes**. Not yet tried on the road.
- **Traffic.** The same check keeps the arrival time up to date, and says so once the way ahead has become five minutes slower. It compares only the road still ahead, so a break doesn't count as a delay, and a jam that grows slowly does. Nothing is said when Apple's answers don't include the road you are on. Turn it off with **Warn about traffic delays**. It doesn't apply to GPX routes.
- **Weather along the route.** Off until you turn it on in **Ride settings**. The preview and ride show hourly forecasts for three to five points, including the ends and, where possible, stops or the highest part of a saved route. Rain, gusts, a large temperature drop and thunderstorms may be spoken once per ride. Similar forecasts are kept in memory for up to 20 minutes; there are no checks while offline or in Simulation mode. Arrival times are estimates, exclude time stopped, and later legs not yet calculated are approximated in a straight line. Forecasts cover only two days and can miss conditions between points; missing data or no warning does not mean the road is safe. Rounded route coordinates and your internet address go to Open-Meteo. Not yet tried on the road.
- **Road blocked.** Tap the no-entry button and choose how much to avoid: the next 500 m or 2 km. Every later route of the ride stays off that stretch, though crossing the road at a junction is still allowed. If every route uses it, places on either side are tried, up to 2.5 km away; if that fails too, you are told and the route stays. On a divided road there is often no way round until you turn back. The same button has **The road is open again**. On a GPX route you rejoin the line past the blocked part. Not yet tried on the road.
- **Hot phone.** When iOS reports that the phone is overheating, map animation and Lock Screen updates are reduced until it cools down, and friends in your group see you move every six seconds instead of every two. **Energy saving** in Ride settings does the same at any time.

## Crash detection

**Never tried on a ride. Thresholds are estimates.** This optional aid can miss a crash or raise a false alarm; do not rely on it as your only way to get help. Apple's own Crash Detection is designed for passenger cars.

Turn it on only after reading the disclosure under **Ride settings → Crash detection**. During a live navigation or Just ride session, it looks for an impact, a drop in fresh GPS speed and sustained stillness or tilt. Crash detection needs GPS speed readings before and after impact; missing speed can't be inferred from GPS positions. A phone drop may be ignored. Missing, old or inaccurate sensor evidence can prevent an alert. Motion delivery with the phone locked has not been verified.

A possible crash starts a 30-second warning with **I'm OK**, an alarm and spoken warning. If it is not cancelled, the app asks your current group for help using the existing group connection; this is not emergency dispatch and delivery is not guaranteed. With no group, no group help is sent. Afterwards the screen offers an editable emergency number and a prepared message to an optional saved contact; you choose whether to call or send. **I'm OK** after a group request asks the group to clear it. Focus, notification settings, silent conditions or iOS suspending the app can prevent an alert or countdown from working.

**Rehearse the alert** is available while not riding and is local: it sends no group message or notification and never calls or texts anyone. Emergency numbers and the optional medical line stay on this phone in a protected record; the app warns if it cannot exclude the record from backups. You may opt to show the medical line on the ride's Lock Screen activity during a real incident; iOS privacy settings may hide it. Optional motion diagnostics retain a short bounded trace and the longest observed sampling gap in memory, without coordinates, until switched off or the app closes; sharing is always your choice. A trace cannot prove what happened after iOS stopped the app.

The app does not include a learned crash classifier or Apple's paid Critical Messaging capability.

## CarPlay

**Never run on a CarPlay screen.** The interface is built and tested against fake templates, not a vehicle. It requires Apple's navigation entitlement and a matching manually selected provisioning profile; the ordinary build does not include that entitlement. See [setup](setup.md#optional-carplay-signing).

The intended interface offers Home, Work, favourites, recent places and saved routes, then a choice of routes before starting. It has a separate map with template controls for panning, zooming and following, and shows current guidance, group calls and enabled route warnings. **End** ends the ride immediately; disconnecting CarPlay does not itself end a ride on the phone. Stale guidance is cleared rather than shown as current. At a stop between legs, use the phone to continue the journey.

On a possible-crash alert, **I'm OK** cancels the current incident. **Hide** only hides the CarPlay alert; an active countdown keeps running, with the group-help and phone options described above if it expires.

The app keeps its existing protection against reading inaccessible settings immediately after a restart: unlock the phone once before a CarPlay-only launch. Neither locked-phone launch nor continued map following with the phone screen off has been verified on a device. While CarPlay is active, iOS may report the app as active even with the phone locked: the hidden phone map may still do work, and a failed automatic parked-bike lookup may not explain that Always location could be needed. The CarPlay map uses its own freshness-checked positions.

## Apple Watch

**Never run on a watch.** The optional companion is built separately and is not in the ordinary build; see [setup](setup.md#optional-apple-watch-build). Installation, pairing, screen layout, accessibility, background location and haptics have not been verified on a watch.

The intended screen shows the next arrow and distance from the phone. While parked, start the watch's own navigation session and allow its location request; use **Stop** to end it. The watch uses background location while that session is active. Left, right and other manoeuvres have distinct intended taps, with separate patterns for a sharp bend, group SOS, possible crash and arrival. A possible crash is intended to repeat the warning pattern twice, spaced apart; a group SOS uses it once. Taps may not be delivered, especially with the wrist down. Do not rely on them as your only directions.

The phone and watch must be reachable for immediate cues and the watch cannot be woken by a phone message. Old cues are discarded and old guidance is hidden. A current, fresh real crash incident can offer **I'm OK** when the phone is reachable; the phone accepts the request only if it still matches that incident. Sending the request is not confirmation that the phone acted on it. If the watch says the phone status is out of date or unreachable, check the phone. The phone-only rehearsal does not reach the watch.

On watchOS 11 and later the iPhone's Live Activity can also appear on the wrist without installing this companion, but it has no directional taps from this app.

## Without signal or GPS

- **Riding without signal.** Start with signal. The routes of the ride, later legs included, then stay on the phone until it ends, so **Continue** works at a stop without any. Off the route with no signal, the phone points the way back and gets a new route as soon as it can. A new Apple Maps destination always needs a connection. The map picture itself may be blank where it wasn't loaded before; Apple's terms don't allow an app to download it in advance. Not yet tried on the road.
- **Places you ride to often.** Open a recorded ride in **History** and tap **Save as a route to ride again**, with or without at least 500 m at each end. It can be ridden with no connection, and if no route can be found to a place, your own routes that lead there are offered.
- **If the app was closed.** Turn on **Offer to resume interrupted rides** to also carry on after the app was closed with no signal.
- **Gaps in GPS.** In a tunnel or underpass the phone estimates the distance to the next turn from your last speed, for up to about a minute, or three with no turn near. It is marked **Estimated, no GPS**, gives one early warning and never says "now". The dashboard and Lock Screen pause, because they can't show that a distance is a guess. Slow traffic makes the estimate run ahead of you. Not yet tried on the road.

## Lock Screen, widgets and Siri

- **Live Activity.** The current turn, on the Lock Screen and in the Dynamic Island on supported devices. On a ride without a destination it shows distance, time and recording.
- **Its buttons.** A no-entry button for a blocked road (the next 500 m) and, with a stop ahead, one to skip it. The answer is spoken. iOS ignores these buttons on a locked phone until Face ID or the passcode has unlocked it; Siri's "Road blocked" and "Skip the next stop" don't need that. Not yet tried on a phone.
- **Widgets.** When you left your bike, and one tap to Home, Work, your group or **Just ride**, on the Home Screen and Lock Screen.
- **Siri.** "Ride home in ClusterNav" or "Ride to" Home, Work or a favourite finds the fastest route and starts. "Ride somewhere in ClusterNav" asks where to and only shows the route, because a name can be misheard or match another place. "Just ride", "Road blocked", "Find fuel", "End ride", "Ride status", "Skip the next stop" and "Message my group" work too, each followed by "in ClusterNav". The ones for use during a ride answer without opening the app. iOS allows ten such phrases for one app; previewing a route, finding the parked bike and "Connect to my bike" are still there as actions in the Shortcuts app. The last one helps in an automation: iOS doesn't start the app for Bluetooth once you have swiped it away. Not yet tried with a headset on the road.

## GPX routes

Tap **Import a GPX file** on the Ride tab, or open a `.gpx` file from Files. Tap the saved route to preview it, with its climb when the file has heights.

- **Turns** are worked out from the shape of the line, so there are no road names. Files with only a few points far apart are refused because they don't show which roads to take.
- **Joining it.** Away from the line, Apple Maps gives directions to it. **Join at the nearest point** skips the part before you. Without a connection, start anyway: the phone shows how far away the route is and in which direction, and turns begin when you reach it.
- **Either direction.** The menu has **Ride it in reverse**, **Rename** and **Remove**. At the end of the route, **Ride back the same way** previews it in reverse.
- **Pins** in the file within 2 km of the route, such as passes, viewpoints and fuel stops, show on the map and are listed in the preview. Import older files again to get them.
- **Sharing.** The share button sends the whole line as a GPX file; the menu can leave out everything within at least 500 m of either end, for routes that begin at home.

Not yet tried on the road.

## Just ride

Tap **Just ride** on the Ride tab for a ride without a destination: live speed, time, distance, altitude, the map and your group. The dashboard shows no arrows. If recording is off you are asked about it first; afterwards the ride opens in History. If the app is closed during one, what was recorded is kept as an incomplete track, but the ride can't be resumed.

## Group rides

- **Start.** Tap the people button on the map, enter your name, and start a group; friends scan the QR code or open the link. They need ClusterNav too, newer than v1.0. If you build the app with [your own relay](../relay/README.md), everyone in the group needs that build.
- **On the map.** Friends are arrows, with how far ahead or behind they are. Coloured arrows at the edge of the map point to friends outside it.
- **Messages.** One tap sends one, such as **Fuel stop** or **Wait for me**. It says **Sent** once the relay has it, not when a friend has read it. **Need help** keeps being sent for ten minutes. You can also set a meeting point.
- **Routes and roles.** **Share my route with the group** offers your destination and stops (not GPX lines); friends tap **Follow** to use them. Pick Lead or Sweep under **My place**, and how far apart is worth a warning.
- **Who sees you.** Everyone with the link sees your live position until you leave, end your ride, or 12 hours pass. Messages are end-to-end encrypted, so the relay can't read them.

Needs mobile data, and is not a way to call emergency services.

## Your bike

- **Other dashboards.** Scan on the Bike tab as usual; the kind of dashboard is shown and marked experimental. A Tripper Pod shows a six-digit code the first time, which you type in. A TVS needs its model picked first. For a Honda, delete the phone pairing on its dashboard first; RoadSync has to be paired again to go back. A Hero keeps its last arrow if the phone stops. Run **Check this bike** while parked.
- **A bike the app doesn't know.** **My dashboard isn't supported** reads its list of Bluetooth services, without sending anything, into a report you can share.
- **Parked bike.** The Bike tab shows the last saved spot, with walking directions back to it. It is saved when the bike disconnects during a ride or with the app open. **Save with the phone locked too** asks iOS to allow location always, so that it also works at any other time; that has not been tried on a bike yet. A link lost on the move saves where you next stop, and a spot you saved yourself at the same stop is kept; use **Save where it's parked** otherwise.
- **Test tools.** For use while parked: a step-by-step bike check, a manual checklist, and a Bluetooth console for seeing what the dashboard really does. **Ride settings → Advanced → Show Diagnostics tab** opens the last two.

## History

- **Turning it on.** On the **History** tab, tap the gear to open **History settings** and turn on **Keep ride history** or **Record GPS tracks** before a new ride. Both are off by default and work independently. A ride ended within a minute is not kept. One list groups rides by day, newest first, whether a ride has a summary, a track or both.
- **Finding rides.** Search by destination or date, or show only routes, group rides or free rides. **All time** adds up everything since this was introduced, including rides whose summaries have been removed because of their age. Destinations are kept by name; turn off **Remember destinations** in History settings to leave them out and remove those saved.
- **Ride details.** Open a ride with a track and tap **Export GPX** to preview and share it. The default preview hides 500 to 750 m around each endpoint, with a wider trim for uncertain GPS fixes. How much differs from ride to ride, so that several rides together don't show where they began. Deleting a track doesn't delete exported copies.
- **Ride picture.** In a ride with a track, **Share as a picture** makes an image with the date, totals and the shape of the route. It leaves out the start and end unless you say otherwise, and has no map or place names.
- **Deleting.** Delete summaries and tracks separately. Summaries contain no positions, only the name of the destination unless that is turned off, and are kept for up to 30 days, with a maximum of 100 rides. Tracks have a separate cap of 100 recordings and 20,000 points per recording.

## Privacy and problems

- **What is kept.** Ride history, GPS tracks and ride recovery are each opt-in, stored on the phone only, and left out of backups. The latest parked spot is saved by default, on the phone only; turn it off or forget it on the Bike tab. The [privacy policy](privacy.html) lists what leaves the phone and when.
- **Diagnostic log.** If something goes wrong on a ride, **Ride settings → Share diagnostic log** saves the app's recent events as a text file, without locations, road names or people. Share it before closing the app.

## Limits

- Locked-screen and background operation on a physical device remain unverified. Declared background modes and simulator behaviour are not proof of reliability on the road.
- Road reliability is not validated and six-hour endurance has not been verified. Do bike checks while parked.
- Cluster timeout after disconnection remains unverified on the N250. The phone's battery is shown on one-colour Bajaj dashboards only; the signal bars beside it show the kind of network, because iOS doesn't tell apps the signal strength: four for 4G and 5G, two for 3G, one for 2G and none without internet.
- A bike that goes out of reach is reconnected by iOS when it is back in range, until you tap **Bike → Disconnect**. After about 100 failed connections in a row the app gives up until you open it again, start a ride or tap **Connect**.
- Real helmet or earphone voice output and sharing from another app's Share sheet still need device testing.
- The arrival time is Apple's route time scaled by the remaining distance. It is refreshed about every five minutes when Apple's answers include the road you are on, but not on GPX routes or without a connection.
- Right-hand traffic is new and has been checked against real Apple Maps routes, but not ridden. With the wrong driving side set, roundabout exits can point the wrong way.
- Turns are read from Apple's instructions in English and Spanish. In any other phone language they are worked out from the shape of the route alone, which leaves out more of them.
- iOS does not let this app answer phone calls or read caller names.
