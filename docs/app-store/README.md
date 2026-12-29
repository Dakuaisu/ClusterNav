# App Store listing

Text to paste into App Store Connect. The notes for the reviewer are in [App Review notes](../app-review-notes.md).

## Product page

Name, up to 30 characters:

```text
ClusterNav: Motorcycle GPS
```

Subtitle, up to 30 characters:

```text
Turn-by-turn on your dashboard
```

Promotional text, up to 170 characters. It can be changed at any time:

```text
No account, no ads, no tracking. Works with only your iPhone, and shows each turn on the dashboard of supported motorcycles over Bluetooth.
```

Keywords, up to 100 characters. Apple doesn't allow other companies' names here:

```text
motorbike,navigation,maps,route,twisty,roads,gpx,bluetooth,cluster,bike,ride,group,scooter,trip
```

Description, up to 4,000 characters:

```text
ClusterNav is navigation made for motorcycle rides. It finds the way with Apple Maps, tells you about each turn in good time, and can show the arrow, distance and arrival time on your motorcycle's own dashboard over Bluetooth.

You don't need a supported motorcycle. Everything else works with only an iPhone.

ON THE ROAD
• A large turn card, or a black cockpit view with one big arrow
• Spoken directions in English or Spanish, to your helmet or earphones
• A warning before sharp bends when your speed calls for it
• Looks for faster routes and traffic ahead about every five minutes
• One tap finds a way round a blocked road
• The next turn on the Lock Screen and in the Dynamic Island

PLAN THE RIDE
• Up to three routes, with the twisty one marked when there is one
• Avoid tolls or highways, and add up to eight stops
• Fuel, food and rest places on the way, with the minutes they add
• GPX routes in either direction, with their climb
• Or just ride: speed, time, distance and altitude without a destination

RIDE TOGETHER
• Friends on the map, with how far ahead or behind they are
• One-tap messages, a shared route and a meeting point
• End-to-end encrypted. Sharing stops when you leave, when your ride ends or after 12 hours

AFTERWARDS
• Where you parked the bike, and the walk back to it
• Ride history and GPS tracks if you turn them on, with GPX export and a picture to share

YOUR DATA
No account, ads or analytics. Your rides and places stay on your iPhone.

DASHBOARDS
The arrows were tested on the one-colour dashboard of the 2026 Bajaj Pulsar N250. Some Suzuki, TVS, Royal Enfield, Kawasaki, Honda, Hero and MV Agusta dashboards are supported from published information, and have not been confirmed on a bike yet. A step-by-step check in the app shows whether yours works. Run it while parked.

BEFORE YOU RIDE
• Set up your ride while parked, and follow the road and its signs, not the app.
• Routes are car routes, because Apple Maps has none for motorcycles.
• New routes need an internet connection.
• Location runs in the background during a ride, which uses more battery.
• Group rides need mobile data, and are not a way to call for help.

YOUR USE OF THIS REAL TIME ROUTE GUIDANCE APPLICATION IS AT YOUR SOLE RISK. LOCATION DATA MAY NOT BE ACCURATE.

ClusterNav is an independent app. It is not affiliated with or endorsed by Bajaj Auto, Suzuki, TVS, Royal Enfield, Kawasaki, Honda, Hero, MV Agusta or Apple.
```

After TestFlight, update the **DASHBOARDS** paragraph with what testers found. Apple doesn't accept unfinished features, so leave out dashboards that nobody could confirm.

## Screenshots

In [screenshots](screenshots/), numbered in order. Apple requires both sizes:

- `large-1320x2868` goes to **iPhone with Dynamic Island (large display)**.
- `medium-1206x2622` goes to **iPhone with Dynamic Island (medium display)**.

They show the real app in the simulator, with sample rides, places and friends and a simulated bike. From April 2027 Apple also requires a set for the iPhone Duo.

## Other fields

| Field | Value |
| --- | --- |
| Categories | Navigation, then Travel |
| Support URL | `https://dakuaisu.github.io/ClusterNav/support.html` (needs GitHub Pages, as below) |
| Marketing URL | `https://github.com/Dakuaisu/ClusterNav` |
| Privacy Policy URL | `https://dakuaisu.github.io/ClusterNav/privacy.html` (needs GitHub Pages: **Settings → Pages → Deploy from a branch → main, /docs**) |
| App Privacy | Data Not Collected, the same as the app's privacy manifest |
| Age rating | **Messaging and Chat** and **Shared Location**: yes, because of group rides. Everything else: no. It should come out as 4+ |
| Content rights | Yes, it shows third-party content, and you have the rights: Apple Maps through MapKit |
| Sign-in required | No |
| Copyright | `2026` and your legal name |
| Price, countries and EU trader status | Yours to decide |

## Encryption

App Store Connect doesn't ask about it, because the build answers with `ITSAppUsesNonExemptEncryption` set to `NO`. Every cipher in the app is Apple's own: AES-GCM and HKDF from CryptoKit for group rides, and RSA and AES from Security and CommonCrypto for pairing with a Honda. [Apple needs no documents for that](https://developer.apple.com/help/app-store-connect/reference/app-information/export-compliance-documentation-for-encryption/). The fixed XOR in the TVS Apache packets has no key, so it isn't encryption.

Apple adds that a [yearly report to the US government](https://developer.apple.com/documentation/security/complying-with-encryption-export-regulations) may still be needed. Change the answer if the app ever gets a cipher of its own or from a library.

## Licence agreement

Apple's [developer agreement](https://developer.apple.com/support/terms/apple-developer-program-license-agreement/) (3.3.3 F) says that a turn-by-turn app must have a licence agreement with a fixed safety notice. Apple's standard one doesn't have it. [license-agreement.txt](license-agreement.txt) does, along with Apple's [minimum terms](https://www.apple.com/legal/internet-services/itunes/dev/minterms/).

Replace the square brackets with your details, then paste it under **App Information → License Agreement**. Apple requires a name, address, phone number and email address in it, and anyone can read it on the app's page. No lawyer has checked it.
