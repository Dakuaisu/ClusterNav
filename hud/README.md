<!-- SPDX-License-Identifier: MIT -->
<!-- SPDX-FileCopyrightText: 2026 Dakuaisu -->
# Open HUD

An open protocol for a small handlebar display that a rider builds, and that ClusterNav can show directions on.

**Never run on a board.** The decoder passes its tests on a computer and the firmware compiles. Nobody has flashed it yet. If you do, [tell us what you saw](https://github.com/Dakuaisu/ClusterNav/issues/new?template=dashboard-report.yml).

It is meant to show the next turn, the distance to it and to the destination, the arrival time and the road name, a mark for a sharp bend ahead, and a mark when somebody in your group asks for help. It is not waterproof by itself, the screen named here is hard to read in direct sun, and it is no safety device. Follow the road and its signs.

With ClusterNav the display takes the place of the bike's own dashboard. The app holds one Bluetooth link, to the dashboard or to the display, never both.

## Parts

| Part | Note | Price seen |
| --- | --- | --- |
| ESP32-C3 "Super Mini" board | USB-C, 3.3 V logic | about ₹250 to ₹300 |
| 1.28 inch round GC9A01 display module, 240 × 240, SPI | A TFT: it washes out in direct sun | about ₹425 to ₹650 |
| 12 V to 5 V converter made for vehicles, inline fuse holder, 1 to 2 A fuse | From a circuit that is live only with the ignition | not priced |
| Sealed push button (optional) | | not priced |
| Case with a gasket, cable gland, handlebar clamp, wire | | not priced |

Prices are from Indian shop search results on 2026-12-29 and were not checked at a seller.

## Wiring

| Display pin | Board pin |
| --- | --- |
| VCC, BL | 3V3 |
| GND | GND |
| SCL (clock) | GPIO 4 |
| SDA (data) | GPIO 6 |
| DC | GPIO 2 |
| CS | GPIO 7 |
| RST | GPIO 3 |
| Button (optional) | GPIO 5 to GND |

They are in `firmware/src/pins.h`. Without a button set `PIN_BUTTON` to -1.

## Build and flash

With [PlatformIO](https://platformio.org) installed, and the board on USB:

```sh
cd hud/firmware
pio run -e esp32c3_gc9a01 -t upload
```

`firmware/compile-check.sh` only compiles, in a container if PlatformIO isn't installed. The first run fetches the tools, which then take 2.3 GB of disk, and took under three minutes. These versions compiled together on 2026-12-29:

| | Version |
| --- | --- |
| PlatformIO | 6.2.0 |
| espressif32 | 6.9.0 (Arduino core 2.0.17, `toolchain-riscv32-esp` 8.4.0+2021r2-patch5) |
| LovyanGFX | 1.1.16 |
| NimBLE-Arduino | 2.6.1 |

The program takes 594 KB of 1.3 MB of flash.

## What it should show

| Screen | When |
| --- | --- |
| Waiting for phone | No phone is connected |
| No data | A phone is connected and has been silent for six seconds |
| The time | A phone is there, without a ride |
| Arrow, distances, arrival time, road | On a ride with a route. "Finding a new route" and "Arrived" take the arrow's place |

A yellow triangle with L or R stands for a sharp bend, with LL or RR for a hairpin. A red HELP stands for somebody in the group who asked for help. An arrow without a drawing leaves its place empty.

## Connect it

In ClusterNav, tap **Bike → Scan**, then **OpenHUD**. The app then calls the display your bike. To go back to the bike's own dashboard, tap **Disconnect**, scan, and pick the bike. The button does nothing until you turn on **Use the dashboard's buttons** under **Ride settings → Handlebar buttons**: at first a short press repeats the direction and a long one reports a blocked road.

## Power

General advice, not tried by anybody here: the supply of a bike is noisy, so use a converter made for vehicles and a fuse, or a USB socket that the bike already has. On a circuit that goes off with the ignition the display goes off too, and the app saves where you parked, as it does with a dashboard.

## Limits

- The link is not encrypted. Somebody close by with radio equipment can read the next turn, distances, the arrival time and road names, and can connect to a display that has no phone. See **Security** in the specification.
- With no ride running and the phone locked, iOS pauses the app, and the display says "No data".
- One device at a time.

## Check it on the bench first

1. After flashing, the screen says "Waiting for phone".
2. A Bluetooth scanner app shows `OpenHUD` and the service from the specification.
3. **Bike → Scan** in ClusterNav lists `OpenHUD`, marked experimental, and a tap connects within seconds.
4. **Check this bike**: each of the four test arrows appears with "TEST" under it, and "Navigation off" blanks it within a second.
5. Carry the phone out of range during a test arrow. The arrow goes within six seconds.
6. Switch the display off and on. It connects again by itself.
7. On a ride with the phone locked for two minutes, the arrow keeps counting down.
8. Press the button short and long, with the phone locked too.

## Write other firmware

[SPEC.md](SPEC.md) has the protocol, `vectors/open-hud-v1.json` the bytes to test against, and `decoder/` a decoder in plain C that keeps the rules about what may still be shown. `decoder/test.sh` checks it on a computer, without a board.

## Licence

Everything in this folder is under the MIT licence in LICENSE. The ClusterNav app is not: see LICENSE.md at the top of the repository. Contributions to this folder are accepted under MIT. Do not paste code from the app or from other projects here; write from SPEC.md.
