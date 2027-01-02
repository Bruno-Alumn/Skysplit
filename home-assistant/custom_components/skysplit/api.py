"""Async HTTP client and pure-Python multi-model consensus engine for Skysplit."""

from __future__ import annotations

import asyncio
from collections import Counter
from collections.abc import Iterable, Sequence
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
import ipaddress
import json
import logging
import math
import re
from statistics import median
from typing import Any
import unicodedata
from urllib.parse import quote, urlsplit

import aiohttp

from .const import (
    AGREEMENT_HIGH,
    AGREEMENT_LOW,
    AGREEMENT_MEDIUM,
    DEFAULT_PORT,
    DEFAULT_TIMEOUT_SECONDS,
    MAX_PEERS,
    MAX_RESPONSE_BYTES,
    MET_NORWAY_FORECAST_URL,
    MET_NORWAY_MODEL,
    MODE_MESH,
    MODE_STANDALONE,
    OPEN_METEO_AIR_QUALITY_URL,
    OPEN_METEO_AQ_VARS,
    OPEN_METEO_FORECAST_URL,
    OPEN_METEO_HOURLY_VARS,
    OPEN_METEO_MODELS,
    USER_AGENT,
    VALID_HA_WEATHER_CONDITIONS,
    derive_ha_condition,
    eaqi_category,
    metno_symbol_to_wmo,
    wmo_to_ha_condition,
)

_LOGGER = logging.getLogger(__name__)

_MAX_RAW_PEER_TOKENS = 32
_FORBIDDEN_PEER_SCHEMES: frozenset[str] = frozenset(
    {
        "javascript",
        "vbscript",
        "data",
        "file",
        "ftp",
        "ftps",
        "gopher",
        "mailto",
        "tel",
        "about",
        "blob",
        "ws",
        "wss",
        "ssh",
        "ldap",
        "ldaps",
    }
)
_HOSTNAME_LABEL_RE = re.compile(r"^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$", re.IGNORECASE)
_WHITESPACE_RE = re.compile(r"\s+")

# Canonical SyncModelID -> display names for readable fallback formatting.
CANONICAL_MODEL_NAMES: dict[str, tuple[str, str]] = {
    "ecmwf_ifs": ("ECMWF IFS", "ECMWF"),
    "ecmwf_ifs025": ("ECMWF IFS", "ECMWF"),
    "gfs": ("NOAA GFS", "GFS"),
    "gfs_seamless": ("NOAA GFS", "GFS"),
    "icon": ("DWD ICON", "ICON"),
    "icon_seamless": ("DWD ICON", "ICON"),
    "meteofrance": ("Météo-France ARPEGE/AROME", "M-France"),
    "meteofrance_seamless": ("Météo-France ARPEGE/AROME", "M-France"),
    "metno": ("MET Norway", "MET No"),
    "gem": ("ECCC GEM", "GEM"),
    "gem_seamless": ("ECCC GEM", "GEM"),
    "aemet": ("AEMET", "AEMET"),
}


class SkysplitApiError(Exception):
    """Base error for Skysplit API failures."""


class SkysplitConnectionError(SkysplitApiError):
    """Raised when no peer or upstream weather source could be reached."""


class SkysplitCityNotFoundError(SkysplitApiError):
    """Raised when a requested city does not exist on any reachable peer."""


class SkysplitInvalidPeerError(SkysplitApiError):
    """Raised when peer URL configuration is empty or invalid."""


@dataclass(slots=True)
class CurrentWeather:
    """Normalized current consensus weather values in metric units."""

    temperature_c: float | None = None
    apparent_temperature_c: float | None = None
    humidity_pct: float | None = None
    wind_speed_ms: float | None = None
    wind_direction_deg: float | None = None
    wind_gust_ms: float | None = None
    pressure_hpa: float | None = None
    pressure_trend_3h_hpa: float | None = None
    cloud_cover_pct: float | None = None
    precipitation_mm: float | None = None
    precipitation_probability_pct: float | None = None
    uv_index: float | None = None
    uv_peak_today: float | None = None
    wmo_code: int | None = None
    condition: str | None = None
    is_day: bool = True
    temperature_spread_c: float | None = None
    agreement: str | None = None
    active_model_count: int = 0
    models: list[dict[str, Any]] = field(default_factory=list)


@dataclass(slots=True)
class RainApproaching:
    """Short-range rain arrival consensus."""

    approaching: bool = False
    minutes_until_rain: int | None = None
    rainy_models: int = 0
    total_models: int = 0
    summary: str | None = None


@dataclass(slots=True)
class OutdoorWindow:
    """Best upcoming outdoor activity window."""

    summary: str | None = None
    start_time: str | None = None
    end_time: str | None = None
    score: int | None = None


@dataclass(slots=True)
class AirQualityData:
    """Normalized air quality readings."""

    eaqi: int | None = None
    us_aqi: int | None = None
    category: str | None = None
    pm25: float | None = None
    pm10: float | None = None
    o3: float | None = None
    no2: float | None = None


@dataclass(slots=True)
class AccuracyData:
    """30-day rolling model accuracy leaderboard & weights."""

    mesh_active: bool = False
    leader_model_id: str | None = None
    leader_model_name: str | None = None
    leader_score: float | None = None
    total_samples: int = 0
    models: list[dict[str, Any]] = field(default_factory=list)


@dataclass(slots=True)
class SkysplitWeatherData:
    """Unified weather payload returned to Home Assistant entities."""

    mode: str
    updated_at: str
    city_id: str
    coord_key: str
    city_name: str
    current: CurrentWeather
    source_device: str | None = None
    source_platform: str | None = None
    active_peer: str | None = None
    peer_count: int = 0
    accuracy_weighted: bool = False
    region: str | None = None
    country: str | None = None
    latitude: float | None = None
    longitude: float | None = None
    timezone: str | None = None
    rain_approaching: RainApproaching = field(default_factory=RainApproaching)
    outdoor_window: OutdoorWindow | None = None
    air_quality: AirQualityData | None = None
    solar: dict[str, Any] | None = None
    advisories: list[dict[str, Any]] = field(default_factory=list)
    accuracy: AccuracyData | None = None
    hourly: list[dict[str, Any]] = field(default_factory=list)
    daily: list[dict[str, Any]] = field(default_factory=list)


def _round_half_away_from_zero_2(value: float) -> float:
    """Round to 2 decimals half-away-from-zero for exact Android/macOS coordKey parity."""
    return math.copysign(math.floor(abs(value) * 100.0 + 0.5) / 100.0, value)


def canonical_coord_key(latitude: float, longitude: float) -> str:
    """Format canonical `%.2f,%.2f` coordinate key matching Android/macOS."""
    if isinstance(latitude, bool) or isinstance(longitude, bool):
        raise ValueError("Coordinates must be finite numbers, not booleans")
    raw_lat = float(latitude)
    raw_lon = float(longitude)
    if not (math.isfinite(raw_lat) and math.isfinite(raw_lon)):
        raise ValueError("Coordinates must be finite numbers")
    if not (-90.0 <= raw_lat <= 90.0 and -180.0 <= raw_lon <= 180.0):
        raise ValueError("Coordinates out of valid bounds")

    lat = _round_half_away_from_zero_2(raw_lat)
    lon = _round_half_away_from_zero_2(raw_lon)
    if abs(lat) < 0.005:
        lat = 0.0
    if abs(lat) >= 89.995:
        lat = 90.0 if lat > 0 else -90.0
        lon = 0.0
    if abs(lon) < 0.005:
        lon = 0.0
    if abs(lon) >= 179.995:
        lon = 180.0
    return f"{lat:.2f},{lon:.2f}"


def normalize_coord_key(
    raw_coord_key: Any = None,
    *,
    latitude: Any = None,
    longitude: Any = None,
) -> str | None:
    """Normalize coordinates or a raw `lat,lon` string into a canonical `coordKey`."""
    lat = _safe_float(latitude)
    lon = _safe_float(longitude)
    if lat is not None and lon is not None and -90.0 <= lat <= 90.0 and -180.0 <= lon <= 180.0:
        return canonical_coord_key(lat, lon)

    text = _safe_str(raw_coord_key)
    if text and "," in text:
        parts = text.split(",")
        if len(parts) == 2:
            p_lat = _safe_float(parts[0].strip())
            p_lon = _safe_float(parts[1].strip())
            if (
                p_lat is not None
                and p_lon is not None
                and -90.0 <= p_lat <= 90.0
                and -180.0 <= p_lon <= 180.0
            ):
                return canonical_coord_key(p_lat, p_lon)
    return None


def normalize_unique_id_component(
    *,
    coord_key: Any = None,
    latitude: Any = None,
    longitude: Any = None,
    fallback: Any = None,
) -> str:
    """Build a canonical, collision-safe unique_id suffix from coordKey or folded city ID/name."""
    normalized_coord = normalize_coord_key(coord_key, latitude=latitude, longitude=longitude)
    if normalized_coord is not None:
        return normalized_coord
    raw = _safe_str(fallback) or _safe_str(coord_key) or "skysplit"
    folded = _WHITESPACE_RE.sub(" ", unicodedata.normalize("NFKC", raw)).strip().casefold()
    return folded or "skysplit"


def _is_valid_hostname(hostname: str) -> bool:
    """Validate an IPv4 address or RFC-1123 DNS hostname."""
    if not hostname or len(hostname) > 253:
        return False
    try:
        ipaddress.IPv4Address(hostname)
        return True
    except ValueError:
        pass
    if hostname.startswith(".") or hostname.endswith(".") or ".." in hostname:
        return False
    labels = hostname.split(".")
    if labels[-1].isdigit():
        # Reject malformed numeric dotted quads like 999.999.999.999 or bare numbers.
        return False
    return all(bool(_HOSTNAME_LABEL_RE.match(label)) for label in labels)


def normalize_peer_url(raw: str, default_port: int = DEFAULT_PORT) -> str:
    """Validate and normalize a single Skysplit peer host or HTTP(S) URL.

    Accepts forms like:
      - ``macbook.tailnet.ts.net:47836``
      - ``100.64.0.12`` (defaults to ``http://100.64.0.12:47836``)
      - ``http://100.64.0.12:47836/``
      - ``https://macbook.tailnet.ts.net``
      - ``[fd7a:115c:a1e0::1]:47836`` or ``fd7a:115c:a1e0::1``

    Rejects non-http(s) schemes, embedded credentials, query/fragment/backslash
    components, control characters, zone IDs, and invalid hostnames or ports.
    """
    text = (raw or "").strip()
    if not text:
        raise SkysplitInvalidPeerError("Empty peer host")
    if any(
        ord(ch) < 32 or ord(ch) == 127 or ch.isspace() or unicodedata.category(ch).startswith("C")
        for ch in text
    ):
        raise SkysplitInvalidPeerError("Peer host contains whitespace or control characters")
    if any(ch in text for ch in ("@", "?", "#", "\\", "%")):
        raise SkysplitInvalidPeerError("Peer host contains disallowed URL characters")

    has_scheme = "://" in text
    if not has_scheme:
        # Handle bare IPv6 address without brackets (e.g. "fd7a:115c:a1e0::1").
        if text.count(":") >= 2 and not text.startswith("["):
            try:
                addr = ipaddress.IPv6Address(text)
                candidate = f"http://[{addr.compressed}]:{default_port}"
            except ValueError as err:
                raise SkysplitInvalidPeerError("Invalid IPv6 peer host") from err
        elif text.startswith("["):
            candidate = f"http://{text}"
        elif ":" in text:
            host_part, sep, port_part = text.partition(":")
            if (
                not host_part
                or not port_part
                or ":" in port_part
                or not (port_part.isascii() and port_part.isdigit())
                or host_part.lower() in _FORBIDDEN_PEER_SCHEMES
            ):
                raise SkysplitInvalidPeerError("Unsupported URL scheme or invalid host:port")
            candidate = f"http://{text}"
        else:
            candidate = f"http://{text}"
    else:
        candidate = text

    try:
        parsed = urlsplit(candidate)
    except ValueError as err:
        raise SkysplitInvalidPeerError("Malformed peer URL") from err

    scheme = parsed.scheme.lower()
    if scheme not in ("http", "https"):
        raise SkysplitInvalidPeerError(f"Unsupported URL scheme: {scheme}")
    if parsed.username is not None or parsed.password is not None:
        raise SkysplitInvalidPeerError("Credentials in peer URL are not allowed")
    if parsed.query or parsed.fragment:
        raise SkysplitInvalidPeerError("Query strings and fragments are not allowed in peer URL")
    if parsed.path not in ("", "/"):
        raise SkysplitInvalidPeerError("Path segments are not allowed in peer URL")

    hostname = parsed.hostname
    if not hostname:
        raise SkysplitInvalidPeerError("Missing hostname in peer URL")

    try:
        port = parsed.port
    except ValueError as err:
        raise SkysplitInvalidPeerError("Invalid port in peer URL") from err

    if port is not None and not (1 <= port <= 65535):
        raise SkysplitInvalidPeerError("Port out of valid range 1..65535")

    if port is None and not has_scheme:
        port = default_port

    # Validate IPv6 vs IPv4/DNS hostname strictly.
    if ":" in hostname or "[" in parsed.netloc or "]" in parsed.netloc:
        try:
            ipv6_addr = ipaddress.IPv6Address(hostname)
        except ValueError as err:
            raise SkysplitInvalidPeerError("Invalid IPv6 hostname in peer URL") from err
        host_display = f"[{ipv6_addr.compressed}]"
    else:
        if not _is_valid_hostname(hostname):
            raise SkysplitInvalidPeerError("Invalid hostname in peer URL")
        host_display = hostname.lower()

    if port is not None:
        return f"{scheme}://{host_display}:{port}"
    return f"{scheme}://{host_display}"


def parse_peer_urls(raw_peers: str | Sequence[str]) -> list[str]:
    """Parse comma/newline/semicolon-separated peer hosts into normalized unique URLs (max 8)."""
    if isinstance(raw_peers, str):
        tokens = [
            part.strip()
            for chunk in raw_peers.replace("\n", ",").replace(";", ",").split(",")
            for part in [chunk.strip()]
            if part
        ]
    else:
        tokens = [str(item).strip() for item in raw_peers if str(item).strip()]

    if not tokens:
        raise SkysplitInvalidPeerError("At least one peer host is required")
    if len(tokens) > _MAX_RAW_PEER_TOKENS:
        raise SkysplitInvalidPeerError(f"Too many peer entries (max {MAX_PEERS})")

    normalized: list[str] = []
    seen: set[str] = set()
    for token in tokens:
        url = normalize_peer_url(token)
        if url not in seen:
            seen.add(url)
            normalized.append(url)
            if len(normalized) > MAX_PEERS:
                raise SkysplitInvalidPeerError(f"At most {MAX_PEERS} peers may be configured")
    return normalized


def _safe_float(value: Any) -> float | None:
    if value is None or isinstance(value, bool):
        return None
    try:
        val = float(value)
    except (TypeError, ValueError):
        return None
    return val if math.isfinite(val) else None


def _safe_int(value: Any) -> int | None:
    if value is None or isinstance(value, bool):
        return None
    try:
        val = float(value)
    except (TypeError, ValueError):
        return None
    if not math.isfinite(val):
        return None
    return int(round(val))


def _safe_bool(value: Any, default: bool = False) -> bool:
    if isinstance(value, bool):
        return value
    if isinstance(value, (int, float)):
        if isinstance(value, float) and not math.isfinite(value):
            return default
        return bool(value)
    if isinstance(value, str):
        low = value.strip().lower()
        if low in ("true", "1", "yes"):
            return True
        if low in ("false", "0", "no"):
            return False
    return default


def _safe_str(value: Any) -> str | None:
    if value is None:
        return None
    text = str(value).strip()
    return text if text else None


def validate_iso_datetime(value: Any) -> str | None:
    """Validate an ISO-8601 date or datetime string, returning the stripped value or None."""
    text = _safe_str(value)
    if not text or len(text) > 64:
        return None
    try:
        datetime.fromisoformat(text.replace("Z", "+00:00"))
    except ValueError:
        return None
    return text


def _reject_non_finite_constant(constant: str) -> Any:
    raise ValueError(f"Non-finite JSON constant not allowed: {constant}")


def _loads_strict_json(raw: bytes | bytearray | str) -> Any:
    """Parse strict RFC 8259 JSON, rejecting NaN, Infinity, and -Infinity."""
    text = raw.decode("utf-8") if isinstance(raw, (bytes, bytearray)) else raw
    return json.loads(text, parse_constant=_reject_non_finite_constant)


def _contains_non_finite(obj: Any) -> bool:
    """Return True if a parsed JSON structure contains any NaN or Infinity float."""
    if isinstance(obj, float):
        return not math.isfinite(obj)
    if isinstance(obj, dict):
        return any(_contains_non_finite(v) for v in obj.values())
    if isinstance(obj, list):
        return any(_contains_non_finite(item) for item in obj)
    return False


def _iso_utc(epoch_seconds: float | int) -> str:
    return (
        datetime.fromtimestamp(float(epoch_seconds), tz=timezone.utc)
        .strftime("%Y-%m-%dT%H:%M:%SZ")
    )


def _now_iso_utc() -> str:
    return datetime.now(tz=timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def _circular_mean_deg(angles: Sequence[float]) -> float | None:
    if not angles:
        return None
    sin_sum = sum(math.sin(math.radians(a)) for a in angles)
    cos_sum = sum(math.cos(math.radians(a)) for a in angles)
    if abs(sin_sum) < 1e-9 and abs(cos_sum) < 1e-9:
        return round(angles[0] % 360.0, 1)
    deg = math.degrees(math.atan2(sin_sum, cos_sum)) % 360.0
    return round(deg, 1)


def _median_or_none(values: Sequence[float], ndigits: int | None = 1) -> float | None:
    if not values:
        return None
    med = float(median(values))
    return round(med, ndigits) if ndigits is not None else med


def _normalize_agreement(raw: Any, temp_spread: float | None = None) -> str | None:
    text = _safe_str(raw)
    if text:
        low = text.lower()
        if low in (AGREEMENT_HIGH, AGREEMENT_MEDIUM, AGREEMENT_LOW):
            return low
    if temp_spread is None:
        return None
    if temp_spread <= 3.0:
        return AGREEMENT_HIGH
    if temp_spread <= 6.0:
        return AGREEMENT_MEDIUM
    return AGREEMENT_LOW


def _resolve_mesh_condition(
    wmo_code: int | None,
    explicit_condition: Any,
    *,
    is_day: bool = True,
    precipitation_mm: float | None = None,
    cloud_cover_pct: float | None = None,
    wind_speed_ms: float | None = None,
    temperature_c: float | None = None,
) -> str | None:
    """Resolve HA condition: WMO code first, then explicit peer `condition`, then metric fallback."""
    mapped = wmo_to_ha_condition(wmo_code, is_day=is_day)
    if mapped is not None:
        return mapped
    explicit = _safe_str(explicit_condition)
    if explicit is not None:
        low = explicit.lower()
        if low in VALID_HA_WEATHER_CONDITIONS:
            return low
    return derive_ha_condition(
        None,
        is_day=is_day,
        precipitation_mm=precipitation_mm,
        cloud_cover_pct=cloud_cover_pct,
        wind_speed_ms=wind_speed_ms,
        temperature_c=temperature_c,
    )


def parse_mesh_weather_payload(
    payload: dict[str, Any],
    *,
    active_peer: str | None = None,
    accuracy_override: dict[str, Any] | None = None,
) -> SkysplitWeatherData:
    """Parse a `/api/v1/weather` JSON response from an Android/macOS Skysplit peer."""
    if not isinstance(payload, dict):
        raise SkysplitApiError("Invalid weather payload: expected JSON object")

    current_obj = payload.get("current")
    if not isinstance(current_obj, dict):
        raise SkysplitApiError("Invalid weather payload: missing current weather object")

    city_obj = payload.get("city") if isinstance(payload.get("city"), dict) else {}

    lat = _safe_float(city_obj.get("latitude"))
    if lat is not None and not (-90.0 <= lat <= 90.0):
        lat = None
    lon = _safe_float(city_obj.get("longitude"))
    if lon is not None and not (-180.0 <= lon <= 180.0):
        lon = None
    city_name = _safe_str(city_obj.get("name")) or "Skysplit"
    coord_key = normalize_coord_key(city_obj.get("coordKey"), latitude=lat, longitude=lon)
    if not coord_key:
        coord_key = _safe_str(city_obj.get("coordKey"))
    city_id = _safe_str(city_obj.get("id")) or coord_key or city_name.lower()

    is_day = _safe_bool(current_obj.get("isDay"), default=True)
    wmo_code = _safe_int(current_obj.get("wmoCode"))
    temp_c = _safe_float(current_obj.get("temperatureC"))
    precip_mm = _safe_float(current_obj.get("precipitationMm"))
    cloud_pct = _safe_float(current_obj.get("cloudCoverPct"))
    wind_ms = _safe_float(current_obj.get("windSpeedMs"))

    condition = _resolve_mesh_condition(
        wmo_code,
        current_obj.get("condition"),
        is_day=is_day,
        precipitation_mm=precip_mm,
        cloud_cover_pct=cloud_pct,
        wind_speed_ms=wind_ms,
        temperature_c=temp_c,
    )

    raw_models = current_obj.get("models") if isinstance(current_obj.get("models"), list) else []
    models: list[dict[str, Any]] = []
    for entry in raw_models:
        if not isinstance(entry, dict):
            continue
        model_id = _safe_str(entry.get("id")) or "unknown"
        default_name, default_short = CANONICAL_MODEL_NAMES.get(model_id, (model_id, model_id))
        models.append(
            {
                "id": model_id,
                "name": _safe_str(entry.get("name")) or default_name,
                "short_name": _safe_str(entry.get("shortName")) or default_short,
                "temperature_c": _safe_float(entry.get("temperatureC")),
                "wind_speed_ms": _safe_float(entry.get("windSpeedMs")),
                "precipitation_mm": _safe_float(entry.get("precipitationMm")),
                "cloud_cover_pct": _safe_float(entry.get("cloudCoverPct")),
                "wmo_code": _safe_int(entry.get("wmoCode")),
                "weight": _safe_float(entry.get("weight")),
            }
        )

    temp_spread = _safe_float(current_obj.get("temperatureSpreadC"))
    active_model_count = _safe_int(current_obj.get("activeModelCount"))
    if active_model_count is None:
        active_model_count = len(models)

    current = CurrentWeather(
        temperature_c=temp_c,
        apparent_temperature_c=_safe_float(current_obj.get("apparentTemperatureC")),
        humidity_pct=_safe_float(current_obj.get("humidityPct")),
        wind_speed_ms=wind_ms,
        wind_direction_deg=_safe_float(current_obj.get("windDirectionDeg")),
        wind_gust_ms=_safe_float(current_obj.get("windGustMs")),
        pressure_hpa=_safe_float(current_obj.get("pressureHpa")),
        pressure_trend_3h_hpa=_safe_float(current_obj.get("pressureTrend3hHpa")),
        cloud_cover_pct=cloud_pct,
        precipitation_mm=precip_mm,
        precipitation_probability_pct=_safe_float(current_obj.get("precipitationProbabilityPct")),
        uv_index=_safe_float(current_obj.get("uvIndex")),
        uv_peak_today=_safe_float(current_obj.get("uvPeakToday")),
        wmo_code=wmo_code,
        condition=condition,
        is_day=is_day,
        temperature_spread_c=temp_spread,
        agreement=(
            _normalize_agreement(current_obj.get("agreement"), temp_spread)
            if (active_model_count >= 2 or temp_spread is not None)
            else None
        ),
        active_model_count=max(0, active_model_count),
        models=models,
    )

    rain_obj = payload.get("rainApproaching")
    if isinstance(rain_obj, dict):
        rain_approaching = RainApproaching(
            approaching=_safe_bool(rain_obj.get("approaching"), default=False),
            minutes_until_rain=_safe_int(rain_obj.get("minutesUntilRain")),
            rainy_models=_safe_int(rain_obj.get("rainyModels")) or 0,
            total_models=_safe_int(rain_obj.get("totalModels")) or 0,
            summary=_safe_str(rain_obj.get("summary")),
        )
    else:
        rain_approaching = RainApproaching()

    outdoor_obj = payload.get("outdoorWindow")
    outdoor_window: OutdoorWindow | None = None
    if isinstance(outdoor_obj, dict):
        outdoor_window = OutdoorWindow(
            summary=_safe_str(outdoor_obj.get("summary")),
            start_time=_safe_str(outdoor_obj.get("startTime")),
            end_time=_safe_str(outdoor_obj.get("endTime")),
            score=_safe_int(outdoor_obj.get("score")),
        )

    aq_obj = payload.get("airQuality")
    air_quality: AirQualityData | None = None
    if isinstance(aq_obj, dict):
        eaqi = _safe_int(aq_obj.get("eaqi"))
        air_quality = AirQualityData(
            eaqi=eaqi,
            us_aqi=_safe_int(aq_obj.get("usAqi")),
            category=_safe_str(aq_obj.get("category")) or eaqi_category(eaqi),
            pm25=_safe_float(aq_obj.get("pm25")),
            pm10=_safe_float(aq_obj.get("pm10")),
            o3=_safe_float(aq_obj.get("o3")),
            no2=_safe_float(aq_obj.get("no2")),
        )

    solar_obj = payload.get("solar")
    solar: dict[str, Any] | None = None
    if isinstance(solar_obj, dict):
        solar = {
            "sunrise": _safe_str(solar_obj.get("sunrise")),
            "sunset": _safe_str(solar_obj.get("sunset")),
            "daylight_minutes": _safe_int(solar_obj.get("daylightMinutes")),
            "elevation_deg": _safe_float(solar_obj.get("elevationDeg")),
            "is_daylight": solar_obj.get("isDaylight")
            if isinstance(solar_obj.get("isDaylight"), bool)
            else None,
        }

    raw_advisories = payload.get("advisories") if isinstance(payload.get("advisories"), list) else []
    advisories: list[dict[str, Any]] = []
    for adv in raw_advisories[:25]:
        if not isinstance(adv, dict):
            continue
        title = _safe_str(adv.get("title"))
        if not title:
            continue
        advisories.append(
            {
                "id": _safe_str(adv.get("id")),
                "title": title,
                "severity": (_safe_str(adv.get("severity")) or "advisory").lower(),
                "category": _safe_str(adv.get("category")),
                "summary": _safe_str(adv.get("summary")),
            }
        )

    acc_obj = payload.get("accuracy")
    if not isinstance(acc_obj, dict) and isinstance(accuracy_override, dict):
        acc_obj = accuracy_override
    accuracy: AccuracyData | None = None
    if isinstance(acc_obj, dict):
        acc_models_raw = acc_obj.get("models") if isinstance(acc_obj.get("models"), list) else []
        acc_models: list[dict[str, Any]] = []
        for entry in acc_models_raw:
            if not isinstance(entry, dict):
                continue
            mid = _safe_str(entry.get("id")) or "unknown"
            default_name, _ = CANONICAL_MODEL_NAMES.get(mid, (mid, mid))
            acc_models.append(
                {
                    "id": mid,
                    "name": _safe_str(entry.get("name")) or default_name,
                    "score": _safe_float(entry.get("score")),
                    "weight": _safe_float(entry.get("weight")),
                    "temp_mae_c": _safe_float(entry.get("tempMaeC")),
                    "samples": _safe_int(entry.get("samples")) or 0,
                }
            )
        leader_id = _safe_str(acc_obj.get("leaderModelId"))
        leader_name = _safe_str(acc_obj.get("leaderModelName"))
        if not leader_name and leader_id:
            leader_name = CANONICAL_MODEL_NAMES.get(leader_id, (leader_id, leader_id))[0]
        accuracy = AccuracyData(
            mesh_active=_safe_bool(acc_obj.get("meshActive"), default=False),
            leader_model_id=leader_id,
            leader_model_name=leader_name,
            leader_score=_safe_float(acc_obj.get("leaderScore")),
            total_samples=_safe_int(acc_obj.get("totalSamples")) or 0,
            models=acc_models,
        )

    raw_hourly = payload.get("hourly") if isinstance(payload.get("hourly"), list) else []
    hourly: list[dict[str, Any]] = []
    for item in raw_hourly:
        if len(hourly) >= 48:
            break
        if not isinstance(item, dict):
            continue
        dt_str = validate_iso_datetime(item.get("datetime"))
        if not dt_str:
            continue
        h_is_day = _safe_bool(item.get("isDay"), default=True)
        h_wmo = _safe_int(item.get("wmoCode"))
        h_temp = _safe_float(item.get("temperatureC"))
        h_precip = _safe_float(item.get("precipitationMm"))
        h_cloud = _safe_float(item.get("cloudCoverPct"))
        h_wind = _safe_float(item.get("windSpeedMs"))
        h_cond = _resolve_mesh_condition(
            h_wmo,
            item.get("condition"),
            is_day=h_is_day,
            precipitation_mm=h_precip,
            cloud_cover_pct=h_cloud,
            wind_speed_ms=h_wind,
            temperature_c=h_temp,
        )
        hourly.append(
            {
                "datetime": dt_str,
                "temperature_c": h_temp,
                "apparent_temperature_c": _safe_float(item.get("apparentTemperatureC")),
                "precipitation_mm": h_precip,
                "precipitation_probability_pct": _safe_float(item.get("precipitationProbabilityPct")),
                "wind_speed_ms": h_wind,
                "wind_direction_deg": _safe_float(item.get("windDirectionDeg")),
                "humidity_pct": _safe_float(item.get("humidityPct")),
                "cloud_cover_pct": h_cloud,
                "pressure_hpa": _safe_float(item.get("pressureHpa")),
                "uv_index": _safe_float(item.get("uvIndex")),
                "wmo_code": h_wmo,
                "condition": h_cond,
                "is_day": h_is_day,
                "temperature_spread_c": _safe_float(item.get("temperatureSpreadC")),
            }
        )

    raw_daily = payload.get("daily") if isinstance(payload.get("daily"), list) else []
    daily: list[dict[str, Any]] = []
    for item in raw_daily:
        if len(daily) >= 7:
            break
        if not isinstance(item, dict):
            continue
        dt_str = validate_iso_datetime(item.get("datetime"))
        if not dt_str:
            continue
        d_wmo = _safe_int(item.get("wmoCode"))
        d_precip = _safe_float(item.get("precipitationMm"))
        d_wind = _safe_float(item.get("windSpeedMs"))
        d_tmax = _safe_float(item.get("temperatureMaxC"))
        d_cond = _resolve_mesh_condition(
            d_wmo,
            item.get("condition"),
            is_day=True,
            precipitation_mm=d_precip,
            wind_speed_ms=d_wind,
            temperature_c=d_tmax,
        )
        daily.append(
            {
                "datetime": dt_str,
                "temperature_max_c": d_tmax,
                "temperature_min_c": _safe_float(item.get("temperatureMinC")),
                "precipitation_mm": d_precip,
                "precipitation_probability_pct": _safe_float(item.get("precipitationProbabilityPct")),
                "wind_speed_ms": d_wind,
                "wind_direction_deg": _safe_float(item.get("windDirectionDeg")),
                "uv_index_max": _safe_float(item.get("uvIndexMax")),
                "wmo_code": d_wmo,
                "condition": d_cond,
                "temperature_spread_c": _safe_float(item.get("temperatureSpreadC")),
            }
        )

    return SkysplitWeatherData(
        mode=MODE_MESH,
        updated_at=validate_iso_datetime(payload.get("updatedAt")) or _now_iso_utc(),
        source_device=_safe_str(payload.get("sourceDevice")),
        source_platform=_safe_str(payload.get("sourcePlatform")),
        active_peer=active_peer,
        peer_count=_safe_int(payload.get("peerCount")) or 0,
        accuracy_weighted=_safe_bool(payload.get("accuracyWeighted"), default=False),
        city_id=city_id,
        coord_key=coord_key or "",
        city_name=city_name,
        region=_safe_str(city_obj.get("region")),
        country=_safe_str(city_obj.get("country")),
        latitude=lat,
        longitude=lon,
        timezone=_safe_str(city_obj.get("timezone")),
        current=current,
        rain_approaching=rain_approaching,
        outdoor_window=outdoor_window,
        air_quality=air_quality,
        solar=solar,
        advisories=advisories,
        accuracy=accuracy,
        hourly=hourly,
        daily=daily,
    )


def _extract_open_meteo_hourly(
    model_id: str,
    model_name: str,
    short_name: str,
    payload: dict[str, Any],
) -> dict[str, Any]:
    """Extract aligned epoch -> sample map from an Open-Meteo JSON response."""
    if payload.get("error") is True:
        return {
            "id": model_id,
            "name": model_name,
            "short_name": short_name,
            "samples": {},
        }
    hourly = payload.get("hourly") if isinstance(payload.get("hourly"), dict) else {}
    times = hourly.get("time") if isinstance(hourly.get("time"), list) else []

    def _at(key: str, idx: int) -> Any:
        arr = hourly.get(key)
        if isinstance(arr, list) and idx < len(arr):
            return arr[idx]
        return None

    # Open-Meteo reports hourly precipitation and precipitation_probability over the PRECEDING
    # hour (t - 1h, t], whereas MET Norway `next_1_hours`, Android, and macOS anchor on [t, t + 1h).
    # Pre-index by UTC hour so hour `t` reads precipitation/probability from `t + 3600`.
    precip_by_epoch: dict[int, float | None] = {}
    prob_by_epoch: dict[int, float | None] = {}
    ordered_epochs: list[int] = []
    for idx, raw_t in enumerate(times):
        t_int = _safe_int(raw_t)
        if t_int is None:
            continue
        hour_epoch = (t_int // 3600) * 3600
        ordered_epochs.append(hour_epoch)
        precip_by_epoch[hour_epoch] = _safe_float(_at("precipitation", idx))
        prob_by_epoch[hour_epoch] = _safe_float(_at("precipitation_probability", idx))

    # Detect ECMWF 3-hour pre-spread blocks (equal non-zero values across a 3h block) so light
    # rain like 0.08 mm/h (0.24 mm / 3h >= 0.2 mm) is not misclassified as dry.
    ecmwf_3h_epochs: set[int] = set()
    if model_id == "ecmwf_ifs025":
        shifted_precip = {ep: precip_by_epoch.get(ep + 3600) for ep in ordered_epochs}
        for ep in sorted(shifted_precip.keys()):
            if (ep // 3600) % 3 != 0:
                continue
            p0 = shifted_precip.get(ep)
            p1 = shifted_precip.get(ep + 3600)
            p2 = shifted_precip.get(ep + 7200)
            if (
                p0 is not None
                and p1 is not None
                and p2 is not None
                and p0 > 0.0
                and abs(p0 - p1) <= 1e-6
                and abs(p1 - p2) <= 1e-6
            ):
                ecmwf_3h_epochs.update((ep, ep + 3600, ep + 7200))

    samples: dict[int, dict[str, Any]] = {}
    for idx, raw_t in enumerate(times):
        t_int = _safe_int(raw_t)
        if t_int is None:
            continue
        # Snap to UTC hour boundary.
        hour_epoch = (t_int // 3600) * 3600
        raw_wmo = _safe_int(_at("weather_code", idx))
        wmo_code = raw_wmo if raw_wmo is not None and 0 <= raw_wmo <= 99 else None
        samples[hour_epoch] = {
            "temperature_c": _safe_float(_at("temperature_2m", idx)),
            "apparent_temperature_c": _safe_float(_at("apparent_temperature", idx)),
            "precipitation_mm": precip_by_epoch.get(hour_epoch + 3600),
            "precipitation_probability_pct": prob_by_epoch.get(hour_epoch + 3600),
            "precip_step_hours": 3 if hour_epoch in ecmwf_3h_epochs else 1,
            "cloud_cover_pct": _safe_float(_at("cloud_cover", idx)),
            "humidity_pct": _safe_float(_at("relative_humidity_2m", idx)),
            "wind_speed_ms": _safe_float(_at("wind_speed_10m", idx)),
            "wind_direction_deg": _safe_float(_at("wind_direction_10m", idx)),
            "wind_gust_ms": _safe_float(_at("wind_gusts_10m", idx)),
            "pressure_hpa": _safe_float(_at("pressure_msl", idx)),
            "uv_index": _safe_float(_at("uv_index", idx)),
            "wmo_code": wmo_code,
        }
    return {
        "id": model_id,
        "name": model_name,
        "short_name": short_name,
        "samples": samples,
    }


def _sanitize_temp(value: Any) -> float | None:
    v = _safe_float(value)
    return v if v is not None and -100.0 <= v <= 70.0 else None


def _sanitize_apparent_temp(value: Any) -> float | None:
    v = _safe_float(value)
    return v if v is not None and -120.0 <= v <= 80.0 else None


def _sanitize_nonneg(value: Any, *, max_val: float) -> float | None:
    v = _safe_float(value)
    if v is None or v < -1e-6 or v > max_val:
        return None
    return max(v, 0.0)


def _sanitize_pct(value: Any) -> float | None:
    v = _safe_float(value)
    if v is None or v < -1e-6:
        return None
    return min(max(v, 0.0), 100.0)


def _sanitize_pressure(value: Any) -> float | None:
    v = _safe_float(value)
    return v if v is not None and 800.0 <= v <= 1100.0 else None


def _lerp_optional(a: float | None, b: float | None, frac: float) -> float | None:
    if a is None:
        return None
    if b is None or frac <= 0.0:
        return a
    return a + (b - a) * frac


def _lerp_angle_deg(a: float | None, b: float | None, frac: float) -> float | None:
    if a is None:
        return None
    if b is None or frac <= 0.0:
        return a % 360.0
    delta = ((b - a + 540.0) % 360.0) - 180.0
    return (a + delta * frac) % 360.0


def _extract_met_norway_hourly(payload: dict[str, Any]) -> dict[str, Any]:
    """Extract aligned epoch -> sample map from MET Norway Locationforecast 2.0 JSON."""
    props = payload.get("properties") if isinstance(payload.get("properties"), dict) else {}
    series = props.get("timeseries") if isinstance(props.get("timeseries"), list) else []
    parsed_entries: list[tuple[int, dict[str, Any], float | None, bool]] = []
    for entry in series:
        if not isinstance(entry, dict):
            continue
        raw_time = _safe_str(entry.get("time"))
        if not raw_time:
            continue
        try:
            dt = datetime.fromisoformat(raw_time.replace("Z", "+00:00"))
        except ValueError:
            continue
        hour_epoch = (int(dt.timestamp()) // 3600) * 3600
        data = entry.get("data") if isinstance(entry.get("data"), dict) else {}
        instant = (
            data.get("instant", {}).get("details", {})
            if isinstance(data.get("instant"), dict)
            else {}
        )
        next_1h = data.get("next_1_hours") if isinstance(data.get("next_1_hours"), dict) else {}
        next_6h = data.get("next_6_hours") if isinstance(data.get("next_6_hours"), dict) else {}
        next_12h = data.get("next_12_hours") if isinstance(data.get("next_12_hours"), dict) else {}
        n1_details = next_1h.get("details") if isinstance(next_1h.get("details"), dict) else {}
        n6_details = next_6h.get("details") if isinstance(next_6h.get("details"), dict) else {}
        precip_1h = _safe_float(n1_details.get("precipitation_amount"))
        precip_6h = _safe_float(n6_details.get("precipitation_amount"))
        has_n1 = bool(next_1h) and precip_1h is not None
        precip_prob = _safe_float(n1_details.get("probability_of_precipitation"))
        if precip_prob is None:
            precip_prob = _safe_float(n6_details.get("probability_of_precipitation"))

        symbol_code = (
            (_safe_str(next_1h["summary"].get("symbol_code")) if isinstance(next_1h.get("summary"), dict) else None)
            or (_safe_str(next_6h["summary"].get("symbol_code")) if isinstance(next_6h.get("summary"), dict) else None)
            or (_safe_str(next_12h["summary"].get("symbol_code")) if isinstance(next_12h.get("summary"), dict) else None)
        )

        base_sample = {
            "temperature_c": _safe_float(instant.get("air_temperature")),
            "apparent_temperature_c": None,
            "precipitation_mm": precip_1h,
            "precipitation_probability_pct": precip_prob,
            "precip_step_hours": 1,
            "cloud_cover_pct": _safe_float(instant.get("cloud_area_fraction")),
            "humidity_pct": _safe_float(instant.get("relative_humidity")),
            "wind_speed_ms": _safe_float(instant.get("wind_speed")),
            "wind_direction_deg": _safe_float(instant.get("wind_from_direction")),
            "wind_gust_ms": _safe_float(instant.get("wind_speed_of_gust")),
            "pressure_hpa": _safe_float(instant.get("air_pressure_at_sea_level")),
            "uv_index": _safe_float(instant.get("ultraviolet_index_clear_sky")),
            "wmo_code": metno_symbol_to_wmo(symbol_code),
        }
        parsed_entries.append((hour_epoch, base_sample, precip_6h, has_n1))

    parsed_entries.sort(key=lambda item: item[0])

    samples: dict[int, dict[str, Any]] = {}
    for idx, (hour_epoch, base_sample, precip_6h, has_n1) in enumerate(parsed_entries):
        next_entry = parsed_entries[idx + 1] if idx + 1 < len(parsed_entries) else None
        gap_hours = (next_entry[0] - hour_epoch) // 3600 if next_entry is not None else 6
        if not has_n1 and precip_6h is not None and 2 <= gap_hours <= 6:
            step = gap_hours
            # The amount is for six hours, also when the next entry comes sooner.
            hourly_precip = precip_6h / 6.0
            next_sample = next_entry[1] if next_entry is not None else None
            for k in range(step):
                ep = hour_epoch + k * 3600
                if ep in samples and k > 0:
                    continue
                frac = k / float(step) if next_sample is not None else 0.0
                samples[ep] = {
                    "temperature_c": _lerp_optional(
                        base_sample["temperature_c"],
                        next_sample["temperature_c"] if next_sample else None,
                        frac,
                    ),
                    "apparent_temperature_c": None,
                    "precipitation_mm": hourly_precip,
                    "precipitation_probability_pct": base_sample["precipitation_probability_pct"],
                    "precip_step_hours": 6,
                    "cloud_cover_pct": _lerp_optional(
                        base_sample["cloud_cover_pct"],
                        next_sample["cloud_cover_pct"] if next_sample else None,
                        frac,
                    ),
                    "humidity_pct": _lerp_optional(
                        base_sample["humidity_pct"],
                        next_sample["humidity_pct"] if next_sample else None,
                        frac,
                    ),
                    "wind_speed_ms": _lerp_optional(
                        base_sample["wind_speed_ms"],
                        next_sample["wind_speed_ms"] if next_sample else None,
                        frac,
                    ),
                    "wind_direction_deg": _lerp_angle_deg(
                        base_sample["wind_direction_deg"],
                        next_sample["wind_direction_deg"] if next_sample else None,
                        frac,
                    ),
                    "wind_gust_ms": _lerp_optional(
                        base_sample["wind_gust_ms"],
                        next_sample["wind_gust_ms"] if next_sample else None,
                        frac,
                    ),
                    "pressure_hpa": _lerp_optional(
                        base_sample["pressure_hpa"],
                        next_sample["pressure_hpa"] if next_sample else None,
                        frac,
                    ),
                    "uv_index": _lerp_optional(
                        base_sample["uv_index"],
                        next_sample["uv_index"] if next_sample else None,
                        frac,
                    ),
                    "wmo_code": base_sample["wmo_code"],
                }
        else:
            if not has_n1 and precip_6h is not None:
                base_sample["precipitation_mm"] = precip_6h / 6.0
                base_sample["precip_step_hours"] = 6
            samples[hour_epoch] = base_sample

    return {
        "id": MET_NORWAY_MODEL[0],
        "name": MET_NORWAY_MODEL[1],
        "short_name": MET_NORWAY_MODEL[2],
        "samples": samples,
    }


def _extract_air_quality(payload: dict[str, Any] | None, target_epoch: int) -> AirQualityData | None:
    """Extract nearest-hour Air Quality data from Open-Meteo Air Quality JSON."""
    if not isinstance(payload, dict):
        return None
    hourly = payload.get("hourly") if isinstance(payload.get("hourly"), dict) else {}
    times = hourly.get("time") if isinstance(hourly.get("time"), list) else []
    if not times:
        return None

    best_idx = None
    best_delta = float("inf")
    for idx, raw_t in enumerate(times):
        t_int = _safe_int(raw_t)
        if t_int is None:
            continue
        delta = abs(t_int - target_epoch)
        if delta < best_delta:
            best_delta = delta
            best_idx = idx
    if best_idx is None or best_delta > 7200:
        return None

    def _at(key: str) -> Any:
        arr = hourly.get(key)
        if isinstance(arr, list) and best_idx < len(arr):
            return arr[best_idx]
        return None

    eaqi = _safe_int(_at("european_aqi"))
    pm25 = _safe_float(_at("pm2_5"))
    pm10 = _safe_float(_at("pm10"))
    o3 = _safe_float(_at("ozone"))
    no2 = _safe_float(_at("nitrogen_dioxide"))
    if eaqi is None and pm25 is None and pm10 is None:
        return None
    return AirQualityData(
        eaqi=eaqi,
        category=eaqi_category(eaqi),
        pm25=round(pm25, 1) if pm25 is not None else None,
        pm10=round(pm10, 1) if pm10 is not None else None,
        o3=round(o3, 1) if o3 is not None else None,
        no2=round(no2, 1) if no2 is not None else None,
    )


_SOLAR_DAYLIGHT_HORIZON_DEG = -0.833
_WET_THRESHOLD_MM = 0.2


def _solar_elevation_deg(epoch: float, latitude: float, longitude: float) -> float:
    """Solar elevation angle in degrees (NOAA/USNO formula matching Swift/Kotlin Solar engine)."""
    if not (math.isfinite(epoch) and math.isfinite(latitude) and math.isfinite(longitude)):
        return 0.0
    clamped_lat = min(max(latitude, -90.0), 90.0)
    rad = math.pi / 180.0
    days = epoch / 86400.0 - 10957.5
    mean_lon = (280.460 + 0.9856474 * days) % 360.0
    mean_anom = ((357.528 + 0.9856003 * days) % 360.0) * rad
    eclip_lon = (mean_lon + 1.915 * math.sin(mean_anom) + 0.020 * math.sin(2.0 * mean_anom)) * rad
    obliquity = (23.439 - 0.0000004 * days) * rad
    right_asc = math.atan2(math.cos(obliquity) * math.sin(eclip_lon), math.cos(eclip_lon))
    sin_decl = min(max(math.sin(obliquity) * math.sin(eclip_lon), -1.0), 1.0)
    decl = math.asin(sin_decl)
    sidereal_hours = (18.697374558 + 24.06570982441908 * days) % 24.0
    hour_angle = sidereal_hours * 15.0 * rad + longitude * rad - right_asc
    phi = clamped_lat * rad
    sin_elev = min(
        max(
            math.sin(phi) * math.sin(decl) + math.cos(phi) * math.cos(decl) * math.cos(hour_angle),
            -1.0,
        ),
        1.0,
    )
    return math.asin(sin_elev) / rad


def _is_daylight(epoch: int, latitude: float, longitude: float) -> bool:
    """True when the sun is above the refraction-adjusted horizon at the midpoint of the hour."""
    return _solar_elevation_deg(float(epoch) + 1800.0, latitude, longitude) > _SOLAR_DAYLIGHT_HORIZON_DEG


def _is_daylight_estimate(epoch: int, longitude: float, latitude: float = 0.0) -> bool:
    """Astronomical daylight check matching Swift/Kotlin Solar (kept for backwards compatibility)."""
    return _is_daylight(epoch, latitude, longitude)


def _sample_is_wet(sample: dict[str, Any], precip_mm: float) -> bool:
    step_hours = sample.get("precip_step_hours")
    if isinstance(step_hours, int) and step_hours > 1:
        return precip_mm * float(step_hours) >= _WET_THRESHOLD_MM - 1e-6
    return precip_mm >= _WET_THRESHOLD_MM - 1e-6


def _rain_intensity_tier_label(peak_mm_h: float) -> str:
    if peak_mm_h >= 7.5:
        return "Heavy"
    if peak_mm_h >= 2.5:
        return "Moderate"
    return "Light"


def _local_timezone_for_city(longitude: float, tz_offset_seconds: int | None = None) -> timezone:
    if tz_offset_seconds is not None and -12 * 3600 <= tz_offset_seconds <= 14 * 3600:
        return timezone(timedelta(seconds=int(tz_offset_seconds)))
    if not math.isfinite(longitude):
        return timezone.utc
    offset_hours = max(-12, min(14, int(round(longitude / 15.0))))
    return timezone(timedelta(hours=offset_hours))


def _choose_wmo_code(codes: Sequence[int]) -> int | None:
    if not codes:
        return None
    counts = Counter(codes)
    # Break ties in favor of higher-severity WMO code (higher numeric value).
    return max(counts.keys(), key=lambda c: (counts[c], c))


def compute_standalone_consensus(
    *,
    city_name: str,
    latitude: float,
    longitude: float,
    model_series: Sequence[dict[str, Any]],
    air_quality_payload: dict[str, Any] | None = None,
    now_epoch: int | None = None,
    tz_offset_seconds: int | None = None,
) -> SkysplitWeatherData:
    """Compute multi-model median consensus, spread, agreement, 48h hourly & 7d daily forecasts."""
    active_series = [m for m in model_series if m.get("samples")]
    if not active_series:
        raise SkysplitConnectionError("No weather model returned valid hourly samples")

    if now_epoch is None:
        now_epoch = int(datetime.now(tz=timezone.utc).timestamp())
    base_hour = (now_epoch // 3600) * 3600

    # Collect all future hourly epochs up to 7 days (168h) for daily aggregation.
    all_epochs = sorted(
        {
            ep
            for m in active_series
            for ep in m["samples"].keys()
            if base_hour <= ep < base_hour + 168 * 3600
        }
    )
    if not all_epochs:
        # Fallback to available timestamps if fixture timestamps differ from wall clock.
        all_epochs = sorted({ep for m in active_series for ep in m["samples"].keys()})
        base_hour = all_epochs[0]

    def _aggregate_hour(hour_epoch: int) -> dict[str, Any]:
        temps: list[float] = []
        apparents: list[float] = []
        precips: list[float] = []
        precip_probs: list[float] = []
        clouds: list[float] = []
        humidities: list[float] = []
        winds: list[float] = []
        wind_dirs: list[float] = []
        gusts: list[float] = []
        pressures: list[float] = []
        uvs: list[float] = []
        wmos: list[int] = []
        per_model: list[dict[str, Any]] = []
        rainy_count = 0
        rain_reporting = 0

        for m in active_series:
            sample = m["samples"].get(hour_epoch)
            if not sample:
                continue
            t = _sanitize_temp(sample.get("temperature_c"))
            if t is not None:
                temps.append(t)
            app_t = _sanitize_apparent_temp(sample.get("apparent_temperature_c"))
            if app_t is not None:
                apparents.append(app_t)
            p = _sanitize_nonneg(sample.get("precipitation_mm"), max_val=1000.0)
            if p is not None:
                precips.append(p)
                rain_reporting += 1
                if _sample_is_wet(sample, p):
                    rainy_count += 1
            pp = _sanitize_pct(sample.get("precipitation_probability_pct"))
            if pp is not None:
                precip_probs.append(pp)
            cc = _sanitize_pct(sample.get("cloud_cover_pct"))
            if cc is not None:
                clouds.append(cc)
            rh = _sanitize_pct(sample.get("humidity_pct"))
            if rh is not None:
                humidities.append(rh)
            ws = _sanitize_nonneg(sample.get("wind_speed_ms"), max_val=150.0)
            if ws is not None:
                winds.append(ws)
            wd = _safe_float(sample.get("wind_direction_deg"))
            if wd is not None:
                wind_dirs.append(wd)
            wg = _sanitize_nonneg(sample.get("wind_gust_ms"), max_val=150.0)
            if wg is not None:
                gusts.append(wg)
            pr = _sanitize_pressure(sample.get("pressure_hpa"))
            if pr is not None:
                pressures.append(pr)
            uv = _sanitize_nonneg(sample.get("uv_index"), max_val=30.0)
            if uv is not None:
                uvs.append(uv)
            if sample.get("wmo_code") is not None:
                wmos.append(sample["wmo_code"])

            per_model.append(
                {
                    "id": m["id"],
                    "name": m["name"],
                    "short_name": m["short_name"],
                    "temperature_c": round(t, 1) if t is not None else None,
                    "wind_speed_ms": round(ws, 1) if ws is not None else None,
                    "precipitation_mm": round(p, 2) if p is not None else None,
                    "cloud_cover_pct": round(cc, 0) if cc is not None else None,
                    "wmo_code": sample.get("wmo_code"),
                    "weight": None,
                }
            )

        temp_med = _median_or_none(temps, 1)
        temp_spread = round(max(temps) - min(temps), 2) if len(temps) >= 2 else None
        precip_med = _median_or_none(precips, 2)
        cloud_med = _median_or_none(clouds, 0)
        wind_med = _median_or_none(winds, 1)
        wmo = _choose_wmo_code(wmos)
        is_day = _is_daylight(hour_epoch, latitude, longitude)
        uv_med = _median_or_none(uvs, 1)
        if not is_day and uv_med is not None:
            uv_med = 0.0
        condition = derive_ha_condition(
            wmo,
            is_day=is_day,
            precipitation_mm=precip_med,
            cloud_cover_pct=cloud_med,
            wind_speed_ms=wind_med,
            temperature_c=temp_med,
        )

        # Agreement tier aligns with Android & macOS ConsensusEngine (<=3°C High, <=6°C Medium, >6°C Low).
        rain_agreement = (
            max(rainy_count, rain_reporting - rainy_count) / rain_reporting
            if rain_reporting > 0
            else 1.0
        )
        if temp_spread is None:
            if rain_reporting >= 2:
                if rain_agreement >= 0.8:
                    agreement = AGREEMENT_HIGH
                elif rain_agreement >= 0.6:
                    agreement = AGREEMENT_MEDIUM
                else:
                    agreement = AGREEMENT_LOW
            else:
                agreement = None
        else:
            if temp_spread <= 3.0 and rain_agreement >= 0.8:
                agreement = AGREEMENT_HIGH
            elif temp_spread <= 6.0 and rain_agreement >= 0.6:
                agreement = AGREEMENT_MEDIUM
            else:
                agreement = AGREEMENT_LOW

        return {
            "epoch": hour_epoch,
            "datetime": _iso_utc(hour_epoch),
            "temperature_c": temp_med,
            "apparent_temperature_c": _median_or_none(apparents, 1),
            "precipitation_mm": precip_med,
            "precipitation_probability_pct": _median_or_none(precip_probs, 0),
            "wind_speed_ms": wind_med,
            "wind_direction_deg": _circular_mean_deg(wind_dirs),
            "wind_gust_ms": _median_or_none(gusts, 1),
            "humidity_pct": _median_or_none(humidities, 0),
            "cloud_cover_pct": cloud_med,
            "pressure_hpa": _median_or_none(pressures, 1),
            "uv_index": uv_med,
            "wmo_code": wmo,
            "condition": condition,
            "is_day": is_day,
            "temperature_spread_c": temp_spread,
            "agreement": agreement,
            "rainy_count": rainy_count,
            "rain_reporting": rain_reporting,
            "per_model": per_model,
        }

    aggregated = [_aggregate_hour(ep) for ep in all_epochs]
    aggregated_by_epoch = {h["epoch"]: h for h in aggregated}
    current_agg = aggregated[0]
    local_tz = _local_timezone_for_city(longitude, tz_offset_seconds)

    # Pressure 3h trend: forward p(+3h) - p(0) matching Android & macOS HA servers; fall back to trailing 3h if missing.
    pressure_trend_3h: float | None = None
    if current_agg["pressure_hpa"] is not None:
        future_3h = aggregated_by_epoch.get(current_agg["epoch"] + 3 * 3600)
        if future_3h is not None and future_3h["pressure_hpa"] is not None:
            pressure_trend_3h = round(future_3h["pressure_hpa"] - current_agg["pressure_hpa"], 1)
        else:
            past_3h_pressures = [
                p
                for m in active_series
                if (current_agg["epoch"] - 3 * 3600) in m["samples"]
                and (p := _sanitize_pressure(m["samples"][current_agg["epoch"] - 3 * 3600].get("pressure_hpa")))
                is not None
            ]
            if past_3h_pressures:
                pressure_trend_3h = round(current_agg["pressure_hpa"] - float(median(past_3h_pressures)), 1)

    # Peak UV today (same local calendar day as current hour).
    today_date = datetime.fromtimestamp(current_agg["epoch"], tz=local_tz).strftime("%Y-%m-%d")
    today_uvs = [
        h["uv_index"]
        for h in aggregated[:24]
        if datetime.fromtimestamp(h["epoch"], tz=local_tz).strftime("%Y-%m-%d") == today_date
        and h["uv_index"] is not None
    ]
    uv_peak_today = max(today_uvs) if today_uvs else current_agg["uv_index"]

    # Rain approaching over next 2 hours (shared contract with macOS & Android HA servers):
    # - Suppressed when already raining now (majority of reporting models wet at current hour).
    # - Fires for the first upcoming hour in (now, now + 2h] where majority of models are wet (>= 0.2 mm).
    current_slot = next(
        (h for h in aggregated if h["epoch"] <= now_epoch < h["epoch"] + 3600),
        current_agg,
    )
    raining_now = (
        current_slot["rain_reporting"] > 0
        and current_slot["rainy_count"] * 2 >= current_slot["rain_reporting"]
    )
    rain_is_approaching = False
    minutes_until_rain: int | None = None
    rainy_models = 0
    total_rain_models = current_slot["rain_reporting"]
    rain_summary: str | None = None
    if not raining_now:
        for idx, h in enumerate(aggregated):
            delta = h["epoch"] - now_epoch
            if delta <= 0:
                continue
            if delta > 2 * 3600:
                break
            if h["rain_reporting"] > 0 and h["rainy_count"] * 2 >= h["rain_reporting"]:
                rain_is_approaching = True
                minutes_until_rain = max(0, int(round(delta / 60.0)))
                rainy_models = h["rainy_count"]
                total_rain_models = h["rain_reporting"]
                next_precip = aggregated[idx + 1]["precipitation_mm"] if idx + 1 < len(aggregated) else None
                peak_rate = max(h["precipitation_mm"] or 0.0, next_precip or 0.0)
                tier = _rain_intensity_tier_label(peak_rate)
                if minutes_until_rain <= 5:
                    rain_summary = f"{tier} rain starting now"
                else:
                    rain_summary = f"{tier} rain in ~{minutes_until_rain} min"
                break

    if not rain_is_approaching:
        # Count distinct models seeing wet conditions in the next 2 hours for context.
        next_2_epochs = [current_slot["epoch"] + i * 3600 for i in range(3)]
        outlook_rainy = 0
        outlook_total = 0
        for m in active_series:
            saw_field = False
            saw_wet = False
            for ep in next_2_epochs:
                sample = m["samples"].get(ep)
                if not sample:
                    continue
                p_val = _sanitize_nonneg(sample.get("precipitation_mm"), max_val=1000.0)
                if p_val is not None:
                    saw_field = True
                    if _sample_is_wet(sample, p_val):
                        saw_wet = True
            if saw_field:
                outlook_total += 1
                if saw_wet:
                    outlook_rainy += 1
        rainy_models = outlook_rainy
        total_rain_models = outlook_total
        rain_summary = None

    rain_approaching = RainApproaching(
        approaching=rain_is_approaching,
        minutes_until_rain=minutes_until_rain,
        rainy_models=rainy_models,
        total_models=total_rain_models,
        summary=rain_summary,
    )

    # Best 3-hour outdoor window in next 18 hours.
    outdoor_window: OutdoorWindow | None = None
    window_candidates = aggregated[:18]
    if len(window_candidates) >= 3:
        best_score = -1.0
        best_slice: list[dict[str, Any]] | None = None
        for idx in range(len(window_candidates) - 2):
            chunk = window_candidates[idx : idx + 3]
            score = 100.0
            for pt in chunk:
                precip = pt["precipitation_mm"] or 0.0
                wind = pt["wind_speed_ms"] or 0.0
                clouds = pt["cloud_cover_pct"] if pt["cloud_cover_pct"] is not None else 50.0
                temp = pt["temperature_c"] if pt["temperature_c"] is not None else 18.0
                if precip >= 0.1:
                    score -= min(45.0, 20.0 + precip * 10.0)
                if wind > 6.0:
                    score -= min(25.0, (wind - 6.0) * 3.0)
                score -= clouds * 0.12
                score -= min(20.0, abs(temp - 20.0) * 0.8)
                if not pt["is_day"]:
                    score -= 15.0
            avg_score = max(0.0, min(100.0, score))
            if avg_score > best_score:
                best_score = avg_score
                best_slice = chunk
        if best_slice:
            start_iso = best_slice[0]["datetime"]
            end_iso = _iso_utc(best_slice[-1]["epoch"] + 3600)
            outdoor_window = OutdoorWindow(
                summary=f"{start_iso[11:16]}–{end_iso[11:16]} UTC",
                start_time=start_iso,
                end_time=end_iso,
                score=int(round(best_score)),
            )

    # Threshold-based severe weather advisories for standalone mode.
    advisories: list[dict[str, Any]] = []
    if current_agg["wind_gust_ms"] is not None and current_agg["wind_gust_ms"] >= 20.0:
        advisories.append(
            {
                "id": "standalone-wind",
                "title": "Strong wind gusts",
                "severity": "severe" if current_agg["wind_gust_ms"] >= 25.0 else "moderate",
                "category": "wind",
                "summary": f"Consensus gusts near {current_agg['wind_gust_ms']:.1f} m/s",
            }
        )
    if current_agg["precipitation_mm"] is not None and current_agg["precipitation_mm"] >= 10.0:
        advisories.append(
            {
                "id": "standalone-rain",
                "title": "Heavy precipitation",
                "severity": "severe",
                "category": "rain",
                "summary": f"Consensus rainfall near {current_agg['precipitation_mm']:.1f} mm/h",
            }
        )
    if current_agg["wmo_code"] in (95, 96, 99):
        advisories.append(
            {
                "id": "standalone-thunderstorm",
                "title": "Thunderstorm risk",
                "severity": "severe",
                "category": "thunderstorm",
                "summary": "Multi-model consensus indicates thunderstorm activity",
            }
        )
    if current_agg["temperature_c"] is not None and current_agg["temperature_c"] >= 38.0:
        advisories.append(
            {
                "id": "standalone-heat",
                "title": "Extreme heat",
                "severity": "severe",
                "category": "heat",
                "summary": f"Consensus temperature {current_agg['temperature_c']:.1f} °C",
            }
        )
    elif current_agg["temperature_c"] is not None and current_agg["temperature_c"] <= -10.0:
        advisories.append(
            {
                "id": "standalone-cold",
                "title": "Extreme cold",
                "severity": "moderate",
                "category": "cold",
                "summary": f"Consensus temperature {current_agg['temperature_c']:.1f} °C",
            }
        )

    # 48h hourly list.
    hourly = [
        {
            "datetime": h["datetime"],
            "temperature_c": h["temperature_c"],
            "apparent_temperature_c": h["apparent_temperature_c"],
            "precipitation_mm": h["precipitation_mm"],
            "precipitation_probability_pct": h["precipitation_probability_pct"],
            "wind_speed_ms": h["wind_speed_ms"],
            "wind_direction_deg": h["wind_direction_deg"],
            "humidity_pct": h["humidity_pct"],
            "cloud_cover_pct": h["cloud_cover_pct"],
            "pressure_hpa": h["pressure_hpa"],
            "uv_index": h["uv_index"],
            "wmo_code": h["wmo_code"],
            "condition": h["condition"],
            "is_day": h["is_day"],
            "temperature_spread_c": h["temperature_spread_c"],
        }
        for h in aggregated[:48]
    ]

    # 7d daily aggregation grouped by city local calendar day.
    by_day: dict[str, list[dict[str, Any]]] = {}
    for h in aggregated:
        day_key = datetime.fromtimestamp(h["epoch"], tz=local_tz).strftime("%Y-%m-%d")
        by_day.setdefault(day_key, []).append(h)

    daily: list[dict[str, Any]] = []
    for day_key in sorted(by_day.keys())[:7]:
        pts = by_day[day_key]
        d_temps = [p["temperature_c"] for p in pts if p["temperature_c"] is not None]
        d_precips = [p["precipitation_mm"] for p in pts if p["precipitation_mm"] is not None]
        d_probs = [
            p["precipitation_probability_pct"]
            for p in pts
            if p["precipitation_probability_pct"] is not None
        ]
        d_winds = [p["wind_speed_ms"] for p in pts if p["wind_speed_ms"] is not None]
        d_dirs = [p["wind_direction_deg"] for p in pts if p["wind_direction_deg"] is not None]
        d_uvs = [p["uv_index"] for p in pts if p["uv_index"] is not None]
        d_spreads = [p["temperature_spread_c"] for p in pts if p["temperature_spread_c"] is not None]
        day_wmos = [p["wmo_code"] for p in pts if p["wmo_code"] is not None and p["is_day"]]
        if not day_wmos:
            day_wmos = [p["wmo_code"] for p in pts if p["wmo_code"] is not None]
        d_wmo = _choose_wmo_code(day_wmos)
        d_tmax = round(max(d_temps), 1) if d_temps else None
        d_tmin = round(min(d_temps), 1) if d_temps else None
        d_precip_sum = round(sum(d_precips), 2) if d_precips else None
        d_wind_max = round(max(d_winds), 1) if d_winds else None
        d_cond = derive_ha_condition(
            d_wmo,
            is_day=True,
            precipitation_mm=d_precip_sum,
            wind_speed_ms=d_wind_max,
            temperature_c=d_tmax,
        )
        daily.append(
            {
                "datetime": f"{day_key}T00:00:00Z",
                "temperature_max_c": d_tmax,
                "temperature_min_c": d_tmin,
                "precipitation_mm": d_precip_sum,
                "precipitation_probability_pct": round(max(d_probs), 0) if d_probs else None,
                "wind_speed_ms": d_wind_max,
                "wind_direction_deg": _circular_mean_deg(d_dirs),
                "uv_index_max": round(max(d_uvs), 1) if d_uvs else None,
                "wmo_code": d_wmo,
                "condition": d_cond,
                "temperature_spread_c": round(sum(d_spreads) / len(d_spreads), 2)
                if d_spreads
                else None,
            }
        )

    coord_key = canonical_coord_key(latitude, longitude)
    current = CurrentWeather(
        temperature_c=current_agg["temperature_c"],
        apparent_temperature_c=current_agg["apparent_temperature_c"],
        humidity_pct=current_agg["humidity_pct"],
        wind_speed_ms=current_agg["wind_speed_ms"],
        wind_direction_deg=current_agg["wind_direction_deg"],
        wind_gust_ms=current_agg["wind_gust_ms"],
        pressure_hpa=current_agg["pressure_hpa"],
        pressure_trend_3h_hpa=pressure_trend_3h,
        cloud_cover_pct=current_agg["cloud_cover_pct"],
        precipitation_mm=current_agg["precipitation_mm"],
        precipitation_probability_pct=current_agg["precipitation_probability_pct"],
        uv_index=current_agg["uv_index"],
        uv_peak_today=uv_peak_today,
        wmo_code=current_agg["wmo_code"],
        condition=current_agg["condition"],
        is_day=current_agg["is_day"],
        temperature_spread_c=current_agg["temperature_spread_c"],
        agreement=current_agg["agreement"],
        active_model_count=len(current_agg["per_model"]),
        models=current_agg["per_model"],
    )

    return SkysplitWeatherData(
        mode=MODE_STANDALONE,
        updated_at=_iso_utc(now_epoch),
        source_device="Home Assistant (Standalone)",
        source_platform="standalone",
        active_peer=None,
        peer_count=0,
        accuracy_weighted=False,
        city_id=coord_key,
        coord_key=coord_key,
        city_name=city_name,
        latitude=round(float(latitude), 4),
        longitude=round(float(longitude), 4),
        timezone="UTC",
        current=current,
        rain_approaching=rain_approaching,
        outdoor_window=outdoor_window,
        air_quality=_extract_air_quality(air_quality_payload, base_hour),
        advisories=advisories,
        accuracy=None,
        hourly=hourly,
        daily=daily,
    )


class SkysplitApiClient:
    """Async client supporting Skysplit Tailscale Mesh failover and Standalone Direct mode."""

    def __init__(
        self,
        session: aiohttp.ClientSession,
        *,
        timeout: int = DEFAULT_TIMEOUT_SECONDS,
    ) -> None:
        self._session = session
        self._timeout = aiohttp.ClientTimeout(total=timeout)

    async def _get_json(
        self,
        url: str,
        *,
        headers: dict[str, str] | None = None,
    ) -> tuple[int, Any]:
        req_headers = {"Accept": "application/json", "User-Agent": USER_AGENT}
        if headers:
            req_headers.update(headers)
        try:
            async with self._session.get(
                url,
                headers=req_headers,
                timeout=self._timeout,
                allow_redirects=False,
            ) as resp:
                status = resp.status
                if status == 404:
                    return status, None
                if status >= 400:
                    raise SkysplitConnectionError(f"HTTP {status} from upstream")
                if status != 200:
                    raise SkysplitConnectionError(f"Unexpected HTTP {status} from upstream")

                resp_headers = getattr(resp, "headers", None)
                if resp_headers:
                    raw_len = resp_headers.get("Content-Length") or resp_headers.get("content-length")
                    if raw_len is not None:
                        try:
                            if int(raw_len) > MAX_RESPONSE_BYTES:
                                raise SkysplitConnectionError("Response body exceeds 2 MB cap")
                        except (TypeError, ValueError):
                            pass

                content = getattr(resp, "content", None)
                if content is not None and hasattr(content, "iter_chunked"):
                    buf = bytearray()
                    async for chunk in content.iter_chunked(65536):
                        if not isinstance(chunk, (bytes, bytearray)):
                            raise SkysplitConnectionError("Invalid response body stream")
                        buf.extend(chunk)
                        if len(buf) > MAX_RESPONSE_BYTES:
                            raise SkysplitConnectionError("Response body exceeds 2 MB cap")
                    data = _loads_strict_json(buf)
                elif hasattr(resp, "read"):
                    raw_bytes = await resp.read()
                    if not isinstance(raw_bytes, (bytes, bytearray)):
                        raise SkysplitConnectionError("Invalid response body bytes")
                    if len(raw_bytes) > MAX_RESPONSE_BYTES:
                        raise SkysplitConnectionError("Response body exceeds 2 MB cap")
                    data = _loads_strict_json(raw_bytes)
                else:
                    data = await resp.json(content_type=None)
                    if _contains_non_finite(data):
                        raise SkysplitConnectionError("Response contains non-finite JSON numbers")

                return status, data
        except SkysplitApiError:
            raise
        except (aiohttp.ClientError, asyncio.TimeoutError, TimeoutError, ValueError) as err:
            raise SkysplitConnectionError(f"Request failed: {type(err).__name__}") from err

    @staticmethod
    def _ordered_peers(peers: Iterable[str], preferred_peer: str | None = None) -> list[str]:
        normalized = parse_peer_urls(list(peers))
        if preferred_peer and preferred_peer in normalized:
            return [preferred_peer, *[p for p in normalized if p != preferred_peer]]
        return normalized

    async def async_check_health(
        self,
        peers: Sequence[str],
        *,
        preferred_peer: str | None = None,
    ) -> tuple[str, dict[str, Any]]:
        """Check `/api/v1/health` across peers with automatic failover."""
        ordered = self._ordered_peers(peers, preferred_peer)
        last_err: Exception | None = None
        for idx, peer in enumerate(ordered):
            try:
                status, data = await self._get_json(f"{peer}/api/v1/health")
                if status == 200 and isinstance(data, dict) and data.get("status") == "ok":
                    return peer, data
                last_err = SkysplitConnectionError("Peer health check returned unexpected status")
            except SkysplitApiError as err:
                _LOGGER.debug("Skysplit peer #%d health check failed: %s", idx + 1, err)
                last_err = err
        raise SkysplitConnectionError("All configured Skysplit peers failed health check") from last_err

    async def async_get_cities(
        self,
        peers: Sequence[str],
        *,
        preferred_peer: str | None = None,
    ) -> tuple[str, list[dict[str, Any]], str | None]:
        """Fetch `/api/v1/cities` across peers with automatic failover."""
        ordered = self._ordered_peers(peers, preferred_peer)
        last_err: Exception | None = None
        for idx, peer in enumerate(ordered):
            try:
                status, data = await self._get_json(f"{peer}/api/v1/cities")
                if status == 200 and isinstance(data, dict) and isinstance(data.get("cities"), list):
                    cities: list[dict[str, Any]] = []
                    for item in data["cities"]:
                        if not isinstance(item, dict):
                            continue
                        name = _safe_str(item.get("name"))
                        if not name:
                            continue
                        cid = _safe_str(item.get("id")) or _safe_str(item.get("coordKey")) or name
                        cities.append(
                            {
                                "id": cid,
                                "coord_key": _safe_str(item.get("coordKey")) or "",
                                "name": name,
                                "region": _safe_str(item.get("region")),
                                "country": _safe_str(item.get("country")),
                                "latitude": _safe_float(item.get("latitude")),
                                "longitude": _safe_float(item.get("longitude")),
                                "timezone": _safe_str(item.get("timezone")),
                                "is_active": _safe_bool(item.get("isActive"), default=False),
                            }
                        )
                    return peer, cities, _safe_str(data.get("activeCityId"))
                last_err = SkysplitConnectionError("Peer returned invalid /api/v1/cities payload")
            except SkysplitApiError as err:
                _LOGGER.debug("Skysplit peer #%d /cities failed: %s", idx + 1, err)
                last_err = err
        raise SkysplitConnectionError("All configured Skysplit peers failed /cities") from last_err

    async def async_get_accuracy_mesh(
        self,
        peers: Sequence[str],
        *,
        city: str | None = None,
        preferred_peer: str | None = None,
    ) -> tuple[str, dict[str, Any]]:
        """Fetch `/api/v1/accuracy` across peers with automatic failover."""
        ordered = self._ordered_peers(peers, preferred_peer)
        query = f"?city={quote(city, safe='')}" if city else ""
        last_err: Exception | None = None
        for idx, peer in enumerate(ordered):
            try:
                status, data = await self._get_json(f"{peer}/api/v1/accuracy{query}")
                if status == 200 and isinstance(data, dict):
                    return peer, data
                last_err = SkysplitConnectionError("Peer returned invalid /api/v1/accuracy payload")
            except SkysplitApiError as err:
                _LOGGER.debug("Skysplit peer #%d /accuracy failed: %s", idx + 1, err)
                last_err = err
        raise SkysplitConnectionError("All configured Skysplit peers failed /accuracy") from last_err

    async def async_get_weather_mesh(
        self,
        peers: Sequence[str],
        *,
        city: str | None = None,
        preferred_peer: str | None = None,
    ) -> SkysplitWeatherData:
        """Fetch `/api/v1/weather` from Tailscale/local peers with automatic failover."""
        ordered = self._ordered_peers(peers, preferred_peer)
        query = f"?city={quote(city, safe='')}" if city else ""
        not_found_count = 0
        last_err: Exception | None = None

        for idx, peer in enumerate(ordered):
            try:
                status, data = await self._get_json(f"{peer}/api/v1/weather{query}")
                if status == 404:
                    not_found_count += 1
                    continue
                if status == 200 and isinstance(data, dict):
                    accuracy_override: dict[str, Any] | None = None
                    if not isinstance(data.get("accuracy"), dict):
                        try:
                            acc_status, acc_data = await self._get_json(
                                f"{peer}/api/v1/accuracy{query}"
                            )
                            if acc_status == 200 and isinstance(acc_data, dict):
                                cities_acc = acc_data.get("cities")
                                if isinstance(cities_acc, list) and cities_acc:
                                    city_obj = data.get("city") if isinstance(data.get("city"), dict) else {}
                                    target_ck = normalize_coord_key(
                                        city_obj.get("coordKey"),
                                        latitude=city_obj.get("latitude"),
                                        longitude=city_obj.get("longitude"),
                                    )
                                    target_name = (_safe_str(city_obj.get("name")) or "").casefold()
                                    matched_city: dict[str, Any] | None = None
                                    for item in cities_acc:
                                        if not isinstance(item, dict):
                                            continue
                                        item_ck = normalize_coord_key(item.get("coordKey"))
                                        item_name = (_safe_str(item.get("cityName")) or "").casefold()
                                        if target_ck and item_ck == target_ck:
                                            matched_city = item
                                            break
                                        if target_name and item_name == target_name:
                                            matched_city = item
                                    if matched_city is None and len(cities_acc) == 1 and isinstance(cities_acc[0], dict):
                                        matched_city = cities_acc[0]
                                    if matched_city is not None:
                                        accuracy_override = {
                                            "meshActive": acc_data.get("meshActive", False),
                                            **matched_city,
                                        }
                        except SkysplitApiError:
                            pass
                    return parse_mesh_weather_payload(
                        data,
                        active_peer=peer,
                        accuracy_override=accuracy_override,
                    )
                last_err = SkysplitConnectionError("Peer returned invalid /api/v1/weather payload")
            except SkysplitApiError as err:
                _LOGGER.debug("Skysplit peer #%d /weather failed: %s", idx + 1, err)
                last_err = err

        if not_found_count > 0 and not_found_count == len(ordered):
            raise SkysplitCityNotFoundError(f"City '{city}' not found on any configured peer")
        raise SkysplitConnectionError("All configured Skysplit peers failed /weather") from last_err

    async def async_get_weather_standalone(
        self,
        *,
        city_name: str,
        latitude: float,
        longitude: float,
    ) -> SkysplitWeatherData:
        """Fetch multi-model forecasts directly from Open-Meteo + MET Norway + Open-Meteo AQ."""
        if isinstance(latitude, bool) or isinstance(longitude, bool):
            raise ValueError("Invalid boolean coordinates")
        lat_val = float(latitude)
        lon_val = float(longitude)
        if not (
            math.isfinite(lat_val)
            and math.isfinite(lon_val)
            and -90.0 <= lat_val <= 90.0
            and -180.0 <= lon_val <= 180.0
        ):
            raise ValueError("Coordinates out of valid bounds")
        lat_str = f"{round(lat_val, 4):.4f}"
        lon_str = f"{round(lon_val, 4):.4f}"

        async def _fetch_om_model(model_id: str, model_name: str, short_name: str) -> dict[str, Any]:
            url = (
                f"{OPEN_METEO_FORECAST_URL}?latitude={lat_str}&longitude={lon_str}"
                f"&hourly={OPEN_METEO_HOURLY_VARS}&models={model_id}"
                f"&forecast_days=8&timeformat=unixtime&timezone=GMT&wind_speed_unit=ms"
            )
            _, data = await self._get_json(url)
            if not isinstance(data, dict):
                raise SkysplitConnectionError(f"Invalid Open-Meteo response for {model_id}")
            return _extract_open_meteo_hourly(model_id, model_name, short_name, data)

        async def _fetch_metno() -> dict[str, Any]:
            url = f"{MET_NORWAY_FORECAST_URL}?lat={lat_str}&lon={lon_str}"
            _, data = await self._get_json(url)
            if not isinstance(data, dict):
                raise SkysplitConnectionError("Invalid MET Norway response")
            return _extract_met_norway_hourly(data)

        async def _fetch_aq() -> dict[str, Any] | None:
            url = (
                f"{OPEN_METEO_AIR_QUALITY_URL}?latitude={lat_str}&longitude={lon_str}"
                f"&hourly={OPEN_METEO_AQ_VARS}&forecast_days=2&timeformat=unixtime&timezone=GMT"
            )
            _, data = await self._get_json(url)
            return data if isinstance(data, dict) else None

        tasks = [
            *[_fetch_om_model(mid, mname, sname) for mid, mname, sname in OPEN_METEO_MODELS],
            _fetch_metno(),
            _fetch_aq(),
        ]
        results = await asyncio.gather(*tasks, return_exceptions=True)

        model_series: list[dict[str, Any]] = []
        for res in results[:-1]:
            if isinstance(res, dict) and res.get("samples"):
                model_series.append(res)
            elif isinstance(res, Exception):
                _LOGGER.debug("Standalone model fetch failed: %s", res)

        aq_result = results[-1]
        aq_payload = aq_result if isinstance(aq_result, dict) else None

        return compute_standalone_consensus(
            city_name=city_name,
            latitude=latitude,
            longitude=longitude,
            model_series=model_series,
            air_quality_payload=aq_payload,
        )
