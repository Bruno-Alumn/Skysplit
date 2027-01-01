# Skysplit for Mac

A menu-bar app that shows what six weather models agree on for your city, how far apart they are, and when they split over the next 48 hours. It also has a live rain radar and keeps score of which model is right most often where you live. It needs no API key and no account, and your location is optional. With **Tailscale Sync**, it shares your cities, models, units and weather API keys with Skysplit on your phones, encrypted and without any server.

```bash
cd mac-companion
./build.sh
open build/SkysplitBar.app
```

Building needs macOS 13 or later and the Xcode Command Line Tools (`xcode-select --install`). There is no Xcode project and nothing to download. The result is one app for both Apple Silicon and Intel.

## What it shows

The menu bar carries a weather symbol, the median temperature of all models and half the gap between the coldest and the warmest one: `18° ±0.8°`. When at least half of the models see rain in the next 12 hours, the rain count takes its place: `18° · 4/5 rain`.

Click it for the details. The popover has three tabs: **Models**, **Radar** and **Accuracy**.

### Models

- **Consensus now.** The median temperature, the range between models, an agreement level (High, Medium or Low) and how many models see rain.
- **Biggest split** and **Best outdoor window.** The hour in the next 48 where models disagree the most on the selected metric, and the longest stretch of daylight that most of them see dry and calm.
- **Model chips.** ECMWF IFS, NOAA GFS, DWD ICON, Météo-France, MET Norway and GEM, each with its current value.
- **Chart.** One line per model over a min-max band, with the median dashed, for **Temp**, **Wind**, **Rain**, **Clouds** or **Humidity**. Nights are shaded.
- **Hourly table.** The same data in color-coded cells, in steps of 1 or 3 hours, with the consensus in the top row. Wind arrows point where the wind is going.

### Radar

A map of the rain of the last 2 hours around your city, from [RainViewer](https://www.rainviewer.com/) over [OpenStreetMap](https://www.openstreetmap.org/copyright), in the colors of the light or dark appearance.

- **Play** runs through the images, at `1x` or `2x`. Drag the scrubber, or press `←` and `→`, to go image by image. The badge reads `Now 12:40` or `40 min ago`.
- Drag the map to move it. Pinch, double-click, turn the mouse wheel or use **+** and **−** to zoom. The third button brings the map back to your city.
- The pin is your city. The arrow next to it points where the wind is going, as the models that are shown agree, with its speed and where it comes from: `14 km/h NW`.
- Images are only fetched while the tab is open.

### Accuracy

Each time forecasts refresh, the app notes what every model says for 6, 12 and 24 hours later. Once that hour is over, it compares the notes with what Open-Meteo reports for it, and keeps the result for 30 days.

- **Overall**, **Temp**, **Rain** and **Wind** each have a leaderboard. Overall is a score out of 100, made of temperature for half, rain for 30 % and wind for 20 %. Temp and Wind show the average error, Rain how often the model was right about rain or no rain.
- Under a model, a note says when it leans one way: `Runs warm by 0.8°`, `Wind 5.4 km/h too strong`, `Often misses rain`.
- A model is ranked after 6 checks. Until then the tab reads `Learning accuracy · 2/6 checks` and says when the next forecasts are due. The first checks come about 7 hours after the first launch.
- A model is only called the most accurate when it is at least 5 points ahead of the next one after 12 checks or more.
- Checks only happen while the app is running. All of it stays on your Mac, one file per city.

### Tailscale Sync

**Tailscale Sync…** is in the units menu and in the right-click menu. It opens a window, and stays off until you turn it on there.

- **What travels.** Your cities, the models that are shown and the units. The outdoor preset, the radar and the alert settings of the Android app are kept and passed on, so that two phones can sync through a Mac. The Mac always shows rain in millimeters and the time as macOS does.
- **Passphrase (optional).** Leave it blank here and on your phones, and they sync as soon as **Tailscale Sync** is on: your tailnet is private already. To add your own, use the same one on every device, of any length. **Generate** makes one that can't be guessed, and **Copy** puts it on the clipboard for your phone.
- **This Mac.** Its `100.x.y.z` address on your tailnet, and whether it is listening. While sync is on, the Mac listens on TCP port `47835`, so phones can push and pull whenever it is awake.
- **Sync weather API keys.** On by default. Paste your AEMET key on the Mac once, and all your devices get it. With the box unchecked, keys are neither sent nor taken. Without a passphrase, keys only travel over Tailscale, not over the local network. Clearing the key removes it from the Mac only.
- **Devices.** The Android phones of your tailnet show up by themselves, as do devices of your local network that run Skysplit. Add a computer by its MagicDNS name or its `100.x.y.z` address. **Test** checks that Skysplit answers there and how fast, **Sync now** exchanges settings with that device, and **Sync All** does it with every device that is online.
- **When it syncs.** When you turn it on, when a setting changes on the Mac, every 15 minutes, and whenever a phone asks. What a phone brings is passed on to the others in the same go.

The most recent change wins, for cities, models, units, the Android settings and API keys separately. A device without any city, or without any key, never removes those of another. What the Mac had before its first sync counts as the oldest, so a Mac that joins takes what your phones already share instead of replacing it, and a phone that was just installed takes the cities of the Mac. Change something on the Mac afterwards and it goes to your phones like any other change.

### Actions and shortcuts

| Action | What it does |
|:--|:--|
| Click the menu-bar item | Opens or closes the popover |
| Right-click the menu-bar item | Offers **Refresh**, **Launch at Login**, **Tailscale Sync…**, **Sync Now** when sync is on, **Check for Updates…** and **Quit Skysplit** |
| Press `1`, `2` or `3` | Switches to **Models**, **Radar** or **Accuracy** |
| Press `⌘R` | Refreshes the forecasts |
| Press `←` or `→` | Steps the pinned hour of the chart and the table, or the image of the radar |
| Press `Space` on the radar | Plays or pauses |
| Click the city name | Switches between saved cities, or opens **Search for a City…** to add and remove them |
| Click a model chip | Hides or shows that model in the consensus, the chart and the table |
| Move the pointer over the chart or the table | Shows every model's value and the consensus for that hour |
| Click the chart or the table | Pins that hour. Click it again to let go |
| Click **Biggest split** or **Best outdoor window** | Pins that hour and scrolls the table to it |
| Click the units (`°C · km/h`) | Switches between °C and °F, and between km/h, mph, kt and m/s, and offers **Launch at Login**, **Tailscale Sync…** and **Check for Updates…** |
| Press `⌘V`, `⌘C`, `⌘A` or `⌘W` in a window | Pastes, copies, selects all, or closes the window |

Shortcuts work while the popover is open, except when you type in the city search.

## How the consensus works

The rules are those of the Android app's **Compare** screen, ported to Swift.

- The consensus of an hour is the median of the models that cover it. The spread is the gap between the lowest and the highest.
- A model sees rain when it forecasts at least 0.1 mm for the hour.
- Agreement is **High** when temperatures are within 3 °C and at least 80 % of models agree on rain or no rain, **Medium** within 6 °C and 60 %, and **Low** otherwise. The weaker of the two decides.
- **Biggest split** ignores gaps below 1.5 °C, 2 m/s, 0.5 mm or 25 % of cloud cover. When no hour gets past that, the pill reads **Models agree**.
- **Best outdoor window** needs at least 2 hours of daylight with Medium agreement or better, at most one model in five seeing rain, wind up to 7 m/s and gusts up to 12.5 m/s.

## How sync works

The same rules and the same bytes as Skysplit for Android.

- A device connects to TCP port `47835` of another, sends one line and reads one line back. Devices of the local network find each other with Bonjour, as `_skysplit-sync._tcp`.
- A line is `SKS1:` followed by the base64 of a 12-byte random nonce, the ciphertext and a 16-byte tag, from AES-256-GCM. The key is PBKDF2-HMAC-SHA256 of the passphrase, with the salt `skysplit-tailscale-sync-v1` and 100,000 rounds. A blank passphrase stands for `skysplit-tailnet-default-v1`.
- That default is public: anyone who can reach port `47835` can read and change the cities and settings of a Mac that has no passphrase. On a tailnet, that is your own devices. On the local network, which the Mac listens on too, it is whoever is on it, which is why API keys are kept out of it. A device added by hand under a name Tailscale doesn't list counts as local. Set a passphrase if you use sync on networks you don't trust.
- What is encrypted is a JSON envelope: `v`, a random `id`, the time `ts` in milliseconds, the name of the device in `from`, a `type` and a `bundle`. `SYNC_EXCHANGE` is answered by `SYNC_ACK` with the merged bundle, and `PING` by `PONG`. The answer carries `re:` and the id of what it answers.
- A frame is refused when its time is more than 15 minutes from the clock of the Mac, or when its id was already seen. What is refused gets no answer: the connection is closed, whether the passphrase, the clock or the frame was wrong.
- A bundle has five sections, `cities`, `compareModels`, `units`, `preferences` and `apiKeys`, each with its `updatedAt`. A section replaces the one a device has when it is strictly more recent. An empty list of cities or of keys never replaces one that is not, and replaces an empty one when both have the same `updatedAt`.
- Models are named `ecmwf_ifs`, `gfs`, `icon`, `meteofrance`, `metno` and `gem` on the wire. A city that comes from a phone and is within about 1 km of one the Mac has is that city. It is sent back as it came, with its coordinates and the weather source it has on Android. One added on the Mac goes out with `openmeteo`, which Android reads as its preferred source for that place.

## Good to know

- The first time the popover opens, macOS asks whether Skysplit can use your location. Allow it, and the forecasts and the radar are those of the place where you are. They follow the Mac: the position is looked up again when the popover opens, and every 30 minutes otherwise. Refuse, and the app keeps your city, or guesses one from the time zone of the Mac, for example Madrid for `Europe/Madrid`.
- Pick **Current Location** in the city menu, or the arrow on the radar, to go back to where you are after choosing a city. If you refused, allow Skysplit under **System Settings › Privacy & Security › Location Services** first. This place is not one of your saved cities, and is never synced.
- Forecasts refresh every 15 minutes and after the Mac wakes. **Refresh** asks again right away, but not more than once a minute per model.
- Each model is fetched on its own. If one fails, its chip shows a warning and the others carry on. Without a connection, forecasts up to 6 hours old stay on screen.
- Forecasts are kept in `~/Library/Caches/io.github.brunoalumn.skysplit.mac`. Cities and settings are in the `io.github.brunoalumn.skysplit.mac` defaults.
- Map and radar tiles are kept in `~/Library/Caches/SkysplitBar/radar_tiles`, up to 20 MB. The least recently used ones go first. Map tiles are kept for a week, radar tiles for 20 minutes.
- The accuracy history is in `~/Library/Application Support/SkysplitBar`, as one `accuracy_<latitude>_<longitude>.json` per city. Delete a file to start over for that city. Files of cities that were not opened for 30 days are removed.
- ECMWF comes in 3-hour steps. Its line is drawn between them, and its rain is spread over the three hours.
- **Launch at Login** is in the right-click menu and in the units menu. macOS may ask you to allow it under **System Settings › General › Login Items**. Move the app to where you want to keep it first, for example `/Applications`, as macOS remembers its place.
- The app asks GitHub for a newer version twice a day at most, and whenever you choose **Check for Updates…**. When there is one, **Update** in the popover or in the menus downloads it, checks that it is signed by the developer of Skysplit, puts it in place of the app and opens it again. Nothing is installed before you click. An app that runs from the Downloads folder or from a disk image goes to `/Applications`. Versions before 1.8 only download the zip: replace the app by hand one last time. A release without a Mac app is not offered.
- The passphrase and the API keys of Tailscale Sync are in `~/Library/Application Support/SkysplitBar/sync-secrets.json`, in plain text, in a file that only your user can read (`0600`). They are never written to the defaults or to a log. New builds read it without asking for anything.
- Versions before 1.5 kept them in your login keychain, under `io.github.brunoalumn.skysplit.mac.sync`. The first time sync is on, or that you open the **Tailscale Sync** window, they are copied from there. macOS may ask for your password that one time: choose **Allow**. If you refuse, you are not asked again, and can paste the key in the window instead. The entry in the keychain is left as it was. You can delete it in **Keychain Access**.
- The first time sync is on, macOS may ask to let Skysplit find devices on your local network, and the firewall to let it accept connections. Sync over Tailscale needs the second one only.
- Sync needs the clocks of your devices to agree within 15 minutes. A device that shows **Refused** has another passphrase or another time. **Not listening** means that Skysplit is not running there or has sync off, and **No answer** that the device is asleep or out of reach.
- The devices of your tailnet are listed by asking the Tailscale app (`tailscale status --json`). Without it, add them by hand.
- The menu-bar item keeps its name (`skysplit_menubar`) and its place between launches, so menu-bar managers such as Tuckaway can hide and show it.
- Releases are signed with a Developer ID and notarized by Apple. What `./build.sh` makes is signed ad hoc. To sign with your own certificate: `CODESIGN_IDENTITY="Developer ID Application: …" ./build.sh`.
- For a faster build of one architecture: `ARCHS=arm64 ./build.sh`.

## Privacy

The app collects nothing and has no analytics. Network requests are limited to:

- `api.open-meteo.com` and `api.met.no` for forecasts, sending only the coordinates of the selected city rounded to about 10 m.
- `geocoding-api.open-meteo.com` for city search, sending what you type and your language. On first launch it is asked once for the city in your time zone's name.
- `api.open-meteo.com` again for the weather of the hours that just passed, to check earlier forecasts. At most every 20 minutes, and only when a forecast is due.
- `api.rainviewer.com` and `tilecache.rainviewer.com` for the list of radar images and their tiles, and `tile.openstreetmap.org` for the map under them, only while the **Radar** tab is open. They receive the numbers of the tiles in view, which tell the area you look at, not the place of your city in it.
- `api.github.com` for the latest release of Skysplit, and `github.com` to download it when you click **Update**. Nothing about you or your Mac is sent.
- Apple, when you allow your location: macOS finds where the Mac is, and gives the name of the place. The position is then used like that of a city, rounded to about 100 m.
- With **Tailscale Sync** on, the devices you sync with, directly: there is no server in between. They receive your cities, your settings and the name of your Mac, and your weather API keys unless you unchecked the box, all encrypted, with your passphrase if you set one. On your local network, the Mac also advertises its name as a `_skysplit-sync._tcp` service.

Weather data by [Open-Meteo.com](https://open-meteo.com/) and [MET Norway](https://api.met.no/), both under CC BY 4.0. Radar by [RainViewer](https://www.rainviewer.com/). Map data © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors, under ODbL.

## Development

```bash
./test.sh
```

This compiles `Sources/Core` together with `Tests/RunTests.swift` and runs the result. The tests cover the consensus rules, forecast alignment, parsing of the services, unit conversion, chart scales and the caches. They also cover the tile math of the radar, the answer of RainViewer, the scoring, ranking and bias notes of the accuracy engine, the comparison of versions for updates and the keyboard shortcuts. For sync, they cover the key and the frames against values computed by other implementations, tampered, old and replayed frames, the merge of bundles, what it does to the settings of the Mac, the detection of Tailscale addresses and whole exchanges over TCP on the loopback. They also cover the file of the passphrase and the API keys, and how it takes over from the keychain. They never touch the network beyond the loopback, nor the keychain.

| Path | Contents |
|:--|:--|
| `Sources/Core` | Models, parsing, consensus, units and caches, plus the map math, the accuracy engine and the release check. Foundation and CryptoKit only, but for sync: `SyncCrypto` (CommonCrypto), `SyncBundle`, `SyncState`, `SyncSecretFile` and `SyncTransport` (Network) |
| `Sources/App` | Menu-bar item, popover and views, radar loading, location, login item, update checker and installer, plus `TailscaleSyncService` and its window. AppKit, SwiftUI, Network and Security |
| `Tests/RunTests.swift` | Test runner without XCTest, so the Command Line Tools are enough |
| `Tools/MakeIcon.swift` | Draws the app icon at build time |

To render the popover to a picture without opening it:

```bash
build/SkysplitBar.app/Contents/MacOS/SkysplitBar --snapshot popover.png --city Lisbon --metric wind --dark
```

Other options are `--step 1|3`, `--pin <hour>`, `--height <points>`, `--search <text>` and `--tab models|radar|accuracy`. With `--accuracy-demo`, the **Accuracy** tab is filled with made-up checks, to see it without waiting for real ones. With `--sync-demo`, the picture is the **Tailscale Sync** window with made-up devices. Add `blank` (the default), `passphrase`, `trouble`, `empty` or `off` to choose what is in it. A snapshot fetches live forecasts and leaves your settings, caches, accuracy history, API keys and keychain alone.

The version is `VERSION` in `build.sh`. The update check compares it with the version in the name of the `SkysplitBar-macos-v<version>.zip` of the latest GitHub release, so a release has to carry a zip with that name to be offered.

To make that zip, run `./release.sh`. It builds the app, signs it with the Developer ID of the team, has it notarized by Apple and puts it in `../dist`. It needs that certificate and a `notarytool` login in the keychain, whose name is in `NOTARY_PROFILE`. The app refuses to install anything that isn't signed by this team.
