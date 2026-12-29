# Dashboard reports

ClusterNav talks to several makers' dashboards from what others have published. Apart from Bajaj's, none has been tried with this app yet. This page says how to check one on your bike, and how a report is judged.

## For riders

You need the app, your bike and about fifteen minutes parked. Use the form under [New issue → Dashboard report](https://github.com/Dakuaisu/ClusterNav/issues/new?template=dashboard-report.yml). Send what you have, also when nothing worked: that is as useful.

**Parked**

1. Park, ignition on, engine off. Close the maker's own app, and disconnect other phones.
2. On the **Bike** tab, connect. Note what the **Dashboard** row says.
3. Tap **Check this bike** and go through it to its report, which saves it.
4. For the photo and for what happens when the link stops: tap **Start over**, go on to step 6, and tap **1. Show a right-turn arrow**. This one stays for 60 seconds; the app takes the four sample arrows away after 5. Take the photo. Then switch Bluetooth off in the iPhone's Settings and count the seconds until the arrow goes, or note that it stayed. Switch Bluetooth on again and leave the screen without tapping **Next**, so that the saved check is kept.

**On a ride**

5. Start a ride with a route and at least five turns. Keep the phone locked for at least two minutes of it. If the dashboard and the road disagree, follow the road.
6. Park. Open **Check this bike** again and answer the two questions under **Last finished check**.
7. Tap **Share the report** there and paste it into the form. For the second report, tap **Bike → Disconnect**, then **My dashboard isn't supported → Look for dashboards**, choose the bike, and share.

If the app doesn't know your dashboard, only the second report is possible, and it is what a new dashboard starts from. Bajaj's N160 and colour dashboards use the same form.

## The rule

Each model has one of these words in the [support matrix](support-matrix.md#other-dashboards):

| Word | What it takes |
| --- | --- |
| **Never tried** | No report with this app on that model |
| **Parked only** | Points 1, 5 and 6 below |
| **Rider-verified** | All six points |
| **Does not work** | Any answer in the report is "fail". The note says which |
| **Not supported** | The app has no messages for it |

One issue has to show, from one bike and with the app version that was current:

1. a check report whose `result` is "Works as tested (parked)" and whose `reconnect` is "pass";
2. `lockedPhone` and `moving` both "pass";
3. answers about riding with at least five turns, no wrong arrow, a distance that counted down and an arrow that went at the end;
4. what the dashboard does when the link stops. One that keeps its arrow needs a warning in the app, as the Hero has;
5. a photo or video of a test arrow;
6. a `dashboard` that matches the row.

A credible report of a failure on the current version takes the word back in the next commit. A commit that changes the bytes a dashboard is sent puts its rows back to **Never tried**, unless the report didn't depend on the changed packets; the note says which.

## For the maintainer

The owner of the repository decides. A pull request may propose.

First edit any serial number, plate or name out of the issue. Then one commit for each report, "Record a rider's report of the <model>", which changes the row in the matrix and names the issue.

The app marks a whole dashboard as experimental, not a model. The mark goes only when every model in its rows is rider-verified: a warning too many is safe, one too few is not. The commit that takes it off, "Stop marking the <dashboard> experimental", changes all of these:

- `isExperimental` in `ClusterDriver.swift`, and the test `onlyDashboardsARiderHasConfirmedGoUnmarked`;
- `README.md`, the sentence under **Dashboards** and its table;
- [provenance](protocol/provenance.md), under "Other dashboards (experimental)";
- the [user guide](user-guide.md), "Other dashboards";
- the [App Store listing](app-store/README.md), DASHBOARDS;
- the welcome card in `OnboardingView.swift`, and the text under the experimental dashboard in `BikeView.swift`.

If one model of a dashboard is confirmed long before the others, the mark can be split. Add `static let riderVerifiedModels: Set<String>` and `func isExperimental(model: String?) -> Bool` to `ClusterProfile`, with the `model` words of the check report, and let the experimental section of `BikeView` read it. The list of a scan keeps the mark of the whole dashboard, because the model isn't known before connecting. This is not built.

## Bench checklists

For dashboards the app cannot talk to yet. None so far. Results go into the form's "Bench checklist".
