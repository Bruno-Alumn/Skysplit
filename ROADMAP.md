# Skysplit Continuous Release Roadmap

Living roadmap guiding Skysplit's iterative releases across **Android** (`app/`, API 24–37) and **macOS** (`mac-companion/`, macOS 13–26). Each release should deliver one cohesive, high-value improvement while preserving Skysplit's minimalist ink-on-paper / true OLED `#000000` design language, fast startup, low battery footprint, and zero bloat.

## Shipped
- **v2.0.0** — Ground-up single-module Android rewrite (`-87%` to `-90%` APK size), 3-tab Liquid Glass navigation + 3 unified sheets, battery-smart native location/caching/WorkManager, Tailscale Sync parity, 1-button GitHub OTA updates.

## Up Next (Prioritized Queue)
1. **v2.1.0 — Minimalist Home-Screen Consensus Widget (Android) & Menu-Bar Polish (macOS)**
   - Lightweight minimalist Android `AppWidgetProvider` (no Glance bloat, pure RemoteViews) showing current city, consensus temp, spread (`±X°`), agreement dot, and next-12h rain count with true light/dark adaptation and battery-friendly updates tied to existing cache/WorkManager.
   - macOS menu-bar display customization (toggle compact/detailed menu-bar readout, optional rain/spread badge, smoother live appearance transitions).
2. **v2.2.0 — Richer Weather Details & Solar/Atmosphere Insights (Android + macOS)**
   - Dew point, apparent/feels-like, surface pressure & 3h pressure trend arrow, UV / solar daylight arc (sunrise, solar noon, sunset, remaining daylight) rendered cleanly as minimalist custom Canvas graphics in both Android Models tab and macOS popover without cluttering the hero.
   - Interactive hourly scrubbing enhancements (compare any single model against consensus delta on tap/hover).
3. **v2.3.0 — Next-Gen Radar & Rain Nowcast (Android + macOS)**
   - Support RainViewer nowcast/forecast frames (when available) clearly distinguished from past frames in the scrubber, precipitation intensity color legend calibrated to dBZ/mm/h, radar timestamp relative labels, and smoother tile crossfade + preloading of adjacent animation frames on Wi-Fi only.
   - Quick "Rain approaching" inline nowcast chip when radar or models detect rain starting within 2 hours.
4. **v2.4.0 — Multi-City Glance & Quick Swipe (Android + macOS)**
   - Horizontal city quick-switch gesture / subtle dot indicator on Android header + compact multi-city live temp/rain preview inside `CitySheet` (Android) and `CitySearchView` (macOS) using cached forecasts (zero extra background radio drain).
   - Keyboard navigation & quick city hotkeys (`⌘1`–`⌘9`) on macOS.
5. **v2.5.0 — Smarter Alerts, Quiet Hours & Accuracy Deep-Dive (Android + macOS)**
   - Quiet hours window and customizable rain/temp spread thresholds for Divergence Alerts; per-city Accuracy history trend sparkline & "weight consensus by accuracy" optional toggle (comparing median vs accuracy-weighted consensus).
   - macOS native `UNUserNotificationCenter` divergence & rain-starting notifications matching Android rules.
6. **v2.6.0 — Performance, Battery & Accessibility Audit Pass (Android + macOS)**
   - Profile cold-start time, frame timings, memory allocations, R8 shrink effectiveness, and network payload bytes; add Android Baseline Profile / startup optimizations, TalkBack & VoiceOver accessibility semantics audit across every custom Canvas chart/control, and RTL / 2× font / foldable posture stress pass.

## Guidelines for Every Autonomous Release
- Never regress Android APK size needlessly, never add heavy SDKs/Play Services, and never reintroduce convoluted multi-level settings menus.
- Keep `mac-companion` and Android Tailscale Sync (`SKS1:` port `47835`) 100% wire-compatible.
- Always append newly shipped versions to **Shipped** and add fresh high-impact ideas to **Up Next** when the queue gets short.
