"""Weather entity for the Skysplit integration."""

from __future__ import annotations

import math
from typing import Any

from homeassistant.components.weather import (
    Forecast,
    SingleCoordinatorWeatherEntity,
    WeatherEntityFeature,
)
from homeassistant.config_entries import ConfigEntry
from homeassistant.const import (
    UnitOfPrecipitationDepth,
    UnitOfPressure,
    UnitOfSpeed,
    UnitOfTemperature,
)
from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.device_registry import DeviceInfo
from homeassistant.helpers.entity_platform import AddEntitiesCallback

from .api import validate_iso_datetime
from .const import (
    DOMAIN,
    INTEGRATION_NAME,
    INTEGRATION_VERSION,
    VALID_HA_WEATHER_CONDITIONS,
    sanitize_attributes,
)
from .coordinator import SkysplitDataUpdateCoordinator


def _finite_float(value: float | None) -> float | None:
    if value is None or isinstance(value, bool):
        return None
    try:
        val = float(value)
    except (TypeError, ValueError):
        return None
    return val if math.isfinite(val) else None


def _valid_condition(value: str | None) -> str | None:
    if not isinstance(value, str):
        return None
    low = value.strip().lower()
    return low if low in VALID_HA_WEATHER_CONDITIONS else None


async def async_setup_entry(
    hass: HomeAssistant,
    entry: ConfigEntry,
    async_add_entities: AddEntitiesCallback,
) -> None:
    """Set up the Skysplit weather entity."""
    coordinator: SkysplitDataUpdateCoordinator = hass.data[DOMAIN][entry.entry_id]
    async_add_entities([SkysplitWeatherEntity(coordinator, entry)])


class SkysplitWeatherEntity(SingleCoordinatorWeatherEntity[SkysplitDataUpdateCoordinator]):
    """Multi-model consensus weather entity backed by Skysplit.

    The base class sends each new forecast to the dashboards that are open.
    """

    _attr_has_entity_name = True
    _attr_name = None
    _attr_native_temperature_unit = UnitOfTemperature.CELSIUS
    _attr_native_wind_speed_unit = UnitOfSpeed.METERS_PER_SECOND
    _attr_native_pressure_unit = UnitOfPressure.HPA
    _attr_native_precipitation_unit = UnitOfPrecipitationDepth.MILLIMETERS
    _attr_supported_features = (
        WeatherEntityFeature.FORECAST_HOURLY | WeatherEntityFeature.FORECAST_DAILY
    )

    def __init__(
        self,
        coordinator: SkysplitDataUpdateCoordinator,
        entry: ConfigEntry,
    ) -> None:
        super().__init__(coordinator)
        self._entry = entry
        self._attr_unique_id = f"{entry.entry_id}_weather"
        city_name = coordinator.data.city_name if coordinator.data else entry.title
        self._attr_device_info = DeviceInfo(
            identifiers={(DOMAIN, entry.entry_id)},
            name=f"{INTEGRATION_NAME} {city_name}" if not city_name.startswith(INTEGRATION_NAME) else city_name,
            manufacturer=INTEGRATION_NAME,
            model=f"Skysplit ({coordinator.mode.title()})",
            sw_version=INTEGRATION_VERSION,
        )

    @property
    def available(self) -> bool:
        return super().available and self.coordinator.data is not None

    @property
    def condition(self) -> str | None:
        return _valid_condition(self.coordinator.data.current.condition) if self.coordinator.data else None

    @property
    def native_temperature(self) -> float | None:
        return _finite_float(self.coordinator.data.current.temperature_c) if self.coordinator.data else None

    @property
    def native_apparent_temperature(self) -> float | None:
        return (
            _finite_float(self.coordinator.data.current.apparent_temperature_c)
            if self.coordinator.data
            else None
        )

    @property
    def humidity(self) -> float | None:
        return _finite_float(self.coordinator.data.current.humidity_pct) if self.coordinator.data else None

    @property
    def native_wind_speed(self) -> float | None:
        return _finite_float(self.coordinator.data.current.wind_speed_ms) if self.coordinator.data else None

    @property
    def wind_bearing(self) -> float | None:
        return _finite_float(self.coordinator.data.current.wind_direction_deg) if self.coordinator.data else None

    @property
    def native_wind_gust_speed(self) -> float | None:
        return _finite_float(self.coordinator.data.current.wind_gust_ms) if self.coordinator.data else None

    @property
    def native_pressure(self) -> float | None:
        return _finite_float(self.coordinator.data.current.pressure_hpa) if self.coordinator.data else None

    @property
    def cloud_coverage(self) -> float | None:
        return _finite_float(self.coordinator.data.current.cloud_cover_pct) if self.coordinator.data else None

    @property
    def uv_index(self) -> float | None:
        return _finite_float(self.coordinator.data.current.uv_index) if self.coordinator.data else None

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        data = self.coordinator.data
        if not data:
            return {}
        attrs: dict[str, Any] = {
            "mode": data.mode,
            "city_name": data.city_name,
            "coord_key": data.coord_key,
            "updated_at": data.updated_at,
            "model_count": data.current.active_model_count,
            "temperature_spread_c": data.current.temperature_spread_c,
            "model_agreement": data.current.agreement,
            "accuracy_weighted": data.accuracy_weighted,
            "accuracy_mesh_active": bool(data.accuracy and data.accuracy.mesh_active),
            "active_peer": data.active_peer,
            "source_device": data.source_device,
            "source_platform": data.source_platform,
            "peer_count": data.peer_count,
            "using_stale_data": self.coordinator.using_stale_data,
            "models": data.current.models,
        }
        if data.solar is not None:
            attrs["solar"] = data.solar
        return sanitize_attributes(attrs)

    @callback
    def _async_forecast_hourly(self) -> list[Forecast] | None:
        """Return 48-hour multi-model consensus forecast."""
        data = self.coordinator.data
        if not data or not data.hourly:
            return None
        forecasts: list[Forecast] = []
        for item in data.hourly:
            dt_str = validate_iso_datetime(item.get("datetime"))
            if not dt_str:
                continue
            entry: dict[str, Any] = {
                "datetime": dt_str,
                "condition": _valid_condition(item.get("condition")),
                "native_temperature": _finite_float(item.get("temperature_c")),
                "native_apparent_temperature": _finite_float(item.get("apparent_temperature_c")),
                "native_precipitation": _finite_float(item.get("precipitation_mm")),
                "precipitation_probability": _finite_float(item.get("precipitation_probability_pct")),
                "native_wind_speed": _finite_float(item.get("wind_speed_ms")),
                "wind_bearing": _finite_float(item.get("wind_direction_deg")),
                "humidity": _finite_float(item.get("humidity_pct")),
                "cloud_coverage": _finite_float(item.get("cloud_cover_pct")),
                "native_pressure": _finite_float(item.get("pressure_hpa")),
                "uv_index": _finite_float(item.get("uv_index")),
                "is_daytime": item.get("is_day") if isinstance(item.get("is_day"), bool) else None,
                "temperature_spread_c": _finite_float(item.get("temperature_spread_c")),
            }
            forecasts.append(Forecast(**{k: v for k, v in entry.items() if v is not None}))
        return forecasts or None

    @callback
    def _async_forecast_daily(self) -> list[Forecast] | None:
        """Return 7-day multi-model consensus forecast."""
        data = self.coordinator.data
        if not data or not data.daily:
            return None
        forecasts: list[Forecast] = []
        for item in data.daily:
            dt_str = validate_iso_datetime(item.get("datetime"))
            if not dt_str:
                continue
            entry: dict[str, Any] = {
                "datetime": dt_str,
                "condition": _valid_condition(item.get("condition")),
                "native_temperature": _finite_float(item.get("temperature_max_c")),
                "native_templow": _finite_float(item.get("temperature_min_c")),
                "native_precipitation": _finite_float(item.get("precipitation_mm")),
                "precipitation_probability": _finite_float(item.get("precipitation_probability_pct")),
                "native_wind_speed": _finite_float(item.get("wind_speed_ms")),
                "wind_bearing": _finite_float(item.get("wind_direction_deg")),
                "uv_index": _finite_float(item.get("uv_index_max")),
                "temperature_spread_c": _finite_float(item.get("temperature_spread_c")),
            }
            forecasts.append(Forecast(**{k: v for k, v in entry.items() if v is not None}))
        return forecasts or None
