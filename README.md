<div align="center">

<img src="docs/media/icon.png" width="128" height="128" alt="Skysplit app icon">

# Skysplit

**Compare weather models at a glance.**

See ECMWF, GFS, ICON, Météo-France, MET Norway and GEM side by side on Android, with no API key required.

<a href="https://github.com/Bruno-Alumn/Skysplit/releases/latest"><img src="https://img.shields.io/badge/Download_for_Android-155FE6?style=for-the-badge&logo=android&logoColor=white" alt="Download Skysplit for Android" height="36"></a>

<a href="https://github.com/Bruno-Alumn/Skysplit/releases/latest"><img src="https://img.shields.io/github/v/release/Bruno-Alumn/Skysplit?style=flat-square&color=155FE6&label=release" alt="Latest release"></a>
<img src="https://img.shields.io/badge/Android-7.0%2B-1f2937?style=flat-square&logo=android&logoColor=white" alt="Android 7.0 or later">
<img src="https://img.shields.io/badge/macOS-13%2B-1f2937?style=flat-square&logo=apple&logoColor=white" alt="macOS 13 or later companion">
<a href="LICENSE"><img src="https://img.shields.io/badge/license-LGPL--3.0-2774c8?style=flat-square" alt="LGPL-3.0 license"></a>

[Features](#features) · [Install](#install) · [Using Skysplit](#using-skysplit) · [Troubleshooting](#troubleshooting) · [Privacy](#privacy) · [Contribute](#contribute)

</div>

---

Skysplit puts multiple numerical weather models onto one chart and one
synchronized hourly table so you can see where forecasts agree and where they
diverge. Open the **Compare** screen from the top bar or the home screen
**Model consensus** card to check temperature spread, wind gusts, rain
agreement, live precipitation radar and which model has been most accurate for
your city over the last 30 days.

Forked from [Breezy Weather](https://github.com/breezy-weather/breezy-weather)
6.2.3 (LGPL-3.0) and inspired by multi-model comparison workflows. Not
affiliated with or endorsed by Breezy Weather.

## Features

**Multi-model comparison**

- Fetches ECMWF IFS, NOAA GFS, DWD ICON, Météo-France, MET Norway, GEM and your active primary weather source in parallel, with no API key needed.
- Minimal custom chart: every model as a thin line over one bold consensus line, the band between them, rain capsules, wind gusts and directions, and haptic hour-by-hour scrubbing.
- Synchronized hourly and 3-hourly comparison table with thermal, wind and rain color marks, wind directions, gusts, active-column highlight, pinned model column and consensus summary row.
- Made for foldables: two independent halves that never cross the hinge when unfolded, chart above and controls below when half opened on a table, and values that are never under your finger. Also activity-tailored **Best outdoor window** presets (**General**, **Cycling**, **Hiking**, **Water / Wind**), 1-tap PNG comparison sharing, plus automatic **Biggest split** highlights for the next 48 hours.
- **Days ahead** outlook for today and the next 5 days: consensus low and high, model spread, how many models see rain and how much they agree, one tap away from the chart.
- **Rain timeline** for the next 24 hours: one strip per model shows who sees rain, when and how much.

**Accuracy, radar and alerts**

- **Accuracy** tab records 6, 12 and 24-hour model forecasts locally and ranks models overall and per metric (**Temp**, **Rain**, **Wind**) over 30 days, with systematic bias and lead-time notes.
- **Radar** tab renders the last 2 hours of RainViewer precipitation frames over disk-cached OpenStreetMap tiles with crossfade playback, focal pinch-zoom, fling inertia and a toggleable consensus wind-stream overlay.
- Optional **Divergence alerts** notify you when models sharply disagree on upcoming rain, gusts or temperature in the next 36 hours, with per-model breakdowns and overnight quiet hours.
- Home screen **Model consensus** card (24-hour sparkline and stacked model range bar) and responsive 3-tier always-black **Model consensus** home screen widget (`4x1` to `4x2`).

**Cleaner interface and self-updates**

- True-black OLED dark surfaces with hairline borders, tabular numerals (`tnum`), a lighter header and shorter transitions that preserve scroll position on refresh.
- Retains Breezy Weather's 50+ weather sources, multi-location support, air quality, pollen, alerts and home screen widgets.
- Built-in GitHub Releases update checker downloads the matching ABI APK (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64` or universal) and hands off to Android's installer inside the app.
- Optional **Tailscale sync** merges your cities, model selection, units, presets and private source API keys directly across your Android phones and Mac over AES-256-GCM encrypted TCP on port `47835`, with zero passphrase setup needed on your tailnet (or an optional shared passphrase for local Wi-Fi) and no cloud server.

## Install

1. Download `skysplit-arm64-v8a-v<version>.apk` (or `skysplit-universal-v<version>.apk` if you are unsure of your device ABI) from the
   [latest release](https://github.com/Bruno-Alumn/Skysplit/releases/latest).
2. Open the APK on your phone and allow your browser or file manager to install apps when Android asks.
3. Open **Skysplit**, add a location (or allow location access), and tap the **Compare** icon in the top bar.

Skysplit runs on Android 7.0 or later (`minSdk 24`), installs alongside Breezy
Weather under package `io.github.brunoalumn.skysplit`, and checks GitHub
Releases for updates automatically in the standard flavor.

> **A note about signing:** Official releases are signed with a consistent private release key (APK signature schemes v2 and v3), so updates install in place without clearing your saved locations, accuracy history or preferences. Signing certificate SHA-256: `6020a5b7c31133565ee08b5bf246d9c9b6aad217dbe576a6054170c482ba9c25`.

## Using Skysplit

1. **Add your city.** Launch **Skysplit** and allow location access or search for a city manually.
2. **Open Compare.** Tap the **Compare** button in the top bar, or tap the **Model consensus** card on the main screen.
3. **Toggle models and tabs.** Tap the values above the chart to add or remove sources, switch between **Models**, **Radar** and **Accuracy** at the bottom, or slide along the chart to inspect any hour.

| Action | What it does |
|:--|:--|
| Tap **Compare** in the top bar | Opens the multi-model chart, table, radar and accuracy tabs for the current city |
| Tap the values above the chart | Lets you show or hide weather models in both the chart and comparison table |
| Drag across the chart | Scrubs every model's value and the consensus spread hour by hour |
| Tap a **Biggest split** or **Best window** pill | Jumps the chart and table directly to that hour |
| Tap a day in **Days ahead** or an hour in **Rain timeline** | Shows that day or hour in the chart and table |
| Tap **Settings › Main screen** | Reorder or hide the **Model consensus** card or any other weather block |
| Tap **Settings › Notifications** | Toggle **Divergence alerts** (Standard or Strict) and background update checks |
| Tap **Settings › Tailscale sync** | Sync cities, models, units, presets and optional API keys across your Android phones and Mac over Tailscale |

### Mac menu bar companion

A native SwiftUI and AppKit menu bar app in [`mac-companion/`](mac-companion/README.md)
puts the live consensus temperature and model spread in your macOS menu bar
(macOS 13 or later, Apple Silicon and Intel) with **Models**, **Radar** and
**Accuracy** tabs, your current location or any city, Launch at Login and one-click updates,
using no API key. Releases are notarized by Apple.

```sh
cd mac-companion && ./build.sh && open build/SkysplitBar.app
```

## Troubleshooting

<details>
<summary><strong>One model shows an error while the others load</strong></summary>

Each model is fetched independently in parallel so a slow or rate-limited provider does not block the rest. Pull down (or use **Refresh** in the Compare menu) to retry that source, or tap the values above the chart to hide it temporarily.
</details>

<details>
<summary><strong>The Accuracy tab says it is still collecting checks</strong></summary>

Skysplit scores real past forecasts rather than synthetic data. Once at least 6 forecast snapshots for your city reach their 6, 12 or 24-hour target time and are verified against observed hours, the ranked model scoreboard appears automatically.
</details>

<details>
<summary><strong>The Radar tab is missing</strong></summary>

The `freenet` build flavor omits non-free network integrations, including the RainViewer/OpenStreetMap radar tab, MET Norway and GitHub update checks. Install the standard `basic` APK from GitHub Releases for the full feature set.
</details>

<details>
<summary><strong>An in-app update download does not open the installer</strong></summary>

Allow **Install unknown apps** for **Skysplit** in Android **Settings › Apps › Skysplit**, then tap **Update** again in **Settings › About**.
</details>

## Privacy

Skysplit collects no personal data, accounts or analytics. Comparison
snapshots and 30-day accuracy scores stay on your device (with coordinates
rounded to about 10 km) and never leave it. See [PRIVACY.md](PRIVACY.md) for
the full policy.

Network requests are limited to:

- Your chosen primary weather source(s) for forecasts, alerts and air quality.
- `api.open-meteo.com` (or your custom Open-Meteo instance) and `api.met.no` (standard flavor) for the models you enable in **Compare**, sending only coordinates rounded to about 10 m.
- `api.rainviewer.com` and OpenStreetMap tile servers, contacted only while the **Radar** tab is open (standard flavor).
- `api.github.com` and `github.com` for checking and downloading Skysplit updates from this repository (standard flavor, configurable in **Settings › Notifications**).
- Your own devices over Tailscale or local Wi-Fi on TCP port `47835` (sealed with PBKDF2-HMAC-SHA256 + AES-256-GCM), only when you enable **Tailscale sync** and add peers.

### Permissions

| Permission | Why it's needed |
|:--|:--|
| **Location** (`ACCESS_COARSE_LOCATION`, `ACCESS_FINE_LOCATION`, optional) | Finds weather for your current position. Deny it if you prefer manual cities. |
| **Background location** (`ACCESS_BACKGROUND_LOCATION`, optional) | Updates widgets and alerts when you travel between cities. |
| **Notifications** (`POST_NOTIFICATIONS`, optional) | Delivers weather alerts, optional **Divergence alerts**, ongoing weather notifications and update prompts. |
| **Internet** (`INTERNET`, `ACCESS_NETWORK_STATE`) | Fetches weather models, radar tiles and GitHub Release updates. |
| **Install packages** (`REQUEST_INSTALL_PACKAGES`, optional) | Launches Android's installer after downloading a newer Skysplit APK inside the app. |

## Contribute

- **Found something broken?** [Open an issue](https://github.com/Bruno-Alumn/Skysplit/issues/new) with your Android version, city/model and steps to reproduce.
- **Want to help?** Fork the repository, run `./gradlew :app:testBasicDebugUnitTest spotlessCheck`, and open a pull request against `main`.

Much of Skysplit was built with AI coding agents, then compiled, tested and
exercised on real hardware before merging.

<details>
<summary><strong>Build from source</strong></summary>
<br>

Requires JDK 21 and the Android SDK (`compileSdk 37.2`, `minSdk 24`, `targetSdk 37`).

```sh
git clone https://github.com/Bruno-Alumn/Skysplit.git
cd Skysplit
./gradlew :app:testBasicDebugUnitTest spotlessCheck :app:assembleBasicDebug
```

For signed release APKs, add `skysplit.signing.storeFile`,
`skysplit.signing.storePassword`, `skysplit.signing.keyAlias` and
`skysplit.signing.keyPassword` to `local.properties` (gitignored), then run
`./gradlew :app:assembleBasicRelease`.

</details>

<details>
<summary><strong>Architecture</strong></summary>
<br>

- `app/src/main/kotlin/org/breezyweather/domain/compare/`: pure Kotlin time alignment, consensus median/spread calculation, peak divergence detection, best outdoor window finder, 30-day accuracy engine and model selection state.
- `app/src/main/kotlin/org/breezyweather/sources/compare/`: parallel coroutine multi-model fetcher with per-source error isolation, 15-minute memory/disk cache, observation fetcher and local accuracy store.
- `app/src/main/kotlin/org/breezyweather/domain/radar/` & `sources/radar/`: RainViewer frame discovery, slippy-tile math and cached tile fetching.
- `app/src/main/kotlin/org/breezyweather/ui/compare/`: Jetpack Compose Compare screen (`Models`, `Radar`, `Accuracy`), custom Canvas multi-line chart with spread envelope, synchronized table and home **Model consensus** card.
- `app/src/main/kotlin/org/breezyweather/background/updater/`: GitHub Releases version check, ABI APK matcher, in-app downloader and `FileProvider` installer handoff.

</details>

<details>
<summary><strong>Project documentation</strong></summary>
<br>

| Document | Contents |
|:--|:--|
| [Changelog](CHANGELOG.md) | Release history for Skysplit and upstream Breezy Weather |
| [Install guide](INSTALL.md) | ABI selection, flavors and signature verification |
| [Mac companion](mac-companion/README.md) | Building and running the macOS menu bar app |
| [Privacy policy](PRIVACY.md) | Network endpoints, on-device storage and flavor differences |

</details>

---

Forked from [Breezy Weather](https://github.com/breezy-weather/breezy-weather) (LGPL-3.0). Trademarks and branding belong to their respective owners; see [LICENSE_ADDITIONAL](LICENSE_ADDITIONAL).

The Compare screen uses the [Geist](https://github.com/vercel/geist-font) typeface (OFL-1.1) and the [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass) library (Apache-2.0).

**LGPL-3.0:** © 2026 Bruno-Alumn and Breezy Weather contributors. See [LICENSE](LICENSE).

<sub>More apps by Bruno-Alumn: [AutoHotspot](https://github.com/Bruno-Alumn/AutoHotspot) · [SolStream](https://github.com/Bruno-Alumn/SolStream) · [Tuckaway](https://github.com/Bruno-Alumn/Tuckaway) · [ThockBox](https://github.com/Bruno-Alumn/ThockBox) · [Rinsewrite](https://github.com/Bruno-Alumn/Rinsewrite) · [TailClip](https://github.com/Bruno-Alumn/TailClip)</sub>
