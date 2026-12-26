"""Sensor entities for the Skysplit integration."""

from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass
import math
from typing import Any

from homeassistant.components.sensor import (
    SensorDeviceClass,
    SensorEntity,
    SensorEntityDescription,
    SensorStateClass,
)
from homeassistant.config_entries import ConfigEntry
from homeassistant.const import UV_INDEX, UnitOfPressure, UnitOfTemperature
from homeassistant.core import HomeAssistant
from homeassistant.helpers.device_registry import DeviceInfo
from homeassistant.helpers.entity_platform import AddEntitiesCallback
from homeassistant.helpers.update_coordinator import CoordinatorEntity

from .api import SkysplitWeatherData
from .const import (
    AGREEMENT_TIERS,
    DOMAIN,
    INTEGRATION_NAME,
    INTEGRATION_VERSION,
    MAX_CONCISE_STATE_LENGTH,
    MODE_MESH,
    sanitize_attributes,
    truncate_state,
)
from .coordinator import SkysplitDataUpdateCoordinator


@dataclass(frozen=True, kw_only=True)
class SkysplitSensorEntityDescription(SensorEntityDescription):
    """Describes a Skysplit sensor entity."""

    value_fn: Callable[[SkysplitWeatherData], Any]
    attrs_fn: Callable[[SkysplitWeatherData, SkysplitDataUpdateCoordinator], dict[str, Any]] | None = None
    mesh_only: bool = False


def _pressure_trend_direction(delta: float | None) -> str | None:
    if delta is None or isinstance(delta, bool):
        return None
    try:
        val = float(delta)
    except (TypeError, ValueError):
        return None
    if not math.isfinite(val):
        return None
    if val >= 1.0:
        return "rising"
    if val <= -1.0:
        return "falling"
    return "steady"


def _rain_approaching_state(data: SkysplitWeatherData) -> str:
    rain = data.rain_approaching
    if rain.summary:
        bounded = truncate_state(rain.summary, MAX_CONCISE_STATE_LENGTH)
        if bounded:
            return bounded
    if rain.approaching:
        if rain.minutes_until_rain == 0:
            return "Raining now"
        if rain.minutes_until_rain is not None:
            return f"In {rain.minutes_until_rain} min"
        return "Approaching"
    return "No rain expected"


SENSOR_DESCRIPTIONS: tuple[SkysplitSensorEntityDescription, ...] = (
    SkysplitSensorEntityDescription(
        key="temperature_spread",
        translation_key="temperature_spread",
        name="Temperature model spread",
        icon="mdi:thermometer-lines",
        native_unit_of_measurement=UnitOfTemperature.CELSIUS,
        state_class=SensorStateClass.MEASUREMENT,
        value_fn=lambda data: data.current.temperature_spread_c,
        attrs_fn=lambda data, _coord: {
            "active_model_count": data.current.active_model_count,
            "agreement": data.current.agreement,
        },
    ),
    SkysplitSensorEntityDescription(
        key="model_agreement",
        translation_key="model_agreement",
        name="Model agreement",
        icon="mdi:check-decagram",
        device_class=SensorDeviceClass.ENUM,
        options=list(AGREEMENT_TIERS),
        value_fn=lambda data: data.current.agreement,
        attrs_fn=lambda data, _coord: {
            "temperature_spread_c": data.current.temperature_spread_c,
            "active_model_count": data.current.active_model_count,
        },
    ),
    SkysplitSensorEntityDescription(
        key="active_models_count",
        translation_key="active_models_count",
        name="Active models",
        icon="mdi:weather-cloudy-clock",
        state_class=SensorStateClass.MEASUREMENT,
        value_fn=lambda data: data.current.active_model_count,
        attrs_fn=lambda data, _coord: {
            "models": [m.get("id") for m in data.current.models],
            "model_names": [m.get("name") for m in data.current.models],
            "accuracy_weighted": data.accuracy_weighted,
        },
    ),
    SkysplitSensorEntityDescription(
        key="most_accurate_model",
        translation_key="most_accurate_model",
        name="Most accurate model",
        icon="mdi:trophy-outline",
        value_fn=lambda data: data.accuracy.leader_model_name if data.accuracy else None,
        attrs_fn=lambda data, _coord: (
            {
                "leader_model_id": data.accuracy.leader_model_id,
                "leader_model_name": data.accuracy.leader_model_name,
                "leader_score": data.accuracy.leader_score,
                "mesh_active": data.accuracy.mesh_active,
                "total_samples": data.accuracy.total_samples,
                "models": data.accuracy.models,
            }
            if data.accuracy
            else {"mesh_active": False, "models": []}
        ),
    ),
    SkysplitSensorEntityDescription(
        key="accuracy_leader_score",
        translation_key="accuracy_leader_score",
        name="Accuracy leader score",
        icon="mdi:bullseye-arrow",
        state_class=SensorStateClass.MEASUREMENT,
        value_fn=lambda data: data.accuracy.leader_score if data.accuracy else None,
        attrs_fn=lambda data, _coord: (
            {
                "leader_model_id": data.accuracy.leader_model_id,
                "leader_model_name": data.accuracy.leader_model_name,
                "mesh_active": data.accuracy.mesh_active,
                "total_samples": data.accuracy.total_samples,
            }
            if data.accuracy
            else {}
        ),
    ),
    SkysplitSensorEntityDescription(
        key="rain_approaching",
        translation_key="rain_approaching",
        name="Rain approaching",
        icon="mdi:weather-pouring",
        value_fn=_rain_approaching_state,
        attrs_fn=lambda data, _coord: {
            "approaching": data.rain_approaching.approaching,
            "minutes_until_rain": data.rain_approaching.minutes_until_rain,
            "rainy_models": data.rain_approaching.rainy_models,
            "total_models": data.rain_approaching.total_models,
            "summary": data.rain_approaching.summary,
        },
    ),
    SkysplitSensorEntityDescription(
        key="air_quality_eaqi",
        translation_key="air_quality_eaqi",
        name="Air quality (EAQI)",
        icon="mdi:air-filter",
        state_class=SensorStateClass.MEASUREMENT,
        value_fn=lambda data: data.air_quality.eaqi if data.air_quality else None,
        attrs_fn=lambda data, _coord: (
            {
                "category": data.air_quality.category,
                "us_aqi": data.air_quality.us_aqi,
                "pm25": data.air_quality.pm25,
                "pm10": data.air_quality.pm10,
                "o3": data.air_quality.o3,
                "no2": data.air_quality.no2,
            }
            if data.air_quality
            else {}
        ),
    ),
    SkysplitSensorEntityDescription(
        key="uv_index",
        translation_key="uv_index",
        name="UV index",
        icon="mdi:sun-wireless",
        native_unit_of_measurement=UV_INDEX,
        state_class=SensorStateClass.MEASUREMENT,
        value_fn=lambda data: data.current.uv_index,
        attrs_fn=lambda data, _coord: {
            "uv_peak_today": data.current.uv_peak_today,
        },
    ),
    SkysplitSensorEntityDescription(
        key="pressure_trend_3h",
        translation_key="pressure_trend_3h",
        name="Pressure 3h trend",
        icon="mdi:gauge",
        native_unit_of_measurement=UnitOfPressure.HPA,
        state_class=SensorStateClass.MEASUREMENT,
        value_fn=lambda data: data.current.pressure_trend_3h_hpa,
        attrs_fn=lambda data, _coord: {
            "direction": _pressure_trend_direction(data.current.pressure_trend_3h_hpa),
            "pressure_hpa": data.current.pressure_hpa,
        },
    ),
    SkysplitSensorEntityDescription(
        key="best_outdoor_window",
        translation_key="best_outdoor_window",
        name="Best outdoor window",
        icon="mdi:walk",
        value_fn=lambda data: data.outdoor_window.summary if data.outdoor_window else None,
        attrs_fn=lambda data, _coord: (
            {
                "summary": data.outdoor_window.summary,
                "start_time": data.outdoor_window.start_time,
                "end_time": data.outdoor_window.end_time,
                "score": data.outdoor_window.score,
            }
            if data.outdoor_window
            else {}
        ),
    ),
    SkysplitSensorEntityDescription(
        key="connected_peers",
        translation_key="connected_peers",
        name="Connected Tailscale peers",
        icon="mdi:lan-connect",
        state_class=SensorStateClass.MEASUREMENT,
        mesh_only=True,
        value_fn=lambda data: data.peer_count,
        attrs_fn=lambda data, coord: {
            "active_peer": data.active_peer,
            "configured_peers_count": coord.configured_peer_count,
            "source_device": data.source_device,
            "source_platform": data.source_platform,
        },
    ),
)


async def async_setup_entry(
    hass: HomeAssistant,
    entry: ConfigEntry,
    async_add_entities: AddEntitiesCallback,
) -> None:
    """Set up Skysplit sensor entities."""
    coordinator: SkysplitDataUpdateCoordinator = hass.data[DOMAIN][entry.entry_id]
    entities = [
        SkysplitSensorEntity(coordinator, entry, description)
        for description in SENSOR_DESCRIPTIONS
        if not description.mesh_only or coordinator.mode == MODE_MESH
    ]
    async_add_entities(entities)


class SkysplitSensorEntity(
    CoordinatorEntity[SkysplitDataUpdateCoordinator],
    SensorEntity,
):
    """Representation of a Skysplit sensor."""

    entity_description: SkysplitSensorEntityDescription
    _attr_has_entity_name = True

    def __init__(
        self,
        coordinator: SkysplitDataUpdateCoordinator,
        entry: ConfigEntry,
        description: SkysplitSensorEntityDescription,
    ) -> None:
        super().__init__(coordinator)
        self.entity_description = description
        self._attr_unique_id = f"{entry.entry_id}_{description.key}"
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
    def native_value(self) -> Any:
        if not self.coordinator.data:
            return None
        val = self.entity_description.value_fn(self.coordinator.data)
        if val is None or isinstance(val, bool):
            return None
        if isinstance(val, float):
            return val if math.isfinite(val) else None
        if isinstance(val, str):
            if self.entity_description.options is not None:
                return val if val in self.entity_description.options else None
            return truncate_state(val, MAX_CONCISE_STATE_LENGTH)
        return val

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        if not self.coordinator.data or not self.entity_description.attrs_fn:
            return {}
        return sanitize_attributes(
            self.entity_description.attrs_fn(self.coordinator.data, self.coordinator)
        )
