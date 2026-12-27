# Frostline

Snow radio for Galaxy Watch (Wear OS 3+): group push-to-talk over a Bluetooth relay mesh, private
one-to-one calls through the group, per-caller vibrations, a Slopes-style trail map with friends on it,
and day tracking that exports to Slopes through the phone app.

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
