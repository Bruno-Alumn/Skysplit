# Old changelogs

- [Changelog for v5.x](docs/CHANGELOG_5.x.md)
- [Changelog for v4.x](docs/CHANGELOG_4.x.md)


# Skysplit 2.16.16

**Android, Mac, iOS/iPadOS & Home Assistant — Safer Sync Keys, Full Keyboard Access & Local Time Zones**
- **iPhone & iPad:** closing Tailscale & LAN Sync no longer wipes an AEMET key that just arrived from another device, and settings changed while offline no longer overwrite newer changes made elsewhere
- **iPhone & iPad:** refusing location access switches to a saved city, removing the shown city on another device does too, and changing the temperature unit updates the radar pins at once. The Cities sheet shows saved temperatures when it opens, and accuracy exports open reliably
- **iPhone & iPad:** after a small clock correction, a saved forecast is no longer called current while it is being refreshed
- **Mac:** with the keyboard, Space presses the focused button on Radar instead of starting playback, and the arrow keys move inside the focused chart. The dates of the accuracy trend match its lines in right-to-left languages
- **Mac, iPhone & iPad:** a forecast that is being saved can no longer be deleted by another read of it, a saved AEMET forecast is used again at launch instead of downloaded, and loading counts only the models that are asked
- **Android:** the sync passphrase is applied when you save it or close Settings, not at each letter, and is hidden from clipboard previews when copied. All synced settings are sent as soon as they change
- **Android:** text fields no longer lose letters when you type fast
- **Android:** widgets follow the clock format, precipitation unit and accuracy weighting at once. Rain countdowns and warnings stay up to date while the app is open, and the current location is checked when you return
- **Android:** AEMET gusts are right in the repeated hour when the clock goes back
- **Android, Mac, iPhone & iPad:** cities with a fixed time zone such as UTC+05:30 show the right local time
- **Mac, iPhone & iPad:** a malformed time zone from another device or a search can no longer crash the app
- **Mac & Home Assistant:** other saved cities no longer report made-up rain or agreement
- **Home Assistant without a Skysplit device:** rain is given for the right hour, MET Norway's 6-hour forecasts cover all 6 hours, days follow the local time of the city, the pressure trend looks ahead, and agreement, daylight and approaching rain follow the same rules as the apps


# Skysplit 2.16.15

**Android, Mac, iOS/iPadOS & Home Assistant — Honest Share Cards, Custom Outdoor Limits on iPhone, Steadier Widgets & Sync**
- **Android, Mac, iPhone & iPad:** the share card of a day ahead shows that day's noon, agreement and rain, and says so, instead of mixing in the numbers of right now
- **iPhone & iPad:** the outdoor window stays visible when there is none and says why, jumps the chart to its first hour when tapped (also while another day is selected, like the biggest split and advisories), and the **Custom** preset can be edited in Settings
- **iPhone & iPad:** opening the app in Spain with an AEMET key no longer downloads every model again, switching cities no longer shows the accuracy and advisories of the last one, and warnings and air quality that were interrupted by leaving the app load when you return
- **iPhone & iPad:** radar zoom buttons dim at their limits, city pins keep clear of the controls, a loading radar shows one message instead of two, the rain scale and the wind and storm arrows are correct in right-to-left languages, and more animations respect Reduce Motion. With Increase Contrast, VoiceOver says the name of each switch
- **Android:** widgets and background alerts work with the suggested city before one is saved, and its accuracy history is no longer deleted. Opening a rain notification loads the radar after Android closed the app
- **Android:** a slow or stuck device on the network can no longer hold up sync
- **Mac, iPhone & iPad:** forecasts of a refused or replaced AEMET key are removed, a small clock correction no longer hides saved forecasts while offline, and a slow place name lookup no longer delays the forecast
- **Android, Mac, iPhone & iPad:** searching for "Toledo, ES" no longer matches "United States", and sync keeps alert and outdoor limits the same on all devices
- **Home Assistant:** "mainly clear" is now sunny or clear-night everywhere, one model alone no longer counts as agreement, and MET Norway hours without a symbol use the next one. Redirects are not followed: enter the final address of a peer that is behind a proxy


# Skysplit 2.16.14

**Android, Mac, iOS/iPadOS & Home Assistant — Updater & Sync Reliability, ECMWF Step Accuracy, Parser Hardening & RTL/Accessibility Polish**
- **Mac:** fixed in-app GitHub Releases auto-updater redirects (allowing presigned CDN signatures on allowlisted GitHub release hosts), coalesced queued Tailscale Sync passes without cancelling active transfers, rebound the Home Assistant local server when Tailscale connects or rotates IP, extracted ISO country codes on macOS 26+ for official Current Location warnings with stale-fix gating, and prevented alert cooldown races across concurrent notifications
- **Android:** fixed Tailscale VPN network callback registration (`NET_CAPABILITY_NOT_VPN`) so VPN connect/disconnect events trigger sync immediately; separated pre-spread 3-hour ECMWF precipitation step starts so accuracy verification aligns exact 3-hour blocks and forecast tails never under-report or fabricate hours; and aligned Open-Meteo, MET Norway, AEMET, Air Quality, and MetAlerts parsers with physical bounds and duplicate-timestamp merging
- **iPhone & iPad:** kept Current Location active across cold launches and refreshed GPS on resume and timezone changes; coalesced Tailscale Sync passes without skipping in-flight peers or echoing remote updates; fixed passphrase Copy button state on trimmed whitespace with a 1.5 s reset; announced rejected/failed model chips clearly in VoiceOver; honored Reduce Motion on severe advisory banners; and completed Increase Contrast token coverage across tabs, charts, and accuracy deltas
- **Android, Mac, iPhone/iPad & Home Assistant:** prevented single-`NaN` radar cells from fabricating storm vectors on Apple platforms, fixed `rainApproachingNowcast` stale/future-grid fallbacks, eliminated CRDT duplicate-bucket double-counting and sub-`5e-8` tie-break divergence, sanitized `SyncPreferences` on merge, bounded precipitation (`<= 1000 mm`) and WMO codes (`0..99`) across daily totals and divergence alerts, and fixed RTL layout across Android accuracy tooltips and city-header swipe nudges, iOS hourly matrix scroll fades, Android TalkBack text field labels, and Mac 3-hour table keyboard/VoiceOver navigation


# Skysplit 2.16.13

**Android, Mac, iOS/iPadOS & Home Assistant — Resilience Under Clock Jumps, Sync & Share Card Parity, RTL & Accessibility Polish**
- **Android, Mac & iPhone/iPad:** provider rate-limit and AEMET cooldowns recover cleanly if the device clock is set back, Mac honors HTTP 503 `Retry-After` cooldowns on the final retry attempt, and in-flight radar refreshes no longer stamp offline errors onto fresh frames after a clock correction
- **iPhone & iPad:** malformed warning responses no longer overwrite cached official severe weather warnings, 12-hour/24-hour clock and timezone changes update live without restarting, saved-city pins on the radar map are tappable and VoiceOver-accessible, radar nowcasts drop the `~` prefix, the Tailscale Sync passphrase can be revealed and copied, AQI scale switching hides when only one scale is available, and the 48-hour pressure chart displays storm-front markers and axis ticks
- **Mac & iPhone/iPad:** share cards show the active metric's hero value and spread (and `"Single model"` when one model is active), Tailscale Sync frames trim cleanly to the 512 KB wire limit, auxiliary-only hourly samples are preserved during alignment, outdoor window daylight matches Android at hour midpoints, stale-grid severe advisories and rain nowcasts anchor to the current hour, and Mac refreshes mid-hour expired forecasts immediately and resets day selection across midnight
- **Android, Mac & iPhone/iPad:** RTL layout fixes across Android radar scrubber/city pins, iOS Days Ahead range bars and 24-hour rain timeline, and Mac daily range bars, precipitation split bars, and city pager chevrons; Increase Contrast tokens threaded across iOS sheets and radar banners; keyboard/VoiceOver-reachable Mac peer ping button with zero hover jitter; and cleaner Android Days Ahead large-font layout and TalkBack grouping
- **Android, Mac, iPhone/iPad & Home Assistant:** WMO 68/69 sleet maps to `snowy-rainy` consistently, standalone Home Assistant reports `None` spread/agreement for single-model hours and exact `+3 h` pressure lookups, Android solar day handles midnight-DST fall-back cleanly, and official warning deduplication uses word-safe matching


# Skysplit 2.16.12

**Android, Mac, iOS/iPadOS & Home Assistant — Cleaner Metric Controls, Offline Radar Clock Recovery & Out-of-Range Guardrails**
- **iPhone & iPad:** all five chart metrics (`Temp`, `Wind`, `Rain`, `Clouds`, `Humidity`) stay visible and balanced on compact iPhones, Slide Over, and larger text sizes (stepping cleanly into two balanced rows instead of hiding `Humidity` off-screen), with a properly proportioned metric bar, chart height, and bottom padding on iPad
- **iPhone & iPad:** the chart unit label no longer crowds the top tick, single-day charts use 3-hour ticks, the hourly table scrolls to match the chart scrubber, and scrubbing the accuracy trend no longer fights vertical scrolling
- **Android, Mac & iPhone/iPad:** correcting a fast clock while offline clears the stale radar notice immediately instead of waiting for a connection, while genuine expired-tile errors still stay flagged until newer radar frames load
- **Android, Mac, iPhone/iPad & Home Assistant:** **Biggest split**, model deltas, pressure history, charts, hourly tables, share cards, and standalone Home Assistant consensus all ignore out-of-range values consistently with the consensus band
- **Android & Mac:** crisper metric selector spacing, full 48 dp touch targets and auto-scroll on narrow panes on Android, spoken full metric names and metric-specific check counts for TalkBack, and synced focused-day model chips with units on Mac


# Skysplit 2.16.11

**Android, Mac & iOS/iPadOS — Humidity Chart, Accuracy Scores in Order**
- **Mac, iPhone & iPad:** the chart and the hourly table can show **Humidity**, model by model, as on Android
- **Android, Mac, iPhone & iPad:** models under the accuracy trend are in the order of the scores shown, instead of that of the last day
- **Android:** **Verify now** can only be tapped when a forecast is ready to be verified, instead of doing nothing until then
- **iPhone & iPad:** after the clock was corrected, rain images are no longer called expired for a few more minutes


# Skysplit 2.16.10

**Android, Mac & iOS/iPadOS — A Radar That Survives a Clock Change**
- **Android, Mac, iPhone & iPad:** when the clock of the device is set back while you use the radar, rain images keep loading, instead of possibly waiting until it is as late again
- **Android:** the radar on screen asks for new images when the clock was set back by half an hour or more, instead of staying as it was until it is as late again
- **Mac, iPhone & iPad:** rain images are no longer called outdated or expired because the clock of the device is behind
- **Android:** after the clock was set back, forecasts and radar still refresh by themselves when the connection comes back
- **iPhone & iPad:** after the clock was set back, a model that couldn't be refreshed is asked for again when you return to the app


# Skysplit 2.16.9

**Android, Mac & iOS/iPadOS — New Radar Images Without a Jump**
- **Mac, iPhone & iPad:** when new rain images arrive while the radar is playing, playback goes on from the image it shows, as on Android, instead of sometimes jumping to one that hasn't loaded yet
- **Android:** when the radar server has no new images, the radar no longer says that you are offline, and, unless you asked for them, says nothing while the images on screen are still recent
- **Android:** a request for new radar images stops when you leave the radar, and the radar asks again after the clock of the device was set back
- **iPhone & iPad:** a busy radar server is asked again no sooner than one that isn't busy


# Skysplit 2.16.8

**Android, Mac & iOS/iPadOS — A Radar That Stays Current**
- **Android, iPhone & iPad:** while the radar is on screen, new rain images come by themselves soon after they are published, as on Mac, instead of only once those on screen are half an hour old or after you use the radar
- **Android:** while the radar asks again for its images, the message about the failure stays, instead of flashing to loading
- **Android:** when a sync removes the city that you are moving, quick taps go on with the next one
- **Mac:** no changes, only the version number


# Skysplit 2.16.7

**Android, Mac & iOS/iPadOS — A Radar That Comes Back by Itself**
- **Android, iPhone & iPad:** when the list of radar images can't be loaded, it is asked for again while the radar is on screen, as on Mac, instead of only after a tap or when the connection comes back. A server that asks for a break still gets it
- **Android:** when you reorder cities, tapping quickly on the same spot goes on moving the same city, instead of undoing the move
- **Android:** the list of cities no longer goes back to reordering by itself after a sync
- **Android:** TalkBack reads the **Reorder** and **Done** buttons of the cities, and the **Ping** and **Remove** buttons of synced devices, once
- **Mac:** no visible changes


# Skysplit 2.16.6

**Android, Mac & iOS/iPadOS — Your Cities in Your Order**
- **Android:** saved cities can be moved up and down, as on Mac, iPhone and iPad: tap **Reorder** in the list of cities. With TalkBack, use the actions of a city
- **Android:** the order is kept, is the one that swiping between cities follows, and goes to your other devices with Tailscale Sync
- **Android:** the radar frees memory when the map needs fewer images than before
- **Mac, iPhone & iPad:** when the radar server asks for a break, the radar says that the server is busy, instead of telling you to check your connection


# Skysplit 2.16.5

**Android — Radar That Follows Your Hand While It Plays**
- **Android:** moving or zooming the map, changing city or pausing while the radar plays no longer hides rain that has already loaded for up to 1.5 seconds
- **Android:** on large tablets, the rain in the middle of the map no longer dims while one image replaces another
- **Android:** coming back to the app while the radar plays no longer asks for an image that is not needed anymore
- **Mac, iPhone & iPad:** no changes, only the version number


# Skysplit 2.16.4

**Android, Mac & iOS/iPadOS — Radar Playback Without Blinks**
- **Android:** while the radar plays, the rain stays on screen until the next image is ready, instead of going away for a moment when playback starts over
- **Android:** playing again after a pause no longer asks for an image that is not needed anymore
- **Android:** when the radar server asks for a short break, the list of images waits 10 seconds at least, as the map does, instead of 15
- **Mac, iPhone & iPad:** radar playback is safer when there are no images


# Skysplit 2.16.3

**Android, Mac & iOS/iPadOS — Radar Playback on Slow & Lost Connections**
- **Android:** when the connection is lost or too slow, playing the radar repeats the images that have loaded, instead of showing maps without their rain
- **Android:** on a slow connection, the image that playback waits for goes on loading while others repeat, instead of starting again each time
- **Android:** when the radar server asks to be left alone, the list of images also waits as long as it asks, up to an hour, and the radar says that the server is busy, not that you are offline
- **Mac, iPhone & iPad:** a server that asks for a short break is asked again right after it, instead of after 30 seconds
- **Mac, iPhone & iPad:** playing the radar goes on correctly when the list of images becomes shorter in the meantime


# Skysplit 2.16.2

**Android, Mac & iOS/iPadOS — Radar Playback That Waits for the Rain**
- **All apps:** playing the radar waits for the next rain image, and repeats those that have loaded in the meantime, instead of showing a map without its rain or the rain of another time
- **Android:** while the radar plays, its few requests a minute go to what is on screen, so the whole loop is there sooner
- **All apps:** when a map or radar server asks to be left alone, it is, for as long as it asks, up to an hour
- **Android:** a late answer to an old AEMET key no longer replaces the answer to the new one


# Skysplit 2.16.1

**Android, Mac & iOS/iPadOS — Radar Maps Without Holes**
- **Android:** the Radar map no longer loses parts of itself on Wi-Fi: rain images loaded ahead pushed the visible map out of memory; the map loads from its middle, and no longer waits for rain images
- **Android:** a changed AEMET key is used at once, also when the previous one had already brought a forecast
- **All apps:** a part of the Radar map that failed to load is asked for again by itself, without moving the map, also while rain images are still loading
- **iPhone & iPad:** the Radar legend has the colours of the rain images, up to storms


# Skysplit 2.16.0

**Android, Mac, iOS/iPadOS & Home Assistant — Forecasts That Stay Put & Say Their Age, Tomorrow Comparison**
- **All apps:** Days ahead says how much warmer or cooler this time tomorrow is; "now" and the day change on time while the app stays open; empty and error states say plainly what is wrong
- **All apps:** a forecast that couldn't be refreshed shows its real age
- **Android:** models that failed are asked again without fetching the others; a model turned on during a refresh is no longer lost; a refused AEMET key says so instead of leaving an old forecast on screen; no hidden loading screen at launch; softer hourly tables, with wind arrows legible on every fill
- **Mac, iPhone & iPad:** a server that refuses one model no longer removes the last forecast of that model
- **Mac app:** the headline shows today's high and low, and tomorrow's from 17:00; model values are no longer cut off when offline; the consensus weighted by accuracy is right from the first moment; changing the AEMET key no longer brings back data from the old one
- **iPhone & iPad:** saved forecasts show at once while the network answers; forecasts older than 6 hours go away; a refresh that was interrupted starts again; the consensus weighted by accuracy no longer jumps after launch; Share is off when there is nothing to share; softer hourly tables
- **Home Assistant:** cards that are open keep their forecast up to date (integration 1.0.1)


# Skysplit 2.15.0

**Android, Mac & iOS/iPadOS — Large-Text Legibility, Calmer Controls & Radar Label Clarity**
- **Android:** city-header pin, chevron, page dots and action icons, the city search icon, and Accuracy model dots now scale with large font sizes; wind and gust values no longer split from their units on foldables; the `48 h` Pressure and air-quality index controls lose their pill borders
- **Mac app:** city search rows, temperatures and agreement dots line up on shared columns; Tailscale Sync and API key settings use one consistent control size with an online-device count; the `48 h` Pressure and air-quality index controls match Android; clearer focus rings in Increase Contrast
- **iPhone & iPad:** the `Offline` badge stays on one line in the iPad toolbar; Radar distance labels move clear of both storm and surface-wind arrows; sync, agreement and Accuracy model dots scale and align with accessibility text sizes


# Skysplit 2.14.0

**Android, Mac, iOS/iPadOS & Home Assistant — Unified Tailscale Accuracy Mesh, Home Assistant Integration, Native iOS/iPadOS App & Craft Overhaul**
- **Unified Tailscale Accuracy Mesh (Android ↔ macOS ↔ iOS/iPadOS):** pools 30-day verified model accuracy snapshots across every Skysplit device on your Tailscale tailnet using bounded CRDT merges (`SyncAccuracy` over `SKS1:`), improving local accuracy-weighted consensus automatically across all devices
- **Home Assistant Integration (`:47836` local/tailnet API + HACS custom component):** serves live multi-model consensus, spread, advisories, rain nowcast, and per-city accuracy leaderboards over a hardened local/tailnet HTTP API with a dedicated `home-assistant/custom_components/skysplit` HACS integration
- **Native iOS & iPadOS App (`ios-app/`):** full SwiftUI companion sharing `mac-companion/Sources/Core`, featuring iPad Split View, Models/Radar/Accuracy tabs, monotone cubic Hermite charts, Share Card PNG export, Tailscale Sync, and Home Assistant setup
- **Bidirectional Linked Scrubbing across Main Chart, Solar Arc & 48 h Pressure Chart:** scrubbing any of the three charts updates all three in lockstep with live model readouts and a single unobtrusive reset control across Android, macOS, and iOS/iPadOS
- **Cross-Platform UI, Accessibility & Reliability Craft:** unified 7-model & agreement design tokens across all 3 platforms, monotone cubic Hermite Accuracy trend scrubbing, 3-platform Share Cards with unit-aware `0°C`/`32°F` freezing hairlines, multi-vector Radar range-ring de-collision & borderless frosted attribution veils, narrow-screen `AX3–AX5`/`2.0×` adaptive `2×2` metric grids, scroll-aware 4-stop matrix/tab fades, Imperial `12h` stress polish, and broad weather/AEMET/widget/sync resilience hardening


# Skysplit 2.13.0

**Android & Mac app — Native AEMET Weather Model & Effortless Tailnet Sync**
- **Native AEMET weather model on both Android and macOS:** adds Spain's official AEMET OpenData hourly forecast (`WeatherModel.AEMET` / wire ID `aemet`) alongside ECMWF, GFS, ICON, Météo-France, MET Norway, and GEM for Mainland Spain, Balearic Islands, Canary Islands, Ceuta, and Melilla (30-day cached municipality lookup with `/api/maestro/municipios` fallback, ISO-8859-1/UTF-8 safe parsing, `Europe/Madrid` & `Atlantic/Canary` timezones, quietly omitted outside Spain)
- **Tailscale Sync ON by default & effortless peer discovery:** turns Tailscale Sync (`syncEnabled` & `syncApiKeys`) ON by default across both Android and macOS, automatically listens on port `47835` when connected to Tailscale, auto-remembers incoming `100.64.0.0/10` tailnet peers so bidirectional syncing works with zero manual IP entry, and adds prominent one-tap **Sync Tailnet Now** / **Sync All Tailnet Devices** actions
- **Free AEMET API key sharing across your tailnet:** automatically shares and accepts the `aemet` API key with every peer on your Tailscale tailnet (`100.64.0.0/10`, `fd7a:115c:a1e0::/48`, `.ts.net`) with no passphrase required; saving or receiving a key immediately triggers a Spanish forecast refresh
- **macOS battery & CPU fix:** fixed an AppKit `NSStatusBarButton.effectiveAppearance` KVO redraw loop during menu-bar replicant snapshotting that could keep `SkysplitBar` at ~90% CPU on multi-display Macs


# Skysplit 2.12.0

**Android & Mac app — 7-Day Multi-Model Envelope Sparklines & Barometric Pressure History Chart**
- **Interactive 7-day multi-model envelope sparklines & rain/snow split inside Days Ahead (Android + macOS):** tap or click any day in Days Ahead (now a full 7-day outlook across both platforms) to expand an inline minimalist drawer right inside the Models view showing a custom Canvas hourly temperature spread envelope (`min–max` band + thermal-tinted consensus curve + `0°C` freezing reference line), a per-hour model-agreement ribbon, baseline rain/snow micro-capsules, a daily median & multi-model accumulation range with frost-hatched rain/snow split bar, a per-model `low/high` & precipitation breakdown, and a 1-tap **Focus chart** pill — all computed from already-aligned forecasts with zero extra network calls
- **Toggleable 48-hour barometric pressure history chart with rapid-drop storm-front markers (Android + macOS):** tap the new `48 h` pill inside Atmosphere & Solar's Pressure cell (flagged with a subtle alert dot whenever a rapid drop is approaching) to expand a custom Canvas 48-hour sea-level pressure curve featuring the multi-model pressure spread band, a dashed `1013 hPa` standard-atmosphere reference line, synchronized active/scrubbed-hour scrubbing, and deduplicated rapid-drop storm-front markers (`≤ −4 hPa / 3h` or `≤ −6 hPa / 6h`, severe tier at `≤ −6 hPa / 3h` or `≤ −10 hPa / 6h`) with 1-tap jump pills straight to the frontal trough hour


# Skysplit 2.11.0

**Android & Mac app — Multi-City Radar Pins, Custom Outdoor Presets & Freshness Diagnostics**
- **Interactive saved-city Radar pins with cached temperatures (Android + macOS):** overlays optional non-overlapping saved-city (and Current Location) pills showing each city's name, cached consensus temperature, and agreement dot directly on the Radar map using zero extra network requests — tap or click any pin for 1-tap city hopping, with a dedicated map-control toggle synced across devices
- **Expanded & customizable Outdoor Window presets with Tailscale Sync (Android + macOS):** adds **Run** (comfort temperature & wind bounds), **Stargaze** (clear dark nighttime sky detection), and **Custom** thresholds (configurable time of day `Day`/`Night`/`Any`, max wind, max cloud cover, and temperature range respecting your chosen units) across both Android's Insights section and macOS's Hero card, synced backward-compatibly over Tailscale Sync (`SKS1:` port `47835`)
- **Expandable Model-Freshness & Cache Diagnostics (Android + macOS):** adds a compact, zero-background-traffic **Freshness & cache** section inside Android Settings and macOS's popover footer / Settings menu showing per-model freshness age & cached hours, Air Quality & Warnings cache age, on-disk cache footprint across forecasts / radar tiles / accuracy history, and a 1-tap **Clear tile cache** action


# Skysplit 2.10.0

**Android & Mac app — Live Radar Storm Track, Precipitation Totals & Per-City Accuracy Export**
- **24h accumulated rainfall & snowfall split bar inside Rain Timeline (Android + macOS):** computes 24-hour median precipitation accumulation and multi-model min–max range directly from existing hourly forecasts (zero extra network requests), separating liquid rain from snow/sleet via WMO weather codes and near-freezing temperature transitions (`0°C–2°C`), rendered with a minimalist custom Canvas split bar (with frost hatching for snow) and rain/snow breakdown respecting `mm`/`in`
- **Subtle Radar city distance rings & live storm-direction motion vector (Android + macOS):** overlays zoom-adaptive hairline concentric distance rings (`5–500 km` or `3–300 mi`) centered on the active city marker with clean north-edge labels, estimates coherent precipitation cell motion (`Cells → NE · XX km/h`) directly from cached RainViewer frames via 2D cross-correlation, draws a dashed storm-direction vector with a 30-minute midpoint tick and 60-minute arrowhead, and adds a 1-tap toggle right in the Radar map controls
- **One-tap CSV & JSON per-city Accuracy verification export (Android + macOS):** exports the active city's 30-day model leaderboard, 6 h/12 h/24 h lead-time scores, and daily verification buckets as spreadsheet-ready RFC-4180 CSV or structured pretty-printed JSON with zero new dependencies — via Android's Share Sheet (`FileProvider`) and macOS **Copy CSV/JSON** & **Save CSV/JSON…** right inside the Accuracy tab


# Skysplit 2.9.0

**Android & Mac app — Severe Weather & Official Warnings Strip + Golden Hour / Moon Phase**
- **Calm minimalist Severe Weather & Official Warnings strip (Android + macOS):** surfaces an understated hairline-bordered advisory strip whenever regional official meteorological warnings (NOAA NWS in the US, MET Norway MetAlerts in Norway, and DWD via Bright Sky in Germany — strictly country-gated and cached for 30 min with zero wasted traffic elsewhere) or 24-hour multi-model consensus extremes (severe/extreme wind gusts, heavy/extreme hourly or 6-hour precipitation, thunderstorms/hail, freezing rain, extreme heat, and extreme cold) trigger — automatically deduplicating overlapping consensus warnings against official advisories, expanding on tap with full details and 1-tap peak-hour inspection, enriching macOS menu-bar tooltips, and feeding into Quiet Hours–aware deduplicated notifications (synced backward-compatibly via Tailscale Sync `SyncPreferences`)
- **Offline Golden Hour, Blue Hour & Moon Phase inside Atmosphere & Solar (Android + macOS):** extends the pure offline astronomical engine with civil twilight (`-6°` to `-0.833°` Blue Hour), photographic Golden Hour (`-0.833°` to `+6°`), and Meeus lunar phase & illumination (`0–100%`) with zero extra network requests — highlighting subtle Blue Hour & Golden Hour twilight bands along the Solar Daylight Arc canvas and showing active/upcoming Golden & Blue Hour windows alongside a custom geometric Canvas Moon phase disc


# Skysplit 2.8.0

**Android & Mac app — Interactive 48h Widget, Lock-Screen Glance & Model-Spread Export**
- **Interactive 12 h / 48 h Consensus Sparkline Widget & Lock-Screen Glance (Android):** added a minimalist 4×2 **Consensus sparkline** widget (`SparklineWidgetProvider`, pure `RemoteViews` + offscreen `Canvas` bitmap strictly under Binder limits, rendered directly from local disk cache with zero extra network calls or background wakeups) displaying the multi-model spread band, per-model curves, bold consensus curve with "Now" marker, baseline precipitation capsules, and a 1-tap `12 h` ↔ `48 h` horizon toggle right on the widget; both Skysplit widgets now also support lock-screen widget hosts (`home_screen|keyguard`) and honor accuracy-weighted consensus when enabled
- **Quick PNG Forecast Card Copy, Share & Save (macOS):** added a crisp 1080×1350 (`2×` Retina) CoreGraphics editorial PNG forecast card renderer matching Skysplit for Android in crisp ink-on-white (Light) and true OLED `#000000` (Dark) — complete with spread band, per-model curves, consensus curve, rain capsules, dashed wind-gust ceiling, `MODELS COMPARED` snapshot grid, and rain/split footer — accessible instantly via `⌘C` anywhere in the popover, the new header Share menu (**Copy Forecast Card**, **Share Forecast Card…** via `NSSharingServicePicker`, **Save PNG…**), or the menu-bar right-click menu


# Skysplit 2.7.0

**Android & Mac app — Air Quality, Pollen & Wind Gusts Overlay**
- **On-demand Air Quality & Pollen inside Atmosphere & Solar (Android + macOS):** optional lightweight Open-Meteo Air Quality integration (1-hour disk cache, 6-hour offline fallback, zero extra background wakeups) displaying European AQI (`EAQI`) or US AQI (`US AQI`) with a 1-tap inline scale switcher, custom Canvas AQI scale bar, PM2.5, Ozone (`O₃`), European CAMS pollen severity & dominant species (or PM10 outside Europe), and live hour-scrubbing synchronization — plus daily **UV peak hour** right beside UV index
- **Interactive Wind Gust Envelope Markers on the Wind chart (Android + macOS):** visualizes consensus wind gusts directly on the Wind chart with a dashed gust-ceiling curve, subtle vertical whiskers, severity-tinted geometric diamond markers, and an emphasized gust stem + diamond at the scrubbed hour; Android's pinned hero readout and macOS's chart tooltip & VoiceOver/TalkBack summaries now display consensus gusts and multi-model gust spread
- **Enriched macOS menu-bar tooltip & Tailscale Sync parity:** hovering the Skysplit menu-bar item now surfaces notable wind gusts, current AQI category, and elevated pollen alongside consensus temperature & agreement, while `SyncPreferences` (`SKS1:` port `47835`) backward-compatibly syncs Air Quality visibility and `EAQI`/`US AQI` scale preference between Android and macOS


# Skysplit 2.6.0

**Android & Mac app — Performance, Battery & Accessibility Audit Pass**
- **Smaller APK, Baseline Profile & faster cold start (Android):** replaced the 11 remaining `material-icons-extended` usages with custom geometric Canvas glyphs (removing the entire `material-icons-extended` dependency), trimmed redundant packaging metadata (`-20.2 KB` across every ABI APK), added an ART Baseline Profile (`baseline-prof.txt`) covering cold-start and chart classes, parallelized disk-cache + accuracy hydration off the main thread, and wired `SplashScreen.setKeepOnScreenCondition` + `ReportDrawnWhen` for glitch-free startup
- **Zero-churn Canvas rendering, memory trim & cancellable tile I/O (Android + macOS):** pre-measured chart/matrix/rain-timeline axis and cell `TextLayoutResult`s outside Canvas draw loops, cached thread-local date/calendar formatters on Android and locale 24-hour preferences + daily solar elevation/peak-UV sweeps + `ChartScale` on macOS, made Android radar tile downloads immediately cancellable on pan/zoom with `ComponentCallbacks2` memory trimming, added zero-allocation alpha scanning for macOS radar tiles, and coalesced macOS menu-bar status redraws
- **TalkBack & VoiceOver accessibility audit across every Canvas chart & control (Android + macOS):** added rich dynamic spoken summaries and hour-stepping custom/adjustable actions to the multi-model chart and hourly matrix on both platforms, spoken 24-hour per-model rain summaries in Android `RainTimelineSection`, color-independent spoken agreement/rain summaries in `DaysAheadSection` and `CitySheet`, proper `toggleable` (`On`/`Off`) switch semantics and `selectableGroup` / `heading()` roles across Android sheets & tabs, accessible `dBZ`/`mm/h` toggle separation in macOS `RadarLegend`, and full live `Reduce Transparency` / `Increase Contrast` / `Reduce Motion` + RTL + 2× font layout polish


# Skysplit 2.5.0

**Android & Mac app — Smarter Alerts, Quiet Hours & Accuracy Deep-Dive**
- **Customizable divergence & rain-starting alerts with Quiet Hours (Android + macOS):** configure rain split thresholds (`2` / `3` / `6` / `10 mm` per 3 h, respecting `in` on Android), daytime temperature spread thresholds (`3°` / `5°` / `7°` / `10°`), rain-starting-within-2h heads-up alerts, and an overnight or daytime **Quiet hours** window (e.g. `22:00 – 07:00`) with built-in alert deduplication cooldowns
- **Native macOS notifications (`UNUserNotificationCenter`):** Skysplit for Mac now delivers native divergence and rain-starting notifications matching Android's exact rules, jumping directly to live Radar for rain-starting alerts or Models for divergence alerts when clicked
- **Per-city Accuracy history trend sparkline (Android + macOS):** custom Canvas multi-model daily accuracy sparkline inside the Accuracy tab showing each model's rolling 30-day trajectory, date span, latest score, and signed trend delta (`+pts` / `−pts`) across Overall, Temp, Rain, and Wind
- **Accuracy-weighted consensus toggle (Android + macOS):** optional **Weight consensus by accuracy** toggle (activating automatically once 2+ models reach 6 verified checks) that weights forecasts by local 30-day verification while preserving the standard unweighted median for instant side-by-side comparison in the Hero readout and Accuracy tab
- **Tailscale Sync parity:** extended `SyncPreferences` backward-compatibly (`SKS1:` port `47835`) so alert thresholds, quiet hours, rain-starting alerts, and accuracy-weighted consensus sync seamlessly between Android and macOS


# Skysplit 2.4.0

**Android & Mac app — Multi-City Glance & Quick Swipe**
- **Cached multi-city live weather previews (Android + macOS):** `CitySheet` on Android and `CitySearchView` (plus the header city menu) on macOS now show each saved city's and Current Location's consensus temperature, weather glyph, agreement dot, and 12-hour rain outlook or spread straight from already-cached forecasts — zero extra background radio or network requests
- **Horizontal quick-switch gesture & header dots (Android + macOS):** swipe horizontally across the Android top bar (RTL-aware, with haptic feedback, smooth slide/fade transition, and TalkBack custom actions) to jump between Current Location and saved cities; both Android and macOS headers show an understated minimalist pager dot indicator (clickable on macOS) whenever 2+ cities are available
- **Keyboard navigation & quick city hotkeys (macOS):** jump straight to saved cities with `⌘1`–`⌘9` (and `⌘0` for Current Location), cycle cities with `⌘[` / `⌘]`, open city search with `⌘K` / `⌘F`, and navigate `CitySearchView` rows with `↑` / `↓`, `Return`, and `Escape` across macOS 13–26


# Skysplit 2.3.0

**Android & Mac app — Next-Gen Radar & Rain Nowcast**
- **RainViewer nowcast / forecast frames & relative scrubber (Android + macOS):** supports RainViewer `nowcast` forecast frames alongside past 2-hour scans when available, with a clear green **Now** boundary divider, dashed warm-amber forecast segment, outlined forecast frame ticks, `FORECAST` badge in the live timestamp pill, and relative timestamp labels (`-2h`, `40 min ago`, `Now`, `+20 min`)
- **Calibrated precipitation intensity legend (dBZ / mm/h):** upgraded the radar legend on both Android and macOS to the 10-band RainViewer Universal Blue scale calibrated to Marshall–Palmer reflectivity & rainfall rates (`Light 20 dBZ / 0.5 mm/h` → `Mod 30 dBZ / 2.5 mm/h` → `Heavy 40 dBZ / 12 mm/h` → `Storm 50+ dBZ / 50+ mm/h`, respecting `in/h` on Android), with one-tap toggle between `mm/h` and `dBZ`
- **Smoother tile crossfade & Wi-Fi-only frame preloading:** added GPU-friendly frame-to-frame radar tile crossfading with flicker-free fallback while tiles decode (respecting macOS Reduce Motion), and gated adjacent animation frame preloading strictly to unmetered Wi-Fi / wired connections (`ConnectivityManager` on Android, `NWPathMonitor` on macOS) to preserve cellular data and radio battery
- **"Rain approaching" inline nowcast chip:** surfaces a calm inline countdown chip inside the Models view (and a compact overlay badge on Radar) whenever multi-model consensus and/or RainViewer nowcast frames detect rain starting within the next 2 hours, with 1-tap jump straight to live Radar


# Skysplit 2.2.0

**Android & Mac app — Atmosphere, Solar & Single-Model Delta Compare**
- **Atmosphere & solar insights (Android + macOS):** new minimalist custom Canvas **Atmosphere & solar** section (keeping the consensus hero uncluttered) showing an offline astronomical **solar daylight arc** (sunrise, solar noon, sunset, total & remaining daylight, polar day/night handling), **Feels like** apparent temperature with actual-temp delta, **Dew point** with comfort level & humidity dot gauge (including Magnus-Tetens fallback for MET Norway), sea-level **Pressure** with a custom Canvas **3-hour pressure trend arrow** (`Rising` / `Steady` / `Falling`), and **UV index** with a Canvas `0–11+` scale bar and daily peak — live-synced with the scrubbed hour and using zero extra network requests
- **Interactive single-model vs consensus delta scrubbing:** tap any model pill in the Android hero/scrub readout, or hover a model chip / Option-click a chip on macOS, to emphasize that model against consensus with a translucent delta ribbon, vertical scrub connector, and signed delta readout (`+X°` / `−X°`, wind, rain, clouds, humidity); macOS chart tooltips also display aligned per-model signed deltas against consensus at every scrubbed hour


# Skysplit 2.1.0

**Android**
- **Minimalist home-screen consensus widget:** pure RemoteViews `AppWidgetProvider` (zero extra bloat; APK stays ~2.1 MB) showing current city, consensus temperature, spread (`±X°`), semantic agreement dot, 12-hour rain outlook, and high/low in crisp ink-on-paper light and true OLED `#000000` dark themes
- **Battery-friendly widget updates:** reads directly from Skysplit's disk cache with zero extra background alarms and refreshes automatically whenever forecasts, location, models, units, or theme change (supporting compact 2×1 up to wide 4×2 layouts, API 24–37)

**Mac app**
- **Menu-bar display customization:** choose between **Temperature & Spread**, **Temperature & Rain**, or **Temperature Only**, plus a toggle to show or hide the menu-bar weather icon (available in both the popover units menu and right-click menu)
- **Live appearance & accessibility polish:** smoothly updates the menu-bar item and open popover when switching system Light/Dark mode, Reduce Transparency, or Increase Contrast on macOS 13–26 without closing or reopening


# Skysplit 2.0.0

**Android — ground-up rewrite**
- **Single lean app (~90% smaller):** rebuilt from scratch as a pure single-module Jetpack Compose app, removing ~253,000 lines of legacy Breezy Weather modules, XML/RecyclerView screens, Hilt/KSP overhead, and convoluted nested settings menus. APK size drops from 16.4 MB to 2.13 MB (`arm64-v8a`) and 22.4 MB to 2.18 MB (`universal`), keeping the same package ID and signing key for seamless in-place upgrades
- **Zero-clutter navigation:** three primary tabs (**Models**, **Radar**, **Accuracy**) in a draggable floating **AndroidLiquidGlass** bar (with vertical rail on landscape/cover screens and API 24–37 tiered fallbacks) plus three calm bottom sheets (**City**, **Models**, and one unified **Settings** sheet)
- **Custom minimalist UI & foldables:** ink on pure white or true OLED `#000000`, bundled Geist typography, custom geometric Canvas weather glyphs, interactive multi-model chart with values pinned above the chart, thumb-zone controls below, Rain Timeline drops, tappable 7-day Days Ahead bars, Hourly Matrix, PNG share card, full-bleed dark-adapted OSM + RainViewer radar with slim scrubber and animated wind streaks, and book/tabletop foldable layouts
- **Battery & speed:** 0 ms disk-cache startup render, one-shot native `LocationManager` with 15-minute cached-fix fast-path, HTTP/2-pooled parallel model fetches with 15-minute cooldown, visible-first tile loading, `RESUMED`-gated radar animations, on-demand NSD peer discovery, and battery-aware WorkManager accuracy & divergence alerts
- **Cross-device sync & 1-button updates:** byte-for-byte compatible Tailscale Sync (`SKS1:` AES-256-GCM on port `47835`) with Skysplit for Mac, plus one-button GitHub Releases OTA updates

**Mac app**
- Version bump to `2.0.0` (universal `arm64` + `x86_64`, signed and notarized by Apple)


# Skysplit 1.9.0

**Android (API 24–37)**
- **Compare screen & Liquid Glass:** tiered glass fallbacks (AGSL lens on Android 13+, RenderEffect blur on Android 12, crisp frosted fallback on Android 7–11), Android 7–8 Geist fallback, fixed non-ASCII Unicode digit crashes, checked `POST_NOTIFICATIONS` grant before enabling alerts, fixed dark-mode radar pin/control contrast and overlaps, and improved 2× font, RTL, narrow cover-screen, and tabletop layouts
- **Main & secondary screens:** unified ink-on-paper light and true-black `#000000` OLED dark tokens with hairline borders across Compose and XML, consistent edge-to-edge system bars and insets across Android 7–17, fixed predictive back in Search, clamped tablet/unfolded widths to `840.dp`, enforced `48dp` touch targets and RTL layout alignment, and fixed dialog/ViewModel leaks

**Mac app (macOS 13–26)**
- **Minimalist look & layout:** replaced heavy blue gradients and shrinking macOS 26/27 segmented pickers with clean minimalist cards and custom tab/metric switchers; the full 48 h chart, X-axis, and legend now fit above the fold
- **Days Ahead ↔ Chart sync:** clicking any day in Days Ahead (including beyond 48 h) focuses both the chart and hourly table on that day
- **Polish & compatibility:** fixed rain tooltip overflow, dark radar button contrast and wind arrow size, search clear button and duplicate-city deduplication, and Tailscale Sync switch/offline-peer contrast; added `#available` guards across macOS 13–26 and Reduce Transparency / Increase Contrast support


# Skysplit 1.8.0

**Mac app**
- Notarized by Apple: it opens without any warning
- One-click updates: **Update** downloads the new version, checks who signed it, replaces the app and opens it again. Coming from 1.7.0 or earlier, replace the app by hand one last time
- Your real location: Skysplit asks to use it the first time you open it, and shows the radar and the forecasts of where you are instead of a city guessed from the time zone. You can still pick any city, and come back with **Current Location** in the city menu or with the arrow on the radar


# Skysplit 1.7.0

**New look of the Compare screen (Android)**
- Ink on white or true black, open space instead of cards, and one typeface (Geist). The only colors left are those of the data
- Custom chart: a bold consensus line which models go through, hours as dots, rain as thin capsules, and what comes after the hour you touch fades out
- “Days ahead” draws the range of all models as a thin line, and what they agree on in the color of its temperature
- “Rain timeline” is made of drops: the more it rains, the larger they are
- The hourly table has no more colored cells: a short mark under each value has the color of its temperature
- Tabs are in a floating bar of liquid glass that bends what scrolls behind it: tap a tab, or drag the lens from one to another. The radar now fills the screen, with its controls in the same glass (refraction needs Android 13 and blur Android 12: older versions get a plain bar)
- The model consensus card of the main screen has the same look

**Simpler Compare screen (Android)**
- Values are now above the chart instead of next to your finger: slide along the chart, and the hour, the consensus and the value of each model are always visible. They are also the legend, so the row of model chips is gone
- What you tap is where thumbs are: Models, Radar and Accuracy are at the bottom, and Temp, Wind, Rain, Clouds and Humidity are below the chart
- Tap a day in “Days ahead” to see it in the chart. It replaces the row of days, and quick presets that did the same thing as Temp, Wind, Rain and Clouds are gone
- Refresh is now in the menu, and you can still pull down
- The model consensus card of the main screen no longer shows the same temperatures twice

**Foldables**
- Unfolded: the chart stays on one half while you scroll the other one, and nothing is ever across the hinge
- Half opened on a table: chart, radar and ranking stand above the hinge, and what you touch is below
- Landscape and small cover screens: tabs move to the side to leave more height to the chart

**Fixes**
- Fixed a crash of the Compare screen on narrow screens with large fonts, caused by “Days ahead” since 1.6.0


# Skysplit 1.6.0

**Compare: Days ahead and Rain timeline (Android and macOS)**
- New “Days ahead” card - For today and the next 5 days: consensus low and high, how far apart models are, how many of them see rain, and how much they agree. Tap a day to see it in the chart
- New “Rain timeline” card - One strip per model for the next 24 hours, to see who sees rain, when and how much, with the first hour at which at least half of them agree. Tap an hour to see it in the chart
- macOS: forecasts are now fetched for 7 days instead of 4, and the last days of “Days ahead” go further than the 48-hour chart

**New icon**
- Half cloud, half sun: one sky, split in two forecasts. Includes the themed icon, the splash screen and the macOS app


# Skysplit 1.5.0

**Relaxed Tailscale Sync (Android and macOS)**
- Removed the mandatory passphrase barrier: leaving the passphrase blank now uses a shared built-in default key across Android and macOS so your tailnet devices sync immediately out of the box (custom passphrases of any length remain supported for shared Wi-Fi)
- Enabled weather source API key sync by default (toggleable), while restricting default-key API key transfers to Tailscale addresses so keys never leak over shared Wi-Fi
- Widened clock-skew tolerance to ±15 minutes, enabled port `47835` immediately when sync is turned on, and added 1-tap **Add** chips for discovered nearby peers on Android
- Migrated macOS `SkysplitBar.app` secret storage from macOS Keychain to a `0600` file (`~/Library/Application Support/SkysplitBar/sync-secrets.json`) so ad-hoc updates stop repeating Keychain prompts

**Android and macOS UI polish**
- Android: fixed Android 17 local-network permission popup when opening Tailscale sync, prevented slow syncs from cancelling mid-flight, fixed multi-peer mDNS discovery on Android 13 and older, fixed home-card rain-bar label overlap and unfolded `M-France` clipping, cleaned up Compare chart scrub text and edge padding, improved OLED contrast on the Outdoor preset menu, added edge fade on model chips, fixed Settings card inner shading, and formatted fresh sync timestamps as "Synced just now"
- macOS: fixed contrast, label spacing, wrapping, scrubber mark alignment, and long peer-name truncation across the Models, Radar, Accuracy and Sync views in both light and dark modes


# Skysplit 1.4.0

**Encrypted Tailscale Config Sync (Android and macOS)**
- Added opt-in peer-to-peer encrypted sync across your Tailscale devices (Android phones and macOS `SkysplitBar.app`) over TCP port `47835` with optional local LAN mDNS discovery (`_skysplit-sync._tcp`)
- Uses `PBKDF2WithHmacSHA256` (100,000 iterations) and `AES-256-GCM` (`SKS1:` wire framing) with ±120 s clock-skew and replay protection, performing a full bidirectional per-section merge in a single round-trip
- Syncs saved cities and primary weather sources, Compare model selection, units, outdoor presets, Radar preferences, divergence settings, and optionally private weather source API keys (such as AEMET) end-to-end without any cloud server
- Added **Settings › Tailscale sync** on Android (detected `100.x` Tailscale IP, passphrase generator, peer ping test, sync-now summary, foreground/background and 6-hour periodic sync) and **Tailscale Sync…** on macOS `SkysplitBar.app` (auto-lists Android tailnet peers, Login Keychain key storage, and ⌘V Edit menu support)


# Skysplit 1.3.0

**Android**
- Added 1-tap **Share** in the Compare top bar to render and share a 1080 px OLED PNG comparison card (consensus temp, spread, rain agreement, 24 h curve, per-model breakdown and best window) through Android's Share Sheet
- Added activity-tailored **Best outdoor window** presets (**General**, **Cycling**, **Hiking**, **Water / Wind**) with criteria shown in your wind unit and persisted across launches
- Upgraded the **Model consensus** OLED home screen widget with three responsive size tiers (`4x1` compact, standard with per-model pill strip, and `4x2` expanded with insight footer and freshness timestamp)
- Externalized Compare, Accuracy, Divergence and Radar strings into `strings_compare.xml` with TalkBack labels, removed duplicate 40 MB OkHttp radar caching in favor of the single 25 MB LRU tile cache, and persisted Radar wind-overlay and speed settings across restarts

**macOS menu bar companion (`SkysplitBar.app`)**
- Added a native **Radar** tab with RainViewer past-2h precipitation frames over themed OpenStreetMap tiles, 20 MB LRU disk cache, playback scrubber, `1x`/`2x` speed, pan/zoom and consensus wind arrow
- Added a 30-day **Accuracy** tab scoring +6 h, +12 h and +24 h snapshots locally across `Overall`, `Temp`, `Rain` and `Wind` with bias notes
- Added **Launch at Login** (`SMAppService.mainApp`), built-in GitHub Releases update checking (`SkysplitBar-macos-v*.zip`), and keyboard shortcuts (`⌘R`, `1`/`2`/`3`, `←`/`→`, `Space`) while preserving Tuckaway menu-bar manager compatibility


# Skysplit 1.2.0

**Compare UI and foldable layout**
- Adaptive two-pane layout at 680 dp and wider (built for foldables and tablets): chart and consensus summary on the left, comparison table on the right
- Tactile hour-tick haptics and animated spring crosshair while scrubbing the chart, with edge-aware callout placement
- Rain bar underlay on the temperature chart (consensus and wettest model), dashed consensus gust curve and directional wind arrows on the wind chart
- Synchronized column highlight and auto-scroll in the comparison table, plus tapping a column header to move the chart cursor
- Redesigned home screen “Model consensus” card with a 24-hour sparkline and stacked multi-model range bar

**Live radar**
- Bounded 25 MB disk LRU tile cache (7-day OSM TTL, 20-minute RainViewer TTL) so reopening Radar is immediate
- Fling inertia, focal-point pinch zoom and animated fly-to re-center on the location pin
- Crossfade radar frame playback with GPU bitmap pre-upload, `1x`/`2x` speed toggle, stepped dBZ legend, floating glass controls and toggleable consensus wind-stream overlay

**Accuracy and divergence alerts**
- Per-metric accuracy leaderboards (`Overall`, `Temp`, `Rain`, `Wind`) with fair day-difficulty adjustment, relative score bars, systematic warm/cool/wind/rain bias notes and 6 h vs 24 h lead-time comparisons
- Wind-gust split detection in divergence alerts alongside rain and temperature splits, expanded per-model `BigTextStyle` notifications, quiet hours (22:00–07:00) and a 3-hour pacing guard

**macOS menu bar companion**
- New native universal (`arm64` + `x86_64`) SwiftUI/AppKit menu bar app in `mac-companion/` (`SkysplitBar.app`) comparing ECMWF, GFS, ICON, Météo-France, MET Norway and GEM with chart, hourly grid, city search and Tuckaway menu-bar manager compatibility


# Skysplit 1.1.0

**Model comparison**
- Compare screen - New “Accuracy” tab: what each model says for 6, 12 and 24 hours later is saved on your device, then compared to what really happened. Once there are 6 checks, models are ranked by their average errors over the last 30 days
- Compare screen - New “Radar” tab: rain of the last 2 hours on a native map, with the current wind (not in the `freenet` flavor)
- Notifications - New optional alert when models sharply disagree about rain or temperature in the next 36 hours, from the menu of the Compare screen or from Settings > Notifications
- Widgets - New “Model consensus” widget, always black
- Fix light rain being ignored for models that only have a forecast every 3 or 6 hours

**Updates**
- New versions are downloaded and installed from the app. Android still asks you to confirm.
- Checking for updates is now enabled by default (not in the `freenet` flavor). You can disable it from Settings > Notifications.

**Privacy**
- The privacy policy was updated for the radar, accuracy checks, background comparisons and update checks


# Skysplit 1.0.0

First release of Skysplit, forked from Breezy Weather 6.2.3 (LGPL-3.0). Changes below this version are those of Breezy Weather.

**Model comparison**
- Compare screen - ECMWF, GFS, ICON, Météo-France, MET Norway, GEM and your own source on the same chart and in the same table, no API key needed
- Compare screen - Consensus (median), spread, agreement between models, biggest split and best outdoor window for the next 48 hours
- Compare screen - Presets for wind, rain and temperature
- Main screen - Add “Model consensus” card, which can be hidden or moved like the others

**Design and performance**
- True black dark theme, with thin borders instead of shadows
- Lighter header, tighter cards, digits that no longer move when values change
- Shorter animations, and refreshing no longer resets the scroll position

**Updates**
- App updates are checked on Skysplit GitHub releases, and the APK that matches your device is offered


# Breezy Weather 6.2.3 (not yet released upstream)

**Improvements and fixes**
- Main screen settings - You can now reset blocks, daily trends, hourly trends to default order
- Main screen - Forecast charts - Add daily/hourly wind gusts
- Main screen - Forecast charts - Remove excessive margin at the top of some charts
- Main screen - Forecast charts - Make threshold lines draw on top of chart instead of behind
- Main screen - Forecast charts - Accessibility: texts will now take into account system font scale
- Main screen - Forecast charts - Fix missing Daily Wind tab when there is no precipitation in the whole period
- Main screen - Forecast charts - Fix last tab sometimes going beyond the block border
- Main screen - Nowcasting - The threshold description texts when font size is high will no longer overlap each other
- Main screen - Nowcasting - The nowcasting description text will no longer overlap with the chart
- Details - Conditions - Add a tooltip in case the text is truncated
- Live Wallpaper - Performance improvements (feedback appreciated!) (@Adenics)
- Notifications - Dismiss old today/tomorrow/nowcasting notifications if no longer relevant
- Widget - Clock + Daily (Vertical) - Temperature style - Now opens calendar when tapping on the date
- Widget - Text - Custom subtitle is no longer truncated at 1 line, when right-aligned
- Per-app language is now correctly remembered (@zbigniewfr)

**Sources**
- AEMET - Fix refresh issue
- AEMET - Supply a new bundled API key valid for 3 months
- BMKG - Should now work without any API key or token
- Bright Sky (DWD) - Fix missing hourly pressure
- Cyprus Department of Meteorology - Added as a new source for Cyprus (@sashkent3)
- Gadgetbridge - Add pressure, cloud cover, and dewpoint (@ThomasKuehne)
- Geosphere - Update to newer endpoint
- MET IE - Fix icons sometimes being wrongly shown as thunderstorms
- MET IE - Fix failure when only used as an alert source
- MET Norway - Add wind gusts
- NWS - Fix “Outdated data” error for some oversea territories when used as a current source
- Open-Meteo - Update selectable weather models
- PAGASA - No longer find a more distant station when one is outdated: will now consistently use the same station and report an outdated data error instead
- Pollen Information - Add missing pollens: ash, chestnut, linden, plantain, sorrel
- SMHI - Add precipitation probability and snow probability

**Technical**
- Default address lookup source for newly added current location is now Android Geocoder (when it is available) for standard versions of the app, to relieve a bit the load on the Nominatim source
- Remove support for Android 6
- Target Android 17.2
- Add pollen levels to datasharing lib
- Remove unused `READ_APP_SPECIFIC_LOCALES` permission

**Translations**
- Translations updated


# Version 6.2.2 (2026-08-23)

**Improvements and fixes**
- Main screen - Add precipitation probability to hourly feels like tab
- Main screen - Make the sun dark instead of bright when the user explicitly asked for dark mode

**Sources**
- BMKG - Fix refresh errors
- Met Office (UK) - Fix shifted day sequence in locations with a different timezone than UTC
- NCEI - Fix parsing error

**Technical**
- [Breezy Update Notifier] Fix broadcast when the location list is changed from the app

**Translations**
- Initial translation for Creoles and pidgins (English based) (En Oh)
- Initial translation for Hawaiian (En Oh)
- Initial translation for Kannada (Vinay)
- Initial translation for Urdu (haseebwt)
- Translations updated


# Version 6.2.1 (2026-06-07)

**Improvements and fixes**
- Cap temperature animation duration to 1 to 2 seconds
- Ensure pollutant and pollen concentrations are always positive to avoid a rare case of crash when some sources provide negative concentrations
- Notification widget - Daily - Fix reversed feels like setting

**Security**
- Enable Arm memory tagging (MTE) asynchronous mode

**Sources**
- AEMET - Fix current visibility and night wind speed units
- China - Use a server which is less likely to return invalid data when language is set to Chinese
- KNMI - Fix duplicate “Today” when migrating from another source
- KNMI - Fix precipitation probability being 100 times too low
- Recosanté - Removed source will no longer be available for choice in the source selection screens

**Translations**
- Translations updated


# Version 6.2.0 (2026-05-01)

**New features**
- Add ability to disable the weather condition background on main screen. You can find it in Settings > Main screen.

**Improvements and fixes**
- Fix failing to refresh some forecast sources in some cases when the source is not reporting total precipitation
- Forbid editing locations when weather is refreshing to avoid race condition
- Fix address lookup not working after changing a source on adding a new location with coordinates input manually (from `geo:` intent)
- Fix some notifications marked as sensitive (will now show on lockscreen)
- Fix notification-widget “Use feels like” option only available when using temperature in statusbar
- Fix notification-widget not always using feels like temperature when the option is enabled
- Fix crash when relative humidity is 0% and dewpoint is missing

**Sources**
- Atmo France - Use new geocoding services to fix refresh issue for some locations
- China - Fix nowcasting refresh silently failing
- ECCC - Fix missing alert title
- FMI - Added as a new forecast, current, air quality, alert, normals source for Finland (@chunshek). Users on devices with hardened memory allocator (`hardened_malloc`) enabled, such as GrapheneOS may want to disable the feature for the app if they find the refresh to be too slow.
- Gadgetbridge - Improved weather codes mapping
- Gadgetbridge - Will now send again longitude, latitude and if it is current location with allowed apps
- HKO - Add daily weather summary + add next hours summary + update existing ones (@chunshek)
- Infoplaza - Added as a new worldwide forecast, current, minutely and normals source (@SKBotNL)
- KNMI - Add textual representation of weather conditions (@willem640)
- Météo-France/OpenWeather - Improve total precipitation computing (@chunshek)
- MET Éireann - Fix all hours being shifted by 1 hour, and 23:00 missing or shifted by 1 day
- Nominatim - Improve address lookup, and add support for districts for a more detailed result
- NWS - Exclude test alerts
- Pirate Weather - Fix weather texts showing temperatures in the wrong unit (@chunshek)
- SMG - Fix missing current data (@chunshek)
- SMG - Add daily min/max humidity (@chunshek)
- SMG - Add/Update weekly/next hours summary + add daily summary (@chunshek)
- SMHI - Fix failure to refresh by migrating to new API (@4eUeP)


# Version 6.1.3 (2026-02-12)

**Hotfix**
- Fix `freenet` flavor being released unbranded


# Version 6.1.2 (2026-02-12)

**Improvements and fixes**
- Remove minus sign when a number is rounded to 0 on Android < 11

**Sources**
- NWS - Fix incorrect alert end date in some cases

**Translations**
- Initial translation for Azerbaijani (Elçin)
- Translations updated

**Technical**
- By default, the app will now compile unbranded. It has always been a requirement to change the name of the app when creating forks, but this has now been simplified. The aim is to avoid the confusion between our app and forks distributing modified releases we do not endorse.


# Version 6.1.1 (2026-02-01)

**Hotfix**
- Fix crash on Android 11-13


# Version 6.1.0 (2026-02-01)

**New features**
- Content provider: allows (with your permission) other apps to query your weather data. [Read the announcement](https://github.com/breezy-weather/breezy-weather/discussions/2089)
- New broadcast: you can use `org.breezyweather.ACTION_UPDATE_NOTIFIER` (or `org.breezyweather.debug.ACTION_UPDATE_NOTIFIER` with the debug build) to be notified of updated locations (most common use case is coupled with the content provider)

**Improvements and fixes**
- Fix crash on some devices when current weather is snow (@Cactric)
- Fix overlap of texts on double line charts when the line “below” goes above the “above” line (for example, a min. night temperature higher than the max. day temperature)
- Fix sun showing up on main screen when yesterday moon is still up and sun has not yet risen
- Fix wind speed being cut on main screen on some devices with some languages
- Fix overlap of rise/set times in sun & moon blocks with some languages if using 12-hour format
- Remove minus sign when a number is rounded to 0 on Android >= 11
- Fix missing precipitation probability in Daily Feels like tab

**Weather sources**
- BMD - Fix refresh error with recently added locations. Affected locations will need to be removed and re-added
- CWA - Fix bulletin (@chunshek)
- CWA - Add support for typhoon warnings (@chunshek)
- Koninklijk Nederlands Meteorologisch Instituut - Added as a forecast, current, alert and normals source for Netherlands (@willem640)
- Icelandic Met Office - Fix refresh error (@chunshek)
- IMS - Add support for rain quantity (@ntzb)
- Open-Meteo - Fix day/night temperatures sometimes being shifted by 1 day
- Pirate Weather - Fix refresh error

**Translations**
- Translations updated


# Version 6.0.12 (2025-11-11)

**This is the last release for Android Lollipop (5.0/5.1) users**

**Improvements and fixes**
- Daily/hourly forecast - Ensure the maximum value is always at a minimum defined value to ensure data is put in perspective, and remove threshold lines that weren’t very useful and cluttering the interface (wind, precipitation, cloud cover)
- Make 24-hour charts and nowcasting charts less prone to swipe to next screen
- Main screen - Fix moon icon disappearing past midnight
- Main screen - Fix blocks not appearing after fade in animation was interrupted due to fast scrolling
- Main screen - Fix animations re-appearing when scrolling (@min7-i)
- Fix current air quality disappearing when refreshing too fast

**Weather sources**
- China - Fix refresh error for some users (@kmod-midori)
- MET Éireann - Migrate to new API
- Nominatim - Add missing preference to change server instance
- Open-Meteo - Allow individual selection of new weather models: ECMWF IFS HRES 9 km, NCEP NAM U.S. Conus, MeteoSwiss
- OpenWeather - Fix current condition not translated
- Pirate Weather - Add support for thunderstorm icon (@cloneofghosts)
- Pollen Information AT - Add support as a pollen source for some European countries (@phileix)

**Translations**
- Translations updated


# Version 6.0.11-rc (2025-09-03)

**Improvements and fixes**
- Fix crash when entering Appearance settings using 12-hour format with scheduled dark mode
- Current location - Fix details sometimes not saved to database (previous location details restored on restart of the app)
- Remove animations in the pressure block as it caused flickering
- Change default distance unit for Germany to kilometer, as per DWD usage
- Change default speed unit for Netherlands to meter per second, as per KNMI usage
- Fix threshold value for scattered cloud cover (@cloneofghosts)

**Translations**
- Translations updated


# Version 6.0.10-rc (2025-09-01)

**Improvements and fixes**
- Add instructions to pull to refresh instead of leaving a blank screen when weather failed to load initially (@Amitesh-exp)

**Weather sources**
- ECCC - Technical changes
- NCDR - Fix error when there is no alert (@chunshek)

**Translations**
- Translations updated


# Version 6.0.9-beta (2025-08-31)

**Improvements and fixes**
- Clarify which dark mode is currently used at system level in Appearance settings, which may help Xiaomi device owners detect a potential bug in the MIUI dark mode implementation
- Freenet - Improve wording of messages about non-free network services
- Freenet - Display the names of non-free network services in source lists to let the user know about the availability of other sources in the Standard flavor
- Android 11+ - Fix unneeded zeros sometimes showing in fractions

**Weather sources**
- IP.SB / Baidu IP Location - Don’t require Android location to be on

**Translations**
- Translations updated

**Technical**
- Fallback to latest known current data rather than current hour forecast when last successful refresh was less than 30 min ago


# Version 6.0.8-beta (2025-08-27)

**Improvements and fixes**
- Minor changes to weather blocks to improve accessibility (text size, color contrast, etc.)
- Widgets - Round temperature values
- Nowcasting block - Fix truncated start and end values

**Translations**
- Translations updated


# Version 6.0.7-beta (2025-08-26)

**Translations**
- Translations updated
- Add missing distance, speed and precipitation unit translations on Android < 7

**Technical**
- Added timezone deduction based on subdivision codes (@chunshek)

# Version 6.0.6-alpha (2025-08-24)

**Improvements and fixes**
- Fix crash on startup on Android 5.0, 5.1 and 6.0
- Fix crash on Android 7.0/7.1 when formatting some units
- Widgets - Fix crash on Android 9.0 to 11.0 with font size set to something other than 100%

**Weather sources**
- [HERE] Removed following recent restrictions on free API

**Translations**
- Translations updated


# Version 6.0.5-alpha (2025-08-23)

This version is still an experimental one, with a significant rewrite of the refresh process core, especially on current locations. Weather data for all locations will be reset due to a major technical change in the database. A simple refresh will bring it back.

**Removed features**
- Mean daytime/nighttime temperatures as threshold lines. Use a normals source instead
- [Met Office UK] Removed address lookup feature
- Pressure unit - Kilogram force per square centimeter

**Improvements and fixes**
- Main screen - Allow to move small blocks by drag & drop
- Main screen - The number of items displayed at once in daily/hourly forecast now depends on display size and font scale (previously always 5 in portrait, and 7 in landscape)
- Main screen - Show “Negligible” inside Pollen block if there is no pollen today instead of an empty block
- Main screen - Allow up to 5 blocks on a row depending on width display size and font scale
- Main screen - Move refresh time out of app bar when scrolling
- Main screen - Fix settings not applying immediately
- Main screen - Fix shooting stars getting stuck in the corner in landscape
- Details - Add a bottom margin at the end of each page, so that it doesn’t overlap with the floating button
- Details - Don’t animate charts when “Other element animations” is disabled
- Details - Air quality - Add individual charts for each pollutant
- Details - Humidity/Dewpoint/Cloud cover - Show min/max of the day
- Details - Pressure/Visibility - Fix sometimes wrong daily value
- Details - Fallback to current value on Today screen when daily value is missing
- Details - Add visibility and cloud cover scales
- Details - Fix top X-axis sometimes showing “-” for some sources
- Details - Charts are now slightly wider following the removal of start and end paddings by removing midnight labels
- Alerts - Add “Translate” and “Share” to text select actions
- Nowcasting chart/Precipitation notification - Fix slightly wrong ending time of precipitation report
- Settings - Improve the location-based dark mode preference to make it easier to understand
- Sources - Add a “Recommended” section to the Source selection screen
- Refresh - Fix a rare crash when Android fails to send us the current location
- Refresh - Add an error when air quality forecast times don’t match hourly forecast times (observed in India, for example)
- Refresh - Ensure range of (almost) all values provided by sources, so you no longer have to freak out when seeing -999° with PirateWeather or 1015° with Meteo AM
- Data sharing - Fix crash when sending too many locations (will now retry with less locations)
- Widgets - Improve UX of custom subtitle documentation (@codewithdipesh)
- Widgets - Improve line height on many widgets
- Widgets - Weekly - Spread day/night temperatures on 2 lines if necessary
- Widgets - Minor fixes
- Wallpaper - Due to some people running outdated versions of Breezy Weather just to see some gimmicks on their wallpaper, we bring back wallpaper animations behind a dangerous disabled-by-default option. We STRONGLY advise against enabling them.

**Weather sources**
- [AccuWeather] Restrict pollen to USA, Canada and Europe as it’s only available there (@chunshek)
- [China] Fix reversed color and severity for alerts (@chunshek)
- [EKUK] Fix failure to refresh air quality
- [FOSS Public Alert Server] Add support for this experimental source for alerts (@chunshek)
- [GeoSphere AT] Fix missing info in warnings
- [GeoSphere AT] Use the newer better endpoint for air quality
- [JMA] Added Thai translations (@chunshek)
- [LVGMC] Fix current observations (@chunshek)
- [NCDR] Added as alert source for Taiwan (@chunshek)
- [NCEI] Added support for normals (@chunshek)
- [Nominatim] Added as another location search
- [NSLC] Added as address lookup source for Taiwan (@chunshek)
- [NWS] Alerts - Updated terminology for Extreme Heat (@chunshek)
- [Open-Meteo] Restrict pollen to Europe as it’s only available there (@chunshek)
- [Pirate Weather] Add support for daily/hourly summaries
- [Veðurstofa Íslands] Added as forecast, current, alert and address lookup source for Iceland (@chunshek)
- [WMO SWIC] Avoid missing alerts which expired date was updated
- [ANAM-BF, DCCMS, DMN, DWR, EMI, GMet, IGEBU, INM, Mali-Météo, Météo Benin, Météo Tchad, Météo Togo, Mettelsat, MSD, Pirate Weather, SMA (Seychelles), SMA (Sudan), SSMS] Add to  ̀freenet` flavor (was missing despite being FOSS)

**Translations**
- Initial translation added for Íslenska (@chunshek)
- Translations updated
- Alternate calendar: add Hebrew calendar
- Alternate calendar: add more defaults based on regional preferences

**Technical**
- Current location process refactoring: coordinates, forced refresh when coordinates changed from more than 5 km
- Address lookup process refactoring to prepare for future ability to add a location manually by coordinates
- Experimental offline timezone deduction for address lookup sources missing the info or for Nominatim search service (@chunshek)
- Unit conversion/formatting refactoring. **Known temporary issue:** Some distance, speed and precipitation units are no longer translated on Android < 7


# Version 6.0.4-alpha (2025-07-23)

**Improvements and fixes**
- Main screen - Improvements to some cut off texts with different display sizes
- Main screen - Improve the “two blocks per row” threshold when using custom font scale
- Details - Fix precipitation probability details being expressed in precipitation unit instead of %
- Fix missing normals every other refresh

**Translations**
- Translations updated


# Version 6.0.3-alpha (2025-07-22)

**New features**
- Redesign of main screen in Material 3 Expressive
- New information previously not shown on main screen: current wind gusts, clock (block not enabled by default)
- Redesign background animations/colors to better adapt to the selected dark mode and avoid saturated colors with bad contrast

**Removed features**
- Main screen - Details in header
- Main screen - Details block
- Custom weather and time per location
- Details of each different “feels like”. Will now just display the source-preferred feels like value, or if not available, our own computed feels like

**Improvements and fixes**
- Fix nowcasting chart not honoring precipitation unit override
- Details - Fix feels like toggle not remembered through days
- Main screen - Fix tapping daily/hourly feels like forecast opening conditions with feels like toggle off
- Details - Display normals as deviation directly under daytime/nighttime temperature
- Improve display of precipitation details
- Details - Make tooltips persistent until you click outside the bounds of the tooltip
- Details - Show current air quality on Today page when no daily air quality is available

**Translations**
- Translations updated


# Version 6.0.2-alpha (2025-07-19)

**Improvements and fixes**
- Fix crash in some cases on old Android devices
- Fix notification icons not showing
- Make main screen top icons feel more intuitive

**Weather sources**
- [Météo-France] Better formatting for warnings


# Version 6.0.1-alpha (2025-07-17)

**New features**
- Twilight dates (dawn and dusk)

**Removed features**
- Sun & Moon data from sources. Will now always be computed by Breezy Weather for consistency

**Improvements and fixes**
- Details page - Fix floating action button not updating in real time (@min7-i)
- Details page - Charts - Fix area fill in Right to Left languages (@chunshek)
- Details page - Fix jumping of the chart when tapping on it
- Details page - Workaround missing top padding in the FAB menu for small device heights (@min7-i)
- Details page - Conditions - move long weather condition description to a dedicated Daily summary card (especially noticeable with AccuWeather source)
- Details page - Sun & Moon - Fix glitched charts (@chunshek)
- Main screen - Attempt to make horizontal swipes in daily/hourly trends less prone to switch to prev/next locations
- Main screen - Move “Settings” icon to location list to be able to display icons on main screen without a submenu.
- Main screen - Better animation for main screen current temperature when using Fahrenheit or Kelvin
- Main screen - Use Material 3 Expressive buttons for forecast buttons
- Main screen - Fix sun & moon direction in RtL languages
- Main screen - Fix air quality direction in RtL languages
- Main screen - Fix missing hourly visibility in some cases
- Settings - Material 3 Expressive theme
- Settings - Add shortcuts to daily/trend configuration from cards configuration
- Fix tint of “Open in another app” icon in landscape mode
- Improve the formatting of today/tomorrow notification
- Live wallpaper - Fix wallpaper animating when switching between apps
- Fix specific language for the app not remembered after reboot
- UV - Better computing of missing hourly UV from day UV (@chunshek)

**Translations**
- Translations updated
- Default units are now based on system region. It does not support Android 16 “Measurement system” preference yet, as there seems to be no way to access this value for now.
- Better number formatting on Android >= 7
- Better measure formatting on Android >= 7


# Version 6.0.0-alpha (2025-06-26)

**New features**
- Complete overhaul of the daily details page to offer a better visualization of the data, and more explanations about the different types of weather data
- Past hourly forecast can now be viewed in the details page

**Removed features**
- Main screen hourly forecast card will now only show the next 24 hours, as the rest of the forecast can now be seen with more readability in the daily details page.
- The dedicated pollen page accessed when tapping on the pollen card now no longer exists, and was replaced by the pollen page in daily details.
- Tapping on the main screen air quality card no longer show more details, but open the air quality page in daily details instead.
- Tapping on an hourly item in the main screen hourly forecast no longer opens a dialog, but now opens the day details page of the currently selected type of data

**Improvements and fixes**
- Redesigned main screen footer to support links to the sources, a link to the privacy policy, and icons for the sources for which it is mandatory
- Fix crash when using “Open in another app” when no app on the phone is able to open it

**Weather sources**
- [ECCC] Added UV index

**Translations**
- Translations updated
