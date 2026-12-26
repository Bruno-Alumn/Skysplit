"""DataUpdateCoordinator for the Skysplit integration."""

from __future__ import annotations

from datetime import timedelta
import logging
import math
from typing import Any

from homeassistant.config_entries import ConfigEntry
from homeassistant.core import HomeAssistant
from homeassistant.helpers.update_coordinator import DataUpdateCoordinator, UpdateFailed

from .api import (
    SkysplitApiClient,
    SkysplitApiError,
    SkysplitInvalidPeerError,
    SkysplitWeatherData,
    parse_peer_urls,
)
from .const import (
    CONF_CITY_ID,
    CONF_CITY_NAME,
    CONF_LATITUDE,
    CONF_LONGITUDE,
    CONF_MODE,
    CONF_PEERS,
    CONF_POLL_INTERVAL,
    DEFAULT_POLL_INTERVAL_MINUTES,
    DOMAIN,
    MAX_POLL_INTERVAL_MINUTES,
    MIN_POLL_INTERVAL_MINUTES,
    MODE_MESH,
    MODE_STANDALONE,
)

_LOGGER = logging.getLogger(__name__)

# Allow brief transient peer sleeps/network blips without immediately blanking HA dashboards.
MAX_STALE_CONSECUTIVE_FAILURES = 2


class SkysplitDataUpdateCoordinator(DataUpdateCoordinator[SkysplitWeatherData]):
    """Coordinate Skysplit weather updates with Tailscale peer failover & stale gracefulness."""

    def __init__(
        self,
        hass: HomeAssistant,
        entry: ConfigEntry,
        client: SkysplitApiClient,
    ) -> None:
        self.entry = entry
        self.client = client
        self.active_peer: str | None = None
        self.last_error: str | None = None
        self.consecutive_failures: int = 0
        self.using_stale_data: bool = False

        poll_minutes = self._resolve_poll_minutes(entry)
        super().__init__(
            hass,
            _LOGGER,
            name=f"{DOMAIN}_{entry.entry_id}",
            update_interval=timedelta(minutes=poll_minutes),
        )

    @staticmethod
    def _resolve_poll_minutes(entry: ConfigEntry) -> int:
        raw = entry.options.get(
            CONF_POLL_INTERVAL,
            entry.data.get(CONF_POLL_INTERVAL, DEFAULT_POLL_INTERVAL_MINUTES),
        )
        if isinstance(raw, bool):
            minutes = DEFAULT_POLL_INTERVAL_MINUTES
        else:
            try:
                minutes = int(raw)
            except (TypeError, ValueError):
                minutes = DEFAULT_POLL_INTERVAL_MINUTES
        return max(MIN_POLL_INTERVAL_MINUTES, min(MAX_POLL_INTERVAL_MINUTES, minutes))

    @property
    def mode(self) -> str:
        return str(self.entry.data.get(CONF_MODE, MODE_STANDALONE))

    @property
    def peers(self) -> list[str]:
        if self.mode != MODE_MESH:
            return []
        raw = self.entry.options.get(CONF_PEERS, self.entry.data.get(CONF_PEERS, ""))
        return parse_peer_urls(raw)

    @property
    def configured_peer_count(self) -> int:
        """Return count of valid configured peers without raising on corrupt config."""
        if self.mode != MODE_MESH:
            return 0
        try:
            return len(self.peers)
        except SkysplitInvalidPeerError:
            return 0

    @property
    def city_query(self) -> str | None:
        return self.entry.data.get(CONF_CITY_ID) or self.entry.data.get(CONF_CITY_NAME)

    async def _async_update_data(self) -> SkysplitWeatherData:
        """Fetch latest weather data from Skysplit Mesh peers or Standalone upstream APIs."""
        try:
            if self.mode == MODE_MESH:
                data = await self.client.async_get_weather_mesh(
                    self.peers,
                    city=self.city_query,
                    preferred_peer=self.active_peer,
                )
                self.active_peer = data.active_peer
            else:
                city_name = str(self.entry.data.get(CONF_CITY_NAME, "Skysplit"))
                raw_lat = self.entry.data[CONF_LATITUDE]
                raw_lon = self.entry.data[CONF_LONGITUDE]
                if isinstance(raw_lat, bool) or isinstance(raw_lon, bool):
                    raise ValueError("Invalid boolean coordinates")
                latitude = float(raw_lat)
                longitude = float(raw_lon)
                if not (
                    math.isfinite(latitude)
                    and math.isfinite(longitude)
                    and -90.0 <= latitude <= 90.0
                    and -180.0 <= longitude <= 180.0
                ):
                    raise ValueError("Coordinates out of valid bounds")
                data = await self.client.async_get_weather_standalone(
                    city_name=city_name,
                    latitude=latitude,
                    longitude=longitude,
                )
                self.active_peer = None

            self.consecutive_failures = 0
            self.last_error = None
            self.using_stale_data = False
            return data

        except SkysplitInvalidPeerError as err:
            self.consecutive_failures += 1
            self.last_error = str(err)
            self.using_stale_data = False
            self.active_peer = None
            raise UpdateFailed(f"Invalid Skysplit peer configuration: {err}") from err
        except SkysplitApiError as err:
            self.consecutive_failures += 1
            self.last_error = str(err)
            if self.data is not None and self.consecutive_failures <= MAX_STALE_CONSECUTIVE_FAILURES:
                self.using_stale_data = True
                _LOGGER.warning(
                    "Skysplit refresh failed (%s); keeping last good data (attempt %d/%d)",
                    err,
                    self.consecutive_failures,
                    MAX_STALE_CONSECUTIVE_FAILURES,
                )
                return self.data
            self.using_stale_data = False
            self.active_peer = None
            raise UpdateFailed(f"Error updating Skysplit weather: {err}") from err
        except (KeyError, ValueError, TypeError) as err:
            self.consecutive_failures += 1
            self.last_error = str(err)
            self.using_stale_data = False
            raise UpdateFailed(f"Invalid Skysplit configuration: {err}") from err

    def diagnostics_summary(self) -> dict[str, Any]:
        """Return safe coordinator runtime state for diagnostics."""
        return {
            "mode": self.mode,
            "configured_peer_count": self.configured_peer_count,
            "has_active_peer": self.active_peer is not None,
            "consecutive_failures": self.consecutive_failures,
            "using_stale_data": self.using_stale_data,
            "last_error": self.last_error,
            "poll_interval_seconds": int(self.update_interval.total_seconds())
            if self.update_interval
            else None,
        }
