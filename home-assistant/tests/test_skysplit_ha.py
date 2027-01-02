"""Comprehensive stdlib-only unit tests for the Skysplit Home Assistant integration."""

from __future__ import annotations

import asyncio
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from enum import IntFlag, StrEnum
import json
from pathlib import Path
import sys
import types
from typing import Any, Generic, TypeVar
import unittest


# ---------------------------------------------------------------------------
# Lightweight zero-dependency stubs for aiohttp, voluptuous, and homeassistant
# ---------------------------------------------------------------------------

def _install_stubs() -> None:
    """Install minimal stdlib stubs so tests run anywhere without pip installs."""
    if "aiohttp" not in sys.modules:
        aiohttp_mod = types.ModuleType("aiohttp")

        class ClientError(Exception):
            pass

        class ClientTimeout:
            def __init__(self, total: float | None = None) -> None:
                self.total = total

        class ClientSession:
            pass

        aiohttp_mod.ClientError = ClientError
        aiohttp_mod.ClientTimeout = ClientTimeout
        aiohttp_mod.ClientSession = ClientSession
        sys.modules["aiohttp"] = aiohttp_mod

    if "voluptuous" not in sys.modules:
        vol_mod = types.ModuleType("voluptuous")

        class _Marker:
            def __init__(self, schema: Any, default: Any = None) -> None:
                self.schema = schema
                self.default = default

            def __hash__(self) -> int:
                return hash(self.schema)

            def __eq__(self, other: object) -> bool:
                return isinstance(other, _Marker) and self.schema == other.schema

        class Required(_Marker):
            pass

        class Optional(_Marker):
            pass

        class Schema:
            def __init__(self, schema: dict[Any, Any]) -> None:
                self.schema = schema

            def __call__(self, data: Any) -> Any:
                return data

        def In(container: Any) -> Any:
            return ("in", container)

        def Coerce(typ: Any) -> Any:
            return ("coerce", typ)

        def Range(min: Any = None, max: Any = None) -> Any:
            return ("range", min, max)

        def All(*validators: Any) -> Any:
            return ("all", validators)

        vol_mod.Required = Required
        vol_mod.Optional = Optional
        vol_mod.Schema = Schema
        vol_mod.In = In
        vol_mod.Coerce = Coerce
        vol_mod.Range = Range
        vol_mod.All = All
        sys.modules["voluptuous"] = vol_mod

    if "homeassistant" in sys.modules:
        return

    def _pkg(name: str) -> types.ModuleType:
        mod = types.ModuleType(name)
        mod.__path__ = []
        sys.modules[name] = mod
        return mod

    ha = _pkg("homeassistant")
    ha_const = _pkg("homeassistant.const")
    ha_core = _pkg("homeassistant.core")
    ha_ce = _pkg("homeassistant.config_entries")
    ha_def = _pkg("homeassistant.data_entry_flow")
    ha_helpers = _pkg("homeassistant.helpers")
    ha_aiohttp = _pkg("homeassistant.helpers.aiohttp_client")
    ha_devreg = _pkg("homeassistant.helpers.device_registry")
    ha_ep = _pkg("homeassistant.helpers.entity_platform")
    ha_uc = _pkg("homeassistant.helpers.update_coordinator")
    ha_comp = _pkg("homeassistant.components")
    ha_weather = _pkg("homeassistant.components.weather")
    ha_sensor = _pkg("homeassistant.components.sensor")
    ha_bs = _pkg("homeassistant.components.binary_sensor")

    # homeassistant.const
    class UnitOfTemperature(StrEnum):
        CELSIUS = "°C"

    class UnitOfSpeed(StrEnum):
        METERS_PER_SECOND = "m/s"

    class UnitOfPressure(StrEnum):
        HPA = "hPa"

    class UnitOfPrecipitationDepth(StrEnum):
        MILLIMETERS = "mm"

    ha_const.UnitOfTemperature = UnitOfTemperature
    ha_const.UnitOfSpeed = UnitOfSpeed
    ha_const.UnitOfPressure = UnitOfPressure
    ha_const.UnitOfPrecipitationDepth = UnitOfPrecipitationDepth
    ha_const.UV_INDEX = "UV index"

    # homeassistant.core
    class _Config:
        location_name = "Home"
        latitude = 40.4168
        longitude = -3.7038

    class _ConfigEntriesManager:
        def __init__(self) -> None:
            self.forwarded: list[tuple[str, list[str]]] = []
            self.unloaded: list[tuple[str, list[str]]] = []
            self.reloaded: list[str] = []

        async def async_forward_entry_setups(self, entry: Any, platforms: list[str]) -> None:
            self.forwarded.append((entry.entry_id, list(platforms)))

        async def async_unload_platforms(self, entry: Any, platforms: list[str]) -> bool:
            self.unloaded.append((entry.entry_id, list(platforms)))
            return True

        async def async_reload(self, entry_id: str) -> None:
            self.reloaded.append(entry_id)

    class HomeAssistant:
        def __init__(self, session: Any = None) -> None:
            self.data: dict[str, Any] = {}
            self.config = _Config()
            self.config_entries = _ConfigEntriesManager()
            self._test_session = session

    def callback(func: Any) -> Any:
        return func

    ha_core.HomeAssistant = HomeAssistant
    ha_core.callback = callback

    # homeassistant.data_entry_flow
    class AbortFlow(Exception):
        def __init__(self, reason: str) -> None:
            super().__init__(reason)
            self.reason = reason

    ha_def.FlowResult = dict[str, Any]
    ha_def.AbortFlow = AbortFlow

    # homeassistant.config_entries
    class ConfigEntry:
        def __init__(
            self,
            *,
            entry_id: str = "entry_1",
            title: str = "Skysplit Madrid",
            data: dict[str, Any] | None = None,
            options: dict[str, Any] | None = None,
            version: int = 1,
        ) -> None:
            self.entry_id = entry_id
            self.title = title
            self.data = dict(data or {})
            self.options = dict(options or {})
            self.version = version
            self._unload_callbacks: list[Any] = []
            self._update_listeners: list[Any] = []

        def async_on_unload(self, cb: Any) -> None:
            self._unload_callbacks.append(cb)

        def add_update_listener(self, cb: Any) -> Any:
            self._update_listeners.append(cb)
            return cb

    class ConfigFlow:
        VERSION = 1

        def __init_subclass__(cls, domain: str | None = None, **kwargs: Any) -> None:
            super().__init_subclass__(**kwargs)
            cls.DOMAIN = domain

        def __init__(self) -> None:
            self.hass: HomeAssistant = HomeAssistant()
            self._unique_id: str | None = None
            self._existing_unique_ids: set[str] = set()

        async def async_set_unique_id(self, unique_id: str) -> None:
            self._unique_id = unique_id

        def _abort_if_unique_id_configured(self) -> None:
            if self._unique_id and self._unique_id in self._existing_unique_ids:
                raise AbortFlow("already_configured")

        def async_show_form(
            self,
            *,
            step_id: str,
            data_schema: Any = None,
            errors: dict[str, str] | None = None,
            description_placeholders: dict[str, str] | None = None,
        ) -> dict[str, Any]:
            return {
                "type": "form",
                "step_id": step_id,
                "data_schema": data_schema,
                "errors": errors or {},
                "description_placeholders": description_placeholders or {},
            }

        def async_create_entry(
            self,
            *,
            title: str,
            data: dict[str, Any],
        ) -> dict[str, Any]:
            return {
                "type": "create_entry",
                "title": title,
                "data": data,
                "unique_id": self._unique_id,
            }

    class OptionsFlow:
        def __init__(self) -> None:
            self.hass: HomeAssistant = HomeAssistant()

        def async_show_form(
            self,
            *,
            step_id: str,
            data_schema: Any = None,
            errors: dict[str, str] | None = None,
        ) -> dict[str, Any]:
            return {
                "type": "form",
                "step_id": step_id,
                "data_schema": data_schema,
                "errors": errors or {},
            }

        def async_create_entry(
            self,
            *,
            title: str,
            data: dict[str, Any],
        ) -> dict[str, Any]:
            return {
                "type": "create_entry",
                "title": title,
                "data": data,
            }

    ha_ce.ConfigEntry = ConfigEntry
    ha_ce.ConfigFlow = ConfigFlow
    ha_ce.OptionsFlow = OptionsFlow
    ha.config_entries = ha_ce

    # homeassistant.helpers.aiohttp_client
    def async_get_clientsession(hass: HomeAssistant) -> Any:
        return hass._test_session

    ha_aiohttp.async_get_clientsession = async_get_clientsession

    # homeassistant.helpers.device_registry
    class DeviceInfo(dict):
        pass

    ha_devreg.DeviceInfo = DeviceInfo

    # homeassistant.helpers.entity_platform
    ha_ep.AddEntitiesCallback = Any

    # homeassistant.helpers.update_coordinator
    T = TypeVar("T")

    class UpdateFailed(Exception):
        pass

    class DataUpdateCoordinator(Generic[T]):
        def __init__(
            self,
            hass: HomeAssistant,
            logger: Any,
            *,
            name: str,
            update_interval: timedelta | None = None,
        ) -> None:
            self.hass = hass
            self.logger = logger
            self.name = name
            self.update_interval = update_interval
            self.data: T | None = None
            self.last_update_success: bool = True

        async def _async_update_data(self) -> T:
            raise NotImplementedError

        async def async_refresh(self) -> None:
            try:
                self.data = await self._async_update_data()
                self.last_update_success = True
            except UpdateFailed:
                self.last_update_success = False
                raise

        async def async_config_entry_first_refresh(self) -> None:
            try:
                self.data = await self._async_update_data()
                self.last_update_success = True
            except UpdateFailed:
                self.last_update_success = False
                raise

    class CoordinatorEntity(Generic[T]):
        def __init__(self, coordinator: T) -> None:
            self.coordinator = coordinator

        @property
        def available(self) -> bool:
            return bool(getattr(self.coordinator, "last_update_success", True))

    ha_uc.DataUpdateCoordinator = DataUpdateCoordinator
    ha_uc.CoordinatorEntity = CoordinatorEntity
    ha_uc.UpdateFailed = UpdateFailed

    # homeassistant.components.weather
    class WeatherEntityFeature(IntFlag):
        FORECAST_DAILY = 1
        FORECAST_HOURLY = 2
        FORECAST_TWICE_DAILY = 4

    class Forecast(dict):
        pass

    class SingleCoordinatorWeatherEntity(CoordinatorEntity[T]):
        """Like the real one: forecasts come from the `_async_forecast_*` callbacks."""

        async def async_forecast_daily(self) -> Any:
            return self._async_forecast_daily()

        async def async_forecast_hourly(self) -> Any:
            return self._async_forecast_hourly()

    ha_weather.WeatherEntityFeature = WeatherEntityFeature
    ha_weather.Forecast = Forecast
    ha_weather.SingleCoordinatorWeatherEntity = SingleCoordinatorWeatherEntity

    # homeassistant.components.sensor
    class SensorDeviceClass(StrEnum):
        ENUM = "enum"
        TEMPERATURE = "temperature"

    class SensorStateClass(StrEnum):
        MEASUREMENT = "measurement"

    @dataclass(frozen=True, kw_only=True)
    class SensorEntityDescription:
        key: str
        translation_key: str | None = None
        name: str | None = None
        icon: str | None = None
        device_class: Any = None
        state_class: Any = None
        native_unit_of_measurement: str | None = None
        options: list[str] | None = None

    class SensorEntity:
        pass

    ha_sensor.SensorDeviceClass = SensorDeviceClass
    ha_sensor.SensorStateClass = SensorStateClass
    ha_sensor.SensorEntityDescription = SensorEntityDescription
    ha_sensor.SensorEntity = SensorEntity

    # homeassistant.components.binary_sensor
    class BinarySensorDeviceClass(StrEnum):
        SAFETY = "safety"
        MOISTURE = "moisture"
        PROBLEM = "problem"

    @dataclass(frozen=True, kw_only=True)
    class BinarySensorEntityDescription:
        key: str
        translation_key: str | None = None
        name: str | None = None
        device_class: Any = None

    class BinarySensorEntity:
        pass

    ha_bs.BinarySensorDeviceClass = BinarySensorDeviceClass
    ha_bs.BinarySensorEntityDescription = BinarySensorEntityDescription
    ha_bs.BinarySensorEntity = BinarySensorEntity


_install_stubs()

HA_ROOT = Path(__file__).resolve().parents[1]
if str(HA_ROOT) not in sys.path:
    sys.path.insert(0, str(HA_ROOT))

import aiohttp  # noqa: E402
from homeassistant.components.binary_sensor import BinarySensorDeviceClass  # noqa: E402
from homeassistant.components.weather import WeatherEntityFeature  # noqa: E402
from homeassistant.config_entries import ConfigEntry  # noqa: E402
from homeassistant.const import (  # noqa: E402
    UnitOfPrecipitationDepth,
    UnitOfPressure,
    UnitOfSpeed,
    UnitOfTemperature,
)
from homeassistant.core import HomeAssistant  # noqa: E402
from homeassistant.data_entry_flow import AbortFlow  # noqa: E402
from homeassistant.helpers.update_coordinator import UpdateFailed  # noqa: E402

from custom_components.skysplit import (  # noqa: E402
    async_setup_entry,
    async_unload_entry,
)
from custom_components.skysplit.api import (  # noqa: E402
    SkysplitApiClient,
    SkysplitCityNotFoundError,
    SkysplitConnectionError,
    SkysplitInvalidPeerError,
    _extract_met_norway_hourly,
    _extract_open_meteo_hourly,
    canonical_coord_key,
    compute_standalone_consensus,
    normalize_peer_url,
    parse_mesh_weather_payload,
    parse_peer_urls,
)
from custom_components.skysplit.binary_sensor import (  # noqa: E402
    async_setup_entry as async_setup_binary_sensors,
)
from custom_components.skysplit.config_flow import (  # noqa: E402
    SkysplitConfigFlow,
    SkysplitOptionsFlow,
)
from custom_components.skysplit.const import (  # noqa: E402
    AGREEMENT_HIGH,
    AGREEMENT_LOW,
    AGREEMENT_MEDIUM,
    CONF_CITY_ID,
    CONF_CITY_NAME,
    CONF_LATITUDE,
    CONF_LONGITUDE,
    CONF_MODE,
    CONF_PEERS,
    CONF_POLL_INTERVAL,
    DOMAIN,
    MODE_MESH,
    MODE_STANDALONE,
    derive_ha_condition,
    metno_symbol_to_wmo,
    wmo_to_ha_condition,
)
from custom_components.skysplit.coordinator import (  # noqa: E402
    SkysplitDataUpdateCoordinator,
)
from custom_components.skysplit.diagnostics import (  # noqa: E402
    REDACTED,
    async_get_config_entry_diagnostics,
    redact_sensitive_data,
)
from custom_components.skysplit.sensor import (  # noqa: E402
    async_setup_entry as async_setup_sensors,
)
from custom_components.skysplit.weather import (  # noqa: E402
    SkysplitWeatherEntity,
    async_setup_entry as async_setup_weather,
)


# ---------------------------------------------------------------------------
# Fake async HTTP session helper
# ---------------------------------------------------------------------------

class _FakeContentStream:
    """Async chunked byte stream emulating aiohttp.StreamReader."""

    def __init__(self, raw: bytes, chunk_size: int = 65536) -> None:
        self._raw = raw
        self._chunk_size = chunk_size

    async def iter_chunked(self, n: int) -> Any:
        step = min(self._chunk_size, n) if n > 0 else self._chunk_size
        for i in range(0, len(self._raw), step):
            yield self._raw[i : i + step]


class _FakeResponse:
    def __init__(
        self,
        status: int,
        payload: Any,
        *,
        raw_body: bytes | None = None,
        headers: dict[str, str] | None = None,
    ) -> None:
        self.status = status
        self._payload = payload
        self.headers = dict(headers or {})
        self._raw_body = raw_body
        self.content = _FakeContentStream(raw_body) if raw_body is not None else None

    async def __aenter__(self) -> _FakeResponse:
        return self

    async def __aexit__(self, *_args: Any) -> None:
        return None

    async def read(self) -> bytes:
        if isinstance(self._payload, Exception):
            raise self._payload
        if self._raw_body is not None:
            return self._raw_body
        return json.dumps(self._payload).encode("utf-8")

    async def json(self, content_type: Any = None) -> Any:
        if isinstance(self._payload, Exception):
            raise self._payload
        if self._raw_body is not None:
            return json.loads(self._raw_body.decode("utf-8"))
        return self._payload


class _FakeSession:
    """Routes URLs to canned responses or simulated errors."""

    def __init__(self, routes: dict[str, Any]) -> None:
        self.routes = routes
        self.calls: list[str] = []

    def get(self, url: str, headers: dict[str, str] | None = None, timeout: Any = None, allow_redirects: bool = True) -> Any:
        self.calls.append(url)
        self.follows_redirects = allow_redirects
        handler = self.routes.get(url)
        if handler is None:
            # Prefix match fallback for Open-Meteo URLs in standalone tests.
            for key, val in self.routes.items():
                if key in url:
                    handler = val
                    break
        if handler is None:
            return _FakeResponse(404, {"error": "not_found"})
        if isinstance(handler, Exception):
            raise handler
        if callable(handler):
            handler = handler(url, headers)
            if isinstance(handler, Exception):
                raise handler
        if isinstance(handler, _FakeResponse):
            return handler
        status, payload = handler
        return _FakeResponse(status, payload)


# ---------------------------------------------------------------------------
# Exact Android/macOS `/api/v1/weather` JSON fixture (locked contract #269-#274)
# ---------------------------------------------------------------------------

def _mesh_weather_fixture() -> dict[str, Any]:
    return {
        "schemaVersion": 1,
        "updatedAt": "2026-12-26T10:00:00Z",
        "sourceDevice": "MacBook Pro",
        "sourcePlatform": "macos",
        "peerCount": 3,
        "accuracyWeighted": True,
        "city": {
            "id": "3117735",
            "coordKey": "40.42,-3.70",
            "name": "Madrid",
            "region": "Madrid",
            "country": "Spain",
            "latitude": 40.4168,
            "longitude": -3.7038,
            "timezone": "Europe/Madrid",
        },
        "current": {
            "temperatureC": 14.2,
            "apparentTemperatureC": 13.1,
            "humidityPct": 62.0,
            "windSpeedMs": 3.4,
            "windDirectionDeg": 240.0,
            "windGustMs": 6.1,
            "pressureHpa": 1018.5,
            "pressureTrend3hHpa": -1.4,
            "cloudCoverPct": 35.0,
            "precipitationMm": 0.0,
            "precipitationProbabilityPct": 15.0,
            "uvIndex": 3.2,
            "uvPeakToday": 4.8,
            "wmoCode": 2,
            "condition": "partlycloudy",
            "isDay": True,
            "temperatureSpreadC": 1.1,
            "agreement": "high",
            "activeModelCount": 7,
            "models": [
                {
                    "id": "ecmwf_ifs",
                    "name": "ECMWF IFS",
                    "shortName": "ECMWF",
                    "temperatureC": 14.4,
                    "windSpeedMs": 3.2,
                    "precipitationMm": 0.0,
                    "cloudCoverPct": 30.0,
                    "wmoCode": 2,
                    "weight": 0.24,
                },
                {
                    "id": "aemet",
                    "name": "AEMET",
                    "shortName": "AEMET",
                    "temperatureC": 14.1,
                    "windSpeedMs": 3.6,
                    "precipitationMm": 0.0,
                    "cloudCoverPct": 40.0,
                    "wmoCode": 2,
                    "weight": 0.21,
                },
            ],
        },
        "rainApproaching": {
            "approaching": True,
            "minutesUntilRain": 45,
            "rainyModels": 5,
            "totalModels": 7,
            "summary": "Rain in ~45 min (5/7 models)",
        },
        "outdoorWindow": {
            "summary": "13:00–17:00",
            "startTime": "2026-12-26T12:00:00Z",
            "endTime": "2026-12-26T16:00:00Z",
            "score": 86,
        },
        "airQuality": {
            "eaqi": 28,
            "usAqi": 34,
            "category": "Fair",
            "pm25": 8.4,
            "pm10": 14.2,
            "o3": 52.0,
            "no2": 11.3,
        },
        "solar": {
            "sunrise": "2026-12-26T07:36:00Z",
            "sunset": "2026-12-26T16:54:00Z",
            "daylightMinutes": 558,
            "elevationDeg": 24.5,
            "isDaylight": True,
        },
        "advisories": [
            {
                "id": "wind-high",
                "title": "Strong wind gusts",
                "severity": "moderate",
                "category": "wind",
                "summary": "Gusts up to 65 km/h expected",
            },
            {
                "id": "rain-warn",
                "title": "Heavy rainfall warning",
                "severity": "severe",
                "category": "rain",
                "summary": "Localized heavy rain expected tonight",
            },
        ],
        "accuracy": {
            "meshActive": True,
            "leaderModelId": "ecmwf_ifs",
            "leaderModelName": "ECMWF IFS",
            "leaderScore": 88.4,
            "totalSamples": 420,
            "models": [
                {
                    "id": "ecmwf_ifs",
                    "name": "ECMWF IFS",
                    "score": 88.4,
                    "weight": 0.24,
                    "tempMaeC": 0.9,
                    "samples": 72,
                },
                {
                    "id": "aemet",
                    "name": "AEMET",
                    "score": 86.1,
                    "weight": 0.21,
                    "tempMaeC": 1.0,
                    "samples": 68,
                },
            ],
        },
        "hourly": [
            {
                "datetime": "2026-12-26T11:00:00Z",
                "temperatureC": 15.0,
                "apparentTemperatureC": 14.0,
                "precipitationMm": 0.0,
                "precipitationProbabilityPct": 10.0,
                "windSpeedMs": 3.5,
                "windDirectionDeg": 245.0,
                "humidityPct": 58.0,
                "cloudCoverPct": 30.0,
                "pressureHpa": 1018.0,
                "uvIndex": 4.1,
                "wmoCode": 2,
                "isDay": True,
                "temperatureSpreadC": 1.0,
            },
            {
                "datetime": "2026-12-26T12:00:00Z",
                "temperatureC": 14.3,
                "apparentTemperatureC": 13.2,
                "precipitationMm": 1.2,
                "precipitationProbabilityPct": 65.0,
                "windSpeedMs": 4.2,
                "windDirectionDeg": 250.0,
                "humidityPct": 70.0,
                "cloudCoverPct": 85.0,
                "pressureHpa": 1016.5,
                "uvIndex": 2.0,
                "wmoCode": 61,
                "isDay": True,
                "temperatureSpreadC": 1.5,
            },
        ],
        "daily": [
            {
                "datetime": "2026-12-26T00:00:00Z",
                "temperatureMaxC": 17.5,
                "temperatureMinC": 6.2,
                "precipitationMm": 1.4,
                "precipitationProbabilityPct": 40.0,
                "windSpeedMs": 4.8,
                "windDirectionDeg": 250.0,
                "uvIndexMax": 4.8,
                "wmoCode": 61,
                "temperatureSpreadC": 1.6,
            },
            {
                "datetime": "2026-12-27T00:00:00Z",
                "temperatureMaxC": 16.0,
                "temperatureMinC": 5.1,
                "precipitationMm": 0.0,
                "precipitationProbabilityPct": 5.0,
                "windSpeedMs": 2.3,
                "windDirectionDeg": 190.0,
                "uvIndexMax": 5.0,
                "wmoCode": 0,
                "temperatureSpreadC": 0.8,
            },
        ],
    }


# ---------------------------------------------------------------------------
# Test Suites
# ---------------------------------------------------------------------------

class TestWmoAndPeerValidation(unittest.TestCase):
    """Test WMO -> HA condition mapping and peer URL validation."""

    def test_wmo_to_ha_condition_day_and_night(self) -> None:
        self.assertEqual(wmo_to_ha_condition(0, is_day=True), "sunny")
        self.assertEqual(wmo_to_ha_condition(0, is_day=False), "clear-night")
        self.assertEqual(wmo_to_ha_condition(1, is_day=False), "clear-night")
        self.assertEqual(wmo_to_ha_condition(2, is_day=True), "partlycloudy")
        self.assertEqual(wmo_to_ha_condition(3, is_day=False), "cloudy")
        self.assertEqual(wmo_to_ha_condition(45), "fog")
        self.assertEqual(wmo_to_ha_condition(61), "rainy")
        self.assertEqual(wmo_to_ha_condition(65), "pouring")
        self.assertEqual(wmo_to_ha_condition(66), "snowy-rainy")
        self.assertEqual(wmo_to_ha_condition(73), "snowy")
        self.assertEqual(wmo_to_ha_condition(95), "lightning-rainy")
        self.assertEqual(wmo_to_ha_condition(99), "hail")
        self.assertIsNone(wmo_to_ha_condition(None))
        self.assertIsNone(wmo_to_ha_condition(999))

    def test_derive_ha_condition_fallback_metrics(self) -> None:
        self.assertEqual(
            derive_ha_condition(None, is_day=False, cloud_cover_pct=10.0),
            "clear-night",
        )
        self.assertEqual(
            derive_ha_condition(None, precipitation_mm=3.2, temperature_c=10.0),
            "pouring",
        )
        self.assertEqual(
            derive_ha_condition(None, precipitation_mm=0.8, temperature_c=-1.0),
            "snowy",
        )
        self.assertEqual(
            derive_ha_condition(None, wind_speed_ms=12.0, cloud_cover_pct=50.0),
            "windy",
        )

    def test_metno_symbol_mapping(self) -> None:
        self.assertEqual(metno_symbol_to_wmo("clearsky_day"), 0)
        self.assertEqual(metno_symbol_to_wmo("partlycloudy_night"), 2)
        self.assertEqual(metno_symbol_to_wmo("heavyrain"), 65)
        self.assertEqual(metno_symbol_to_wmo("heavyrainandthunder"), 95)
        self.assertEqual(metno_symbol_to_wmo("lightsnow"), 71)
        self.assertEqual(metno_symbol_to_wmo("fog"), 45)

    def test_peer_url_parsing_and_security(self) -> None:
        peers = parse_peer_urls("macbook.tailnet.ts.net:47836, 100.64.0.12, https://pixel.ts.net")
        self.assertEqual(
            peers,
            [
                "http://macbook.tailnet.ts.net:47836",
                "http://100.64.0.12:47836",
                "https://pixel.ts.net",
            ],
        )
        # Bare IPv6 address automatically gets brackets + default port.
        self.assertEqual(
            normalize_peer_url("fd7a:115c:a1e0::1"),
            "http://[fd7a:115c:a1e0::1]:47836",
        )
        # Deduplication preserves order.
        self.assertEqual(
            parse_peer_urls("100.64.0.12, http://100.64.0.12:47836/"),
            ["http://100.64.0.12:47836"],
        )

        # Reject unsafe schemes, credentials, queries, paths, empty strings.
        for bad in (
            "",
            "   ",
            "file:///etc/passwd",
            "ftp://100.64.0.1:47836",
            "http://user:secret@100.64.0.1:47836",
            "http://100.64.0.1:47836/api/v1/weather",
            "http://100.64.0.1:47836?token=abc",
            "100.64.0.1:99999",
            "bad host\nwith space",
        ):
            with self.assertRaises(SkysplitInvalidPeerError, msg=f"Should reject {bad!r}"):
                parse_peer_urls(bad)

    def test_canonical_coord_key(self) -> None:
        self.assertEqual(canonical_coord_key(40.4168, -3.7038), "40.42,-3.70")
        self.assertEqual(canonical_coord_key(-0.001, -0.002), "0.00,0.00")
        self.assertEqual(canonical_coord_key(89.999, -120.0), "90.00,0.00")
        self.assertEqual(canonical_coord_key(10.0, -179.999), "10.00,180.00")


class TestMeshApiAndFailover(unittest.IsolatedAsyncioTestCase):
    def test_a_single_model_has_no_agreement(self) -> None:
        payload = _mesh_weather_fixture()
        payload["current"].update(activeModelCount=1, temperatureSpreadC=None, agreement="high")
        self.assertIsNone(parse_mesh_weather_payload(payload).current.agreement)

    """Test Mesh JSON parsing, multi-peer failover, and coordinator resilience."""

    def test_parse_mesh_weather_fixture(self) -> None:
        fixture = _mesh_weather_fixture()
        data = parse_mesh_weather_payload(
            fixture,
            active_peer="http://macbook.tailnet.ts.net:47836",
        )
        self.assertEqual(data.mode, MODE_MESH)
        self.assertEqual(data.city_id, "3117735")
        self.assertEqual(data.coord_key, "40.42,-3.70")
        self.assertEqual(data.city_name, "Madrid")
        self.assertEqual(data.peer_count, 3)
        self.assertTrue(data.accuracy_weighted)
        self.assertEqual(data.current.temperature_c, 14.2)
        self.assertEqual(data.current.condition, "partlycloudy")
        self.assertEqual(data.current.temperature_spread_c, 1.1)
        self.assertEqual(data.current.agreement, AGREEMENT_HIGH)
        self.assertEqual(data.current.active_model_count, 7)
        self.assertEqual([m["id"] for m in data.current.models], ["ecmwf_ifs", "aemet"])
        self.assertTrue(data.rain_approaching.approaching)
        self.assertEqual(data.rain_approaching.minutes_until_rain, 45)
        self.assertEqual(data.air_quality.eaqi, 28)
        self.assertEqual(data.air_quality.us_aqi, 34)
        self.assertEqual(data.accuracy.leader_model_name, "ECMWF IFS")
        self.assertEqual(data.accuracy.leader_score, 88.4)
        self.assertEqual(len(data.advisories), 2)
        self.assertEqual(len(data.hourly), 2)
        self.assertEqual(len(data.daily), 2)
        self.assertEqual(data.solar["daylight_minutes"], 558)

    async def test_multi_peer_failover_when_peer1_times_out(self) -> None:
        peer1 = "http://macbook.tailnet.ts.net:47836"
        peer2 = "http://pixel.tailnet.ts.net:47836"
        session = _FakeSession(
            {
                f"{peer1}/api/v1/weather?city=3117735": asyncio.TimeoutError(),
                f"{peer2}/api/v1/weather?city=3117735": (200, _mesh_weather_fixture()),
            }
        )
        client = SkysplitApiClient(session)
        data = await client.async_get_weather_mesh([peer1, peer2], city="3117735")
        self.assertEqual(data.active_peer, peer2)
        self.assertEqual(data.city_name, "Madrid")
        self.assertEqual(len(session.calls), 2)
        self.assertFalse(session.follows_redirects)

    async def test_cross_platform_failover_queries_by_coord_key(self) -> None:
        """Failover from Mac UUID peer to Android UUID peer succeeds via canonical coordKey."""
        mac_peer = "http://macbook.tailnet.ts.net:47836"
        android_peer = "http://pixel.tailnet.ts.net:47836"
        lisbon_fixture = _mesh_weather_fixture()
        lisbon_fixture["sourceDevice"] = "Pixel 9"
        lisbon_fixture["sourcePlatform"] = "android"
        lisbon_fixture["city"] = {
            "id": "android-local-uuid-999",
            "coordKey": "38.72,-9.14",
            "name": "Lisbon",
            "country": "Portugal",
            "latitude": 38.7223,
            "longitude": -9.1393,
            "timezone": "Europe/Lisbon",
        }
        # Step 1: Config flow discovers city on Mac peer with Mac-local UUID.
        setup_session = _FakeSession(
            {
                f"{mac_peer}/api/v1/health": (200, {"status": "ok", "service": "skysplit"}),
                f"{mac_peer}/api/v1/cities": (
                    200,
                    {
                        "activeCityId": "mac-local-uuid-111",
                        "cities": [
                            {
                                "id": "mac-local-uuid-111",
                                "coordKey": "38.72,-9.14",
                                "name": "Lisbon",
                                "country": "Portugal",
                                "isActive": True,
                            }
                        ],
                    },
                ),
            }
        )
        flow = SkysplitConfigFlow()
        flow.hass = HomeAssistant(session=setup_session)
        await flow.async_step_mesh({CONF_PEERS: f"{mac_peer}, {android_peer}", CONF_POLL_INTERVAL: 10})
        created = await flow.async_step_mesh_city({CONF_CITY_ID: "mac-local-uuid-111"})
        self.assertEqual(created["data"][CONF_CITY_ID], "38.72,-9.14")

        # Step 2: Mac goes to sleep; Android rejects Mac's UUID but accepts coordKey `38.72,-9.14`.
        poll_session = _FakeSession(
            {
                f"{mac_peer}/api/v1/weather?city=38.72%2C-9.14": asyncio.TimeoutError(),
                f"{android_peer}/api/v1/weather?city=38.72%2C-9.14": (200, lisbon_fixture),
                f"{android_peer}/api/v1/weather?city=mac-local-uuid-111": (
                    404,
                    {"error": "city_not_found"},
                ),
            }
        )
        hass = HomeAssistant(session=poll_session)
        entry = ConfigEntry(entry_id="cross_uuid", title=created["title"], data=created["data"])
        coordinator = SkysplitDataUpdateCoordinator(hass, entry, SkysplitApiClient(poll_session))
        await coordinator.async_config_entry_first_refresh()
        self.assertEqual(coordinator.active_peer, android_peer)
        self.assertEqual(coordinator.data.city_name, "Lisbon")
        self.assertEqual(coordinator.data.source_platform, "android")

    def test_mesh_explicit_condition_precedence_when_wmo_omitted(self) -> None:
        """Explicit peer `condition` takes precedence over metric fallback when `wmoCode` is null."""
        fixture = _mesh_weather_fixture()
        # Current: wmoCode omitted, heavy cloudCover (would be 'cloudy'), explicit 'fog' must win.
        fixture["current"]["wmoCode"] = None
        fixture["current"]["cloudCoverPct"] = 95.0
        fixture["current"]["condition"] = "fog"
        # Hourly[0]: wmoCode omitted, dry low clouds (would be 'partlycloudy'), explicit 'lightning-rainy' must win.
        fixture["hourly"][0]["wmoCode"] = None
        fixture["hourly"][0]["cloudCoverPct"] = 40.0
        fixture["hourly"][0]["condition"] = "lightning-rainy"
        # Daily[0]: wmoCode omitted, precip > 0 (would be 'rainy'), explicit 'snowy-rainy' must win.
        fixture["daily"][0]["wmoCode"] = None
        fixture["daily"][0]["precipitationMm"] = 1.5
        fixture["daily"][0]["condition"] = "snowy-rainy"
        # Daily[1]: wmoCode IS present (0 -> 'sunny') and must still take precedence over explicit 'cloudy'.
        fixture["daily"][1]["wmoCode"] = 0
        fixture["daily"][1]["condition"] = "cloudy"

        parsed = parse_mesh_weather_payload(fixture)
        self.assertEqual(parsed.current.condition, "fog")
        self.assertEqual(parsed.hourly[0]["condition"], "lightning-rainy")
        self.assertEqual(parsed.daily[0]["condition"], "snowy-rainy")
        self.assertEqual(parsed.daily[1]["condition"], "sunny")

    async def test_weather_fetches_accuracy_fallback_when_omitted(self) -> None:
        peer = "http://macbook.tailnet.ts.net:47836"
        fixture = _mesh_weather_fixture()
        fixture.pop("accuracy")
        acc_payload = {
            "schemaVersion": 1,
            "updatedAt": "2026-12-26T10:00:00Z",
            "meshActive": True,
            "peerCount": 2,
            "cities": [
                {
                    "coordKey": "40.42,-3.70",
                    "cityName": "Madrid",
                    "leaderModelId": "aemet",
                    "leaderModelName": "AEMET",
                    "leaderScore": 91.2,
                    "totalSamples": 510,
                    "models": [
                        {
                            "id": "aemet",
                            "name": "AEMET",
                            "score": 91.2,
                            "weight": 0.30,
                            "tempMaeC": 0.7,
                            "samples": 80,
                        }
                    ],
                }
            ],
        }
        session = _FakeSession(
            {
                f"{peer}/api/v1/weather?city=3117735": (200, fixture),
                f"{peer}/api/v1/accuracy?city=3117735": (200, acc_payload),
            }
        )
        client = SkysplitApiClient(session)
        data = await client.async_get_weather_mesh([peer], city="3117735")
        self.assertIsNotNone(data.accuracy)
        self.assertEqual(data.accuracy.leader_model_name, "AEMET")
        self.assertEqual(data.accuracy.leader_score, 91.2)

    async def test_all_peers_404_raises_city_not_found(self) -> None:
        peer1 = "http://100.64.0.1:47836"
        peer2 = "http://100.64.0.2:47836"
        session = _FakeSession(
            {
                f"{peer1}/api/v1/weather?city=unknown": (404, {"error": "city_not_found"}),
                f"{peer2}/api/v1/weather?city=unknown": (404, {"error": "city_not_found"}),
            }
        )
        client = SkysplitApiClient(session)
        with self.assertRaises(SkysplitCityNotFoundError):
            await client.async_get_weather_mesh([peer1, peer2], city="unknown")

    async def test_coordinator_sticky_peer_and_stale_gracefulness(self) -> None:
        peer1 = "http://100.64.0.1:47836"
        peer2 = "http://100.64.0.2:47836"
        state = {"fail_all": False}

        def _p2_handler(_url: str, _headers: Any) -> Any:
            if state["fail_all"]:
                return aiohttp.ClientError("offline")
            return (200, _mesh_weather_fixture())

        session = _FakeSession(
            {
                f"{peer1}/api/v1/weather?city=3117735": asyncio.TimeoutError(),
                f"{peer2}/api/v1/weather?city=3117735": _p2_handler,
            }
        )
        hass = HomeAssistant(session=session)
        entry = ConfigEntry(
            entry_id="mesh_entry",
            title="Skysplit Madrid",
            data={
                CONF_MODE: MODE_MESH,
                CONF_PEERS: f"{peer1}, {peer2}",
                CONF_CITY_ID: "3117735",
                CONF_CITY_NAME: "Madrid",
                CONF_POLL_INTERVAL: 10,
            },
        )
        coordinator = SkysplitDataUpdateCoordinator(hass, entry, SkysplitApiClient(session))

        # Initial refresh fails over to peer2 and remembers active_peer.
        await coordinator.async_config_entry_first_refresh()
        self.assertEqual(coordinator.active_peer, peer2)
        self.assertFalse(coordinator.using_stale_data)

        # Transient failures keep stale data for up to 2 attempts, then raise UpdateFailed.
        state["fail_all"] = True
        await coordinator.async_refresh()
        self.assertTrue(coordinator.using_stale_data)
        self.assertEqual(coordinator.consecutive_failures, 1)
        await coordinator.async_refresh()
        self.assertTrue(coordinator.using_stale_data)
        self.assertEqual(coordinator.consecutive_failures, 2)
        with self.assertRaises(UpdateFailed):
            await coordinator.async_refresh()


class TestStandaloneConsensusMath(unittest.IsolatedAsyncioTestCase):
    def test_met_norway_falls_back_when_the_next_hour_is_empty(self) -> None:
        def hour(next_1_hours: dict[str, Any]) -> dict[str, Any]:
            payload = {"properties": {"timeseries": [{
                "time": "2026-12-26T10:00:00Z",
                "data": {
                    "instant": {"details": {"air_temperature": 5.0}},
                    "next_1_hours": next_1_hours,
                    "next_6_hours": {
                        "summary": {"symbol_code": "rain"},
                        "details": {"precipitation_amount": 6.0, "probability_of_precipitation": 70.0},
                    },
                },
            }]}}
            samples = _extract_met_norway_hourly(payload)["samples"]
            return next(iter(samples.values()))

        for empty in ({}, {"summary": {}, "details": {}}, {"summary": {"symbol_code": ""}, "details": None}):
            sample = hour(empty)
            self.assertEqual(sample["wmo_code"], metno_symbol_to_wmo("rain"))
            self.assertEqual(sample["precipitation_mm"], 1.0)
        own = hour({"summary": {"symbol_code": "clearsky_day"}, "details": {"precipitation_amount": 0.0}})
        self.assertEqual(own["wmo_code"], 0)
        self.assertEqual(own["precipitation_mm"], 0.0)

    """Test pure-Python Standalone Open-Meteo + MET Norway consensus math."""

    def _build_om_payload(
        self,
        base_epoch: int,
        hours: int,
        *,
        temp_offset: float = 0.0,
        rain_at_hour: int | None = None,
        rain_mm: float = 0.0,
        pressure_base: float = 1015.0,
        pressure_step: float = -0.5,
        wind_gust: float = 5.0,
        wmo_code: int = 2,
    ) -> dict[str, Any]:
        times = [base_epoch + i * 3600 for i in range(-3, hours)]
        temps = [15.0 + temp_offset + (i % 6) * 0.5 for i in range(-3, hours)]
        precips = [
            rain_mm if (rain_at_hour is not None and i == rain_at_hour) else 0.0
            for i in range(-3, hours)
        ]
        pressures = [pressure_base + i * pressure_step for i in range(-3, hours)]
        return {
            "hourly": {
                "time": times,
                "temperature_2m": temps,
                "apparent_temperature": [t - 0.8 for t in temps],
                "precipitation": precips,
                "precipitation_probability": [80 if p >= 0.1 else 10 for p in precips],
                "cloud_cover": [40 for _ in times],
                "relative_humidity_2m": [60 for _ in times],
                "wind_speed_10m": [3.0 for _ in times],
                "wind_direction_10m": [270 for _ in times],
                "wind_gusts_10m": [wind_gust for _ in times],
                "pressure_msl": pressures,
                "uv_index": [4.0 for _ in times],
                "weather_code": [wmo_code for _ in times],
            }
        }

    def test_consensus_median_spread_agreement_hourly_and_daily(self) -> None:
        base_epoch = int(datetime(2026, 12, 26, 10, 0, tzinfo=timezone.utc).timestamp())
        m1 = _extract_open_meteo_hourly(
            "ecmwf_ifs025",
            "ECMWF IFS",
            "ECMWF",
            self._build_om_payload(base_epoch, 168, temp_offset=0.0, rain_at_hour=3, rain_mm=1.2),
        )
        m2 = _extract_open_meteo_hourly(
            "gfs_seamless",
            "NOAA GFS",
            "GFS",
            self._build_om_payload(base_epoch, 168, temp_offset=1.0, rain_at_hour=3, rain_mm=0.8),
        )
        m3 = _extract_open_meteo_hourly(
            "icon_seamless",
            "DWD ICON",
            "ICON",
            self._build_om_payload(base_epoch, 168, temp_offset=0.4, rain_at_hour=3, rain_mm=0.5),
        )

        # MET Norway sample aligned to base_epoch
        metno_payload = {
            "properties": {
                "timeseries": [
                    {
                        "time": datetime.fromtimestamp(base_epoch + i * 3600, tz=timezone.utc).strftime(
                            "%Y-%m-%dT%H:%M:%SZ"
                        ),
                        "data": {
                            "instant": {
                                "details": {
                                    "air_temperature": 15.6 + (i % 6) * 0.5,
                                    "cloud_area_fraction": 35.0,
                                    "relative_humidity": 62.0,
                                    "wind_speed": 3.2,
                                    "wind_from_direction": 265.0,
                                    "air_pressure_at_sea_level": 1015.0 - i * 0.5,
                                }
                            },
                            "next_1_hours": {
                                "summary": {"symbol_code": "partlycloudy_day"},
                                "details": {"precipitation_amount": 0.9 if i == 2 else 0.0},
                            },
                        },
                    }
                    for i in range(48)
                ]
            }
        }
        m4 = _extract_met_norway_hourly(metno_payload)

        aq_payload = {
            "hourly": {
                "time": [base_epoch],
                "european_aqi": [22],
                "pm2_5": [6.5],
                "pm10": [11.0],
                "ozone": [48.0],
                "nitrogen_dioxide": [9.2],
            }
        }

        result = compute_standalone_consensus(
            city_name="Lisbon",
            latitude=38.7223,
            longitude=-9.1393,
            model_series=[m1, m2, m3, m4],
            air_quality_payload=aq_payload,
            now_epoch=base_epoch,
        )

        self.assertEqual(result.mode, MODE_STANDALONE)
        self.assertEqual(result.city_name, "Lisbon")
        self.assertEqual(result.current.active_model_count, 4)
        # Temperatures at base_epoch: 15.0, 15.4, 15.6, 16.0 -> median 15.5, spread 1.0
        self.assertEqual(result.current.temperature_c, 15.5)
        self.assertEqual(result.current.temperature_spread_c, 1.0)
        self.assertEqual(result.current.agreement, AGREEMENT_HIGH)
        self.assertEqual(result.current.pressure_trend_3h_hpa, -1.5)
        self.assertTrue(result.rain_approaching.approaching)
        self.assertEqual(result.rain_approaching.minutes_until_rain, 120)
        self.assertEqual(result.rain_approaching.rainy_models, 4)
        self.assertEqual(result.air_quality.eaqi, 22)
        self.assertEqual(result.air_quality.category, "Fair")
        self.assertIsNotNone(result.outdoor_window)
        self.assertEqual(len(result.hourly), 48)
        self.assertEqual(len(result.daily), 7)

    def test_low_agreement_and_severe_advisories_in_standalone(self) -> None:
        base_epoch = int(datetime(2026, 12, 26, 12, 0, tzinfo=timezone.utc).timestamp())
        m1 = _extract_open_meteo_hourly(
            "ecmwf_ifs025",
            "ECMWF IFS",
            "ECMWF",
            self._build_om_payload(base_epoch, 24, temp_offset=0.0, wind_gust=26.0, wmo_code=95),
        )
        m2 = _extract_open_meteo_hourly(
            "gfs_seamless",
            "NOAA GFS",
            "GFS",
            self._build_om_payload(base_epoch, 24, temp_offset=6.5, wind_gust=24.0, wmo_code=95),
        )
        result = compute_standalone_consensus(
            city_name="Stormville",
            latitude=45.0,
            longitude=2.0,
            model_series=[m1, m2],
            now_epoch=base_epoch,
        )
        self.assertEqual(result.current.temperature_spread_c, 6.5)
        self.assertEqual(result.current.agreement, AGREEMENT_LOW)
        adv_ids = {a["id"] for a in result.advisories}
        self.assertIn("standalone-wind", adv_ids)
        self.assertIn("standalone-thunderstorm", adv_ids)

    async def test_standalone_client_survives_partial_model_outage(self) -> None:
        base_epoch = (int(datetime.now(tz=timezone.utc).timestamp()) // 3600) * 3600
        good_om = self._build_om_payload(base_epoch, 72)
        session = _FakeSession(
            {
                "models=ecmwf_ifs025": (200, good_om),
                "models=gfs_seamless": asyncio.TimeoutError(),
                "models=icon_seamless": (200, good_om),
                "models=meteofrance_seamless": (503, {}),
                "models=gem_seamless": (200, good_om),
                "api.met.no": aiohttp.ClientError("blocked"),
                "air-quality-api.open-meteo.com": (
                    200,
                    {"hourly": {"time": [base_epoch], "european_aqi": [18], "pm2_5": [4.2]}},
                ),
            }
        )
        client = SkysplitApiClient(session)
        data = await client.async_get_weather_standalone(
            city_name="Madrid",
            latitude=40.4168,
            longitude=-3.7038,
        )
        self.assertEqual(data.current.active_model_count, 3)
        self.assertEqual(data.air_quality.eaqi, 18)


class TestEntitiesAndLifecycle(unittest.IsolatedAsyncioTestCase):
    """Test WeatherEntity, SensorEntity, BinarySensorEntity, setup/unload, and Diagnostics."""

    async def _create_mesh_coordinator(
        self,
        fixture: dict[str, Any] | None = None,
    ) -> tuple[HomeAssistant, ConfigEntry, SkysplitDataUpdateCoordinator]:
        peer = "http://macbook.tailnet.ts.net:47836"
        payload = fixture if fixture is not None else _mesh_weather_fixture()
        session = _FakeSession({f"{peer}/api/v1/weather?city=3117735": (200, payload)})
        hass = HomeAssistant(session=session)
        entry = ConfigEntry(
            entry_id="entry_madrid",
            title="Skysplit Madrid",
            data={
                CONF_MODE: MODE_MESH,
                CONF_PEERS: peer,
                CONF_CITY_ID: "3117735",
                CONF_CITY_NAME: "Madrid",
                CONF_POLL_INTERVAL: 10,
            },
        )
        coordinator = SkysplitDataUpdateCoordinator(hass, entry, SkysplitApiClient(session))
        await coordinator.async_config_entry_first_refresh()
        hass.data.setdefault(DOMAIN, {})[entry.entry_id] = coordinator
        return hass, entry, coordinator

    async def test_weather_entity_units_forecasts_and_attributes(self) -> None:
        hass, entry, _coord = await self._create_mesh_coordinator()
        added: list[SkysplitWeatherEntity] = []
        await async_setup_weather(hass, entry, added.extend)
        self.assertEqual(len(added), 1)
        entity = added[0]

        self.assertEqual(entity._attr_native_temperature_unit, UnitOfTemperature.CELSIUS)
        self.assertEqual(entity._attr_native_wind_speed_unit, UnitOfSpeed.METERS_PER_SECOND)
        self.assertEqual(entity._attr_native_pressure_unit, UnitOfPressure.HPA)
        self.assertEqual(entity._attr_native_precipitation_unit, UnitOfPrecipitationDepth.MILLIMETERS)
        self.assertEqual(
            entity._attr_supported_features,
            WeatherEntityFeature.FORECAST_HOURLY | WeatherEntityFeature.FORECAST_DAILY,
        )

        self.assertEqual(entity.condition, "partlycloudy")
        self.assertEqual(entity.native_temperature, 14.2)
        self.assertEqual(entity.native_apparent_temperature, 13.1)
        self.assertEqual(entity.humidity, 62.0)
        self.assertEqual(entity.native_wind_speed, 3.4)
        self.assertEqual(entity.wind_bearing, 240.0)
        self.assertEqual(entity.native_pressure, 1018.5)
        self.assertEqual(entity.uv_index, 3.2)

        attrs = entity.extra_state_attributes
        self.assertEqual(attrs["model_count"], 7)
        self.assertTrue(attrs["accuracy_weighted"])
        self.assertTrue(attrs["accuracy_mesh_active"])
        self.assertEqual(attrs["active_peer"], "http://macbook.tailnet.ts.net:47836")
        self.assertEqual([m["id"] for m in attrs["models"]], ["ecmwf_ifs", "aemet"])
        self.assertIn("solar", attrs)

        hourly = await entity.async_forecast_hourly()
        self.assertEqual(len(hourly), 2)
        self.assertEqual(hourly[0]["native_temperature"], 15.0)
        self.assertEqual(hourly[1]["condition"], "rainy")
        self.assertEqual(hourly[1]["native_precipitation"], 1.2)

        daily = await entity.async_forecast_daily()
        self.assertEqual(len(daily), 2)
        self.assertEqual(daily[0]["native_temperature"], 17.5)
        self.assertEqual(daily[0]["native_templow"], 6.2)
        self.assertEqual(daily[1]["condition"], "sunny")

    async def test_all_sensors_in_mesh_and_standalone(self) -> None:
        hass, entry, _coord = await self._create_mesh_coordinator()
        sensors: list[Any] = []
        await async_setup_sensors(hass, entry, sensors.extend)
        by_key = {s.entity_description.key: s for s in sensors}

        expected_keys = {
            "temperature_spread",
            "model_agreement",
            "active_models_count",
            "most_accurate_model",
            "accuracy_leader_score",
            "rain_approaching",
            "air_quality_eaqi",
            "uv_index",
            "pressure_trend_3h",
            "best_outdoor_window",
            "connected_peers",
        }
        self.assertEqual(set(by_key.keys()), expected_keys)
        self.assertEqual(by_key["temperature_spread"].native_value, 1.1)
        self.assertEqual(by_key["model_agreement"].native_value, "high")
        self.assertEqual(by_key["active_models_count"].native_value, 7)
        self.assertEqual(by_key["most_accurate_model"].native_value, "ECMWF IFS")
        self.assertEqual(len(by_key["most_accurate_model"].extra_state_attributes["models"]), 2)
        self.assertEqual(by_key["accuracy_leader_score"].native_value, 88.4)
        self.assertEqual(by_key["rain_approaching"].native_value, "Rain in ~45 min (5/7 models)")
        self.assertEqual(by_key["rain_approaching"].extra_state_attributes["minutes_until_rain"], 45)
        self.assertEqual(by_key["air_quality_eaqi"].native_value, 28)
        self.assertEqual(by_key["air_quality_eaqi"].extra_state_attributes["pm25"], 8.4)
        self.assertEqual(by_key["air_quality_eaqi"].extra_state_attributes["pm10"], 14.2)
        self.assertEqual(by_key["air_quality_eaqi"].extra_state_attributes["o3"], 52.0)
        self.assertEqual(by_key["uv_index"].native_value, 3.2)
        self.assertEqual(by_key["uv_index"].extra_state_attributes["uv_peak_today"], 4.8)
        self.assertEqual(by_key["pressure_trend_3h"].native_value, -1.4)
        self.assertEqual(by_key["pressure_trend_3h"].extra_state_attributes["direction"], "falling")
        self.assertEqual(by_key["best_outdoor_window"].native_value, "13:00–17:00")
        self.assertEqual(by_key["connected_peers"].native_value, 3)

        # In Standalone mode, connected_peers should NOT be registered.
        standalone_entry = ConfigEntry(
            entry_id="entry_standalone",
            title="Skysplit Madrid",
            data={
                CONF_MODE: MODE_STANDALONE,
                CONF_CITY_NAME: "Madrid",
                CONF_LATITUDE: 40.4168,
                CONF_LONGITUDE: -3.7038,
            },
        )
        standalone_coord = SkysplitDataUpdateCoordinator(hass, standalone_entry, SkysplitApiClient(_FakeSession({})))
        standalone_coord.data = parse_mesh_weather_payload(_mesh_weather_fixture())
        hass.data[DOMAIN][standalone_entry.entry_id] = standalone_coord
        standalone_sensors: list[Any] = []
        await async_setup_sensors(hass, standalone_entry, standalone_sensors.extend)
        self.assertNotIn("connected_peers", {s.entity_description.key for s in standalone_sensors})
        self.assertEqual(len(standalone_sensors), 10)

    async def test_all_binary_sensors(self) -> None:
        fixture = _mesh_weather_fixture()
        fixture["current"]["agreement"] = AGREEMENT_LOW
        fixture["current"]["temperatureSpreadC"] = 4.6
        hass, entry, _coord = await self._create_mesh_coordinator(fixture)
        bs_list: list[Any] = []
        await async_setup_binary_sensors(hass, entry, bs_list.extend)
        by_key = {b.entity_description.key: b for b in bs_list}

        self.assertEqual(
            set(by_key.keys()),
            {"severe_weather_alert", "rain_approaching", "high_forecast_uncertainty"},
        )
        self.assertEqual(
            by_key["severe_weather_alert"].entity_description.device_class,
            BinarySensorDeviceClass.SAFETY,
        )
        self.assertTrue(by_key["severe_weather_alert"].is_on)
        self.assertEqual(by_key["severe_weather_alert"].extra_state_attributes["count"], 2)
        self.assertEqual(
            by_key["severe_weather_alert"].extra_state_attributes["highest_severity"],
            "severe",
        )

        self.assertEqual(
            by_key["rain_approaching"].entity_description.device_class,
            BinarySensorDeviceClass.MOISTURE,
        )
        self.assertTrue(by_key["rain_approaching"].is_on)

        self.assertEqual(
            by_key["high_forecast_uncertainty"].entity_description.device_class,
            BinarySensorDeviceClass.PROBLEM,
        )
        self.assertTrue(by_key["high_forecast_uncertainty"].is_on)

        # Flip agreement to medium and remove advisories -> both should turn False.
        fixture["current"]["agreement"] = AGREEMENT_MEDIUM
        fixture["advisories"] = []
        fixture["rainApproaching"]["approaching"] = False
        hass2, entry2, _coord2 = await self._create_mesh_coordinator(fixture)
        bs_list2: list[Any] = []
        await async_setup_binary_sensors(hass2, entry2, bs_list2.extend)
        by_key2 = {b.entity_description.key: b for b in bs_list2}
        self.assertFalse(by_key2["severe_weather_alert"].is_on)
        self.assertFalse(by_key2["rain_approaching"].is_on)
        self.assertFalse(by_key2["high_forecast_uncertainty"].is_on)

    async def test_setup_and_unload_entry(self) -> None:
        peer = "http://macbook.tailnet.ts.net:47836"
        session = _FakeSession({f"{peer}/api/v1/weather?city=3117735": (200, _mesh_weather_fixture())})
        hass = HomeAssistant(session=session)
        entry = ConfigEntry(
            entry_id="lifecycle_entry",
            title="Skysplit Madrid",
            data={
                CONF_MODE: MODE_MESH,
                CONF_PEERS: peer,
                CONF_CITY_ID: "3117735",
                CONF_CITY_NAME: "Madrid",
            },
        )
        ok = await async_setup_entry(hass, entry)
        self.assertTrue(ok)
        self.assertIn("lifecycle_entry", hass.data[DOMAIN])
        self.assertEqual(
            hass.config_entries.forwarded,
            [("lifecycle_entry", ["weather", "sensor", "binary_sensor"])],
        )

        unloaded = await async_unload_entry(hass, entry)
        self.assertTrue(unloaded)
        self.assertNotIn("lifecycle_entry", hass.data[DOMAIN])

    async def test_diagnostics_redaction(self) -> None:
        hass, entry, _coord = await self._create_mesh_coordinator()
        # Inject extra sensitive fields into entry options to ensure recursive redaction.
        entry.options = {
            CONF_PEERS: "http://100.64.12.34:47836, http://secret-mac.tailnet.ts.net:47836",
            "api_key": "aemet-super-secret-key",
            "sync_passphrase": "horse-battery-staple",
            "nested": {"auth_token": "tok_123456"},
        }
        diag = await async_get_config_entry_diagnostics(hass, entry)
        serialized = json.dumps(diag)

        self.assertEqual(diag["entry"]["data"]["peers"], REDACTED)
        self.assertEqual(diag["entry"]["options"]["peers"], REDACTED)
        self.assertEqual(diag["entry"]["options"]["api_key"], REDACTED)
        self.assertEqual(diag["entry"]["options"]["sync_passphrase"], REDACTED)
        self.assertEqual(diag["entry"]["options"]["nested"]["auth_token"], REDACTED)
        self.assertEqual(diag["weather"]["active_peer"], REDACTED)
        self.assertEqual(diag["weather"]["source_device"], REDACTED)
        self.assertEqual(diag["weather"]["latitude"], REDACTED)
        self.assertEqual(diag["weather"]["longitude"], REDACTED)

        for leaked in (
            "100.64.12.34",
            "secret-mac.tailnet.ts.net",
            "macbook.tailnet.ts.net",
            "aemet-super-secret-key",
            "horse-battery-staple",
            "tok_123456",
            "MacBook Pro",
        ):
            self.assertNotIn(leaked, serialized)

        # Verify standalone helper redacts tuples and arbitrary token keys too.
        redacted = redact_sensitive_data({"custom_secret_val": "xyz", "ok": 42})
        self.assertEqual(redacted, {"custom_secret_val": REDACTED, "ok": 42})


class TestConfigAndOptionsFlow(unittest.IsolatedAsyncioTestCase):
    """Test UI Config Flow and Options Flow happy & error paths."""

    async def test_mesh_config_flow_happy_path_and_failover(self) -> None:
        peer1 = "http://asleep.tailnet.ts.net:47836"
        peer2 = "http://awake.tailnet.ts.net:47836"
        session = _FakeSession(
            {
                f"{peer1}/api/v1/health": asyncio.TimeoutError(),
                f"{peer2}/api/v1/health": (200, {"status": "ok", "service": "skysplit"}),
                f"{peer2}/api/v1/cities": (
                    200,
                    {
                        "activeCityId": "3117735",
                        "cities": [
                            {
                                "id": "3117735",
                                "coordKey": "40.42,-3.70",
                                "name": "Madrid",
                                "country": "Spain",
                                "isActive": True,
                            },
                            {
                                "id": "2267057",
                                "coordKey": "38.72,-9.14",
                                "name": "Lisbon",
                                "country": "Portugal",
                                "isActive": False,
                            },
                        ],
                    },
                ),
            }
        )
        flow = SkysplitConfigFlow()
        flow.hass = HomeAssistant(session=session)

        res1 = await flow.async_step_user()
        self.assertEqual(res1["step_id"], "user")

        res2 = await flow.async_step_user({CONF_MODE: MODE_MESH})
        self.assertEqual(res2["step_id"], "mesh")

        res3 = await flow.async_step_mesh(
            {CONF_PEERS: "asleep.tailnet.ts.net, awake.tailnet.ts.net:47836", CONF_POLL_INTERVAL: 15}
        )
        self.assertEqual(res3["step_id"], "mesh_city")
        self.assertEqual(res3["description_placeholders"]["active_peer"], peer2)

        res4 = await flow.async_step_mesh_city({CONF_CITY_ID: "2267057"})
        self.assertEqual(res4["type"], "create_entry")
        self.assertEqual(res4["title"], "Skysplit Lisbon")
        self.assertEqual(res4["unique_id"], "mesh:38.72,-9.14")
        self.assertEqual(res4["data"][CONF_CITY_ID], "38.72,-9.14")
        self.assertEqual(res4["data"][CONF_POLL_INTERVAL], 15)

    async def test_mesh_config_flow_error_paths(self) -> None:
        flow = SkysplitConfigFlow()
        flow.hass = HomeAssistant(session=_FakeSession({}))

        # Invalid URL scheme
        res_bad = await flow.async_step_mesh({CONF_PEERS: "ftp://100.64.0.1:47836"})
        self.assertEqual(res_bad["errors"]["base"], "invalid_peers")

        # Cannot connect
        res_conn = await flow.async_step_mesh({CONF_PEERS: "100.64.0.99"})
        self.assertEqual(res_conn["errors"]["base"], "cannot_connect")

        # Empty cities returned
        peer = "http://100.64.0.5:47836"
        flow.hass = HomeAssistant(
            session=_FakeSession(
                {
                    f"{peer}/api/v1/health": (200, {"status": "ok", "service": "skysplit"}),
                    f"{peer}/api/v1/cities": (200, {"activeCityId": None, "cities": []}),
                }
            )
        )
        res_empty = await flow.async_step_mesh({CONF_PEERS: "100.64.0.5"})
        self.assertEqual(res_empty["errors"]["base"], "no_cities")

    async def test_standalone_config_flow_validation_and_duplicate_abort(self) -> None:
        flow = SkysplitConfigFlow()
        flow.hass = HomeAssistant()

        res_name = await flow.async_step_standalone(
            {CONF_CITY_NAME: "   ", CONF_LATITUDE: 40.4, CONF_LONGITUDE: -3.7}
        )
        self.assertEqual(res_name["errors"]["base"], "invalid_city_name")

        res_coords = await flow.async_step_standalone(
            {CONF_CITY_NAME: "Mars", CONF_LATITUDE: 120.0, CONF_LONGITUDE: -3.7}
        )
        self.assertEqual(res_coords["errors"]["base"], "invalid_coordinates")

        res_ok = await flow.async_step_standalone(
            {
                CONF_CITY_NAME: "Madrid",
                CONF_LATITUDE: 40.4168,
                CONF_LONGITUDE: -3.7038,
                CONF_POLL_INTERVAL: 5,
            }
        )
        self.assertEqual(res_ok["type"], "create_entry")
        self.assertEqual(res_ok["unique_id"], "standalone:40.42,-3.70")

        # Duplicate unique_id aborts cleanly.
        flow._existing_unique_ids.add("standalone:40.42,-3.70")
        with self.assertRaises(AbortFlow) as ctx:
            await flow.async_step_standalone(
                {CONF_CITY_NAME: "Madrid", CONF_LATITUDE: 40.4168, CONF_LONGITUDE: -3.7038}
            )
        self.assertEqual(ctx.exception.reason, "already_configured")

    async def test_options_flow_mesh_and_standalone(self) -> None:
        peer = "http://100.64.0.77:47836"
        entry = ConfigEntry(
            entry_id="opt_mesh",
            data={
                CONF_MODE: MODE_MESH,
                CONF_PEERS: "http://100.64.0.1:47836",
                CONF_POLL_INTERVAL: 10,
            },
        )
        opt_flow = SkysplitConfigFlow.async_get_options_flow(entry)
        self.assertIsInstance(opt_flow, SkysplitOptionsFlow)
        opt_flow.hass = HomeAssistant(
            session=_FakeSession({f"{peer}/api/v1/health": (200, {"status": "ok"})})
        )

        # Invalid peer rejected
        res_err = await opt_flow.async_step_init({CONF_PEERS: "file:///bad", CONF_POLL_INTERVAL: 10})
        self.assertEqual(res_err["errors"]["base"], "invalid_peers")

        # Unreachable peer rejected
        res_conn = await opt_flow.async_step_init({CONF_PEERS: "100.64.0.99", CONF_POLL_INTERVAL: 10})
        self.assertEqual(res_conn["errors"]["base"], "cannot_connect")

        # Reachable peer updates options cleanly
        res_ok = await opt_flow.async_step_init({CONF_PEERS: "100.64.0.77", CONF_POLL_INTERVAL: 20})
        self.assertEqual(res_ok["type"], "create_entry")
        self.assertEqual(res_ok["data"], {CONF_PEERS: peer, CONF_POLL_INTERVAL: 20})

        # Standalone options flow updates poll interval directly
        st_entry = ConfigEntry(
            entry_id="opt_st",
            data={CONF_MODE: MODE_STANDALONE, CONF_POLL_INTERVAL: 10},
        )
        st_opt = SkysplitOptionsFlow(st_entry)
        st_opt.hass = HomeAssistant()
        res_st = await st_opt.async_step_init({CONF_POLL_INTERVAL: 30})
        self.assertEqual(res_st["type"], "create_entry")
        self.assertEqual(res_st["data"], {CONF_POLL_INTERVAL: 30})


class TestAccuracyEndpointAndMetadata(unittest.IsolatedAsyncioTestCase):
    """Test /api/v1/accuracy failover and HACS/manifest/translations metadata integrity."""

    async def test_accuracy_endpoint_failover(self) -> None:
        peer1 = "http://100.64.0.10:47836"
        peer2 = "http://100.64.0.20:47836"
        acc_payload = {
            "schemaVersion": 1,
            "updatedAt": "2026-12-26T10:00:00Z",
            "meshActive": True,
            "peerCount": 2,
            "cities": [
                {
                    "coordKey": "40.42,-3.70",
                    "cityName": "Madrid",
                    "leaderModelId": "ecmwf_ifs",
                    "leaderModelName": "ECMWF IFS",
                    "leaderScore": 89.5,
                    "totalSamples": 312,
                    "models": [],
                }
            ],
        }
        session = _FakeSession(
            {
                f"{peer1}/api/v1/accuracy?city=Madrid": asyncio.TimeoutError(),
                f"{peer2}/api/v1/accuracy?city=Madrid": (200, acc_payload),
            }
        )
        client = SkysplitApiClient(session)
        active_peer, data = await client.async_get_accuracy_mesh([peer1, peer2], city="Madrid")
        self.assertEqual(active_peer, peer2)
        self.assertTrue(data["meshActive"])
        self.assertEqual(data["cities"][0]["leaderModelId"], "ecmwf_ifs")

    def test_manifest_hacs_and_translations_valid(self) -> None:
        hacs_path = HA_ROOT / "hacs.json"
        comp_dir = HA_ROOT / "custom_components" / "skysplit"
        manifest = json.loads((comp_dir / "manifest.json").read_text(encoding="utf-8"))
        hacs = json.loads(hacs_path.read_text(encoding="utf-8"))
        strings = json.loads((comp_dir / "strings.json").read_text(encoding="utf-8"))
        en_trans = json.loads((comp_dir / "translations" / "en.json").read_text(encoding="utf-8"))

        self.assertEqual(hacs["name"], "Skysplit")
        self.assertEqual(manifest["domain"], "skysplit")
        self.assertEqual(manifest["name"], "Skysplit")
        self.assertTrue(manifest["config_flow"])
        self.assertEqual(manifest["iot_class"], "local_polling")
        self.assertEqual(manifest["integration_type"], "service")
        self.assertEqual(manifest["version"], "1.0.1")
        self.assertEqual(manifest["requirements"], [])
        self.assertEqual(strings, en_trans)


class TestAdversarialHardening(unittest.IsolatedAsyncioTestCase):
    """Pass 10 adversarial regression tests for failover, security, lifecycle, and HA limits."""

    async def test_multi_peer_failover_adversarial_responses(self) -> None:
        """Peer 1 returning 500/404/403/truncated/non-object/NaN/Inf/>2MB/empty fails over to Peer 2."""
        peer1 = "http://100.64.0.10:47836"
        peer2 = "http://100.64.0.20:47836"
        good = _mesh_weather_fixture()
        oversized_bytes = b'{"pad":"' + (b"x" * (2 * 1024 * 1024 + 64)) + b'"}'

        bad_responses: list[tuple[str, Any]] = [
            ("http_500", _FakeResponse(500, {"error": "internal"})),
            ("http_404", _FakeResponse(404, {"error": "city_not_found"})),
            ("http_403", _FakeResponse(403, {"error": "forbidden"})),
            ("truncated_json", _FakeResponse(200, None, raw_body=b'{"city":{"name":"Mad')),
            ("non_json_html", _FakeResponse(200, None, raw_body=b"<html>502 Bad Gateway</html>")),
            ("json_list", _FakeResponse(200, None, raw_body=b"[1, 2, 3]")),
            ("json_string", _FakeResponse(200, None, raw_body=b'"hello"')),
            ("json_null", _FakeResponse(200, None, raw_body=b"null")),
            ("json_empty_object", _FakeResponse(200, None, raw_body=b"{}")),
            (
                "json_nan_number",
                _FakeResponse(
                    200,
                    None,
                    raw_body=b'{"city":{"name":"Madrid"},"current":{"temperatureC":NaN}}',
                ),
            ),
            (
                "json_infinity_number",
                _FakeResponse(
                    200,
                    None,
                    raw_body=b'{"city":{"name":"Madrid"},"current":{"temperatureC":Infinity}}',
                ),
            ),
            (
                "oversized_content_length",
                _FakeResponse(
                    200,
                    good,
                    headers={"Content-Length": str(3 * 1024 * 1024)},
                ),
            ),
            (
                "oversized_stream_body",
                _FakeResponse(200, None, raw_body=oversized_bytes),
            ),
            ("timeout", asyncio.TimeoutError()),
        ]

        for label, bad_resp in bad_responses:
            with self.subTest(case=label):
                session = _FakeSession(
                    {
                        f"{peer1}/api/v1/weather?city=40.42%2C-3.70": bad_resp,
                        f"{peer2}/api/v1/weather?city=40.42%2C-3.70": (200, good),
                    }
                )
                client = SkysplitApiClient(session)
                data = await client.async_get_weather_mesh([peer1, peer2], city="40.42,-3.70")
                self.assertEqual(data.active_peer, peer2)
                self.assertEqual(data.city_name, "Madrid")

    def test_peer_url_adversarial_validation_and_cap(self) -> None:
        """Reject injection vectors, enforce IPv6 bracketing, and cap peer count at 8."""
        # Valid IPv6 variants
        self.assertEqual(
            normalize_peer_url("fd7a:115c:a1e0::1"),
            "http://[fd7a:115c:a1e0::1]:47836",
        )
        self.assertEqual(
            normalize_peer_url("[fd7a:115c:a1e0::1]:47836"),
            "http://[fd7a:115c:a1e0::1]:47836",
        )
        self.assertEqual(
            normalize_peer_url("[fd7a:115c:a1e0::1]"),
            "http://[fd7a:115c:a1e0::1]:47836",
        )
        self.assertEqual(
            normalize_peer_url("http://[fd7a:115c:a1e0::1]:47836/"),
            "http://[fd7a:115c:a1e0::1]:47836",
        )

        # Exactly 8 peers allowed; 9 peers rejected
        eight = [f"100.64.0.{i}" for i in range(1, 9)]
        self.assertEqual(len(parse_peer_urls(eight)), 8)
        nine = [f"100.64.0.{i}" for i in range(1, 10)]
        with self.assertRaises(SkysplitInvalidPeerError):
            parse_peer_urls(nine)

        # Reject dangerous schemes, credentials, control chars, query/fragment, bad IPv6
        for bad in (
            "javascript:alert(1)",
            "javascript:80",
            "file:///etc/passwd",
            "file:/etc/passwd",
            "ftp://100.64.0.1:47836",
            "data:text/html,<h1>x</h1>",
            "ws://100.64.0.1:47836",
            "http://user:pass@100.64.0.1:47836",
            "user:pass@100.64.0.1:47836",
            "http://@100.64.0.1:47836",
            "http://100.64.0.1:47836#",
            "http://100.64.0.1:47836?",
            "http://100.64.0.1:47836#frag",
            "http://100.64.0.1:47836?a=1",
            "http://100.64.0.1\\@evil.com:47836",
            "100.64.0.1\x00:47836",
            "100.64.0.1\x7f:47836",
            "100.64.0.1\t:47836",
            "http://[not-an-ipv6]:47836",
            "fe80::1%eth0",
            "[fe80::1%eth0]:47836",
            "100.64.0.1:0",
            "999.999.999.999:47836",
            "-badhost.local:47836",
        ):
            with self.subTest(bad=bad):
                with self.assertRaises(SkysplitInvalidPeerError):
                    normalize_peer_url(bad)

    async def test_unique_id_normalization_and_standalone_bounds(self) -> None:
        """Canonical coordKey/folded-name deduplication and strict lat/lon bounds."""
        peer = "http://100.64.0.1:47836"
        # Mesh city with non-canonical coordKey spacing/precision normalizes to canonical coordKey
        session = _FakeSession(
            {
                f"{peer}/api/v1/health": (200, {"status": "ok"}),
                f"{peer}/api/v1/cities": (
                    200,
                    {
                        "activeCityId": "c1",
                        "cities": [
                            {
                                "id": "c1",
                                "coordKey": " 40.4168 , -3.7038 ",
                                "name": "Madrid",
                                "latitude": 40.4168,
                                "longitude": -3.7038,
                            },
                            {
                                "id": "  MÁLAGA  ",
                                "name": "Málaga",
                            },
                        ],
                    },
                ),
            }
        )
        flow = SkysplitConfigFlow()
        flow.hass = HomeAssistant(session=session)
        await flow.async_step_mesh({CONF_PEERS: peer, CONF_POLL_INTERVAL: 10})
        res_coord = await flow.async_step_mesh_city({CONF_CITY_ID: "c1"})
        self.assertEqual(res_coord["unique_id"], "mesh:40.42,-3.70")

        # Duplicate with folded fallback id aborts cleanly
        flow2 = SkysplitConfigFlow()
        flow2.hass = HomeAssistant(session=session)
        flow2._existing_unique_ids.add("mesh:málaga")
        await flow2.async_step_mesh({CONF_PEERS: peer, CONF_POLL_INTERVAL: 10})
        with self.assertRaises(AbortFlow) as ctx:
            await flow2.async_step_mesh_city({CONF_CITY_ID: "  MÁLAGA  "})
        self.assertEqual(ctx.exception.reason, "already_configured")

        # Standalone bounds reject NaN, Inf, bool, out-of-range
        st_flow = SkysplitConfigFlow()
        st_flow.hass = HomeAssistant()
        for bad_lat, bad_lon in (
            (float("nan"), 0.0),
            (0.0, float("inf")),
            (float("-inf"), 0.0),
            (90.0001, 0.0),
            (-90.0001, 0.0),
            (0.0, 180.0001),
            (0.0, -180.0001),
            (True, 0.0),
            (0.0, False),
        ):
            with self.subTest(lat=bad_lat, lon=bad_lon):
                res = await st_flow.async_step_standalone(
                    {CONF_CITY_NAME: "Test", CONF_LATITUDE: bad_lat, CONF_LONGITUDE: bad_lon}
                )
                self.assertEqual(res["errors"]["base"], "invalid_coordinates")

        # Antimeridian/signed-zero duplicates collapse to the same unique_id
        st_flow._existing_unique_ids.add("standalone:0.00,0.00")
        with self.assertRaises(AbortFlow):
            await st_flow.async_step_standalone(
                {CONF_CITY_NAME: "Null Island", CONF_LATITUDE: -0.001, CONF_LONGITUDE: -0.002}
            )

    async def test_options_update_reload_and_clean_unload(self) -> None:
        """OptionsFlow rejects >8 peers, update listener triggers reload, unload removes DOMAIN."""
        peer1 = "http://100.64.0.1:47836"
        peer2 = "http://100.64.0.2:47836"
        session = _FakeSession(
            {
                f"{peer1}/api/v1/weather?city=40.42%2C-3.70": (200, _mesh_weather_fixture()),
                f"{peer2}/api/v1/health": (200, {"status": "ok"}),
                f"{peer2}/api/v1/weather?city=40.42%2C-3.70": (200, _mesh_weather_fixture()),
            }
        )
        hass = HomeAssistant(session=session)
        entry = ConfigEntry(
            entry_id="reload_entry",
            title="Skysplit Madrid",
            data={
                CONF_MODE: MODE_MESH,
                CONF_PEERS: peer1,
                CONF_CITY_ID: "40.42,-3.70",
                CONF_CITY_NAME: "Madrid",
                CONF_POLL_INTERVAL: 10,
            },
        )
        self.assertTrue(await async_setup_entry(hass, entry))
        self.assertEqual(len(entry._update_listeners), 1)
        self.assertEqual(len(entry._unload_callbacks), 1)

        # OptionsFlow rejects >8 peers before saving
        opt_flow = SkysplitConfigFlow.async_get_options_flow(entry)
        opt_flow.hass = hass
        too_many = ", ".join(f"100.64.0.{i}" for i in range(1, 10))
        res_too_many = await opt_flow.async_step_init(
            {CONF_PEERS: too_many, CONF_POLL_INTERVAL: 15}
        )
        self.assertEqual(res_too_many["errors"]["base"], "invalid_peers")

        # Valid options update saves and invoking update listener triggers async_reload
        res_ok = await opt_flow.async_step_init({CONF_PEERS: peer2, CONF_POLL_INTERVAL: 25})
        self.assertEqual(res_ok["type"], "create_entry")
        entry.options = dict(res_ok["data"])
        await entry._update_listeners[0](hass, entry)
        self.assertEqual(hass.config_entries.reloaded, ["reload_entry"])

        # Unload cleans up entry cleanly from hass.data[DOMAIN]
        self.assertTrue(await async_unload_entry(hass, entry))
        self.assertNotIn("reload_entry", hass.data[DOMAIN])
        self.assertEqual(hass.data[DOMAIN], {})

        # Re-setup with updated options picks up peer2 and new 25m poll interval
        self.assertTrue(await async_setup_entry(hass, entry))
        reloaded_coord = hass.data[DOMAIN]["reload_entry"]
        self.assertEqual(reloaded_coord.active_peer, peer2)
        self.assertEqual(reloaded_coord.update_interval, timedelta(minutes=25))
        self.assertTrue(await async_unload_entry(hass, entry))
        self.assertNotIn("reload_entry", hass.data[DOMAIN])

        # Setup failure rolls back coordinator registration cleanly
        async def _boom(_entry: Any, _platforms: list[str]) -> None:
            raise RuntimeError("platform setup failed")

        hass.config_entries.async_forward_entry_setups = _boom
        with self.assertRaises(RuntimeError):
            await async_setup_entry(hass, entry)
        self.assertNotIn("reload_entry", hass.data[DOMAIN])

    async def test_entity_255_char_state_limit_and_invalid_condition(self) -> None:
        """String sensors strictly bound native_value <= 120 chars (<= 255) with full detail in attrs."""
        fixture = _mesh_weather_fixture()
        long_outdoor = "Sunny & mild outdoor window with low wind " + ("details " * 50) + "\nline2"
        long_rain = "Heavy convective shower band approaching from west " + ("details " * 50)
        long_leader = "Super-Verbose-Ensemble-Model-Name-" + ("X" * 300)
        fixture["outdoorWindow"]["summary"] = long_outdoor
        fixture["rainApproaching"]["summary"] = long_rain
        fixture["accuracy"]["leaderModelName"] = long_leader
        # Oversized invalid explicit condition when wmoCode is omitted must not leak into weather.condition
        fixture["current"]["wmoCode"] = None
        fixture["current"]["condition"] = "invalid_condition_" + ("Z" * 300)
        fixture["current"]["cloudCoverPct"] = 10.0
        fixture["current"]["isDay"] = True

        peer = "http://100.64.0.1:47836"
        session = _FakeSession({f"{peer}/api/v1/weather?city=3117735": (200, fixture)})
        hass = HomeAssistant(session=session)
        entry = ConfigEntry(
            entry_id="state_limit_entry",
            title="Skysplit Madrid",
            data={
                CONF_MODE: MODE_MESH,
                CONF_PEERS: peer,
                CONF_CITY_ID: "3117735",
                CONF_CITY_NAME: "Madrid",
            },
        )
        coord = SkysplitDataUpdateCoordinator(hass, entry, SkysplitApiClient(session))
        await coord.async_config_entry_first_refresh()
        hass.data.setdefault(DOMAIN, {})[entry.entry_id] = coord

        weather_list: list[SkysplitWeatherEntity] = []
        await async_setup_weather(hass, entry, weather_list.extend)
        weather = weather_list[0]
        # Falls back to metric-derived valid HA condition ("sunny"), not invalid 300-char string
        self.assertEqual(weather.condition, "sunny")

        sensors: list[Any] = []
        await async_setup_sensors(hass, entry, sensors.extend)
        by_key = {s.entity_description.key: s for s in sensors}

        for key in ("best_outdoor_window", "rain_approaching", "most_accurate_model"):
            val = by_key[key].native_value
            self.assertIsInstance(val, str)
            self.assertLessEqual(len(val), 120)
            self.assertLessEqual(len(val), 255)
            self.assertNotIn("\n", val)
            self.assertTrue(val.endswith("…"))

        # Full untruncated detail preserved in extra_state_attributes
        self.assertEqual(by_key["best_outdoor_window"].extra_state_attributes["summary"], long_outdoor.strip())
        self.assertEqual(by_key["rain_approaching"].extra_state_attributes["summary"], long_rain.strip())
        self.assertEqual(
            by_key["most_accurate_model"].extra_state_attributes["leader_model_name"],
            long_leader.strip(),
        )

    async def test_partial_forecasts_invalid_iso_nan_and_availability_transitions(self) -> None:
        """Invalid ISO timestamps skipped, NaN/Inf sanitized, and entity availability transitions cleanly."""
        fixture = _mesh_weather_fixture()
        fixture["updatedAt"] = "not-a-timestamp"
        fixture["current"]["wmoCode"] = None
        fixture["current"].pop("isDay", None)
        fixture["current"]["condition"] = None
        fixture["current"]["cloudCoverPct"] = None
        fixture["current"]["precipitationMm"] = None
        fixture["current"]["windSpeedMs"] = None
        fixture["hourly"] = [
            {"datetime": "not-an-iso-date", "temperatureC": 10.0},
            {"datetime": "2026-99-99T99:99:99Z", "temperatureC": 11.0},
            {"datetime": "2026-12-26T13:00:00Z", "temperatureC": 14.5},
        ]
        fixture["daily"] = [
            {"datetime": "invalid-day", "temperatureMaxC": 20.0},
        ]

        # Test programmatic NaN/Inf resilience in const helpers & _safe_int
        from custom_components.skysplit.api import _safe_int
        from custom_components.skysplit.const import eaqi_category

        self.assertIsNone(_safe_int(float("inf")))
        self.assertIsNone(_safe_int(float("-inf")))
        self.assertIsNone(_safe_int(float("nan")))
        self.assertIsNone(wmo_to_ha_condition(True))
        self.assertIsNone(wmo_to_ha_condition(False))
        self.assertIsNone(eaqi_category(float("nan")))
        self.assertIsNone(eaqi_category(float("inf")))
        self.assertIsNone(eaqi_category(True))
        self.assertIsNone(derive_ha_condition(None, cloud_cover_pct=float("nan"), precipitation_mm=float("nan")))

        peer = "http://100.64.0.1:47836"
        state = {"fail": False}

        def _handler(_url: str, _headers: Any) -> Any:
            if state["fail"]:
                return asyncio.TimeoutError()
            return (200, fixture)

        session = _FakeSession({f"{peer}/api/v1/weather?city=3117735": _handler})
        hass = HomeAssistant(session=session)
        entry = ConfigEntry(
            entry_id="avail_entry",
            title="Skysplit Madrid",
            data={
                CONF_MODE: MODE_MESH,
                CONF_PEERS: peer,
                CONF_CITY_ID: "3117735",
                CONF_CITY_NAME: "Madrid",
            },
        )
        coord = SkysplitDataUpdateCoordinator(hass, entry, SkysplitApiClient(session))
        await coord.async_config_entry_first_refresh()
        hass.data.setdefault(DOMAIN, {})[entry.entry_id] = coord

        # Inject programmatic NaN into coordinator data to verify entity-level sanitization
        coord.data.current.pressure_trend_3h_hpa = float("nan")
        coord.data.current.uv_index = float("inf")

        weather_list: list[SkysplitWeatherEntity] = []
        await async_setup_weather(hass, entry, weather_list.extend)
        sensors: list[Any] = []
        await async_setup_sensors(hass, entry, sensors.extend)
        bs_list: list[Any] = []
        await async_setup_binary_sensors(hass, entry, bs_list.extend)

        weather = weather_list[0]
        by_key = {s.entity_description.key: s for s in sensors}
        self.assertIsNone(weather.uv_index)
        self.assertIsNone(by_key["pressure_trend_3h"].native_value)
        self.assertIsNone(by_key["pressure_trend_3h"].extra_state_attributes["direction"])

        # Strict JSON serialization (allow_nan=False) must succeed for all entity attributes
        json.dumps(weather.extra_state_attributes, allow_nan=False)
        for s in sensors:
            json.dumps(s.extra_state_attributes, allow_nan=False)
        for b in bs_list:
            json.dumps(b.extra_state_attributes, allow_nan=False)

        # Hourly only keeps the single valid ISO entry; daily with only invalid timestamps returns None
        hourly = await weather.async_forecast_hourly()
        self.assertEqual(len(hourly), 1)
        self.assertEqual(hourly[0]["datetime"], "2026-12-26T13:00:00Z")
        self.assertIsNone(await weather.async_forecast_daily())

        # Availability transitions: fresh -> stale (1, 2) -> unavailable (3) -> recovered
        all_entities: list[Any] = [weather, *sensors, *bs_list]
        self.assertTrue(all(e.available for e in all_entities))

        state["fail"] = True
        await coord.async_refresh()
        self.assertTrue(coord.using_stale_data)
        self.assertTrue(all(e.available for e in all_entities))

        await coord.async_refresh()
        self.assertTrue(coord.using_stale_data)
        self.assertTrue(all(e.available for e in all_entities))

        with self.assertRaises(UpdateFailed):
            await coord.async_refresh()
        self.assertFalse(coord.using_stale_data)
        self.assertTrue(all(not e.available for e in all_entities))

        state["fail"] = False
        await coord.async_refresh()
        self.assertFalse(coord.using_stale_data)
        self.assertTrue(all(e.available for e in all_entities))

    async def test_diagnostics_deep_redaction_lists_errors_and_coords(self) -> None:
        """Diagnostics redacts URLs, IPs, IPv6, ts.net hosts, coords, and tokens everywhere."""
        peer = "http://100.64.9.9:47836"
        session = _FakeSession({f"{peer}/api/v1/weather?city=40.42%2C-3.70": (200, _mesh_weather_fixture())})
        hass = HomeAssistant(session=session)
        entry = ConfigEntry(
            entry_id="diag_deep",
            title="Skysplit Madrid",
            data={
                CONF_MODE: MODE_MESH,
                CONF_PEERS: f"{peer}, http://[fd7a:115c:a1e0::42]:47836",
                CONF_CITY_ID: "40.42,-3.70",
                CONF_CITY_NAME: "Madrid",
            },
            options={
                "extra_list": [
                    "http://secret-peer.tailnet.ts.net:47836/api/v1/weather",
                    "fd7a:115c:a1e0::42",
                    "100.64.9.9:47836",
                    "Bearer super_secret_jwt_token",
                    {"active_peer": "http://100.64.7.7:47836", "coords": "40.42,-3.70"},
                ]
            },
        )
        coord = SkysplitDataUpdateCoordinator(hass, entry, SkysplitApiClient(session))
        await coord.async_config_entry_first_refresh()
        coord.last_error = (
            "Failed http://100.64.9.9:47836/api/v1/weather?city=40.42,-3.70 "
            "on pixel.tailnet.ts.net and fd7a:115c:a1e0::42"
        )
        coord.data.current.uv_index = float("nan")
        hass.data.setdefault(DOMAIN, {})[entry.entry_id] = coord

        diag = await async_get_config_entry_diagnostics(hass, entry)
        serialized = json.dumps(diag, allow_nan=False)

        for secret in (
            "100.64.9.9",
            "100.64.7.7",
            "fd7a:115c:a1e0::42",
            "secret-peer.tailnet.ts.net",
            "pixel.tailnet.ts.net",
            "40.42,-3.70",
            "super_secret_jwt_token",
            "MacBook Pro",
        ):
            self.assertNotIn(secret, serialized, msg=f"Diagnostics leaked {secret!r}")

        # Safe diagnostic metadata must remain intact
        self.assertEqual(diag["coordinator"]["mode"], MODE_MESH)
        self.assertEqual(diag["coordinator"]["configured_peer_count"], 2)
        self.assertTrue(diag["coordinator"]["has_active_peer"])
        self.assertEqual(diag["weather"]["source_platform"], "macos")
        # ISO timestamps must NOT be mangled by IPv6 scrubber
        self.assertEqual(diag["weather"]["updated_at"], "2026-12-26T10:00:00Z")
        self.assertEqual(diag["weather"]["solar"]["sunrise"], "2026-12-26T07:36:00Z")

    async def test_corrupt_peers_defensive_diagnostics_and_sensor_attrs(self) -> None:
        """Corrupt peer config must not crash diagnostics_summary or connected_peers attributes."""
        peer = "http://100.64.9.9:47836"
        session = _FakeSession({f"{peer}/api/v1/weather?city=40.42%2C-3.70": (200, _mesh_weather_fixture())})
        hass = HomeAssistant(session=session)
        entry = ConfigEntry(
            entry_id="corrupt_peers_entry",
            title="Skysplit Madrid",
            data={
                CONF_MODE: MODE_MESH,
                CONF_PEERS: peer,
                CONF_CITY_ID: "40.42,-3.70",
                CONF_CITY_NAME: "Madrid",
            },
        )
        coord = SkysplitDataUpdateCoordinator(hass, entry, SkysplitApiClient(session))
        await coord.async_config_entry_first_refresh()
        hass.data.setdefault(DOMAIN, {})[entry.entry_id] = coord

        # Corrupt options after initial setup
        entry.options = {CONF_PEERS: "javascript:alert(1)"}
        sensors: list[Any] = []
        await async_setup_sensors(hass, entry, sensors.extend)
        connected_sensor = next(s for s in sensors if s.entity_description.key == "connected_peers")
        self.assertEqual(connected_sensor.extra_state_attributes["configured_peers_count"], 0)
        self.assertEqual(coord.diagnostics_summary()["configured_peer_count"], 0)
        diag = await async_get_config_entry_diagnostics(hass, entry)
        self.assertEqual(diag["coordinator"]["configured_peer_count"], 0)

        # Next refresh immediately raises UpdateFailed on invalid peers
        with self.assertRaises(UpdateFailed):
            await coord.async_refresh()
        self.assertFalse(connected_sensor.available)

    def test_canonical_coord_key_parity_and_bounds(self) -> None:
        """Half-away-from-zero parity with Android/macOS and strict finite/range checks."""
        self.assertEqual(canonical_coord_key(40.145, -3.145), "40.15,-3.15")
        self.assertEqual(canonical_coord_key(-89.999, 45.0), "-90.00,0.00")
        self.assertEqual(canonical_coord_key(0.0, 179.995), "0.00,180.00")
        for bad_lat, bad_lon in (
            (float("nan"), 0.0),
            (0.0, float("inf")),
            (90.5, 0.0),
            (0.0, -181.0),
            (True, 0.0),
        ):
            with self.assertRaises(ValueError):
                canonical_coord_key(bad_lat, bad_lon)

    def test_standalone_consensus_sanitizes_out_of_range_values(self) -> None:
        """Corrupt negative, >100%, sentinel temp, and invalid pressure readings are rejected or clamped."""
        base = 1_767_225_600
        series = [
            {
                "id": "ecmwf_ifs025",
                "name": "ECMWF",
                "short_name": "ECMWF",
                "samples": {
                    base: {
                        "temperature_c": -999.0,
                        "precipitation_mm": -5.0,
                        "cloud_cover_pct": -20.0,
                        "humidity_pct": -15.0,
                        "wind_speed_ms": -8.0,
                        "pressure_hpa": 50.0,
                    },
                },
            },
            {
                "id": "gfs_seamless",
                "name": "GFS",
                "short_name": "GFS",
                "samples": {
                    base: {
                        "temperature_c": 18.0,
                        "precipitation_mm": 2.0,
                        "cloud_cover_pct": 140.0,
                        "humidity_pct": 130.0,
                        "wind_speed_ms": 6.0,
                        "pressure_hpa": 1014.0,
                    },
                },
            },
            {
                "id": "icon_seamless",
                "name": "ICON",
                "short_name": "ICON",
                "samples": {
                    base: {
                        "temperature_c": 20.0,
                        "precipitation_mm": 4.0,
                        "cloud_cover_pct": 60.0,
                        "humidity_pct": 50.0,
                        "wind_speed_ms": 8.0,
                        "pressure_hpa": 1016.0,
                    },
                },
            },
        ]
        data = compute_standalone_consensus(
            city_name="Madrid",
            latitude=40.42,
            longitude=-3.70,
            model_series=series,
            now_epoch=base,
        )
        self.assertEqual(data.current.temperature_c, 19.0)
        self.assertEqual(data.current.temperature_spread_c, 2.0)
        self.assertEqual(data.current.cloud_cover_pct, 80.0)
        self.assertEqual(data.current.humidity_pct, 75.0)
        self.assertEqual(data.current.wind_speed_ms, 7.0)
        self.assertEqual(data.current.pressure_hpa, 1015.0)
        self.assertEqual(data.current.precipitation_mm, 3.0)
        self.assertIsNone(data.current.models[0]["temperature_c"])
        self.assertIsNone(data.current.models[0]["wind_speed_ms"])
        self.assertIsNone(data.current.models[0]["precipitation_mm"])
        self.assertIsNone(data.current.models[0]["cloud_cover_pct"])
        self.assertEqual(data.current.models[1]["cloud_cover_pct"], 100.0)

        # Corrupt past-3h pressure (50 hPa / NaN) and corrupt rain_approaching (-5 / 9999 mm) are ignored.
        series_trend = [
            {
                "id": "ecmwf_ifs025",
                "name": "ECMWF",
                "short_name": "ECMWF",
                "samples": {
                    base - 3 * 3600: {"pressure_hpa": 50.0},
                    base: {"temperature_c": 18.0, "precipitation_mm": 0.0, "pressure_hpa": 1015.0},
                    base + 3600: {"temperature_c": 18.0, "precipitation_mm": 9999.0},
                },
            },
            {
                "id": "gfs_seamless",
                "name": "GFS",
                "short_name": "GFS",
                "samples": {
                    base - 3 * 3600: {"pressure_hpa": 1012.0},
                    base: {"temperature_c": 19.0, "precipitation_mm": 0.0, "pressure_hpa": 1015.0},
                    base + 3600: {"temperature_c": 19.0, "precipitation_mm": -5.0},
                },
            },
        ]
        trend_data = compute_standalone_consensus(
            city_name="Madrid",
            latitude=40.42,
            longitude=-3.70,
            model_series=series_trend,
            now_epoch=base,
        )
        self.assertEqual(trend_data.current.pressure_trend_3h_hpa, 3.0)
        self.assertFalse(trend_data.rain_approaching.approaching)
        self.assertEqual(trend_data.rain_approaching.rainy_models, 0)

    def test_wmo_sleet_single_model_none_spread_and_sparse_pressure_trend(self) -> None:
        self.assertEqual(derive_ha_condition(68, is_day=True), "snowy-rainy")
        self.assertEqual(derive_ha_condition(69, is_day=False), "snowy-rainy")

        base = 1_750_000_000
        base -= base % 3600
        # Single model with sparse epochs (+0h, +1h, +3h, +6h) so index 3 is +6h, not +3h.
        series = [
            {
                "id": "ecmwf_ifs025",
                "name": "ECMWF",
                "short_name": "ECMWF",
                "samples": {
                    base: {"temperature_c": 18.0, "pressure_hpa": 1012.0, "wmo_code": 68},
                    base + 1 * 3600: {"temperature_c": 19.0, "pressure_hpa": 1013.0},
                    base + 3 * 3600: {"temperature_c": 20.0, "pressure_hpa": 1015.0},
                    base + 6 * 3600: {"temperature_c": 21.0, "pressure_hpa": 1020.0},
                },
            }
        ]
        data = compute_standalone_consensus(
            city_name="Oslo",
            latitude=59.91,
            longitude=10.75,
            model_series=series,
            now_epoch=base,
        )
        self.assertIsNone(data.current.temperature_spread_c)
        self.assertIsNone(data.current.agreement)
        self.assertEqual(data.current.condition, "snowy-rainy")
        # Must use base + 3h (1015 - 1012 = +3.0), not aggregated[3] (+6h -> +8.0).
        self.assertEqual(data.current.pressure_trend_3h_hpa, 3.0)

    def test_v21614_metno_wmo_eaqi_boundaries_and_open_meteo_error_guard(self) -> None:
        from custom_components.skysplit.const import eaqi_category

        self.assertEqual(metno_symbol_to_wmo("sleet"), 68)
        self.assertEqual(metno_symbol_to_wmo("lightrainshowers_day"), 80)
        self.assertEqual(metno_symbol_to_wmo("rainshowers_day"), 81)
        self.assertEqual(metno_symbol_to_wmo("heavyrainshowers_night"), 82)

        self.assertEqual(eaqi_category(19), "Good")
        self.assertEqual(eaqi_category(20), "Fair")
        self.assertEqual(eaqi_category(39), "Fair")
        self.assertEqual(eaqi_category(40), "Moderate")
        self.assertEqual(eaqi_category(59), "Moderate")
        self.assertEqual(eaqi_category(60), "Poor")
        self.assertEqual(eaqi_category(79), "Poor")
        self.assertEqual(eaqi_category(80), "Very poor")
        self.assertEqual(eaqi_category(99), "Very poor")
        self.assertEqual(eaqi_category(100), "Extremely poor")

        err_out = _extract_open_meteo_hourly("ecmwf", "ECMWF", "ECMWF", {"error": True, "hourly": {"time": [1750000000]}})
        self.assertEqual(err_out["samples"], {})

        bad_wmo = _extract_open_meteo_hourly(
            "ecmwf",
            "ECMWF",
            "ECMWF",
            {"hourly": {"time": [1750000000], "temperature_2m": [15.0], "weather_code": [999]}},
        )
        self.assertIsNone(next(iter(bad_wmo["samples"].values()))["wmo_code"])

        metno = _extract_met_norway_hourly(
            {
                "properties": {
                    "timeseries": [
                        {
                            "time": "2026-06-01T12:00:00Z",
                            "data": {
                                "instant": {"details": {"air_temperature": 14.0}},
                                "next_1_hours": {"details": {"precipitation_amount": 0.5, "probability_of_precipitation": 75.0}},
                                "next_12_hours": {"summary": {"symbol_code": "rainshowers_day"}},
                            },
                        }
                    ]
                }
            }
        )
        sample = next(iter(metno["samples"].values()))
        self.assertEqual(sample["precipitation_probability_pct"], 75.0)
        self.assertEqual(sample["wmo_code"], 81)

    def test_v21616_standalone_parity_open_meteo_shift_metno_6h_solar_agreement_and_rain_approaching(self) -> None:
        from custom_components.skysplit.api import _normalize_agreement

        # 1. Open-Meteo (t - 1h, t] shifts onto t aligning with MET Norway next_1_hours at t
        t0 = int(datetime(2026, 6, 15, 12, 0, tzinfo=timezone.utc).timestamp())
        om_rain = _extract_open_meteo_hourly(
            "gfs_seamless",
            "NOAA GFS",
            "GFS",
            {
                "hourly": {
                    "time": [t0, t0 + 3600, t0 + 7200],
                    "temperature_2m": [20.0, 21.0, 22.0],
                    "precipitation": [0.0, 1.5, 0.0],
                    "precipitation_probability": [10, 80, 10],
                }
            },
        )
        self.assertEqual(om_rain["samples"][t0]["precipitation_mm"], 1.5)
        self.assertEqual(om_rain["samples"][t0]["precipitation_probability_pct"], 80.0)
        self.assertEqual(om_rain["samples"][t0 + 3600]["precipitation_mm"], 0.0)

        # ECMWF 3-hour pre-spread 0.08 mm/h (0.24 mm / 3h >= 0.2 mm) carries precip_step_hours == 3
        ecmwf_3h = _extract_open_meteo_hourly(
            "ecmwf_ifs025",
            "ECMWF IFS",
            "ECMWF",
            {
                "hourly": {
                    "time": [t0, t0 + 3600, t0 + 7200, t0 + 10800],
                    "temperature_2m": [15.0, 15.0, 15.0, 15.0],
                    "precipitation": [0.0, 0.08, 0.08, 0.08],
                }
            },
        )
        self.assertEqual(ecmwf_3h["samples"][t0]["precip_step_hours"], 3)

        # 2. MET Norway 6-hourly long-range expansion preserves 100% of rainfall (24.0 mm) and fills all 24h
        day_start = int(datetime(2026, 6, 20, 0, 0, tzinfo=timezone.utc).timestamp())
        metno_6h = _extract_met_norway_hourly(
            {
                "properties": {
                    "timeseries": [
                        {
                            "time": datetime.fromtimestamp(day_start + h * 3600, tz=timezone.utc).strftime(
                                "%Y-%m-%dT%H:%M:%SZ"
                            ),
                            "data": {
                                "instant": {"details": {"air_temperature": 12.0 + h * 0.2}},
                                "next_6_hours": {
                                    "summary": {"symbol_code": "rain"},
                                    "details": {"precipitation_amount": 6.0},
                                },
                            },
                        }
                        for h in (0, 6, 12, 18)
                    ]
                }
            }
        )
        self.assertEqual(len(metno_6h["samples"]), 24)
        res_6h = compute_standalone_consensus(
            city_name="Oslo",
            latitude=59.91,
            longitude=10.75,
            model_series=[metno_6h],
            now_epoch=day_start,
            tz_offset_seconds=0,
        )
        self.assertEqual(res_6h.daily[0]["precipitation_mm"], 24.0)

        # The amount stays a 6-hour one when the next entry comes after 3 hours: 1 mm/h, not 2.
        metno_short = _extract_met_norway_hourly(
            {
                "properties": {
                    "timeseries": [
                        {
                            "time": f"2026-06-20T{h:02d}:00:00Z",
                            "data": {
                                "instant": {"details": {"air_temperature": 12.0}},
                                "next_6_hours": {"details": {"precipitation_amount": 6.0}},
                            },
                        }
                        for h in (0, 3)
                    ]
                }
            }
        )["samples"]
        for h in range(3):
            self.assertEqual(metno_short[day_start + h * 3600]["precipitation_mm"], 1.0)
            self.assertEqual(metno_short[day_start + h * 3600]["precip_step_hours"], 6)

        # 3. Agreement threshold parity (<= 3.0 high, <= 6.0 medium, > 6.0 low) + rain-only agreement
        self.assertEqual(_normalize_agreement(None, temp_spread=2.5), AGREEMENT_HIGH)
        self.assertEqual(_normalize_agreement(None, temp_spread=4.5), AGREEMENT_MEDIUM)
        self.assertEqual(_normalize_agreement(None, temp_spread=6.5), AGREEMENT_LOW)
        rain_only_models = [
            {"id": "m1", "name": "M1", "short_name": "M1", "samples": {t0: {"precipitation_mm": 1.0}}},
            {"id": "m2", "name": "M2", "short_name": "M2", "samples": {t0: {"precipitation_mm": 1.2}}},
        ]
        rain_only_res = compute_standalone_consensus(
            city_name="RainOnly",
            latitude=40.0,
            longitude=0.0,
            model_series=rain_only_models,
            now_epoch=t0,
        )
        self.assertEqual(rain_only_res.current.agreement, AGREEMENT_HIGH)

        # 4. Polar night & midnight sun in Tromso (69.65N) + nighttime UV clamp to 0.0
        winter_start = int(datetime(2026, 12, 21, 0, 0, tzinfo=timezone.utc).timestamp())
        winter_samples = {
            winter_start + h * 3600: {"temperature_c": -5.0, "uv_index": 2.5, "wmo_code": 0}
            for h in range(24)
        }
        winter_res = compute_standalone_consensus(
            city_name="Tromso",
            latitude=69.65,
            longitude=18.96,
            model_series=[{"id": "m1", "name": "M1", "short_name": "M1", "samples": winter_samples}],
            now_epoch=winter_start,
        )
        self.assertTrue(all(not h["is_day"] for h in winter_res.hourly))
        self.assertTrue(all(h["uv_index"] == 0.0 for h in winter_res.hourly))

        summer_start = int(datetime(2026, 6, 21, 0, 0, tzinfo=timezone.utc).timestamp())
        summer_samples = {
            summer_start + h * 3600: {"temperature_c": 12.0, "uv_index": 2.0, "wmo_code": 0}
            for h in range(24)
        }
        summer_res = compute_standalone_consensus(
            city_name="Tromso",
            latitude=69.65,
            longitude=18.96,
            model_series=[{"id": "m1", "name": "M1", "short_name": "M1", "samples": summer_samples}],
            now_epoch=summer_start,
        )
        self.assertTrue(all(h["is_day"] for h in summer_res.hourly))

        # 5. Forward +3h pressure trend parity even when trailing -3h sample exists + 2h majority rain_approaching
        p_samples = {
            t0 - 3 * 3600: {"temperature_c": 18.0, "pressure_hpa": 1000.0, "precipitation_mm": 0.0},
            t0: {"temperature_c": 18.0, "pressure_hpa": 1010.0, "precipitation_mm": 0.0},
            t0 + 3600: {"temperature_c": 18.0, "pressure_hpa": 1009.0, "precipitation_mm": 0.0},
            t0 + 2 * 3600: {"temperature_c": 18.0, "pressure_hpa": 1008.0, "precipitation_mm": 0.0},
            t0 + 3 * 3600: {"temperature_c": 18.0, "pressure_hpa": 1006.0, "precipitation_mm": 0.0},
            t0 + 4 * 3600: {"temperature_c": 18.0, "pressure_hpa": 1005.0, "precipitation_mm": 2.0},
        }
        dry_samples = {ep: {**s, "precipitation_mm": 0.0} for ep, s in p_samples.items()}
        trend_res = compute_standalone_consensus(
            city_name="Los Angeles",
            latitude=34.05,
            longitude=-118.24,
            model_series=[
                {"id": "m1", "name": "M1", "short_name": "M1", "samples": p_samples},
                {"id": "m2", "name": "M2", "short_name": "M2", "samples": dry_samples},
                {"id": "m3", "name": "M3", "short_name": "M3", "samples": dry_samples},
            ],
            now_epoch=t0,
        )
        # Forward +3h is 1006 - 1010 = -4.0 (not trailing +10.0)
        self.assertEqual(trend_res.current.pressure_trend_3h_hpa, -4.0)
        # 1-of-3 rainy at +4h is outside 2h majority contract -> not approaching
        self.assertFalse(trend_res.rain_approaching.approaching)
        # Local day key for Los Angeles (-118.24 -> UTC-8) at 2026-06-15T12:00Z is 2026-06-15
        self.assertTrue(trend_res.daily[0]["datetime"].startswith("2026-06-15"))


if __name__ == "__main__":
    unittest.main()
