# Skysplit for Home Assistant

[![HACS Custom](https://img.shields.io/badge/HACS-Custom-41BDF5.svg)](https://hacs.xyz/)

Multi-model weather consensus, forecast agreement, rain nowcasting, air quality, severe advisories, and 30-day rolling model accuracy tracking for Home Assistant — powered by **Skysplit**.

## Two Ways to Run

1. **Tailscale / Skysplit Mesh (Recommended)** — Connects directly to your Android phone and/or Mac running Skysplit over Tailscale or local LAN (port `47836`).
   - Includes **automatic multi-peer failover**: list both your Mac and Android device (`macbook.tailnet.ts.net:47836, pixel.tailnet.ts.net:47836`) and Home Assistant automatically switches peers whenever one sleeps or leaves Wi-Fi.
   - Surfaces your **Unified Tailscale Accuracy Mesh** leaderboard (30-day rolling model scores, accuracy-weighted consensus, and regional **AEMET** readings in Spain) with zero cloud relay.
   - Read-only local HTTP API restricted to loopback, Tailscale (`100.64.0.0/10`, `fd7a:115c:a1e0::/48`), and RFC1918 LAN IPs. API keys and sync passphrases are never exposed.
2. **Standalone Direct Mode** — Runs directly inside Home Assistant with **no API keys** and no companion device required.
   - Fetches 5 Open-Meteo models (`ECMWF IFS`, `NOAA GFS`, `DWD ICON`, `Météo-France`, `ECCC GEM`) + `MET Norway` + Open-Meteo Air Quality in parallel, and computes pure-Python multi-model median consensus, temperature spread, agreement tier, 48-hour hourly forecasts, and 7-day daily forecasts.

---

## Installation

### Option 1: HACS (Custom Repository)

1. Open **HACS** in Home Assistant → **Integrations**.
2. Click the **⋮** menu in the top right → **Custom repositories**.
3. Add the repository URL `https://github.com/Bruno-Alumn/Skysplit` (or a fork/mirror pointing to `home-assistant/`) with category **Integration**.
4. Search for **Skysplit**, click **Download**, and restart Home Assistant.

> **Note:** Because this integration lives inside the `home-assistant/` subdirectory of the monorepo, if you add the monorepo directly in HACS and HACS expects `custom_components/` at the repository root, use Option 2 below to copy `home-assistant/custom_components/skysplit` directly.

### Option 2: Manual Installation

1. Copy `home-assistant/custom_components/skysplit` into your Home Assistant config directory:
   ```bash
   cp -r home-assistant/custom_components/skysplit /config/custom_components/skysplit
   ```
2. Restart Home Assistant.
3. Go to **Settings → Devices & Services → + Add Integration** and search for **Skysplit**.

---

## Setup Guides

### Tailscale / Skysplit Mesh Setup

1. On your **Android** device (Skysplit → Settings → Tailscale Sync / Home Assistant API) and/or **macOS** (SkysplitBar → Preferences → Sync / Home Assistant API), enable the **Home Assistant Local API** (default port `47836`).
2. Copy the Tailscale MagicDNS hostname or `100.x.y.z` IP shown in Skysplit (e.g. `macbook.tailnet.ts.net:47836`).
3. In Home Assistant, add the **Skysplit** integration and choose **Tailscale / Skysplit Mesh (recommended)**.
4. Enter one or more comma-separated peers for automatic failover:
   ```text
   macbook.tailnet.ts.net:47836, pixel.tailnet.ts.net:47836
   ```
   *(If you omit `:47836`, port `47836` is added automatically.)*
5. Select which saved Skysplit city you want to monitor.
6. You can add or reorder peers and adjust the poll interval (default: 10 minutes) anytime via **Configure** (Options Flow).

### Standalone Direct Setup

1. In Home Assistant, add the **Skysplit** integration and choose **Standalone Direct (Open-Meteo + MET Norway)**.
2. Enter your city name, latitude, longitude, and update interval (default: 10 minutes).
3. Click **Submit** — no API keys or accounts needed.

---

## Entities Created

For each configured city, Skysplit creates a single device with:

| Platform | Entity | Description |
| --- | --- | --- |
| `weather` | `weather.skysplit_<city>` | Multi-model consensus current conditions + 48h hourly & 7d daily forecasts (native metric units; auto-converted by HA). Attributes include per-model readings (including AEMET), model count, accuracy-weighted flag, and active Tailscale peer. |
| `sensor` | Temperature model spread | `max - min` temperature spread across models (`°C`) |
| `sensor` | Model agreement | Enum: `high`, `medium`, or `low` |
| `sensor` | Active models | Number of weather models contributing to consensus |
| `sensor` | Most accurate model | 30-day mesh accuracy leader name (full per-model scores & weights in attributes) |
| `sensor` | Accuracy leader score | 0–100 accuracy score of the leading model |
| `sensor` | Rain approaching | Human-readable short-range rain summary (`minutes_until_rain`, `rainy_models`, `total_models` in attributes) |
| `sensor` | Air quality (EAQI) | European AQI (`category`, `us_aqi`, `pm25`, `pm10`, `o3`, `no2` in attributes) |
| `sensor` | UV index | Current UV index (`uv_peak_today` in attributes) |
| `sensor` | Pressure 3h trend | 3-hour barometric pressure delta (`hPa`, `direction` in attributes) |
| `sensor` | Best outdoor window | Recommended upcoming outdoor time window (`start_time`, `end_time`, `score` in attributes) |
| `sensor` | Connected Tailscale peers | *(Mesh mode only)* Number of connected mesh peers (`active_peer`, `source_device` in attributes) |
| `binary_sensor` | Severe weather alert | `safety` — `on` when active weather advisories exist (full `advisories` list in attributes) |
| `binary_sensor` | Rain approaching | `moisture` — `on` when model majority expects rain soon |
| `binary_sensor` | High forecast uncertainty | `problem` — `on` when `model_agreement == low` |

---

## Lovelace Dashboard Card Example

```yaml
type: vertical-stack
cards:
  - type: weather-forecast
    entity: weather.skysplit_madrid
    name: Skysplit Madrid
    forecast_type: hourly
    show_current: true
    show_forecast: true
  - type: entities
    title: Multi-Model Consensus & Accuracy
    entities:
      - entity: sensor.skysplit_madrid_model_agreement
      - entity: sensor.skysplit_madrid_temperature_model_spread
      - entity: sensor.skysplit_madrid_active_models
      - entity: sensor.skysplit_madrid_most_accurate_model
      - entity: sensor.skysplit_madrid_accuracy_leader_score
      - entity: sensor.skysplit_madrid_rain_approaching
      - entity: sensor.skysplit_madrid_best_outdoor_window
      - entity: sensor.skysplit_madrid_air_quality_eaqi
      - entity: sensor.skysplit_madrid_pressure_3h_trend
      - entity: binary_sensor.skysplit_madrid_severe_weather_alert
      - entity: binary_sensor.skysplit_madrid_high_forecast_uncertainty
```

---

## Automation Examples

### 1. Severe Weather Alert Notification

```yaml
alias: "Skysplit: Severe Weather Alert"
trigger:
  - platform: state
    entity_id: binary_sensor.skysplit_madrid_severe_weather_alert
    to: "on"
action:
  - service: notify.mobile_app_my_phone
    data:
      title: "Severe Weather Alert ({{ state_attr('binary_sensor.skysplit_madrid_severe_weather_alert', 'highest_severity') | upper }})"
      message: >
        {% set alerts = state_attr('binary_sensor.skysplit_madrid_severe_weather_alert', 'advisories') or [] %}
        {{ alerts | map(attribute='title') | join(', ') }}
```

### 2. Rain Approaching — Close Roof Windows & Remind Umbrella

```yaml
alias: "Skysplit: Rain Approaching"
trigger:
  - platform: state
    entity_id: binary_sensor.skysplit_madrid_rain_approaching
    to: "on"
condition:
  - condition: numeric_state
    entity_id: binary_sensor.skysplit_madrid_rain_approaching
    attribute: minutes_until_rain
    below: 60
action:
  - service: notify.mobile_app_my_phone
    data:
      title: "Rain Approaching"
      message: "{{ states('sensor.skysplit_madrid_rain_approaching') }}"
```

### 3. High Forecast Uncertainty Warning

```yaml
alias: "Skysplit: Low Model Agreement"
trigger:
  - platform: state
    entity_id: binary_sensor.skysplit_madrid_high_forecast_uncertainty
    to: "on"
    for:
      minutes: 15
action:
  - service: persistent_notification.create
    data:
      title: "Forecast Models Disagree"
      message: >
        Model agreement is low with a {{ states('sensor.skysplit_madrid_temperature_model_spread') }} °C
        spread across {{ states('sensor.skysplit_madrid_active_models') }} models. Pack layers!
```

---

## Running Unit Tests

The test suite uses only the Python 3 standard library (`unittest`) with lightweight stubs and requires zero external `pip` packages:

```bash
python3 -m py_compile home-assistant/custom_components/skysplit/*.py home-assistant/tests/*.py
python3 -m unittest discover -s home-assistant/tests -v
```
