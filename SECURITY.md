# Is Frostline safe?

You are asked to install an app from outside the Play Store that wants your microphone and location. You should be careful. This page says what it does, what it can't do, and what nobody can promise you.

Checked on 28 December 2026, version 4.20. The code was written with an AI, Claude, which also did these checks. **No independent expert has reviewed it yet.**

## Can somebody get into my phone through it?

Nothing we tried worked. This is what stands in the way:

1. **With a private code, strangers are turned away at the door.** Every packet is encrypted and signed (AES-128-GCM). Anything without the right code is thrown away before the app looks inside. We changed a real packet in 352 ways: none got in. Old recordings played back are refused too. Without a code anybody nearby can send to the app, so we also threw 4,000 broken packets at the phone and the watch on an open channel: neither closed.
2. **It can't run code it is sent.** What arrives is sound, positions and short messages. The app has no way to load extra code, run commands or open web pages inside itself.
3. **The sound decoder was attacked on purpose.** It is written in C, where a mistake could let a poisoned call take over the app, so it is the likeliest way in. We fed it about 94,000 broken calls with memory-error detectors on, and nothing broke. The test is in `tools/fuzz`.
4. **Android keeps it in a box.** Even if somebody took over Frostline, they would get what Frostline may use: the microphone, your location, Bluetooth and the internet. That is serious, but they would not get your photos, passwords, messages or other apps without also breaking Android itself.
5. **A fake update won't install.** The app only accepts updates signed with the same key as the one you have, and Android checks that again.

## Who can hear me or see where I am?

**From 4.20 a channel is all you need, and it works like a walkie-talkie:** anybody nearby with Frostline on the same channel can listen, talk and see your position, and nothing is encrypted. You can turn off your position in Setup. An open channel never uses the internet, unless you connect Zello.

Want it private? Set a private code (Setup, Private code). Then only people with that code can, and not the maker of the app.

- **Use a strong code** (tap Make a strong one). A short one can be guessed from a recording.
- **Anybody with the code is trusted.** They can hear everything and pretend to be somebody else in the group.
- **Zello friends:** calls that go to Zello leave our encryption, and Zello's own rules apply.

## What stays after I remove it?

From 4.25 your settings can come back when you install Frostline again within 30 days: name, channel, private code, blocked people and the list of your days. Android keeps that copy in your own Google account, if backup is turned on there. We can't see it. The Zello password is never in it. Without that backup, and without ticking "keep app data" when you remove the app, everything is gone.

## Why it asks for each permission

| Permission | Why |
|---|---|
| Microphone | To talk. It is only used while you hold the talk button, or tap it on, and when you test your own voice |
| Location | To show friends where you are, for directions and for your day's runs. You can turn sharing off |
| Bluetooth and nearby devices | To reach friends without signal |
| Notifications | Missed calls, messages, help calls |
| Internet | Friends out of range, maps, weather and updates |
| Install apps | Only for Frostline's own updates. On the phone Android asks you first. On the watch it starts when you tap Update |

It does not ask for contacts, photos, files, text messages, phone calls or the camera.

## What goes over the internet

- **Our relay** (Cloudflare): encrypted packets for friends out of range. It can't read them. It can see that a device is online, its number and internet address, and when and how much it sends. Messages are deleted after about 3 hours. Voice is never stored.
- **Map and weather services** (OpenStreetMap's Nominatim and Overpass servers, Open-Meteo, Amazon's elevation tiles): the resort you look up and the area of the map.
- **GitHub:** whether there is a new version.
- **Zello,** only if you set it up.

There are no ads, no analytics and no account.

## Check it yourself

- All the code is in this project. The relay's is in `relay/`.
- Only download from this project's Releases page.
- Every real copy is signed with the same key. `apksigner verify --print-certs Frostline-Phone.apk` must show this SHA-256:
  `274cf331024042602e2378b4ba2aeceadda6a73973d394c48507cddfd0bbbc40`

## What we can't promise

- That there are no mistakes. We found and fixed several in 4.19 and 4.20, and there may be more.
- That the download was built from exactly this code. You can build it yourself, but there is no automatic proof yet.
- That whoever holds the signing key keeps it safe. Somebody who stole it could make an update that looks real.
- That you can't be noticed. A stranger with the right receiver can tell that the same device is nearby, and Bluetooth can be jammed.

**Don't rely on Frostline in an emergency.** Call the ski patrol or the local emergency number.

Found a problem? Open an issue that says so without the details, and we will ask you for them privately.
