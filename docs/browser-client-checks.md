# Checks for joining a group ride in a browser

The page behind an invitation has been tried only in Chrome on a Mac and in Safari in the iPhone simulator. Go through this with one iPhone and one Android phone before the real relay gets a new version of it: installed apps and every invitation share that relay.

First put it under another name, from the `relay` folder:

```sh
npx wrangler login
npm run deploy:staging   # prints https://clusternav-relay-staging.<you>.workers.dev
```

Below, `<staging>` is that host. An invitation is `https://<staging>/join#` and 22 letters or digits; all who are to meet need the same one. Do it parked, and with a made-up group.

Date: ____ iPhone and iOS: ____ Android phone, version and Chrome: ____ Commit: ____

| # | Check | Pass or fail, and what was seen |
| --- | --- | --- |
| 1 | From a computer: `curl -sI https://<staging>/join` shows a `content-security-policy` with `connect-src 'self' https://tiles.openfreemap.org`, `referrer-policy: no-referrer` and `x-content-type-options: nosniff`. `curl -sI https://<staging>/join/` answers 307, `curl -sI https://<staging>/.DS_Store` 404. `curl -sI -H 'Accept-Encoding: br' https://<staging>/vendor/maplibre-gl-6.23.1/maplibre-gl.mjs` shows a `content-encoding` and `immutable` | |
| 2 | iPhone, Safari: open an invitation from a chat. The page loads, the address shows `/join` without the 22 characters, and **Open ClusterNav** opens the app | |
| 3 | Join in Safari. Neither "No connection" nor "This browser blocks the connection to the relay" stays on the page | |
| 4 | Reload. **Rejoin your last ride as …** is offered, and the other phone shows one rider, not two | |
| 5 | **Show the map**: the map and its credit appear. Turn it off: the sketch is back | |
| 6 | **Share my position**, then lock the phone for a minute. The other phone shows "Seen … ago" after about 25 seconds, and the rider live again within about 10 seconds of unlocking. On the unlocked phone, a friend who stopped meanwhile is shown as old at once | |
| 7 | **Keep the screen on**: two minutes without a touch, the phone lying still. The other phone must not show "Seen … ago" meanwhile. Again in Low Power Mode, noting what the page says | |
| 8 | **Fuel stop** ends in "Sent". **Need help** asks first, then the other phone shows the red banner; **All good** clears it | |
| 9 | **Meet where I am** puts the flag on the other phone. **Call it off** removes it | |
| 10 | Add the page to the Home Screen. It opens without a ride. Paste the link and join. Try **Keep the screen on** there. Switch the network off and open it again | |
| 11 | Open the link inside a chat app's own browser. Is the hint shown, and does sharing work? | |
| 12 | **Leave the group**: "… left the group" on the other phone | |
| 13 | Android, Chrome: 2 to 9, 11 and 12, without the app. Switch to another app for a minute and back. Choose approximate location: the page says so. Install the page, then tap an invitation in a chat: does the installed page open with the invitation? | |
| 14 | The app and a browser in one group. This needs a build of the app whose relay is `<staging>` (see "Run your own" in [relay/README.md](../relay/README.md)). The app shows the browser's rider as an arrow, says that they joined and speaks a note. The browser shows the app's rider, "· Lead" after **My place**, a shared route as pins and a list, and the app's **Need help** as the red banner. A browser that only watches is "Waiting for GPS" on the iPhone | |
| 15 | Write the date, phones, versions and results into [support-matrix.md](support-matrix.md) | |

Only then, `npm run deploy` for the real relay. From then on every invitation, also one sent before, opens the new page. Afterwards `npx wrangler delete --name clusternav-relay-staging` removes the trial.
