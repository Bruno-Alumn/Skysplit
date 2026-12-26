"""Binary sensor entities for the Skysplit integration."""

from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass
from typing import Any

from homeassistant.components.binary_sensor import (
    BinarySensorDeviceClass,
    BinarySensorEntity,
    BinarySensorEntityDescription,
)
from homeassistant.config_entries import ConfigEntry
from homeassistant.core import HomeAssistant
from homeassistant.helpers.device_registry import DeviceInfo
from homeassistant.helpers.entity_platform import AddEntitiesCallback
from homeassistant.helpers.update_coordinator import CoordinatorEntity

from .api import SkysplitWeatherData
from .const import (
    AGREEMENT_LOW,
    DOMAIN,
    INTEGRATION_NAME,
    INTEGRATION_VERSION,
    SEVERE_ALERT_LEVELS,
    sanitize_attributes,
)
from .coordinator import SkysplitDataUpdateCoordinator

_SEVERITY_RANK: dict[str, int] = {
    "advisory": 1,
    "watch": 1,
    "moderate": 2,
    "warning": 3,
    "severe": 3,
    "extreme": 4,
}


def _active_advisories(data: SkysplitWeatherData) -> list[dict[str, Any]]:
    return [
        adv
        for adv in data.advisories
        if str(adv.get("severity", "")).lower() in SEVERE_ALERT_LEVELS
    ]


def _highest_severity(advisories: list[dict[str, Any]]) -> str | None:
    if not advisories:
        return None
    best = max(
        advisories,
        key=lambda a: _SEVERITY_RANK.get(str(a.get("severity", "")).lower(), 0),
    )
    return str(best.get("severity", "advisory")).lower()


@dataclass(frozen=True, kw_only=True)
class SkysplitBinarySensorEntityDescription(BinarySensorEntityDescription):
    """Describes a Skysplit binary sensor entity."""

    is_on_fn: Callable[[SkysplitWeatherData], bool]
    attrs_fn: Callable[[SkysplitWeatherData], dict[str, Any]]


BINARY_SENSOR_DESCRIPTIONS: tuple[SkysplitBinarySensorEntityDescription, ...] = (
    SkysplitBinarySensorEntityDescription(
        key="severe_weather_alert",
        translation_key="severe_weather_alert",
        name="Severe weather alert",
        device_class=BinarySensorDeviceClass.SAFETY,
        is_on_fn=lambda data: len(_active_advisories(data)) > 0,
        attrs_fn=lambda data: {
            "count": len(_active_advisories(data)),
            "highest_severity": _highest_severity(_active_advisories(data)),
            "advisories": _active_advisories(data),
        },
    ),
    SkysplitBinarySensorEntityDescription(
        key="rain_approaching",
        translation_key="rain_approaching",
        name="Rain approaching",
        device_class=BinarySensorDeviceClass.MOISTURE,
        is_on_fn=lambda data: bool(data.rain_approaching.approaching),
        attrs_fn=lambda data: {
            "minutes_until_rain": data.rain_approaching.minutes_until_rain,
            "rainy_models": data.rain_approaching.rainy_models,
            "total_models": data.rain_approaching.total_models,
            "summary": data.rain_approaching.summary,
        },
    ),
    SkysplitBinarySensorEntityDescription(
        key="high_forecast_uncertainty",
        translation_key="high_forecast_uncertainty",
        name="High forecast uncertainty",
        device_class=BinarySensorDeviceClass.PROBLEM,
        is_on_fn=lambda data: data.current.agreement == AGREEMENT_LOW,
        attrs_fn=lambda data: {
            "agreement": data.current.agreement,
            "temperature_spread_c": data.current.temperature_spread_c,
            "active_model_count": data.current.active_model_count,
        },
    ),
)


async def async_setup_entry(
    hass: HomeAssistant,
    entry: ConfigEntry,
    async_add_entities: AddEntitiesCallback,
) -> None:
    """Set up Skysplit binary sensor entities."""
    coordinator: SkysplitDataUpdateCoordinator = hass.data[DOMAIN][entry.entry_id]
    async_add_entities(
        [
            SkysplitBinarySensorEntity(coordinator, entry, description)
            for description in BINARY_SENSOR_DESCRIPTIONS
        ]
    )


class SkysplitBinarySensorEntity(
    CoordinatorEntity[SkysplitDataUpdateCoordinator],
    BinarySensorEntity,
):
    """Representation of a Skysplit binary sensor."""

    entity_description: SkysplitBinarySensorEntityDescription
    _attr_has_entity_name = True

    def __init__(
        self,
        coordinator: SkysplitDataUpdateCoordinator,
        entry: ConfigEntry,
        description: SkysplitBinarySensorEntityDescription,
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
    def is_on(self) -> bool | None:
        if not self.coordinator.data:
            return None
        return self.entity_description.is_on_fn(self.coordinator.data)

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        if not self.coordinator.data:
            return {}
        return sanitize_attributes(self.entity_description.attrs_fn(self.coordinator.data))
