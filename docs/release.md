# Releasing to TestFlight and the App Store

Every step here is the owner's: they need a paid membership, a signature, a legal name or a motorcycle. Nothing in it has been done yet. The scripts named have been run without signing; what only a signed run can show is said where it comes up.

## 1. Decide whether to release now

The eight parked checks of the [support matrix](support-matrix.md) ("Release gate") stand at 0 of 8, and the README calls this a development build. A TestFlight build for a few riders you know is one answer.

*Done when* you have written down which it is.

## 2. Decide under which name and identifier

- An individual membership shows your legal name as the seller.
- The [licence agreement](app-store/license-agreement.txt) needs a name, address, phone number and email address that anyone can read.
- Trader status has to be declared for the EU, even if you don't sell there.
- Choose the bundle ID now. It can't change once the app record exists, and it must be one that no free Personal Team has registered.
- Leave mainland China out. It is reported to want a filing number, and to refuse apps that use CallKit, which ClusterNav uses to notice calls. Neither was checked in a primary source.

*Done when* the name, the address and the bundle ID are fixed.

## 3. Enrol

99 USD a year. In India only through the **Apple Developer** app, with a photo ID; the price in rupees is shown at the end.

*Done when* [developer.apple.com/account](https://developer.apple.com/account) shows the membership.

## 4. Team and identifiers

1. Add the paid team under **Xcode → Settings → Accounts**.
2. Put `N250_DEVELOPMENT_TEAM` and `N250_BUNDLE_ID` into `Config/Local.xcconfig`, which is never committed.
3. Run the app once on your iPhone from Xcode. That registers the phone.

*Done when* Apple's website lists three App IDs, `<bundle id>`, `<bundle id>.widgets` and `<bundle id>.share`, each with App Groups, and the group `group.<bundle id>` on all three. If the group is missing, register it by hand.

## 5. App Store Connect

Accept the agreements; a free app needs no banking. Create the app record. The [listing](app-store/README.md) has the texts and answers: name, categories, age rating, content rights, licence agreement, privacy policy, App Privacy ("Data Not Collected", which holds only with `N250_WEATHER_HOST` empty or once Open-Meteo's logs are settled: they may keep the rounded points for 90 days), price, countries and trader status.

*Done when* no field of the version page is marked as missing, apart from the build and the screenshots.

## 6. The two web pages

Put an address that you read into `docs/support.html`, in both places where it says `[SUPPORT EMAIL]`, and push. Then enable GitHub Pages:

| Option | What it means |
| --- | --- |
| **Settings → Pages → Deploy from a branch → main, /docs** (what the app and the listing expect) | The address is the one built into the app. Every file committed under `docs/` is on the site. The site's front page answers 404; only the two pages matter. On a free GitHub plan the repository probably has to be public; the Pages settings say so. The reading of the export rules needs it public anyway |
| A workflow that publishes only the two pages | The same address if they sit at the top of what it publishes, and nothing else is on the site. It needs a workflow with write access to Pages. Not built |
| Another host or a domain of your own | Another address, so a new build of the app and a changed test. Not planned |

*Done when* `scripts/release.sh links` says `LINKS PASSED`, and both links under **Ride settings** open on a phone.

## 7. The video

One take on the Pulsar: start a ride, lock the phone, the voice audible, the arrow on the dashboard, the Lock Screen. Its link goes into the [review notes](app-review-notes.md) in place of the line in square brackets.

*Done when* the link opens in a private window.

## 8. Build and upload

```sh
scripts/release.sh check                       # unsigned: layout, versions, privacy, sizes
BUILD_NUMBER=<n> scripts/release.sh archive    # higher than the last upload of this version
scripts/release.sh export
scripts/release.sh validate
scripts/release.sh upload
```

Run them one at a time the first time, and read each result. Without `BUILD_NUMBER` it is the date and time. `validate` and `upload` sign in with an App Store Connect key (`ASC_KEY_ID`, `ASC_ISSUER_ID`, `ASC_KEY_PATH`) or an Apple Account (`ASC_USERNAME`, `ASC_PASSWORD_ITEM`); the `.ipa` can also be dragged into Apple's Transporter app.

The first run settles what nobody could try without a membership:

- whether Xcode registers the App Group for the paid team by itself;
- whether a key alone is enough to sign and upload. If not, the account in Xcode and Transporter are the way;
- whether Apple accepts the icon and the two extensions.

Then set the tag the script suggests and push it: the published source has to match the build, which the export position relies on. Don't use a tag that begins with `v`; it would publish the unsigned build on GitHub.

*Done when* the build appears under **TestFlight** and no email from Apple names a missing API declaration.

An unsigned Release build of 29 December 2026 came to 35.6 MB, 16.6 MB zipped: 15.3 MB is the app's own code with the routing library, 8.3 MB the map framework and 5.6 MB pictures.

## 9. TestFlight

Fill in the test information from the [listing](app-store/README.md#testflight). Start with an internal group. The first build for an external group goes through Beta App Review, with the same notes. Then turn on the public link. A build expires after 90 days. To withdraw one, expire it; the next needs a higher build number.

*Done when* somebody outside your team has installed it.

## 10. Once there is a link

Add a first row to the install table in the README, `| [TestFlight](<public link>) | An iPhone with iOS 17 or later |`, change the sentence above it, and update the App Store row of the support matrix.

## 11. The App Store

Rewrite **DASHBOARDS** in the listing with what testers found, and leave out what nobody could confirm: Apple doesn't accept unfinished features. That includes the word "experimental" in the app, which a reviewer may read that way. Look once at the sixteen screenshots for makers' logos. Upload both sets, the notes and the video, and submit.

If Apple refuses the `bluetooth-peripheral` background mode, take it out of `UIBackgroundModes` in `project.yml` and out of the test `theAppDeclaresTheBackgroundWorkItDoes`. It serves one dashboard, which nobody has confirmed.

## 12. Later

- Screenshots for the iPhone Duo, before April 2027.
- Keep the relay deployed, and without logs: the App Privacy answer rests on that.
- Possible with the membership, and not built: weather from WeatherKit (500,000 calls a month are included), Universal Links for invitations (the first paid-only entitlement; [CONTRIBUTING.md](../CONTRIBUTING.md) has the recipe), and a tip jar, which needs the Paid Apps Agreement, tax and banking, and contradicts "no purchases" in the notes and the listing.
