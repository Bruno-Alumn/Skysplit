"""Constants and weather condition mappings for the Skysplit integration."""

from __future__ import annotations

import math
import re
from typing import Any, Final
import unicodedata

DOMAIN: Final = "skysplit"
INTEGRATION_NAME: Final = "Skysplit"
INTEGRATION_VERSION: Final = "1.0.1"

DEFAULT_PORT: Final = 47836
DEFAULT_POLL_INTERVAL_MINUTES: Final = 10
MIN_POLL_INTERVAL_MINUTES: Final = 2
MAX_POLL_INTERVAL_MINUTES: Final = 120
DEFAULT_TIMEOUT_SECONDS: Final = 15
MAX_PEERS: Final = 8
MAX_RESPONSE_BYTES: Final = 2 * 1024 * 1024  # 2 MiB hard cap per HTTP response
MAX_STATE_LENGTH: Final = 255  # Home Assistant hard state string limit
MAX_CONCISE_STATE_LENGTH: Final = 120

# Official Home Assistant weather entity condition strings.
VALID_HA_WEATHER_CONDITIONS: Final[frozenset[str]] = frozenset(
    {
        "clear-night",
        "cloudy",
        "exceptional",
        "fog",
        "hail",
        "lightning",
        "lightning-rainy",
        "partlycloudy",
        "pouring",
        "rainy",
        "snowy",
        "snowy-rainy",
        "sunny",
        "windy",
        "windy-variant",
    }
)

_WHITESPACE_RE = re.compile(r"\s+")

MODE_MESH: Final = "mesh"
MODE_STANDALONE: Final = "standalone"
VALID_MODES: Final = (MODE_MESH, MODE_STANDALONE)

CONF_MODE: Final = "mode"
CONF_PEERS: Final = "peers"
CONF_CITY_ID: Final = "city_id"
CONF_CITY_NAME: Final = "city_name"
CONF_LATITUDE: Final = "latitude"
CONF_LONGITUDE: Final = "longitude"
CONF_POLL_INTERVAL: Final = "poll_interval"

PLATFORMS: Final[list[str]] = ["weather", "sensor", "binary_sensor"]

AGREEMENT_HIGH: Final = "high"
AGREEMENT_MEDIUM: Final = "medium"
AGREEMENT_LOW: Final = "low"
AGREEMENT_TIERS: Final[tuple[str, ...]] = (
    AGREEMENT_HIGH,
    AGREEMENT_MEDIUM,
    AGREEMENT_LOW,
)

# Severity levels considered active severe weather alerts for binary_sensor.
SEVERE_ALERT_LEVELS: Final[frozenset[str]] = frozenset(
    {"advisory", "moderate", "severe", "extreme", "warning", "watch"}
)

USER_AGENT: Final = "SkysplitHA/1.0 (+https://github.com/Bruno-Alumn/Skysplit)"

OPEN_METEO_FORECAST_URL: Final = "https://api.open-meteo.com/v1/forecast"
OPEN_METEO_AIR_QUALITY_URL: Final = "https://air-quality-api.open-meteo.com/v1/air-quality"
MET_NORWAY_FORECAST_URL: Final = "https://api.met.no/weatherapi/locationforecast/2.0/compact"

OPEN_METEO_MODELS: Final[tuple[tuple[str, str, str], ...]] = (
    ("ecmwf_ifs025", "ECMWF IFS", "ECMWF"),
    ("gfs_seamless", "NOAA GFS", "GFS"),
    ("icon_seamless", "DWD ICON", "ICON"),
    ("meteofrance_seamless", "Météo-France ARPEGE/AROME", "M-France"),
    ("gem_seamless", "ECCC GEM", "GEM"),
)

MET_NORWAY_MODEL: Final[tuple[str, str, str]] = ("metno", "MET Norway", "MET No")

OPEN_METEO_HOURLY_VARS: Final = (
    "temperature_2m,apparent_temperature,precipitation,precipitation_probability,"
    "cloud_cover,relative_humidity_2m,wind_speed_10m,wind_direction_10m,"
    "wind_gusts_10m,pressure_msl,uv_index,weather_code"
)

OPEN_METEO_AQ_VARS: Final = "european_aqi,pm2_5,pm10,ozone,nitrogen_dioxide"

# Standard WMO weather interpretation codes -> Home Assistant condition strings.
WMO_CODE_TO_CONDITION: Final[dict[int, str]] = {
    0: "sunny",
    1: "sunny",
    2: "partlycloudy",
    3: "cloudy",
    45: "fog",
    48: "fog",
    51: "rainy",
    53: "rainy",
    55: "rainy",
    56: "snowy-rainy",
    57: "snowy-rainy",
    61: "rainy",
    63: "rainy",
    65: "pouring",
    66: "snowy-rainy",
    67: "snowy-rainy",
    68: "snowy-rainy",
    69: "snowy-rainy",
    71: "snowy",
    73: "snowy",
    75: "snowy",
    77: "snowy",
    80: "rainy",
    81: "rainy",
    82: "pouring",
    85: "snowy",
    86: "snowy",
    95: "lightning-rainy",
    96: "hail",
    99: "hail",
}


def _finite_number(value: Any) -> float | None:
    """Return a finite float or None, rejecting booleans and NaN/Infinity."""
    if value is None or isinstance(value, bool):
        return None
    try:
        val = float(value)
    except (TypeError, ValueError):
        return None
    return val if math.isfinite(val) else None


def truncate_state(
    value: str | None,
    max_length: int = MAX_CONCISE_STATE_LENGTH,
) -> str | None:
    """Clean control characters and bound a state string strictly <= HA's 255-char limit."""
    if value is None:
        return None
    cleaned_chars = [
        " " if (ord(ch) < 32 or ord(ch) == 127 or unicodedata.category(ch).startswith("C")) else ch
        for ch in str(value)
    ]
    cleaned = _WHITESPACE_RE.sub(" ", "".join(cleaned_chars)).strip()
    if not cleaned:
        return None
    limit = max(1, min(int(max_length), MAX_STATE_LENGTH))
    if len(cleaned) <= limit:
        return cleaned
    if limit == 1:
        return "…"
    return cleaned[: limit - 1].rstrip() + "…"


def sanitize_attributes(obj: Any) -> Any:
    """Recursively replace non-finite floats (NaN/Infinity) with None for safe HA serialization."""
    if isinstance(obj, bool):
        return obj
    if isinstance(obj, float):
        return obj if math.isfinite(obj) else None
    if isinstance(obj, dict):
        return {k: sanitize_attributes(v) for k, v in obj.items()}
    if isinstance(obj, list):
        return [sanitize_attributes(item) for item in obj]
    if isinstance(obj, tuple):
        return [sanitize_attributes(item) for item in obj]
    return obj


def wmo_to_ha_condition(wmo_code: int | None, is_day: bool = True) -> str | None:
    """Convert a WMO weather code into a Home Assistant weather condition."""
    if wmo_code is None or isinstance(wmo_code, bool):
        return None
    if isinstance(wmo_code, float) and not math.isfinite(wmo_code):
        return None
    try:
        code = int(wmo_code)
    except (TypeError, ValueError, OverflowError):
        return None

    condition = WMO_CODE_TO_CONDITION.get(code)
    if condition is None:
        return None
    if condition == "sunny" and not is_day:
        return "clear-night"
    return condition


def derive_ha_condition(
    wmo_code: int | None = None,
    *,
    is_day: bool = True,
    precipitation_mm: float | None = None,
    cloud_cover_pct: float | None = None,
    wind_speed_ms: float | None = None,
    temperature_c: float | None = None,
) -> str | None:
    """Resolve Home Assistant weather condition from WMO code or fallback metrics."""
    mapped = wmo_to_ha_condition(wmo_code, is_day=is_day)
    if mapped is not None:
        return mapped

    precip = _finite_number(precipitation_mm)
    temp = _finite_number(temperature_c)
    wind = _finite_number(wind_speed_ms)
    cloud = _finite_number(cloud_cover_pct)

    if precip is not None and precip >= 0.1:
        if temp is not None and temp <= 0.5:
            return "snowy"
        if precip >= 2.5:
            return "pouring"
        return "rainy"

    if wind is not None and wind >= 10.8:
        return "windy"

    if cloud is not None:
        if cloud < 25.0:
            return "sunny" if is_day else "clear-night"
        if cloud < 75.0:
            return "partlycloudy"
        return "cloudy"

    return None


def metno_symbol_to_wmo(symbol_code: str | None) -> int | None:
    """Map MET Norway Locationforecast symbol_code to an equivalent WMO code."""
    if not symbol_code:
        return None
    base = symbol_code.split("_", 1)[0].lower()
    if "thunder" in base:
        return 95
    if "sleet" in base:
        return 68
    if "snow" in base:
        if "heavy" in base:
            return 75
        if "light" in base:
            return 71
        return 73
    if "rainshowers" in base:
        if "heavy" in base:
            return 82
        if "light" in base:
            return 80
        return 81
    if "rain" in base:
        if "heavy" in base:
            return 65
        if "light" in base:
            return 61
        return 63
    if "fog" in base:
        return 45
    if base in ("clearsky", "fair"):
        return 0 if base == "clearsky" else 1
    if base == "partlycloudy":
        return 2
    if base == "cloudy":
        return 3
    return None


def eaqi_category(eaqi: int | float | None) -> str | None:
    """Classify European Air Quality Index (EEA scale)."""
    val = _finite_number(eaqi)
    if val is None or val < 0:
        return None
    if val < 20:
        return "Good"
    if val < 40:
        return "Fair"
    if val < 60:
        return "Moderate"
    if val < 80:
        return "Poor"
    if val < 100:
        return "Very poor"
    return "Extremely poor"
