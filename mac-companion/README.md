# Skysplit for Mac

A menu-bar app that shows what six weather models agree on for your city, how far apart they are, and when they split over the next 48 hours. It needs no API key, no account and no location permission.

```bash
cd mac-companion
./build.sh
open build/SkysplitBar.app
```

Building needs macOS 13 or later and the Xcode Command Line Tools (`xcode-select --install`). There is no Xcode project and nothing to download. The result is one app for both Apple Silicon and Intel.

## What it shows

The menu bar carries a weather symbol, the median temperature of all models and half the gap between the coldest and the warmest one: `18° ±0.8°`. When at least half of the models see rain in the next 12 hours, the rain count takes its place: `18° · 4/5 rain`.

Click it for the details:

- **Consensus now.** The median temperature, the range between models, an agreement level (High, Medium or Low) and how many models see rain.
- **Biggest split** and **Best outdoor window.** The hour in the next 48 where models disagree the most on the selected metric, and the longest stretch of daylight that most of them see dry and calm.
- **Model chips.** ECMWF IFS, NOAA GFS, DWD ICON, Météo-France, MET Norway and GEM, each with its current value.
- **Chart.** One line per model over a min-max band, with the median dashed, for **Temp**, **Wind**, **Rain** or **Clouds**. Nights are shaded.
- **Hourly table.** The same data in color-coded cells, in steps of 1 or 3 hours, with the consensus in the top row. Wind arrows point where the wind is going.

| Action | What it does |
|:--|:--|
| Click the menu-bar item | Opens or closes the popover |
| Right-click the menu-bar item | Offers **Refresh** and **Quit Skysplit** |
| Click the city name | Switches between saved cities, or opens **Search for a City…** to add and remove them |
| Click a model chip | Hides or shows that model in the consensus, the chart and the table |
| Move the pointer over the chart or the table | Shows every model's value and the consensus for that hour |
| Click the chart or the table | Pins that hour. Click it again to let go |
| Click **Biggest split** or **Best outdoor window** | Pins that hour and scrolls the table to it |
| Click the units (`°C · km/h`) | Switches between °C and °F, and between km/h, mph, kt and m/s |

## How the consensus works

The rules are those of the Android app's **Compare** screen, ported to Swift.

- The consensus of an hour is the median of the models that cover it. The spread is the gap between the lowest and the highest.
- A model sees rain when it forecasts at least 0.1 mm for the hour.
- Agreement is **High** when temperatures are within 3 °C and at least 80 % of models agree on rain or no rain, **Medium** within 6 °C and 60 %, and **Low** otherwise. The weaker of the two decides.
- **Biggest split** ignores gaps below 1.5 °C, 2 m/s, 0.5 mm or 25 % of cloud cover. When no hour gets past that, the pill reads **Models agree**.
- **Best outdoor window** needs at least 2 hours of daylight with Medium agreement or better, at most one model in five seeing rain, wind up to 7 m/s and gusts up to 12.5 m/s.

## Good to know

- On first launch the app guesses a city from the Mac's time zone, for example Madrid for `Europe/Madrid`. It never asks for your location. Pick another city under **Search for a City…**.
- Forecasts refresh every 15 minutes and after the Mac wakes. **Refresh** asks again right away, but not more than once a minute per model.
- Each model is fetched on its own. If one fails, its chip shows a warning and the others carry on. Without a connection, forecasts up to 6 hours old stay on screen.
- Forecasts are kept in `~/Library/Caches/io.github.brunoalumn.skysplit.mac`. Cities and settings are in the `io.github.brunoalumn.skysplit.mac` defaults.
- ECMWF comes in 3-hour steps. Its line is drawn between them, and its rain is spread over the three hours.
- To start the app at login, add it under **System Settings › General › Login Items**.
- The default build is signed ad hoc. To sign with your own certificate: `CODESIGN_IDENTITY="Apple Development: …" ./build.sh`.
- For a faster build of one architecture: `ARCHS=arm64 ./build.sh`.

## Privacy

The app collects nothing and has no analytics. Network requests are limited to:

- `api.open-meteo.com` and `api.met.no` for forecasts, sending only the coordinates of the selected city rounded to about 10 m.
- `geocoding-api.open-meteo.com` for city search, sending what you type and your language. On first launch it is asked once for the city in your time zone's name.

Weather data by [Open-Meteo.com](https://open-meteo.com/) and [MET Norway](https://api.met.no/), both under CC BY 4.0.

## Development

```bash
./test.sh
```

This compiles `Sources/Core` together with `Tests/RunTests.swift` and runs the result. The tests cover the consensus rules, forecast alignment, parsing of the three services, unit conversion, chart scales and the cache. They never touch the network.

| Path | Contents |
|:--|:--|
| `Sources/Core` | Models, parsing, consensus, units and cache. Foundation only |
| `Sources/App` | Menu-bar item, popover and views. AppKit and SwiftUI |
| `Tests/RunTests.swift` | Test runner without XCTest, so the Command Line Tools are enough |
| `Tools/MakeIcon.swift` | Draws the app icon at build time |

To render the popover to a picture without opening it:

```bash
build/SkysplitBar.app/Contents/MacOS/SkysplitBar --snapshot popover.png --city Lisbon --metric wind --dark
```

Other options are `--step 1|3`, `--pin <hour>`, `--height <points>` and `--search <text>`. A snapshot fetches live forecasts and leaves your settings and cache alone.
