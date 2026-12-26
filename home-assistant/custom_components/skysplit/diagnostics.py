"""Diagnostics support for Skysplit with strict redaction of hosts and secrets."""

from __future__ import annotations

from dataclasses import asdict
from typing import Any

from homeassistant.config_entries import ConfigEntry
from homeassistant.core import HomeAssistant

from .const import DOMAIN
from .coordinator import SkysplitDataUpdateCoordinator

REDACTED = "**REDACTED**"

TO_REDACT: frozenset[str] = frozenset(
    {
        "peers",
        "peer",
        "active_peer",
        "host",
        "hostname",
        "ip",
        "ip_address",
        "url",
        "endpoint",
        "source_device",
        "token",
        "access_token",
        "refresh_token",
        "secret",
        "passphrase",
        "password",
        "api_key",
        "apikey",
        "aemet_api_key",
        "authorization",
        "cookie",
        "latitude",
        "longitude",
        "coord_key",
    }
)


def redact_sensitive_data(obj: Any) -> Any:
    """Recursively redact sensitive keys from nested dicts and lists."""
    if isinstance(obj, dict):
        result: dict[str, Any] = {}
        for key, value in obj.items():
            key_lower = str(key).lower()
            if (
                key_lower in TO_REDACT
                or any(marker in key_lower for marker in ("token", "secret", "password", "passphrase", "api_key"))
            ):
                result[key] = REDACTED
            else:
                result[key] = redact_sensitive_data(value)
        return result
    if isinstance(obj, list):
        return [redact_sensitive_data(item) for item in obj]
    if isinstance(obj, tuple):
        return [redact_sensitive_data(item) for item in obj]
    return obj


async def async_get_config_entry_diagnostics(
    hass: HomeAssistant,
    entry: ConfigEntry,
) -> dict[str, Any]:
    """Return redacted diagnostics for a Skysplit config entry."""
    coordinator: SkysplitDataUpdateCoordinator | None = hass.data.get(DOMAIN, {}).get(entry.entry_id)

    weather_snapshot: dict[str, Any] | None = None
    if coordinator and coordinator.data is not None:
        raw = asdict(coordinator.data)
        # Keep diagnostics concise by summarizing forecast lengths instead of dumping 55 raw rows.
        raw["hourly_count"] = len(raw.pop("hourly", []))
        raw["daily_count"] = len(raw.pop("daily", []))
        weather_snapshot = raw

    payload = {
        "entry": {
            "entry_id": entry.entry_id,
            "title": entry.title,
            "version": getattr(entry, "version", 1),
            "data": dict(entry.data),
            "options": dict(entry.options),
        },
        "coordinator": coordinator.diagnostics_summary() if coordinator else None,
        "weather": weather_snapshot,
    }
    return redact_sensitive_data(payload)
