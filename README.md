<img src="logo.svg" width="96" alt="">

# Frostline

Snow radio for Galaxy Watch (Wear OS 3+): group push-to-talk over a Bluetooth relay mesh, private
one-to-one calls through the group, per-caller vibrations, a Slopes-style trail map with friends on it,
and day tracking that exports to Slopes through the phone app.

**[Is it safe?](SECURITY.md)** What it can and can't do, why it asks for each permission, and how to check.

| Folder | What |
|---|---|
| `wear/` | Watch app: radio engine (`RadioService`), radio screen, settings, talk-to picker, map, tracking |
| `shared/` | Radio code both apps use: notes, who is in range, meeting point, dots, voice levelling, last-resort internet |
| `relay/` | The Cloudflare Worker that carries messages and voice to friends out of Bluetooth range. It only ever sees encrypted packets. `test/live.mjs` checks a running one |
| `native/` | RNNoise 0.2 and Opus 1.5.2 with a small JNI layer (`voice.c`), and DeepFilterNet3 in Rust (`clean/`, MIT or Apache-2.0). Built libraries are in `shared/jni`, so a normal build doesn't need the NDK |
| `mobile/` | Phone app: a full radio of its own (`PhoneRadio`, `Watches`, `RadioTab`), plus the companion parts: rider profile, day cards (route + stats) and "Open in Slopes", watch-app install helper |
| `install-frostline.bat` / `.sh` | One-command watch installers for Windows / Mac and Linux |

## Build

```
./gradlew :mobile:assembleRelease
```

This builds both apps and bundles the watch APK inside the phone app:
`mobile/build/outputs/apk/release/mobile-release.apk` and `wear/build/outputs/apk/release/wear-release.apk`.

## Resort maps

`shared/assets/atlas.bin` and `resorts.csv` hold 1,637 resorts in Japan, Australia, Italy, France and the United States: runs, lifts, link
trails and terrain, about 2 KB for a small one. `Atlas` reads them. The scripts in `tools/atlas` made them from OpenSkiMap's files (ski_areas,
runs and lifts .geojson, in the working folder) and Terrain Tiles. The 26 maps in `resorts/packs` are fuller, with forest, water, roads and buildings.
Map data is © OpenStreetMap contributors and under the ODbL, and so are these files.

## Directions

`Guide` finds the way from the map alone and keeps the place on it. `Nav` adds the voice: what to say, when to look again. Both are plain Java,
shared by phone (`PhoneNav`) and watch (`Trail`). They know what is drawn, not what is open.

## Publishing an update

The phone app looks at this repository's latest release twice a day. Make a release with the tag `v4.10` (the version, with a v) and attach the
signed `Frostline-Phone.apk` under exactly that name. The version in `mobile/build.gradle` has to be the same and its versionCode higher. Phones
install it only if it is signed with the same key, and then update the watch.

## iPhone friends

iPhones join through the free Zello app. One Galaxy Watch per group is the bridge (`Bridge`, `ZelloLink`): it passes calls between the
Bluetooth mesh and a Zello channel over its phone's internet. The login is made and checked in the phone app (`ZelloActivity`, `ZelloCheck`).
No Zello key is ever stored in this repository.

## Signing

`frostline.keystore` is deliberately not in git. Put it in the project root to build updates that install
over existing copies (and that let the phone and watch apps talk to each other). Without it, both apps are
signed with the same local debug key, which works for testing.

## Licences

RNNoise (native/rnnoise/COPYING) and Opus (native/opus/COPYING) are BSD-licensed; keep their notices when sharing the source or the apps.
