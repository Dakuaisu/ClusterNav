# The style of the offline map

`make-style.mjs` writes `MapAssets/styles/ride-light.json` and `ride-dark.json` from the design of
[Protomaps](https://github.com/protomaps/basemaps) (`@protomaps/basemaps` 5.7.2, BSD 3-Clause), which is only used here and
never comes with the app. Names and roads are larger than in the original, because a phone on a handlebar is read at arm's
length. Its rules are at the top of the script.

```sh
npm --prefix scripts/map-style ci
node scripts/map-style/make-style.mjs
node scripts/map-style/make-style.mjs --check
```

The lettering and the icons in `MapAssets/fonts` and `MapAssets/sprites` are copies out of
[protomaps/basemaps-assets](https://github.com/protomaps/basemaps-assets) at commit
`028c18f713baecad011301ff7a69acc39bcc2ae7`: Noto Sans Regular, Medium and Italic, in the nine ranges that Latin, Greek and
Cyrillic names and their accents need, and the light and dark icon sheets. A name in another script is shown in English, or
not at all.

Everything in a style has to be on the phone: `OfflineMapStyleTests` refuses any other address.
