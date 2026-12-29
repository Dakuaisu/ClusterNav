# Protocol provenance

ClusterNav's cluster encoders are a Swift port of Ride Relay (MIT, © 2026 Mano K):

- Repository: https://github.com/manov-ik/ride-relay
- Pinned commit: `530632e4ae116645a16710a15f73e492159a7699` (v1.7, 2026-10-26)
- Files the port follows (SHA-256 at the pin):
  - `app/src/com/bajajnav/relay/TbtFrame.java` `fe6e783777c8739c97e6d60fbe30748a89150db64acce74a7e902a9b460b2107`
  - `app/src/com/bajajnav/relay/Pack.java` `a190a94471f0d63bfab00a73adfe67a564e56592e1f550db0a077b969fe3040e`
  - `app/src/com/bajajnav/relay/GeneralPacket.java` `d742b6a400f09c5eb6005b5000c9f7535c02067aa40731850270a283447d7508`
- Also read: `docs/PROTOCOL.md`, `ClusterLink.java`, `RelayService.java`, `NavParser.java` (blink rule).

No upstream code is redistributed; the MIT notice is in [THIRD_PARTY_NOTICES.md](../../THIRD_PARTY_NOTICES.md).

## Oracle

`scripts/oracle/generate-vectors.sh` compiles the three pinned files **unmodified** with two oracle-only
stubs (`android.os.Build.MODEL = "iPhone"`, a `PhoneBridge` reporting no call) plus `VectorGen.java`, and
writes `Packages/RideCore/Tests/RideCoreTests/Resources/golden-vectors.json` (synthetic inputs only).
`--check` regenerates and diffs. Java is a development-only dependency.

## Behaviour pinned by the vectors (not by upstream comments)

| Topic | Observed upstream behaviour | RideCore |
| --- | --- | --- |
| Distance | Not true 16.16: low word is decimal hundredths, truncated via `double`. 4,350 m → `4.34 km`; 1,999 m → `1.99 km` | Same arithmetic (deliberate fix deferred until bench evidence) |
| Units | Byte 0 bit4 = step unit (1 = metres), bit7 = PM; byte 12 bit0 = total unit, bits 2-3 = GPS active | Same |
| Stop frame | **Not** 48 zeros: `10 00… 05 (byte 12) … 15 (checksum)` | Same; cluster reaction to be observed (task 9/20) |
| Text | `[^0-9A-Za-z.]` → one space per code point, trimmed, first 31 bytes kept (the appended "." is cut) | Same |
| Out-of-range input | Silently wraps (hour > 15, exit > 15, km > 65,535) or clamps negatives | **Rejected**; the session clears the dashboard instead |
| Unknown maneuver | Upstream maps to wrong-way (66) | **Suppressed** (clear), never wrong-way or straight |
| Blink | Icon + 32 when step < 100 m, except destination | Same |
| Roundabout exit | High nibble of byte 7 (upstream relay actually always sends 0) | The Apple build uses route geometry and step text to derive an exit direction, then `RoundaboutCalibration.n250` maps it to an angle; unknown/undrawable → dashboard cleared |
| General status | Legacy 55 bytes (no checksum) / V2 89 bytes (checksum @88); heartbeat shared, wrapping | Both profiles. `legacy55` by default on one-colour Bajaj dashboards, none on colour ones until the rider picks one; see [below](#phone-status-packet). |

## Phone status packet

`legacy55` is what the N250's one-colour dashboard draws: the owner's bench test showed the battery and the signal bars,
and [@K3rrs0nix](https://github.com/K3rrs0nix/ClusterNav) reports the same on a Pulsar N250 UG 2026 in Venezuela. Other
projects send this layout to an [N160](https://github.com/AnishUdupaN/bajaj_ride_connect) and an
[N160S](https://github.com/RahulGorai0206/Pulsar-N160S-NavBike), whose author found that the longer one garbles names
there. [PulsarNav](https://github.com/nikhilmaity00/pulsarnav) sends colour dashboards `v2_89` instead, which this app
has never tried, so they get nothing by default. PulsarNav also puts a checksum in byte 54 and says that some dashboards
disconnect without it. Ride Relay and the other two leave that byte empty, as this app does, and neither N250 needed it.

It goes out every second, as in [n160tbt](https://github.com/hyderus/n160tbt), whose author read that interval in Bajaj's own
app, and in both projects above. [Nightbeam](https://github.com/realpervez/Nightbeam), a fork of this app, reports that a
one-colour Pulsar N160 draws no arrow without it. That dashboard also has the playlist channel (0510), so only favourites
(0910) and recent calls (0B10) mean a colour screen.

## Open hazards (need the parked-bike test)

- Whether the N250 needs status packets to keep the link up.
- Whether the stop frame clears the N250 display, and the cluster's own timeout after link loss.
- Roundabout (owner bench 2026-11-12): byte-7 high nibble is an exit **angle** on a fixed picture (entry at
  bottom, 1/8 turn per step), not an exit count. Glyph 85 sweeps clockwise (1 sharp left … 7 sharp right),
  glyph 78 anticlockwise (1 right … 6 sharp left). Upstream's cw→78 naming is reversed for drawing; RideCore maps
  clockwise → 85, anticlockwise → 78.

## Other dashboards (experimental)

Written from public projects at these commits. **None has been tried with this app on a bike.** The [support matrix](../support-matrix.md#other-dashboards) records each rider's report.

| Dashboard | Source | Compared with it |
| --- | --- | --- |
| Suzuki Ride Connect | [Zuki Nav](https://github.com/th4rv4/Zuki_Nav) `0ae80ee` (MIT); [RogerDash](https://github.com/rooo1/RogerDash) `6687784` (Apache-2.0) also read | 10,000 greeting packets identical, and 10,000 status packets with byte 2 set to Zuki Nav's fixed `1`; this app sends the phone's battery level there, as RogerDash does. Of 40,000 navigation packets, 11,678 identical and the rest different only in the distances and checksum: this app cuts where Zuki Nav rounds, so it never shows more, and at most 100 m less below 100 km |
| TVS Ntorq | [Ntorq Companion](https://github.com/lagzenthakuri/ntorq-companion) `65b7194` (MIT) | 30,000 control, clock and text packets identical |
| Royal Enfield Tripper Pod | [WazeTripper](https://github.com/jnsdias/wazetripper) `7c4235d` (Apache-2.0); [interceptor650-mfd](https://github.com/SumedhSankhe/interceptor650-mfd) `30848a1` (Apache-2.0) also read | 30,000 navigation packets identical |
| TVS Raider and Jupiter 125 | Facts from [Disha](https://github.com/sameeramperera/Disha) and [JupiterXonnect](https://github.com/kavangcb29/JupiterXonnect) (no licence; nothing copied) | Same packets and arrow numbers as the Ntorq |
| TVS Apache RTR 160 2V (2025) | [apache-nav-bridge](https://github.com/FayasMohammedM/apache-nav-bridge) `b1b21b0` (MIT); arrow numbers also in [apache-rtr-200-companion](https://github.com/hashir-one/apache-rtr-200-companion) `d4f7053` (MIT) | Three packets recorded from the maker's app identical. Only the right turn was in the recording |
| Kawasaki Rideology (BLE5) | [Wazeology](https://github.com/agstrc/wazeology) `ff0fe8a` (Apache-2.0); facts from [KawaNav](https://github.com/Darthbob/kawa-nav) (GPL, nothing copied) | 30,000 navigation packets and all ten setup questions identical |
| Hero Xpulse 210 | [EasyTurnbyTurn](https://github.com/panzcakes/EasyTurnbyTurn) `c7e6556` (MIT); facts from [xpulse](https://github.com/iammohan01/xpulse) and [heroxp](https://github.com/jowinjohnchemban/heroxp) | 30,000 navigation packets identical |
| Honda RoadSync | [ScooterLink](https://github.com/gdorgian/ScooterLink) `0a5a53c` and [OpenRideSync](https://github.com/eddie772tw/OpenRideSync) `6775ab1` (MIT); facts from [RoadSyncProbe](https://github.com/vladansw/RoadSyncProbe) | Screen and registration bytes as recorded; pairing played through against a scripted bike; button bytes as published, not recorded by us |
| MV Agusta | Facts from [VegaBridge](https://github.com/Seji64/VegaBridge) `3ba1c45` | Shapes as recorded |

The comparison was made once, on 2026-12-23, by running the projects' own encoders on random inputs. It is not part of
the test suite, which has a small set of published and recorded packets. It shows that the packets are the same as
theirs, not that a dashboard draws them.

- Suzuki and Tripper service numbers are also used by unrelated gadgets, so nothing is written unless the name fits too.
- Suzuki's colour (TFT) scooters, "SC...", are refused: owners report that they accept these packets and draw nothing.
- TVS models that ask for a reply made with TVS's own key are refused. The key is not in this app.
- Tripper Pod: the phone connects to the Pod and also offers a service that the Pod writes its answers to. The Tripper
  Dash (Himalayan and Guerrilla 450) is a different device and is not supported.
- TVS models share one Bluetooth service but not one set of packets, so nothing is sent until the rider has picked the
  model. The iQube numbers its arrows differently and is refused by name.
- Hero's dashboard never drops an old picture by itself. Clearing sends "cancelled" and then the phone's status, which
  replaces it. If the phone or Bluetooth stops, the last arrow stays.
- Honda: on first pairing the phone makes a key and the bike answers with one of its own, kept in the Keychain. No key of
  Honda's is involved. The bike keeps one phone, so RoadSync has to be paired again afterwards. One owner's PCX stopped
  showing its phone screen after extra colours were registered, until paired again; only RoadSync's own are used here.
- MV Agusta is asked for no settings and is not told where the ride goes.
- Bajaj's colour dashboards have no blinking arrows for close turns; they are recognised by their extra channels.

### Handlebar remotes

The keys that remotes send, and what other apps do with them, are from MyRoute-app's support article "Bluetooth controllers" (modified 2026-03-26), OsmAnd's page "Interact with map", Kurviger's "Remote Control Support" (2026-08-04) and the manual of the DMD Remote 2. Facts only from WunderLINQ-iOS (GPL-3.0) and BarButtons_HBC_Evo (CC BY-NC 4.0); nothing copied. **No remote has been tried with this app.** The times that tell a short press from a long one follow what others use and were never measured.

### Looked at and left out (2026-12-23)

| Dashboard | Why |
| --- | --- |
| Vespa and Piaggio | The link opens only after answering a check with a formula and a fixed code from the maker's app |
| Yamaha (Garmin screens) | Shows pictures drawn by the phone, not arrows, over a link meant for the maker's app |
| BMW | Classic Bluetooth, which iPhone apps can't use |
| KYMCO Noodoe | Classic Bluetooth and uploaded pictures |
| CFMoto, Benelli, QJMotor, Royal Enfield Tripper Dash, Ducati | Live video over Wi-Fi |
| Ather | Needs a code taken from the maker's app |
| Zero | Its Bluetooth service is shared by unrelated devices and no name to tell it by is published |
| Harley-Davidson X440 | Its only published protocol has never been tried on one, and disagrees with others |
| TVS iQube, Apache RTR 200 (2021), RTR 310 | No known way to take an arrow away |
| TVS Ronin | Its navigation packets are published as unconfirmed |
| Voge, Zontes | No navigation packets published |
| Triumph, Aprilia, Indian, Jawa, Yezdi, SYM, Peugeot, Energica, Ola, Revolt, Ultraviolette, Husqvarna | No checkable packets found |

- KTM is left out. Older dashboards use Bluetooth Classic; the newer ones need an encrypted session for which no
  published recording was found to check against.
- Handlebar controls over HID, the Bluetooth service of keyboards and remotes, are left out as a Bluetooth driver: iOS keeps
  that service from apps and turns it into key presses itself.
- Media keys: the voice mixes with the rider's music, so iOS sends play and skip to the music app. Inferred, not tried.
- Volume keys: App Review guideline 2.5.9 forbids changing what they do.

## Open HUD (this project's own protocol)

Designed here, for displays riders build. It follows no other project's bytes and is compatible with none.

| Prior art | What was taken |
| --- | --- |
| [Komoot BLE Connect](https://github.com/coltc50/BLEConnect) `e2fb9f1`, a fork of Komoot's 2019 text (Apache-2.0; Komoot's own repository is no longer public) | The ideas of repeating the instruction and of treating silence as a lost link. Its roles are the reverse (the phone is the server); its UUIDs and arrow numbers are not used. Not compatible, and not affiliated with or endorsed by komoot |
| [MotoNav](https://github.com/IamThejus/MotoNav) `a82f782` (MIT) | That a phone can drive an ESP32-C3 with a GC9A01 screen as the Bluetooth central, and the wiring of those two parts. No code or bytes |
| [navi-moto](https://github.com/fvalladaresg1975/navi-moto) `9107811` and its firmware `f2b4db8` (MIT) | That the same works on an ESP32-S3 with an AMOLED screen, and a set of library versions that build together. No code or bytes |
| Apple's Accessory Design Guidelines, release R32 update 2 | Advertising and connection values |

The app's driver and a C decoder are checked against one file of golden vectors. That shows the two agree with the specification, not that a display works: the firmware has never run on a board.
