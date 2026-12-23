# Third-party notices

## Ride Relay (protocol encoders)

RideCore's TBT frame and general-status encoders are derived from Ride Relay
(https://github.com/manov-ik/ride-relay, commit 530632e4ae116645a16710a15f73e492159a7699).

```
MIT License

Copyright (c) 2026 Mano K

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## Zuki Nav, Ntorq Companion and others (Suzuki, TVS, Hero and Honda packets)

`SuzukiDriver` follows Zuki Nav (https://github.com/th4rv4/Zuki_Nav, commit 0ae80eead7f3be87ee7350a6f298eed3626a5085)
and `NtorqDriver` follows Ntorq Companion (https://github.com/lagzenthakuri/ntorq-companion,
commit 65b71947d5ee89995b8b7da3d4d0cdf509593e3b).
`ApacheDriver` follows apache-nav-bridge (https://github.com/FayasMohammedM/apache-nav-bridge) and apache-rtr-200-companion
(https://github.com/hashir-one/apache-rtr-200-companion), `HeroDriver` EasyTurnbyTurn
(https://github.com/panzcakes/EasyTurnbyTurn), and `HondaDriver` ScooterLink (https://github.com/gdorgian/ScooterLink)
and OpenRideSync (https://github.com/eddie772tw/OpenRideSync).

```
MIT License

Copyright (c) 2026 th4rv4
Copyright (c) 2026 lagzenthakuri
Copyright (c) 2026 Fayas Mohammed M
Copyright (c) 2026 Muhammed Hashir M (@hashir-one)
Copyright (c) 2026 Easy Turn by Turn contributors
Copyright (c) 2026 gdorgian
Copyright (c) 2026 eddie772tw and OpenRideSync contributors

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## WazeTripper, interceptor650-mfd, RogerDash and Wazeology (Tripper Pod, Suzuki and Kawasaki)

`TripperDriver` follows WazeTripper (https://github.com/jnsdias/wazetripper, commit
7c4235d5c4de5a1a60aa74ea6ece0c06e9ffab07), rewritten in Swift. Interceptor 650 MFD, Copyright 2026 Sumedh Sankhe
(https://github.com/SumedhSankhe/interceptor650-mfd, commit 30848a10855a6dd4e7b8dc8038350addf992f86f) and RogerDash
(https://github.com/rooo1/RogerDash, commit 6687784c2bd715603861b483f998f0fed0e994cf) were also consulted. `KawasakiDriver` follows Wazeology
(https://github.com/agstrc/wazeology, commit ff0fe8a), rewritten in Swift. All four are
licensed under the Apache License, Version 2.0 (https://www.apache.org/licenses/LICENSE-2.0).

## Open Location Code (plus-code decoder and test data)

`OpenLocationCode` in RideCore ports the decoder and validity rules of the reference
implementation, and the test target bundles its `decoding.csv` / `validityTests.csv`
(https://github.com/google/open-location-code, commit 83986da0156bbf51fba33d0327d8ca4b7f955c89).
Copyright Google LLC, licensed under the Apache License, Version 2.0
(https://www.apache.org/licenses/LICENSE-2.0).
