# Skysplit Continuous Release Roadmap

Living roadmap guiding Skysplit's iterative releases across **Android** (`app/`, API 24–37) and **macOS** (`mac-companion/`, macOS 13–26). Each release should deliver one cohesive, high-value improvement while preserving Skysplit's minimalist ink-on-paper / true OLED `#000000` design language, fast startup, low battery footprint, and zero bloat.

## Shipped
- **v2.6.0** — Performance, Battery & Accessibility Audit Pass (removed `material-icons-extended` via custom Canvas glyphs + trimmed packaging for `-20.2 KB` smaller APKs across all 5 ABIs, added ART Baseline Profile + parallel off-main-thread cold-start hydration + `ReportDrawnWhen`, eliminated per-frame Canvas text measurement and date/solar/chart-scale churn across Android & macOS, added cancellable radar tile downloads + `ComponentCallbacks2` memory trimming + zero-allocation macOS radar alpha scan + coalesced menu-bar redraws, and completed a full TalkBack & VoiceOver semantics, `toggleable`/`selectableGroup`/`heading()`, RTL, 2× font, and live Reduce Motion/Transparency/Contrast audit).
- **v2.5.0** — Smarter Alerts, Quiet Hours & Accuracy Deep-Dive (customizable rain/temp spread thresholds, rain-starting-within-2h alerts, overnight/daytime Quiet Hours with dedup cooldowns, native macOS `UNUserNotificationCenter` notifications matching Android rules, custom Canvas per-city Accuracy history trend sparklines, optional "Weight consensus by accuracy" toggle comparing weighted consensus vs unweighted median, and backward-compatible Tailscale Sync `SyncPreferences` parity).
- **v2.4.0** — Multi-City Glance & Quick Swipe (horizontal city quick-switch swipe gesture with RTL/haptics/TalkBack and subtle pager dots on Android header, clickable header dots on macOS, cache-backed live temp/agreement/rain previews in Android `CitySheet` and macOS `CitySearchView` with zero extra network calls, and full macOS keyboard navigation with `⌘1`–`⌘9`, `⌘0`, `⌘[` / `⌘]`, `⌘K`, and `↑`/`↓`/`Return`).
- **v2.3.0** — Next-Gen Radar & Rain Nowcast (RainViewer nowcast/forecast frames distinguished from past scans in the scrubber with a `Now` divider and relative timestamps, calibrated dBZ / mm/h Universal Blue intensity legend, smooth tile crossfade with Wi-Fi-only adjacent frame preloading, and a 1-tap "Rain approaching" inline nowcast chip when rain starts within 2 hours across Android and macOS).
- **v2.2.0** — Richer Atmosphere & Solar insights (custom Canvas solar daylight arc with sunrise/noon/sunset/remaining daylight, feels-like, dew point, sea-level pressure + 3h trend arrow, UV scale bar) and interactive single-model vs consensus delta scrubbing across Android and macOS.
- **v2.1.0** — Minimalist Android home-screen consensus widget (pure RemoteViews, light/OLED dark, cache-backed) & macOS customizable menu-bar styles + live appearance/accessibility reactivity.
- **v2.0.0** — Ground-up single-module Android rewrite (`-87%` to `-90%` APK size), 3-tab Liquid Glass navigation + 3 unified sheets, battery-smart native location/caching/WorkManager, Tailscale Sync parity, 1-button GitHub OTA updates.

## Up Next (Prioritized Queue)
1. **v2.7.0 — Air Quality, Pollen & Wind Gusts Overlay (Android + macOS)**
   - Optional lightweight Open-Meteo Air Quality & European/US AQI + PM2.5 / Ozone / UV-peak glance inside Atmosphere & Solar (on-demand cached, zero bloat), plus interactive wind gust envelope markers on the Wind chart and macOS menu-bar AQI/gust tooltip enrichment.
2. **v2.8.0 — Interactive 48h Widget, Lock-Screen Glance & Model-Spread Export (Android + macOS)**
   - Compact Android 4×2 12-hour consensus sparkline widget variant (pure RemoteViews Canvas bitmap rendered from disk cache, zero extra wakeups) alongside macOS Notification Center / popover quick PNG forecast card copy-to-clipboard (`⌘C` / Share) matching Android's minimalist share card.
3. **v2.9.0 — Severe Weather & Official Warnings Strip + Golden Hour / Moon Phase (Android + macOS)**
   - Calm minimalist severe-weather advisory strip when official meteo warnings or extreme consensus gusts/precipitation/heat thresholds trigger (deduplicated with Quiet Hours), plus offline astronomical Moon phase, illumination, and Golden/Blue Hour markers integrated cleanly into the Atmosphere & Solar arc with zero extra network calls.

## Guidelines for Every Autonomous Release
- Never regress Android APK size needlessly, never add heavy SDKs/Play Services, and never reintroduce convoluted multi-level settings menus.
- Keep `mac-companion` and Android Tailscale Sync (`SKS1:` port `47835`) 100% wire-compatible.
- Always append newly shipped versions to **Shipped** and add fresh high-impact ideas to **Up Next** when the queue gets short.
