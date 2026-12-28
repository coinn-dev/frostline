# Frostline design system: field equipment

**World:** a field radio lying on a contour map. One rounded key on its base (the only big thing on screen), monospace radio codes,
real topography behind. Buttons, rows and panels are the same rounded cap (`Key`). On air the key turns red and sits down.

## Colour (`Look`, shared by watch and phone)
- The rider picks a main colour (8) and a background (5: black, graphite, olive, navy, light). The talk button can have its own.
- Text on any fill is black or white, whichever contrasts more. Accent text is darkened on light until it reaches 4.5:1.
- Night: red on black, talk block dim until you transmit. On air is always red; an incoming call fills the block with the caller's colour.

## Type
- Condensed bold capitals on keys, monospace for codes (NET, CH, RX, callsigns, clock);

## Layout
- Radio: who / talk key / MAP and MENU. The touch zones are full-width bands, bigger than the keys.
- Map: top block = speed or resort name, side keys = zoom, bottom block = record. Away from the resort the map centres on the resort.
- Lists: small setting name, large value, 60dp minimum. Phone: see below.

## Battery and motion
- The talk screen moves only the ring of friends, at most 30 times a second, and only while it is open and a dot really moved. All else redraws on change.
- Maximum saving mode: low-power Bluetooth from the start, rare rescans, GPS every 5 s, positions every 30 s.

## Terrain map packs
- Built on the phone: OSM runs/lifts, 128 x 128 heights (Terrain Tiles, fallback Open-Meteo), 20 m contours.
- Watch shades from the background colour to the main colour, lit from the north-west. One cached bitmap.
- The watch reports what it has stored (`/packs`), and collects missed maps each time the map opens.
- 14 resorts ship inside both apps (`resorts/packs`). Map data (c) OpenStreetMap contributors, ODbL.
- Layers: shading, forest, water, contours (100 m labelled), creeks, roads, buildings, runs with downhill arrows, lifts with towers, names, peaks.
  All of it is one cached bitmap; only you, friends, your track and the plates are drawn live.

## Voice
- Send (`MicChain`): 48 kHz, wind high-pass, RNNoise with 3.5 % of the untouched sound left in, a gate driven by its speech probability, SmoothVolume (levelling, no clipping), then `VoicePack`.
- `VoicePack`: Opus 16 kHz at 20 kbit/s inside Note packets when every listener said CAN_OPUS in a hello and no Zello bridge from before 4.15 is about; otherwise the 8 kHz ADPCM of 4.3.
- If the native library won't load, or RNNoise needs over 6 ms per 10 ms, the 4.4 way is used (NoiseCut, 8 kHz). Receive: `Listen` (presence, gate, levelling, limiter), full watch volume.

## Find
- One arrow, one distance. Screen fills with the main colour and the wrist clicks when you face them. Inside GPS error it says "Close by" instead of pointing.
- Opening it sends T_FIND to that friend; their watch answers with a position every 4 s for 35 s, only if they share position.

## Map detail
- Simple (default): runs, lifts, main roads, 100 m contours, six names at most. Full adds the rest.

## Updates
- The phone app carries the watch app and sends it as `/update`; the watch stores it and shows "Update to x" in the Menu. Nothing installs until it is tapped.
- Android only accepts it if signed with the same key. The PC installer grants the install permission once.

## Zello bridge
- `Bridge` adds Zello friends to the mesh as riders with negative ids. Nothing from a negative id goes back to Zello, and calls between two Galaxy riders never leave the mesh.
- Beacon `T_BRIDGE` every 8 s: the lowest id that is online bridges, others stand by.
- The private key stays encrypted on the phone; the watch gets a 30-day token, renewed over `/askzello`.

## Group (4.4)
- `Note` messages travel as packet type 9, which 4.3 relays and ignores (type 9 is also the DEV test report: a note starts with byte 1, a report is text).
- Hello every 2 minutes when idle, so silence means something. A lost direct link is reported after 20 s unless they answer through somebody else.
- Dots: `FriendDot` glides in a straight line to where a friend will be. Within GPS error (15 m or more) it holds still and breathes.
- An open talk screen asks the five nearest friends for quick positions: T_FIND with body 2, which never buzzes them. 4.3 buzzes once.
- Phone radio: same mesh, own rider id, off until turned on. Its Wi-Fi Aware link (phones only, no voice) runs only while somebody is missing.
- Internet last, and only with a group code (`Mail`, 4.6). While somebody is missing it keeps one WebSocket open to the relay (`Live`, `relay/`): notes arrive at once, and calls and help calls go to friends out of Bluetooth range. Below 20% battery it closes and swaps every 5 minutes instead (`NetLink`). With everybody in range it looks in the mailbox every 15 minutes.
- Calls carry a list of who needs them (online and not heard over Bluetooth), three 40 ms pieces to a message. A speaker who is online sends for themselves; otherwise the lowest rider id online nearby does. Whoever receives passes it on over Bluetooth, so one person's data serves everybody beside them.
- Daily mobile data: Off, 1 MB (notes only), 50 MB (default) or 200 MB. Wi-Fi isn't counted. The last megabyte is kept for notes.
- Help calls go over the line only live, never from the mailbox: an old one must not raise an alarm.

## Voice (4.7)
- Noise out: `Cleaner` runs DeepFilterNet3 (`native/clean`, model in `shared/assets/voice.bin`) on devices that pass a one-time speed test (6 of every 10 ms). Others use RNNoise. It loads in the background when the radio starts and is never tried again after a crash.
- `MicChain` leaves in as much of the untouched sound as it can: what is left of the noise stays 37 dB below the voice. Between words it turns down, not off.
- Volume moves slowly (6 dB a second up) so a voice keeps its own ups and downs. Opus at 32 kbit/s.
- `Listen` treats 4.5+ voices as clean: no second gate. The loudest call volume is 2 dB quieter than in 4.5 and far less squashed.

## Maps (4.7)
- Phone: `TrailMap` paints the same `.flp` packs on a background thread into one picture, half as large again as the view; gestures only move the picture. You, friends and the meeting point are drawn live.
- Watch: the simple map has faint terrain and names. Keys hide after 5 s; the first touch only brings them back.
- "On Skyline", "At Gondola Adam": the nearest named run or lift within 45 m.

## Phone (4.8)
- Radio is the watch's gravity grid at full size (`GridStage`). You are in the middle, up is where the phone points. Friends sit in their true direction, distance squeezed, and pull the grid towards them in their colour. The talker pulls hardest and the grid ripples. Out of range: a ring, a weak pull, no colour. It redraws only while something moves, and jumps instead of gliding when animations are off.
- Quick messages and the talk key stay above the tabs, within reach of a thumb. Set-once settings live in Setup.
- Radio and Maps are edge to edge; the next section peeks in below. Other tabs: large title, still grid behind (`GridStage.still`), text on it carries a halo.
- Lists are ruled lines in one card (`item`), never boxes in boxes. Only things you press stand up as keys.
- Tabs: drawn signs (`TabIcon`) with a word under each; the open one has a filled pill.

## Directions (4.9)
- The way is a wide light line with the accent inside, unlike any run. Dashed means "only a direction": the map knows no way.
- One step at a time: arrow, distance, name. Left is two short buzzes, right is one long one, anything else a single short one.
- The watch's MAP key becomes the next turn while a way is on. Nothing new to learn: pressing it still opens the map.
- Say what isn't known. A slope nobody has drawn is called that, and a run harder than the setting is announced before you set off.
- GPS runs for directions only while they are on, every 3 s. A day being recorded brings its own.

## Watch (4.9)
- Text to read sits on a flat block, never straight on the pattern. Keys have an edge, blocks don't.
- Names step aside for people on the map, and the clock steps aside for a friend straight ahead.
- Friends pull the watch's grid. It is redrawn only after clear movement, four times a second at most, 1.5 s in battery saver.

## Power (4.10)
- Nobody looking means nobody pays. The talk screen and the map ask for positions every 10 s while they are open, and every lease ends 14 s later, on my watch and on my friends'. A glance under 4 s asks for nothing.
- Quiet links with a good signal wake a third as often (`LinkPace`). A weak link keeps its normal rhythm, because range comes first, and a call speeds every link up.
- Recorded days: GPS every 3 s on a run, 12 s in a queue, 25 s on a lift, 60 s after five minutes still. The barometer notices the next run.
- Positions go out by themselves every 45 s, not 15: each one wakes every watch in the group.
- At 30% maximum saving comes on by itself.

## Power on the phone (4.11)
- With friends linked it looks for others 6 s at a time, 90 s to 6 min apart, instead of always. Only the advert stays on. Alone, it searches all the time for ten minutes, then in short looks. Opening the Radio tab searches at once.
- GPS: 3 s while somebody looks or directions run, 20 s on the move, a minute with nobody about, and nearly off after five minutes in one spot. The motion sensor wakes it.
- The Wi-Fi link to other phones runs for ten minutes after losing somebody, then one minute in four, by the clock so both phones are on together.
- Timers that matter in a pocket go through `Wake`, never a bare Handler.

## Deep sleep (4.12)
- Five minutes after everybody has a direct link, both apps leave the listening to the Bluetooth chip. It wakes them for a call, a message or a lost link.
- No hellos every two minutes: Bluetooth itself says when a link goes. One every ten minutes is kept to be safe. Timers every 5 min, looks for new people every 15.
- The phone's GPS drops to every 3 min, enough for "last seen here". Somebody looking brings it back at once.
- Not while recording a day, following directions, meeting up, calling for help, with somebody missing or reached through a friend, or in the last two hours before the lifts close.

## Slipping away (4.13)
- In a call, voice that waits half a second to leave, or half a second of silence from the talker, counts as stuck: the link goes long range and the internet and Wi-Fi links open at once, while Bluetooth is still trying. Calls then go both ways; copies are dropped as always.
- Changing to long range needs a working link, so a weakening one is measured every 2 s and changes below -80 dBm, or when it falls 7 dB between readings.
- A dropped link has one second to come back before the other ways open. People are still only told after 20 s.
- While somebody is missing, both apps also call and listen in Bluetooth's long-range mode (coded PHY), if the hardware has it.

## Extreme range (4.14)
- Three levels per link (`LongRange`): normal, long (coded S2, below -80 dBm) and extreme (coded S8, below -88 dBm). A stuck call moves up one level at once.
- S8 carries about an eighth of the data, so voice drops from 32 to 12 kbit/s (`SmallVoice`), in the middle of a call if need be. Every hello says whether that version can do it and whether one of its links needs it. One older version nearby and the group stays at S2 with the normal voice.
- An extreme link never uses the quick call rhythm: one packet lasts too long for it.
- The internet line opens as soon as a link goes long range, before a call gets stuck.

## Everybody's own pull (4.15)
- `Pull` works out a swirl, a reach and a strength for each friend from their id, so they look the same on every watch and phone. Closer pulls harder, whoever talks hardest.
- The watch shows it in colour, and for friends whose direction isn't known too. It is still redrawn only when somebody has clearly moved.

## Reach (4.15)
- Range booster: a spare phone that passes everything on. It never rests its search, always listens and advertises in long range, plays nothing, shares no position, and never confirms a help call. Hellos carry BOOSTER, so nobody is warned when it goes out of range or waits for it at a meeting point.
- For the first minute after losing somebody, long-range adverts go out four times a second instead of once, and the first half minute or so of listening is without breaks.
- The Zello bridge translates between Opus and 8 kHz (`Bridge`), so the group keeps the good voice and extreme range. Its beacon has a second byte that says so; bridges without it still bring the old format.

## Gravity switch (4.151)
- Off: a straight grid everywhere, no colours in the lines, and the phone's grid stops animating during calls. One switch on each device: phone Setup > App colours, watch Menu > Colours (only with the Grid pattern).
- `AppUpdate.newer` reads a version like 4.151 as 4.15.1, so 4.16 counts as newer.

## Catch-up calls (4.16)
- `CatchUp`: the talker keeps each call in memory for two hours and offers it to every friend who should have heard it. Whoever heard nearly all of it says so. Anybody else fetches it four 440-byte pieces at a time, resumes where it stopped, and gives way to live calls.
- With nobody in range the talk key still works if a friend with 4.16 was here in the last two hours: it is kept for them.
- Packets are type 9 with format 2 and a second byte that older versions take for a hello, so they relay it, ignore it, and never put it in the internet mailbox. Bluetooth, and the phones' Wi-Fi link while that is up; never mobile data.
- One switch per device, on by default. Off: nothing is kept or fetched, and the hello says so. Boosters take no part.
- `Replay` now queues 0.9 s. It used to stop at 0.4 s, but after a choppy call the speaker waits for up to 0.7 s, so playback could hang.

## Logo (4.17)
- A peak with its snow line, the "frost line", and a signal coming off the top. `logo_front` on orange `@color/logo`, as an adaptive icon, so every launcher cuts its own shape. `logo_one` is the one-colour version for Android 13 themed icons, `ic_stat_radio` the notification sign. `logo.svg` is the picture for GitHub.

## The logo is alive (4.18)
- `Logo` (shared) draws it: the mountain in the app's colour, the waves in the colour of my dot, grey while the radio is off. The ground is always dark, so any two colours can be told apart, and the mountain uses the dark-mode key colour even in light mode.
- Watch: in the menu, on a tile (`FrostTile`) and on the watch face (`FaceShortcut`, small picture, icon or number of friends in range). `Faces` decides what they show and asks for an update only when that changed, at most every 15 s, at once when the radio goes on or off. The tile is one picture drawn by the app itself, so it looks like the app.
- Phone: under the title on Radio, in the radio's notification, and as a widget cut to the shape of the phone's own icons (`HomeLogo`).
- The app icon itself can't follow: Android only allows swapping between icons built in, and launchers may drop or move the icon when that happens. It has fixed colours, orange and ice blue.

## Harder to attack (4.19)
- `Fresh`: the once-only number in every sealed packet now holds a mark, the sender's time and a counter. Receivers compare it with the newest one from the same friend: calls and greetings may be 2 minutes behind, messages 3 h 15 min (the mailbox keeps them for 3 h). Remembered while the app is off. Clocks are never trusted by themselves. Versions before 4.19 don't look inside and are let through until they first send a time. An intro is made anew for every link.
- `Code`: group codes up to 16 digits on the watch, made by the phone, sent to the owner's own watch over the data layer (and deleted there) and to friends with Invite. Codes under about 40 bits, and simple patterns, are called easy to guess. The salt and the number of rounds stay as they are, because changing either would split groups with older versions: length is what counts.
- A group without a code says so when the radio is first turned on, on the Radio tab and in the watch's menu.
- The watch hangs up on a link that hasn't said who it is within 15 s, as the phone did already.
- The signing password is no longer in the project: builds read FROSTPASS from the environment.
- Not solved: a packet of ours shows a fixed device number and the time, so a stranger with a receiver can tell that the same device is about. Everybody with the code can pretend to be anybody else in the group. Bluetooth can be jammed.

## A channel is enough (4.20)
- No code is asked for. Everybody nearby on the same channel can talk. The code is now an optional private code; codes set before stay, and a radio with a code and one without don't link.
- An open channel never uses the internet: the mailbox's address is made from the code, and one made from "channel 1" would join every stranger in the world.
- Mistakes found by reading everything, each shown by a failing test first:
  - Two people calling for help shared one alert: the second replaced the first, and either one's "I'm OK" removed it. On the phone the alarm also started again with every repeat. Now each caller has their own.
  - Turning the watch's radio off in a call left its volume at the maximum, because the job that puts it back was thrown away.
  - After changing the code, the mailbox position of the old group was kept, so kept messages of the new group were skipped until its count caught up. `mailOf` says whose position it is.
  - The phone kept talking to one chosen friend after changing channel or code, when that friend wasn't there any more.
- A link that sends something the watch can't read is closed, whatever goes wrong while reading it.

## Blocking (4.21)
- `Blocked` (shared): a list of radio numbers on my own devices, sent between phone and watch as `/blocked`, the newest list counts. Whatever comes from them is still passed on for the others, but not heard, shown or alarmed. They can still hear me: only a private code stops that, and the app says so.

## Quick messages out loud (4.22)
- `Aloud` (shared): a quick message or a meeting point from a friend gives one 2 s buzz at full strength, and 5 s after it ends Android's own voice reads it ("Sam says: Wait for me"). Its notification keeps still, on a channel of its own.
- Calls go first: it waits until the radio is quiet, stops when a call starts, and reads the message again from the beginning afterwards. More than 90 s late it isn't read any more.
- The voice is started when the message arrives, so that the wait hides its start, and closed after 30 s. One switch per device, on by default. A device without a voice buzzes and shows the message.

## Meet here and the watch link (4.23)
- `Spot` (shared): "Meet here" asks GPS, Android's own mix and the network at once, and pins the first position from this moment within 25 m, after 6 s one within 60 m, after 20 s the best there is, and says how rough it is. Before, it took any position up to a minute old, and with none it only wrote a line in the log. The pin also stands among the friends on the phone's Radio tab; a tap starts directions.
- `WatchLink` (phone): looks every 4 s while the app is open. The watch announces the capability `frostline_watch`, which Google's layer only shows to an app with the same signature, so three cases can be told apart and explained: no watch, a watch where Frostline doesn't answer, and connected. `/hello` makes the watch tell its version, `/buzz` makes it buzz.
- An app with another signature now says so in words that help.

## It remembers (4.25)
- `Keep` (shared, the Application of both apps) copies the settings into `keep.xml`, without passwords (everything Zello), what belongs to a single day, and map files. That is the only file Android's backup may take, to the owner's own Google account.
- Installed again, Android puts the file back before the first start and `Keep` fills the settings from it. `hasFragileUserData` adds a "keep app data" box to Android's uninstall question on phones, which keeps everything.
- A new installation is told by its first-install time, the age by the last use. More than 30 days: all of it is cleared. On another device the radio gets a new number, because two radios with one number don't hear each other.
- Limits that aren't ours: the backup is made about once a day, on Wi-Fi (watches: charging, Wear OS 4 and later), and only with backup turned on. An app signed with another key gets nothing back.
