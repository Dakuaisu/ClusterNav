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
- [Road alerts](#road-alerts)
- [Your bike](#your-bike)
- [History](#history)
- [Privacy and problems](#privacy-and-problems)
- [Limits](#limits)

## Your first ride

1. While parked, close the bike maker's own app and disconnect other phones. Open **Bike → Scan for bike** and pick yours. Directions on the phone work without a bike too.
2. On the **Ride** tab, search for a place and confirm it.
3. Pick a route. In the preview, **Pre-Ride Ready** shows **Route**, **Position**, **Bike** and **Helmet audio**. Check them while parked.
4. Tap **Start**. It checks your current position first. A missing bike or spoken directions being off don't block it.

To look around without riding, turn on **Ride settings → Advanced and diagnostics → Simulation mode**.

## Where to

- **Ways to pick a place.** Search, the **Home** and **Work** shortcuts, favourites and recents, a long press on the map, coordinates or plus codes, a pasted map link, the Share sheet of another app, or Siri for Home, Work and favourites.
- **Places without a name.** Hold a finger on the map to pick any point; its name is looked up when there is a connection. With a route open, holding offers **Add as a stop** or **Ride here instead**. It does nothing during a ride.
- **Favourites.** Use the menu beside a favourite to rename or remove it, or to set it as Home or Work.
- **Stops on the way.** A trip can have up to eight. Add them when confirming a destination or with **Add stops** in a live preview, and reorder or remove them before the ride. Each leg ends at its stop; continuing calculates a fresh route from where you are. A stop added during a ride comes next.
- **Fuel, food or rest.** **Fuel, food or rest on the way** in the preview suggests places from Apple Maps, least added time first. During a ride, **Fuel, food or rest ahead** in the ride details does the same for the next 30 km. Not yet tried against live Apple Maps results.
- **Shorter order of stops.** With two or more stops, **Find a shorter order** compares your order with the shortest one by road and shows the saving; nothing changes until you tap **Use this order**.
- **Round trip.** In live mode, tap **Round trip**, choose 10–300 km and a compass direction, then **Find round trips**. It needs a current GPS position and the offline map of the area: the phone works these routes out itself, because Apple's may not be kept. No connection is needed. A build without offline maps doesn't show the button. Choose a result to preview it, then tap **Start**. Distances are estimates and can differ from what you asked for. Turn on **Keep this round trip**, or choose **Keep this round trip** from its GPX route menu later, to retain it; otherwise the next generated round trip replaces it. It can be exported as GPX, but a saved-route ride cannot be shared with a group as a ride plan. Not yet tried on the road.
- **Ride plans.** In the route preview, tap **Save as a ride plan** to keep the destination, its stops and route choices together. Plans appear on the Ride tab; using one restores its choices and asks for a fresh route. The share button sends the places and choices as a file. A friend opens it in ClusterNav and finds it in their own plans; other apps see its places as a GPX route.

## Choosing a route

- **Alternatives.** Apple Maps gives up to three from one request, drawn on the map behind the panel. Pick one in the list, or tap its line or time-and-distance label, then tap **Start**. **Avoid tolls** and **Avoid highways** look for routes again.
- **Route style.** Under **Ride settings → Routes**, **Fast** keeps the usual first route. **Flowing** selects the twistiest available alternative up to 60% longer than the quickest. **Twisty** does the same and, when highways are allowed, automatically looks once more without them; it keeps your own selection if you change it while searching. A **Twistiest** tag marks a clearly twistier route. You can also ask to **Look for a twistier route** yourself. Apple Maps does not support the paved-road preference, so it is hidden there; a provider that does offer it can only favour paved roads, not guarantee them. If you start a slower route on purpose, a faster one is only offered when it saves at least two minutes more than you gave up. A missed turn still leads to the quickest route. Routes worked out on the phone without signal ignore the style and the paved-road preference; they do follow the toll and highway choices.
- **Rehearse the route.** In the preview, open **Rehearse this route** to step through each turn and tap **Hear it**. The cue plays on the audio output in use, so it also checks the headset.

Routes are Apple's car routes, because Apple Maps has no motorcycle profile.

## While riding

- **Two turns close together.** When they come within 150 m of each other, the phone shows **Then** with the second one and says both together.
- **Old positions are never shown as directions.** A position at least 5 s old, worse than 50 m, invalid or in the future pauses turn directions on app-controlled surfaces. A disconnected dashboard or a suspended system display may retain its last content; clearing it has not been verified on hardware.
- **Cockpit.** Tap the gauge button for a black, high-contrast view of the next turn; tap the map button to go back. The screen stays awake while riding.
- **Map zoom.** The map is closer in slow streets and before a turn, and further away with more road ahead when fast. Moving the map stops it until you tap the arrow button. Turn it off with **Zoom the map with speed**. With a handlebar remote, + and - (or the up and down keys) move the map up to two steps closer or further than the speed would choose, until the ride ends. They need **Zoom the map with speed** on and the map on the screen. Not yet tried with a remote.
- **Voice.** Choose Detailed, Concise or Essential. Essential gives one cue near each turn and keeps warnings, rerouting and arrival, but skips routine traffic and group news. The speaker button repeats the last direction, and speech pauses if the headset disconnects. **Ride settings → Audio and voice → Voice** lists installed voices and plays a sample. A previously chosen voice that is no longer installed is identified; another available voice is used instead. Get more voices in iPhone Settings under **Accessibility → Spoken Content → Voices**. Directions speak English or Spanish; screens and Siri's answers are in English only. **Essential has not been tried on the road.**
- **Helmet headsets.** After a quiet spell, **Headset wake** can play a chime, a very quiet tone (**Silent**), or nothing (**Off**). The default is Chime with a 0.6 s lead; you can try 0.2 or 0.3 s while parked. Keep headset firmware current. Look for **Audio Multitasking** on Sena or **Parallel Audio Streaming** on Cardo, which may not work on some iPhones. **Headset wake settings have not been checked on a Cardo or Sena or tried on the road.**
- **Driving side.** Decides which way round roundabouts go and the side of U-turns. **Auto** follows the region set in the iPhone's settings, not where you are, so choose a side under **Ride settings → Routes → Driving side** when you ride in a country that drives on the other one. A change also applies to the ride in progress.
- **Missed turns.** Off the route, the app finds a new one. Above 20 km/h a route that carries on is preferred to one that turns you round, if it takes less than two minutes longer.
- **Sharp bends.** The next bend is shown when your speed and the bend's radius would need a strong lean, early enough to brake gently. The sharpest are spoken, at most every 20 seconds. This comes from the line on the map: bends the map doesn't show are missed, so no warning doesn't mean the road is clear. Turn it off in **Ride settings**.
- **Faster routes.** About every five minutes Apple Maps is asked whether another way is now quicker. It is offered when at least ten minutes are left and it saves two minutes or more (up to five on long rides), early enough to take the turn. Without a tap the ride switches to it after about 30 seconds, or sooner when the turn-off is near, but not while GPS is lost. After **Cancel**, nothing is offered for a quarter of an hour. Turn off **Ride settings → Routes → Switch unless I cancel** to change only when you tap **Switch**; an unanswered offer then goes away after a minute. It needs a connection, doesn't apply to GPX routes, and can be turned off altogether with **Look for faster routes**. Not yet tried on the road.
- **Traffic.** The same check keeps the arrival time up to date, and says so once the way ahead has become five minutes slower. It compares only the road still ahead, so a break doesn't count as a delay, and a jam that grows slowly does. Nothing is said when Apple's answers don't include the road you are on. Turn it off with **Warn about traffic delays**. It doesn't apply to GPX routes.
- **Weather along the route.** Off until you turn it on in **Ride settings**. The preview and ride show hourly forecasts for three to five points, including the ends and, where possible, stops or the highest part of a saved route. Rain, gusts, a large temperature drop and thunderstorms may be spoken once per ride, except with Essential voice. Similar forecasts are kept in memory for up to 20 minutes; there are no checks while offline or in Simulation mode. Arrival times are estimates, exclude time stopped, and later legs not yet calculated are approximated in a straight line. Forecasts cover only two days and can miss conditions between points; missing data or no warning does not mean the road is safe. Rounded route coordinates and your internet address go to Open-Meteo. Not yet tried on the road.
- **Road blocked.** Tap the no-entry button and choose how much to avoid: the next 500 m or 2 km. Every later route of the ride stays off that stretch, though crossing the road at a junction is still allowed. If every route uses it, places on either side are tried, up to 2.5 km away; if that fails too, you are told and the route stays. On a divided road there is often no way round until you turn back. The same button has **The road is open again**. On a GPX route you rejoin the line past the blocked part. Not yet tried on the road.
- **Hot phone.** When iOS reports that the phone is overheating, map animation and Lock Screen updates are reduced until it cools down, and friends in your group see you move every six seconds instead of every two. **Energy saving** in Ride settings does the same at any time.
- **Handlebar buttons.** A Bluetooth remote that works as a keyboard (BarButtons, WunderLINQ, SilverFox, Carpe Iter, Remotek, DMD and others) can repeat the direction (N or Enter), re-centre the map (C or L), skip the next stop (D), report a blocked road (B), turn spoken directions on or off (M) and zoom the map (+ and -). Pair it in the iPhone's Settings. It works only while ClusterNav is open on the screen and the phone is unlocked, and only during a ride. The answer is spoken, so with spoken directions off you hear nothing. **Ride settings → Display and controls → Handlebar buttons** shows what each button sends and lets you change it. On a DMD Remote 2, B is a single click. Need help and End ride can't be put on a button. **Not yet tried with a remote.**

## Crash detection

**Never tried on a ride. Thresholds are estimates.** This optional aid can miss a crash or raise a false alarm; do not rely on it as your only way to get help. Apple's own Crash Detection is designed for passenger cars.

Turn it on only after reading the disclosure under **Ride settings → Safety and emergency → Crash detection**. During a live navigation or Just ride session, it looks for an impact, a drop in fresh GPS speed and sustained stillness or tilt. Crash detection needs GPS speed readings before and after impact; missing speed can't be inferred from GPS positions. A phone drop may be ignored. Missing, old or inaccurate sensor evidence can prevent an alert. Motion delivery with the phone locked has not been verified.

A possible crash starts a 30-second warning with **I'm OK**, an alarm and spoken warning. If it is not cancelled, the screen offers to ask your group for help, to call the emergency number you saved, and a prepared message to an optional contact. **Nothing is sent and no call is made by itself**, because a pothole and a stop after it can look like a crash. Group help is not emergency services; it may wait for signal and delivery is not guaranteed. **I'm OK** after a group request asks the group to clear it, but the all-clear may not be delivered. Focus, notification settings, silent conditions or iOS suspending the app can prevent an alert or countdown from working.

**Rehearse the alert** is available while not riding and is local: it sends no group message or notification and never calls or texts anyone. Emergency numbers and the optional medical line stay on this phone in a protected record; the app warns if it cannot exclude the record from backups. You may opt to show the medical line on the ride's Lock Screen activity during a real incident; iOS privacy settings may hide it. Optional motion diagnostics retain a short bounded trace and the longest observed sampling gap in memory, without coordinates, until switched off or the app closes; sharing is always your choice. A trace cannot prove what happened after iOS stopped the app.

The app does not include a learned crash classifier or Apple's paid Critical Messaging capability.

## CarPlay

**Never run on a CarPlay screen.** The interface is built and tested against fake templates, not a vehicle. It requires Apple's navigation entitlement and a matching manually selected provisioning profile; the ordinary build does not include that entitlement. See [setup](setup.md#optional-carplay-signing).

The intended interface offers Home, Work, favourites, recent places and saved routes, then a choice of routes before starting. It has a separate map with template controls for panning, zooming and following, and shows current guidance, group calls and enabled route warnings. **End** ends the ride immediately; disconnecting CarPlay does not itself end a ride on the phone. The app requests that stale guidance be cleared; a suspended system display has not been verified to update within the expiry. At a stop between legs, continue on the phone only while safely stopped.

On a possible-crash alert, **I'm OK** cancels the current incident. **Hide** only hides the CarPlay alert; an active countdown keeps running, and the options described above wait on the phone if it expires.

The app keeps its existing protection against reading inaccessible settings immediately after a restart: unlock the phone once before a CarPlay-only launch. Neither locked-phone launch nor continued map following with the phone screen off has been verified on a device. While CarPlay is active, iOS may report the app as active even with the phone locked: the hidden phone map may still do work, and a failed automatic parked-bike lookup may not explain that Always location could be needed. The CarPlay map uses its own freshness-checked positions.

## Apple Watch

**Never run on a watch.** The optional companion is built separately and is not in the ordinary build; see [setup](setup.md#optional-apple-watch-build). Installation, pairing, screen layout, accessibility, background location and haptics have not been verified on a watch.

The intended screen shows the next arrow and distance from the phone. While parked, tap **Start cues** and allow the watch's location request; **Stop cues** ends the watch session, not the phone ride. The watch uses background location while that session is active. Left, right and other manoeuvres have distinct intended taps, with separate patterns for a sharp bend, group SOS, possible crash and arrival. A possible crash is intended to repeat the warning pattern twice, spaced apart; a group SOS uses it once. Taps may not be delivered, especially with the wrist down. Do not rely on them as your only directions.

The phone and watch must be reachable for immediate cues and the watch cannot be woken by a phone message. Old cues are discarded and old guidance is hidden. A current, fresh real crash incident can offer **I'm OK** when the phone is reachable; the phone accepts the request only if it still matches that incident. Sending the request is not confirmation that the phone acted on it. If the watch says the phone status is out of date or unreachable, check the phone. The phone-only rehearsal does not reach the watch.

On watchOS 11 and later the iPhone's Live Activity can also appear on the wrist without installing this companion, but it has no directional taps from this app.

## Without signal or GPS

- **Riding without signal.** Start with signal. The routes of the ride, later legs included, then stay on the phone until it ends, so **Continue** works at a stop without any. Off the route with no signal, the phone points the way back and gets a new route as soon as it can. Where an offline map is installed, the phone finds a new route by itself, for a motorcycle and from OpenStreetMap data; elsewhere a new destination needs a connection. Apple's map picture may be blank where it wasn't loaded before; Apple's terms don't allow an app to download it in advance. With an offline map of the area (**Ride settings → Maps and road alerts → Offline maps**), the app draws its own map from OpenStreetMap while the phone has no connection: roads and names in English, your position, a saved route or one worked out on the phone, and its pins. An Apple Maps route is not drawn on it, and neither are friends or the choice between routes. Apple's map returns about three seconds after the connection does, or after you leave the downloaded area; with a signal that comes and goes it waits half a minute. Tried on an iPhone, not yet on the road.
- **Offline maps.** In builds that name a server for them, **Ride settings → Maps and road alerts → Offline maps** lists regions to download: the map, and the road data the phone needs to find routes by itself. The download size and required free space are shown separately; the latter includes unpacking and 200 MB spare. A region is marked ready after installation and checking. Downloads use Wi-Fi unless you allow mobile data, wait while Low Data Mode is on, and carry on with the phone locked. Road alert data is imported separately. A route is found on the phone only when its places lie in regions you have. Regions follow a coarse grid and reach a little past their borders. Tried on one iPhone, and not yet ridden with.
- **Routes found on the phone.** They are marked **On this phone**. Their time knows nothing of traffic and is a rough guide, and it isn't refreshed on the way. Apple Maps is still asked first whenever there is signal; the phone takes over when there is none, or when Apple hasn't answered after five seconds. Avoid tolls, Avoid highways and Road blocked count for both. Not yet tried on a phone or on the road.
- **What works as a destination without signal:** saved places, Home and Work, recent places, pasted coordinates and full plus codes, links that hold coordinates, saved routes, ride plans, and holding a place on the map.
- **What still needs signal:** searching for a place by name, the name of a place held on the map, fuel and rest suggestions, short map links, traffic and faster routes, later legs fetched ahead, and group rides.
- **Places you ride to often.** Open a recorded ride in **History** and tap **Save as a route to ride again**, with or without at least 500 m at each end. It can be ridden with no connection, and if no route can be found to a place, your own routes that lead there are offered.
- **If the app was closed.** Turn on **Offer to resume interrupted rides** to also carry on after the app was closed with no signal.
- **Gaps in GPS.** When the last position is five seconds old or worse than 50 m, in a tunnel for example, turn arrows, distances and spoken turns stop on every surface the app controls. The phone shows **Guidance paused** and says once that directions are paused. They return with the next good position on the route. A dashboard that has lost its connection may keep showing its last arrow. Not yet tried on the road.

## Lock Screen, widgets and Siri

- **Live Activity.** The current turn, on the Lock Screen and in the Dynamic Island on supported devices; arrival is labelled as an estimate. When the activity is marked stale it shows guidance unavailable without a turn or action. System-managed updates during suspension have not been verified on a phone. On a ride without a destination it shows distance, time and recording.
- **Its buttons.** A no-entry button for a blocked road (the next 500 m) and, with a stop ahead, one to skip it. The answer is spoken. iOS ignores these buttons on a locked phone until Face ID or the passcode has unlocked it; Siri's "Road blocked" and "Skip the next stop" don't need that. Not yet tried on a phone.
- **Widgets.** When you left your bike, and one tap to Home, Work, your group or **Just ride**, on the Home Screen and Lock Screen. Unset shortcuts say **Set Home** or **Set Work**. If shared data cannot be read, the widget asks you to open ClusterNav to check instead of saying a place is not saved. Widget refresh timing has not been verified on a phone.
- **Siri.** "Ride home in ClusterNav" or "Ride to" Home, Work or a favourite finds the fastest route and starts. "Ride somewhere in ClusterNav" asks where to and only shows the route, because a name can be misheard or match another place. "Just ride", "Road blocked", "Find fuel", "End ride", "Ride status", "Skip the next stop" and "Message my group" work too, each followed by "in ClusterNav". The ones for use during a ride answer without opening the app. iOS allows ten such phrases for one app; previewing a route, finding the parked bike and "Connect to my bike" are still there as actions in the Shortcuts app. The last one helps in an automation: iOS doesn't start the app for Bluetooth once you have swiped it away. Not yet tried with a headset on the road.

## GPX routes

Tap **Import a GPX file** on the Ride tab, or open a `.gpx` file from Files. Tap the saved route to preview it, with its climb when the file has heights.

- **Turns** are worked out from the shape of the line, so there are no road names. Files with only a few points far apart are refused because they don't show which roads to take.
- **Joining it.** Away from the line, Apple Maps gives directions to it. **Join at the nearest point** skips the part before you. Without a connection, directions to the line come from the phone where an offline map is installed. Elsewhere start anyway: the phone shows how far away the route is and in which direction, and turns begin when you reach it.
- **Either direction.** The menu has **Ride it in reverse**, **Rename** and **Remove**. At the end of the route, **Ride back the same way** previews it in reverse.
- **Pins** in the file within 2 km of the route, such as passes, viewpoints and fuel stops, show on the map and are listed in the preview. Import older files again to get them.
- **Sharing.** The share button sends the whole line as a GPX file; the menu can leave out everything within at least 500 m of either end, for routes that begin at home.

Not yet tried on the road.

## Just ride

Tap **Just ride** on the Ride tab for a ride without a destination: live speed, time, distance, altitude, the map and your group. The dashboard shows no arrows. If recording is off you are asked about it first; afterwards the ride opens in History. If the app is closed during one, what was recorded is kept as an incomplete track, but the ride can't be resumed.

## Group rides

- **Start.** Tap the people button on the map, enter your name, and start a group; friends scan the QR code or open the link. Friends with ClusterNav (newer than v1.0) open it in the app. Anyone else can join in a browser. If you build the app with [your own relay](../relay/README.md), everyone in the group needs that build.
- **On the map.** Friends are arrows, with names, roles and estimated distances. Edge arrows point to friends outside the map; coincident riders share a labelled count. An old position is marked last known. Friends cannot be shown or focused on the offline map.
- **Messages.** One tap sends one, such as **Fuel stop** or **Wait for me**. **Sent** does not mean a friend has read it: a relay may confirm acceptance, but some cannot. A request waiting for signal may not be delivered. **Need help** asks this group only, not emergency services; after confirmation by the relay, it may be repeated for up to ten minutes. You can also set a meeting point.
- **Friends without the app.** The link opens a page where they enter a name and see everyone. They can share their position, send the same messages and set a meeting point, but only while the page is open and their screen is on; you see them as "Seen … ago" otherwise. Somebody who only watches shows as "Waiting for GPS". The page can't share a route or pick Lead or Sweep. **Not tried on a phone yet.**
- **Routes and roles.** **Share destination and stops** offers those places (not GPX lines); friends tap **Follow** to use them. Pick Lead or Sweep under **My place**, and how far apart is worth a warning.
- **Hazard pins.** While stopped, tap **Hazard** and choose a pin, such as pothole or gravel. Friends using the app can see it and get an approach warning. Pins expire after 30 minutes. **Not tried between phones on the road.**
- **Arrival callouts.** Turn on **Announce arrivals** under **Speak group ride news** to hear when a friend reaches the meeting point or a stop. This is off by default, and Essential skips these callouts. **Not tried on the road.**
- **Who sees you.** Everyone with the link can see your name, position, speed, direction and shared messages until you leave, end your ride, or 12 hours pass. Anyone with the link can pass it on; start a new group if it reaches someone you don't trust. Messages are end-to-end encrypted, so the relay can't read them.

Needs mobile data, and is not a way to call emergency services.

## Road alerts

In **Ride settings → Maps and road alerts → Road alert data**, use **Import hazard data** to select a compatible pack from Files. These packs are separate from downloaded map regions; removing one leaves its original file and offline maps alone. No alerts are available without a pack. Speed breaker alerts are on by default; camera alerts are off. Check local law before enabling cameras. The app can warn by banner, vibration and voice, including in Essential mode. Not every hazard is mapped. **Not tried on the road, including on divided roads.**

## Your bike

- **Other dashboards.** Scan on the Bike tab as usual; the kind of dashboard is shown and marked experimental. A Tripper Pod shows a six-digit code the first time, which you type in. A TVS needs its model picked first. For a Honda, delete the phone pairing on its dashboard first; RoadSync has to be paired again to go back. A Honda's Previous, Next, Back, Select, Mute and Menu buttons can do things too once you turn on **Use the dashboard's buttons** under **Ride settings → Display and controls → Handlebar buttons**: at first Select repeats the direction and, held, reports a blocked road. While the dashboard shows its own screen it passes on only Mute. Never tried on a bike. A Hero keeps its last arrow if the phone stops. Run **Check this bike** while parked. After a ride, answer its two questions and share the report: see [dashboard reports](dashboard-validation.md).
- **A display you build yourself.** Open HUD is this project's open protocol for a small handlebar display made from an ESP32 board and a round screen; [hud/README.md](../hud/README.md) has the parts, the wiring and the firmware. Scan on the Bike tab and tap **OpenHUD**. It takes the place of the bike: the app talks to one device, the bike's own dashboard or the display, never both, and calls it your bike. To change, tap **Disconnect**, scan and pick the other one. The display shows the next turn, both distances, the arrival time and the road name, a mark for a sharp bend, and a mark when someone in your group asks for help. Its button can be given the handlebar actions. The link is not encrypted. With no ride running and the phone locked, iOS pauses the app and the display says "No data". The firmware has been compiled and never run on a board; nobody has tried this on a bike.
- **A bike the app doesn't know.** **My dashboard isn't supported** reads its list of Bluetooth services, without sending anything, into a report. Parts of serial-like names are masked but the report could still identify a device. Review it before sharing; the issue form is public.
- **Parked bike.** The Bike tab shows the last saved spot, with walking directions back to it. It is saved when the bike disconnects during a ride or with the app open. **Save with the phone locked too** asks iOS to allow location always, so that it also works at any other time; that has not been tried on a bike yet. A link lost on the move saves where you next stop, and a spot you saved yourself at the same stop is kept; use **Save where it's parked** otherwise.
- **Test tools.** For use while parked: a step-by-step bike check, a manual checklist, and a Bluetooth console for seeing what the dashboard really does. The last two are under **Ride settings → Advanced and diagnostics → Diagnostics**. Confirm a named experiment before it sends test bytes. Review checklist notes and console logs before sharing them; they can contain what you entered.
- **Garage.** Open **Bike → Garage** to add a bike, set its odometer and log service and fuel. A selected or linked bike counts estimated ride distance even with history off. Suggested service intervals do not establish when work was done. Record the actual date and odometer for a service before due estimates and optional reminders are calculated. Older records are unchanged but need this confirmation too. Fuel economy needs two full fills and uses up to five full-to-full intervals, including partial fills. Costs use the phone's current currency; saved amounts are not converted if the currency changes. The menu beside a fill edits or deletes it, and a bike can be renamed or deleted with its records. **Distance counting and reminders have not been tried on the road.**
- **Documents.** Open **Bike → Garage → Documents** to import a photo or PDF. Up to 20 copies of 15 MiB each can be kept; imported images are resized and compressed. The original stays where it was, even when you delete a copy. Open the vault with Face ID or your device passcode; it locks after two minutes without interaction and when the app becomes inactive. Copies are sealed on this phone and aren't backed up; a new or reset phone won't have them, and removing the passcode makes them unreadable. Optional expiry notifications may show the document kind on the Lock Screen. The viewer has zoom, fit and PDF page controls; adjust brightness in Control Center. **Vault authentication has not been verified on a real iPhone. The vault and reminders have not been tried on the road.**

## History

- **Turning it on.** On the **History** tab, tap **History settings** and turn on **Keep ride history** or **Record GPS tracks** before a new ride. Both are off by default and work independently. A ride ended within a minute is not kept. One list groups rides by day, newest first, whether a ride has a summary, a track or both.
- **Finding rides.** Search by destination or date, or show only routes, group rides or free rides; **Clear search and filters** resets an empty search. Totals cover all rides in the chosen period, not filtered results, and are hidden while searching or filtering. **All time** includes archived totals whose individual summaries are no longer available. Destinations are kept by name; turn off **Remember destinations** in History settings to leave them out and remove those saved.
- **Ride details.** The recap labels GPS distance as estimated, elapsed time as including stops, and average speed as the mean of recorded samples. Chart gaps contain no interpolated reading; use the previous and next reading buttons or VoiceOver actions to explore them. **Export GPX** previews the exact points in the file. The default hides at least 500 m around each endpoint, with a wider trim for uncertain GPS fixes. Remaining points retain exact times and available telemetry; hiding ends does not make the ride anonymous. Nothing is exported if the trim leaves no points.
- **Ride picture.** **Share as a picture** previews an image with the date, whole-ride totals and route shape. It hides the start and end unless you say otherwise, and has no map or place names; someone familiar with the area may still recognise it. An empty outline cannot be shared.
- **Deleting.** Delete summaries and tracks separately. Deleting all summaries also removes archived totals; separately saved routes and exported copies remain. Summary JSON may include remembered destination names, but not GPS positions. Summaries are kept for up to 30 days, with a maximum of 100 rides. Tracks have a separate cap of 100 recordings and 20,000 points per recording.

## Privacy and problems

- **What is kept.** Ride history, GPS tracks and ride recovery are each opt-in, stored on the phone only, and left out of backups. The latest parked spot is saved by default, on the phone only; turn it off or forget it on the Bike tab. The [privacy policy](privacy.html) lists what leaves the phone and when.
- **Diagnostic log.** If something goes wrong on a ride, **Ride settings → Advanced and diagnostics → Preview and share diagnostic log** shows the app's recent events before you choose whether to share the same text file. It contains no locations, road names or people. Share it before closing the app; a shared copy remains where you send it.

## Limits

- Locked-screen and background operation on a physical device remain unverified. Declared background modes and simulator behaviour are not proof of reliability on the road.
- Road reliability is not validated and six-hour endurance has not been verified. Do bike checks while parked.
- Cluster timeout after disconnection remains unverified on the N250. The phone's battery is shown on one-colour Bajaj dashboards only; the signal bars beside it show the kind of network, because iOS doesn't tell apps the signal strength: four for 4G and 5G, two for 3G, one for 2G and none without internet.
- A bike that goes out of reach is reconnected by iOS when it is back in range, until you tap **Bike → Disconnect**. After about 300 failed connections in a row the app gives up until you open it again, start a ride or tap **Connect**.
- Real helmet or earphone voice output and sharing from another app's Share sheet still need device testing.
- The arrival time is Apple's route time scaled by the remaining distance. It is refreshed about every five minutes when Apple's answers include the road you are on, but not on GPX routes or without a connection.
- Right-hand traffic is new and has been checked against real Apple Maps routes, but not ridden. With the wrong driving side set, roundabout exits can point the wrong way.
- Turns are read from Apple's instructions in English and Spanish. In any other phone language they are worked out from the shape of the route alone, which leaves out more of them.
- iOS does not let this app answer phone calls or read caller names.
