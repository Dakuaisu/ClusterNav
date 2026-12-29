<!-- SPDX-License-Identifier: MIT -->
<!-- SPDX-FileCopyrightText: 2026 Dakuaisu -->
# Open HUD, version 1

A small Bluetooth protocol for a display on the handlebar: the next turn, distances, the arrival time and the road name, in fixed frames of at most 20 bytes. This is enough to write the firmware of a display, or another app that drives one.

**Never run on a board.** The bytes below are checked by two implementations in two languages against one file of vectors, `vectors/open-hud-v1.json`. That shows that they agree with this text, not that a display works.

**Roles.** One phone, one display. The phone is the Bluetooth central and GATT client; the display ("HUD") is the peripheral and GATT server. With ClusterNav the display takes the place of the bike's own dashboard. The app holds one Bluetooth link, to the dashboard or to the display, never both.

**Services.** One primary service with two characteristics. The numbers were made for this protocol and never change.

| Attribute | UUID | Properties | Use |
| --- | --- | --- | --- |
| Service | `4D930001-8017-4328-B0A3-AC32B1A2E7DE` | | One in each HUD |
| `frame` | `4D930002-8017-4328-B0A3-AC32B1A2E7DE` | Write and Write Without Response, both mandatory | Phone to HUD, one frame in each write |
| `events` | `4D930003-8017-4328-B0A3-AC32B1A2E7DE` | Notify and Read, both mandatory | HUD to phone, one event in each notification. The value read is always the current HELLO |

No characteristic may require pairing, bonding or encryption. The HUD accepts one connection.

**Advertising.** The advertising packet holds the Flags, the complete 128-bit service UUID and a local name of at most 8 bytes: 3 + 18 + 10 = 31 bytes. The reference name is `OpenHUD`, also as the GAP device name. A name should begin with `OpenHUD`, so that a phone can label the device before it connects; ClusterNav accepts any name once it finds the service. Nothing personal goes into advertising data. A scan response may add a longer name and the transmit power, but a phone may never see it, so the packet itself must be enough.

The interval is 20 ms for the first 30 s after power-up or a disconnect, then 152.5 ms. Advertising stops while connected and starts again at once on a disconnect. The address must stay the same between power-ups (public or static), or the phone can't find the HUD again.

**Connection.** The HUD asks for an interval of 30 to 45 ms, latency 0 and a supervision time-out of 6 s, which is within Apple's rules for accessories. Every frame fits the default ATT MTU of 23; no larger one is needed.

**Common rules.** Byte 0 is the type: `0x01` to `0x7F` from phone to HUD, `0x80` to `0xFF` from HUD to phone. Integers are little-endian. A sender writes reserved bits and bytes as 0. A receiver ignores unknown types, reserved bits, and bytes beyond the length given. Metres, minutes and km/h travel unrounded; the HUD formats them.

**Sequence number.** Byte 1 of every frame from the phone is `seq`. It starts at 0 on each connection and rises by one, modulo 256, with every frame the phone writes, of any type. A HUD may count gaps as a sign of the link's quality. It must not drop, delay or reorder frames because of `seq`.

## Phone to HUD

**NAV**, `0x01`, 20 bytes. Accept 20 or more.

| Offset | Size | Field | Values |
| --- | --- | --- | --- |
| 0 | 1 | type | `0x01` |
| 1 | 1 | seq | |
| 2 | 1 | phase | 1 turn ahead, 2 finding a new route, 3 arrived. Anything else: show no guidance |
| 3 | 1 | icon | A number from the registry below; 0 none |
| 4 | 1 | icon_arg | Low nibble: number of the roundabout's exit, 1 to 15, 0 unknown. High nibble: direction of that exit, 1 to 8, 0 unknown |
| 5 | 3 | step_m | Metres to the manoeuvre; `0xFFFFFF` unknown |
| 8 | 3 | remaining_m | Metres to the end of this leg; `0xFFFFFF` unknown |
| 11 | 2 | remaining_min | Minutes, rounded up; `0xFFFF` unknown |
| 13 | 2 | eta_min | Arrival, in minutes after local midnight, 0 to 1439; `0xFFFF` or above 1439 unknown |
| 15 | 1 | flags | See below |
| 16 | 1 | limit_kmh | Speed limit; 0 unknown |
| 17 | 1 | text_id | The TEXT that belongs to this frame; 0 none |
| 18 | 2 | reserved | 0 |

| Flag | Meaning |
| --- | --- |
| bit 0 | A sharp bend ahead |
| bit 1 | It goes to the left; clear, to the right. Counts only with bit 0 |
| bit 2 | It is a hairpin. Counts only with bit 0 |
| bit 3 | Somebody in the rider's group has asked for help |
| bit 4 | A speed camera ahead |
| bits 5 to 7 | Reserved |

ClusterNav has no data about speed limits or cameras. It always sends `limit_kmh` 0 and bit 4 clear. They are defined so that firmware needn't change later.

**TEXT**, `0x02`, 5 to 20 bytes: `[0x02, seq, text_id, frag, 1 to 16 bytes]`. `text_id` is 1 to 255. In `frag` the high nibble is the number of fragments minus 1 (0 to 2) and the low nibble the index, from 0. A text has at most 3 fragments, 48 bytes of UTF-8.

The HUD joins the fragments of one `text_id` in the order of their index and only then decodes UTF-8, because a character may straddle two of them. Index 0 starts a new text. A fragment out of order, or of another id, discards the unfinished one. A complete text replaces the stored one, also under the same id. The HUD shows the stored text only with a NAV whose `text_id` equals its id.

The phone picks `text_id` so that a changed text almost always gets another one. ClusterNav takes FNV-1a (32 bit, offset `2166136261`, prime `16777619`) over the bytes sent, then `hash % 255 + 1`.

**TIME**, `0x03`, the heartbeat, 9 bytes. Accept 9 or more: `[0x03, seq, proto_major = 1, proto_minor = 0, hour, minute, second, battery_bars, flags]`. Local time, hour 0 to 23. `battery_bars` is the phone's battery, 0 to 4, `0xFF` unknown. `flags` has the bits of NAV; only bit 3, help, is defined here.

**CLEAR**, `0x04`, 2 bytes. Accept 2 or more: `[0x04, seq]`. Remove guidance and the stored text at once.

## HUD to phone

| Event | Layout | Meaning |
| --- | --- | --- |
| HELLO `0x81`, 8 bytes | `[0x81, proto_major, proto_minor, caps, buttons, fw_major, fw_minor, fw_patch]` | The value of `events` when read; it should also be notified once after the phone subscribes. `caps`: bit 0 shows text, bit 1 has buttons, bit 2 reports its battery. `buttons`: how many, 0 to 8 |
| BUTTON `0x82`, 3 bytes | `[0x82, button, press]` | `button` 1 to 8. `press`: 1 short, 2 long. The HUD times the press and sends one event for each. Other values are reserved |
| BATTERY `0x83`, 3 bytes | `[0x83, percent, flags]` | 0 to 100, `0xFF` unknown or powered from the bike; bit 0 of `flags`: charging |

To ClusterNav, buttons 1 to 8 are, in this order, select, back, next, previous, up, down, left and right. A display with one button has select. The rider chooses what each does, and has to allow it first. At the start a short press of select repeats the direction, and a long one reports a blocked road.

ClusterNav reads only the version from HELLO and ignores BATTERY.

## Icon registry

Numbers are fixed for ever. A HUD without a drawing for a number shows no arrow, **never a straight one**.

| Icon | Meaning | Icon | Meaning |
| --- | --- | --- | --- |
| 0 | nothing | 11 | fork right |
| 1 | straight on | 12 | ramp or exit left |
| 2 | turn left | 13 | ramp or exit right |
| 3 | turn right | 14 | merge |
| 4 | slight left | 15 | U-turn to the left |
| 5 | slight right | 16 | U-turn to the right |
| 6 | sharp left | 17 | roundabout, clockwise (left-hand traffic) |
| 7 | sharp right | 18 | roundabout, anticlockwise |
| 8 | keep left | 19 | ferry |
| 9 | keep right | 20 | ferry train |
| 10 | fork left | 21 | destination |

22 to 127 are reserved for this registry; 128 to 255 are for experiments. A manoeuvre without a number is not sent: the phone sends CLEAR instead.

The direction of a roundabout's exit, seen from the entry: 1 sharp left, 2 left, 3 slight left, 4 straight, 5 slight right, 6 right, 7 sharp right, 8 U-turn.

## When something is out of date

A stale arrow is worse than none.

The phone must

- send CLEAR after connecting, and before it disconnects on purpose;
- send TIME at least every 2 s while connected, with a ride and without one;
- while guiding, send NAV when it changes and at least every 2 s (ClusterNav: every second);
- send a TEXT before the first NAV that names it (ClusterNav: again a second later, then every 15 s);
- send CLEAR, not NAV, once its position is older than 5 s or guidance has ended.

The HUD must

- show guidance only from a NAV that came less than 5 s ago;
- show "no data" and nothing else when no valid frame of a known type has come for 6 s. TIME counts;
- blank at once on CLEAR and on a disconnect, and then show "waiting for phone".

When iOS pauses the app, with no ride running and the phone locked, the heartbeats stop, and the HUD says "no data" although the link is up.

## Versions

A change that breaks something gets a new service UUID, so finding the service is the check of the version. Additions that break nothing use new frame types, reserved bits, bytes after the end, and bits of `caps`. `proto_major` in HELLO must be 1 on this service; `proto_minor` is for information.

## Security

There is no pairing, bonding or encryption in version 1. The next turn, distances, the arrival time, road names, the clock and the flags travel in the clear, and somebody close by with radio equipment can read them. Anyone in range can connect to a HUD that has no phone connected, write frames to it and read its button presses. What limits this: one connection at a time, no advertising while connected, and a display that blanks without a live phone.

A HUD is an aid. The rider follows the road and its signs.

## Prior art

Komoot's BLE Connect (2019), MotoNav and navi-moto drive displays from a phone too. Open HUD follows none of them and is compatible with none.
