# Contributing

Reports from riders help most: what your dashboard showed, on which motorcycle. Code is welcome too, under the rules below.

## Building and signing

The [setup guide](docs/setup.md) has the steps. A free Apple team is enough. Your team and bundle ID go into `Config/Local.xcconfig`, which is never committed.

## Running the tests

```sh
scripts/test.sh core    # the shared logic, on the Mac
scripts/test.sh app     # the app on a simulator
scripts/test.sh relay   # the group ride relay and its page; needs Node.js
```

A change in behaviour comes with its test. UI tests use XCTest, everything else Swift Testing. Say what you could not try, above all on a motorcycle.

## Commit messages

One sentence that says what the rider or developer gets, as an instruction: "Keep the waits between connection attempts short". No prefix, no full stop, one concern in each commit, and no co-author or tool lines.

## Not without an issue that agrees it first

- Private or undocumented Apple APIs.
- Code for analytics, crash reports, advertising or tracking, or a request to a host the app doesn't already contact.
- Any dependency. A new one is pinned with `exactVersion:`, and its licence goes into [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
- An entitlement, purpose string, background mode or URL scheme.
- A cipher that is not Apple's own.
- Accounts, purchases or ads.

Apple's review guidelines hold the developer responsible for everything in the app, other people's code included, and guideline 2.5.1 allows public APIs only.

## No paid-only entitlement in the default set

The three `.entitlements` files hold the App Group and nothing else, so that anyone can build the app with a free team. `scripts/release.sh check` looks at them. By Apple's table, these need a paid membership: Associated Domains, Push Notifications, Siri, WeatherKit, iCloud, Sign in with Apple, In-App Purchase, Apple Pay, Game Center, NFC, Time Sensitive and Communication Notifications, Network Extensions, Personal VPN, Access Wi-Fi Information and App Attest.

If one is ever needed, keep two sets. This was checked twice on copies of the project with XcodeGen 2.46.0 by reading the build settings. It has never been applied, or tried with a signed build.

1. Remove the three `entitlements:` blocks from `project.yml`. XcodeGen sets `CODE_SIGN_ENTITLEMENTS` on each target from them, which beats any `.xcconfig`.
2. Give each of the three targets `CODE_SIGN_ENTITLEMENTS: Config/Entitlements/$(N250_ENTITLEMENTS_SET)/$(TARGET_NAME).entitlements` in `settings.base`.
3. Add `N250_ENTITLEMENTS_SET = personal` to `Config/App.xcconfig`, above the `#include?` line.
4. Write both sets by hand: `Config/Entitlements/personal/` with the App Group only, and `Config/Entitlements/store/`.
5. Whoever releases chooses `store`, in `Config/Local.xcconfig` or with `N250_ENTITLEMENTS_SET=store` on the command line.
6. In the same commit, point the workflow step below and the entitlements check in `scripts/release.sh` at the personal set.

## The unsigned build depends on one file's text

In `.github/workflows/build-unsigned-ipa.yml`, the step "Record the App Group" replaces the literal `$(N250_BUNDLE_ID)` in `ClusterNav/ClusterNav.entitlements` and signs the `.ipa` with the result, so that sideloading tools can read the group's name. If the file's path or that text changes, nothing is replaced and the `.ipa` silently carries a wrong group.

## APIs that need a declared reason

Apple refuses an upload that uses certain APIs without saying why. Run `scripts/privacy-check.sh`.

## Licence of contributions

By opening a pull request you confirm that the contribution is your own work, or that you have the right to submit it. You license it to everyone under the licence of the directory it is in: the [PolyForm Noncommercial License 1.0.0](LICENSE.md), unless that directory carries a LICENSE file of its own. You also give the project's owner a non-exclusive, perpetual, irrevocable, worldwide, royalty-free licence to use, change and distribute it under other terms, which is what lets the owner publish the app on TestFlight and the App Store. No lawyer has checked this text.
