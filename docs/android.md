# Android app: the plan

**Decided on 2026-12-29. Nothing has been written yet.**

On 2026-12-30 it was decided to port the whole app, with this as its first part. The task is written down in the
[prompt for the Android port](android-port-prompt.md).

The first Android app reads the turn-by-turn notification that Google Maps shows while it navigates, and sends the turn to the bike's dashboard. It draws no map and finds no routes. The rider plans and rides with Google Maps as usual.

## Why this way

- **No cost for each rider.** Google's own navigation kit would cost about $8 for 1,000 destinations in India, after 7,000 free ones a month.
- **Google Maps stays as it is**, with its live traffic, place search and two-wheeler routes.
- **It is the quickest way** to find out how the dashboards behave with Android phones.
- **Others do it.** [Navigation for KTM motorcycles](https://play.google.com/store/apps/details?id=com.undingen.maps4ktm) works like this and is on Google Play.

An iPhone app can't do the same: iOS lets no app read another app's notifications.

## How it works

1. The rider allows notification access, once, after the app has said what it reads and why.
2. The rider starts navigation in Google Maps.
3. The app takes the arrow, the distance, the road and the arrival time from the notification.
4. It turns them into the packets the dashboard understands and sends them over Bluetooth, as the iPhone app does.
5. When the notification goes, or can't be read, the dashboard is cleared. An old arrow must never stay, and a turn that isn't understood is not guessed.

It is to be written in Kotlin. The packet formats are in [protocol provenance](protocol/provenance.md), and the test vectors of RideCore can check the Kotlin encoders too.

## What Google Play asks for

- Reading navigation notifications is the app's main purpose, and the listing says so.
- A screen in the app says what is read and why, and asks for consent, before Android's own setting opens.
- Only notifications of navigation apps are looked at. Nothing from them is kept, sold or sent anywhere but to the bike.
- A privacy policy, and the data safety form in the Play Console.

No rule against this use was found on 2026-12-29 in Google's pages on [sensitive permissions](https://support.google.com/googleplay/android-developer/answer/16558241) and [user data](https://support.google.com/googleplay/android-developer/answer/10144311). Google still reviews each app, so approval isn't certain.

## Risks

- **A Google Maps update can break it.** In September 2026 a rider reported that the turns of the KTM app had stopped after one. Android's newer live notifications have broken such readers as well. The reader needs tests with recorded notifications, and a quick way to publish a fix.
- **Languages.** The notification is in the phone's language. English comes first.
- **Phone makers** that stop apps in the background may cut the connection to the bike.

## Later

- **Maps and routes of our own**, from the same OpenStreetMap files as the iPhone app's [offline maps](offline-measurements.md), so that the app no longer depends on Google Maps.
- **Mappls (MapmyIndia)** for live traffic and Indian place search, if its terms and prices suit. To be asked first.
- **Google's navigation kit** only as a paid extra, if at all. See the [cost model](cost-model.md).

## To settle before starting

- [ ] An Android phone to test with
- [ ] A Google Play developer account
- [ ] Which dashboard comes first. The owner's Pulsar N250 is the only bike at hand
- [ ] Whether the app is free or paid
