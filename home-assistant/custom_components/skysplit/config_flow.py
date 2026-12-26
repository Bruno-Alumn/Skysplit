"""Config flow and options flow for the Skysplit integration."""

from __future__ import annotations

import logging
import math
from typing import Any

import voluptuous as vol

from homeassistant import config_entries
from homeassistant.core import callback
from homeassistant.data_entry_flow import FlowResult
from homeassistant.helpers.aiohttp_client import async_get_clientsession

from .api import (
    SkysplitApiClient,
    SkysplitApiError,
    SkysplitConnectionError,
    SkysplitInvalidPeerError,
    canonical_coord_key,
    normalize_unique_id_component,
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
    MAX_CONCISE_STATE_LENGTH,
    MAX_POLL_INTERVAL_MINUTES,
    MIN_POLL_INTERVAL_MINUTES,
    MODE_MESH,
    MODE_STANDALONE,
    truncate_state,
)

_LOGGER = logging.getLogger(__name__)


def _clamp_poll_interval(value: Any) -> int:
    if isinstance(value, bool):
        return DEFAULT_POLL_INTERVAL_MINUTES
    try:
        minutes = int(value)
    except (TypeError, ValueError):
        return DEFAULT_POLL_INTERVAL_MINUTES
    return max(MIN_POLL_INTERVAL_MINUTES, min(MAX_POLL_INTERVAL_MINUTES, minutes))


def _validate_coordinates(latitude: Any, longitude: Any) -> tuple[float, float] | None:
    if isinstance(latitude, bool) or isinstance(longitude, bool):
        return None
    try:
        lat = float(latitude)
        lon = float(longitude)
    except (TypeError, ValueError):
        return None
    if not (math.isfinite(lat) and math.isfinite(lon)):
        return None
    if not (-90.0 <= lat <= 90.0 and -180.0 <= lon <= 180.0):
        return None
    return lat, lon


class SkysplitConfigFlow(config_entries.ConfigFlow, domain=DOMAIN):
    """Handle a config flow for Skysplit."""

    VERSION = 1

    def __init__(self) -> None:
        super().__init__()
        self._mesh_peers: list[str] = []
        self._mesh_poll_interval: int = DEFAULT_POLL_INTERVAL_MINUTES
        self._mesh_active_peer: str = ""
        self._mesh_cities: list[dict[str, Any]] = []
        self._mesh_active_city_id: str | None = None

    @staticmethod
    @callback
    def async_get_options_flow(
        config_entry: config_entries.ConfigEntry,
    ) -> SkysplitOptionsFlow:
        """Return the options flow handler."""
        return SkysplitOptionsFlow(config_entry)

    async def async_step_user(
        self,
        user_input: dict[str, Any] | None = None,
    ) -> FlowResult:
        """Step 1: Choose Tailscale/Local Mesh vs Standalone Direct mode."""
        if user_input is not None:
            mode = user_input.get(CONF_MODE, MODE_MESH)
            if mode == MODE_STANDALONE:
                return await self.async_step_standalone()
            return await self.async_step_mesh()

        schema = vol.Schema(
            {
                vol.Required(CONF_MODE, default=MODE_MESH): vol.In(
                    {
                        MODE_MESH: "Tailscale / Skysplit Mesh (recommended)",
                        MODE_STANDALONE: "Standalone Direct (Open-Meteo + MET Norway)",
                    }
                )
            }
        )
        return self.async_show_form(step_id="user", data_schema=schema)

    async def async_step_mesh(
        self,
        user_input: dict[str, Any] | None = None,
    ) -> FlowResult:
        """Step 2A: Enter Tailscale/LAN peer host(s) and verify health + cities."""
        errors: dict[str, str] = {}
        default_peers = ""
        default_interval = DEFAULT_POLL_INTERVAL_MINUTES

        if user_input is not None:
            raw_peers = str(user_input.get(CONF_PEERS, "")).strip()
            default_peers = raw_peers
            default_interval = _clamp_poll_interval(user_input.get(CONF_POLL_INTERVAL))
            try:
                peers = parse_peer_urls(raw_peers)
            except SkysplitInvalidPeerError:
                errors["base"] = "invalid_peers"
            else:
                client = SkysplitApiClient(async_get_clientsession(self.hass))
                try:
                    active_peer, _health = await client.async_check_health(peers)
                    active_peer, cities, active_city_id = await client.async_get_cities(
                        peers,
                        preferred_peer=active_peer,
                    )
                except SkysplitApiError:
                    errors["base"] = "cannot_connect"
                except Exception:  # pragma: no cover - defensive catch
                    _LOGGER.exception("Unexpected error connecting to Skysplit mesh peer")
                    errors["base"] = "unknown"
                else:
                    if not cities:
                        errors["base"] = "no_cities"
                    else:
                        self._mesh_peers = peers
                        self._mesh_poll_interval = default_interval
                        self._mesh_active_peer = active_peer
                        self._mesh_cities = cities
                        self._mesh_active_city_id = active_city_id
                        return await self.async_step_mesh_city()

        schema = vol.Schema(
            {
                vol.Required(CONF_PEERS, default=default_peers): str,
                vol.Optional(
                    CONF_POLL_INTERVAL,
                    default=default_interval,
                ): vol.All(
                    vol.Coerce(int),
                    vol.Range(min=MIN_POLL_INTERVAL_MINUTES, max=MAX_POLL_INTERVAL_MINUTES),
                ),
            }
        )
        return self.async_show_form(step_id="mesh", data_schema=schema, errors=errors)

    async def async_step_mesh_city(
        self,
        user_input: dict[str, Any] | None = None,
    ) -> FlowResult:
        """Step 3A: Choose which saved city from the Skysplit Mesh peer to track."""
        city_map = {str(city["id"]): city for city in self._mesh_cities}
        if not city_map:
            return await self.async_step_mesh()
        city_options: dict[str, str] = {}
        for cid, city in city_map.items():
            label = city["name"]
            if city.get("country"):
                label = f"{label} ({city['country']})"
            city_options[cid] = label

        default_city_id = (
            self._mesh_active_city_id
            if self._mesh_active_city_id in city_map
            else next(iter(city_map.keys()))
        )

        if user_input is not None:
            selected_id = str(user_input.get(CONF_CITY_ID, default_city_id)).strip()
            selected = city_map.get(selected_id, city_map[default_city_id])
            portable_city_id = normalize_unique_id_component(
                coord_key=selected.get("coord_key"),
                latitude=selected.get("latitude"),
                longitude=selected.get("longitude"),
                fallback=selected.get("id") or selected.get("name"),
            )
            await self.async_set_unique_id(f"mesh:{portable_city_id}")
            self._abort_if_unique_id_configured()

            city_name = truncate_state(selected["name"], MAX_CONCISE_STATE_LENGTH) or "Skysplit"
            return self.async_create_entry(
                title=f"Skysplit {city_name}",
                data={
                    CONF_MODE: MODE_MESH,
                    CONF_PEERS: ", ".join(self._mesh_peers),
                    CONF_CITY_ID: portable_city_id,
                    CONF_CITY_NAME: city_name,
                    CONF_POLL_INTERVAL: self._mesh_poll_interval,
                },
            )

        schema = vol.Schema(
            {
                vol.Required(CONF_CITY_ID, default=default_city_id): vol.In(city_options),
            }
        )
        return self.async_show_form(
            step_id="mesh_city",
            data_schema=schema,
            description_placeholders={"active_peer": self._mesh_active_peer},
        )

    async def async_step_standalone(
        self,
        user_input: dict[str, Any] | None = None,
    ) -> FlowResult:
        """Step 2B: Configure Standalone Direct mode with city name & coordinates."""
        errors: dict[str, str] = {}
        default_name = getattr(self.hass.config, "location_name", None) or "Home"
        default_lat = getattr(self.hass.config, "latitude", 0.0)
        default_lon = getattr(self.hass.config, "longitude", 0.0)
        default_interval = DEFAULT_POLL_INTERVAL_MINUTES

        if user_input is not None:
            raw_city_name = user_input.get(CONF_CITY_NAME, "")
            city_name = truncate_state(str(raw_city_name), MAX_CONCISE_STATE_LENGTH) or ""
            default_name = city_name or default_name
            default_interval = _clamp_poll_interval(user_input.get(CONF_POLL_INTERVAL))
            coords = _validate_coordinates(
                user_input.get(CONF_LATITUDE),
                user_input.get(CONF_LONGITUDE),
            )
            if not city_name:
                errors["base"] = "invalid_city_name"
            elif coords is None:
                errors["base"] = "invalid_coordinates"
            else:
                lat, lon = coords
                coord_key = canonical_coord_key(lat, lon)
                await self.async_set_unique_id(f"standalone:{coord_key}")
                self._abort_if_unique_id_configured()
                return self.async_create_entry(
                    title=f"Skysplit {city_name}",
                    data={
                        CONF_MODE: MODE_STANDALONE,
                        CONF_CITY_NAME: city_name,
                        CONF_LATITUDE: round(lat, 4),
                        CONF_LONGITUDE: round(lon, 4),
                        CONF_POLL_INTERVAL: default_interval,
                    },
                )

        schema = vol.Schema(
            {
                vol.Required(CONF_CITY_NAME, default=default_name): str,
                vol.Required(CONF_LATITUDE, default=default_lat): vol.Coerce(float),
                vol.Required(CONF_LONGITUDE, default=default_lon): vol.Coerce(float),
                vol.Optional(
                    CONF_POLL_INTERVAL,
                    default=default_interval,
                ): vol.All(
                    vol.Coerce(int),
                    vol.Range(min=MIN_POLL_INTERVAL_MINUTES, max=MAX_POLL_INTERVAL_MINUTES),
                ),
            }
        )
        return self.async_show_form(step_id="standalone", data_schema=schema, errors=errors)


class SkysplitOptionsFlow(config_entries.OptionsFlow):
    """Handle Skysplit options updates (peer list & polling interval)."""

    def __init__(self, config_entry: config_entries.ConfigEntry) -> None:
        super().__init__()
        self._config_entry = config_entry

    async def async_step_init(
        self,
        user_input: dict[str, Any] | None = None,
    ) -> FlowResult:
        """Manage Skysplit options."""
        errors: dict[str, str] = {}
        mode = self._config_entry.data.get(CONF_MODE, MODE_STANDALONE)
        current_interval = _clamp_poll_interval(
            self._config_entry.options.get(
                CONF_POLL_INTERVAL,
                self._config_entry.data.get(CONF_POLL_INTERVAL, DEFAULT_POLL_INTERVAL_MINUTES),
            )
        )
        current_peers = str(
            self._config_entry.options.get(
                CONF_PEERS,
                self._config_entry.data.get(CONF_PEERS, ""),
            )
        )

        if user_input is not None:
            new_interval = _clamp_poll_interval(user_input.get(CONF_POLL_INTERVAL, current_interval))
            if mode == MODE_MESH:
                raw_peers = str(user_input.get(CONF_PEERS, current_peers)).strip()
                current_peers = raw_peers
                try:
                    peers = parse_peer_urls(raw_peers)
                except SkysplitInvalidPeerError:
                    errors["base"] = "invalid_peers"
                else:
                    client = SkysplitApiClient(async_get_clientsession(self.hass))
                    try:
                        await client.async_check_health(peers)
                    except SkysplitApiError:
                        errors["base"] = "cannot_connect"
                    except Exception:  # pragma: no cover - defensive catch
                        _LOGGER.exception("Unexpected error validating updated Skysplit peers")
                        errors["base"] = "unknown"
                    else:
                        return self.async_create_entry(
                            title="",
                            data={
                                CONF_PEERS: ", ".join(peers),
                                CONF_POLL_INTERVAL: new_interval,
                            },
                        )
            else:
                return self.async_create_entry(
                    title="",
                    data={CONF_POLL_INTERVAL: new_interval},
                )

        fields: dict[Any, Any] = {}
        if mode == MODE_MESH:
            fields[vol.Required(CONF_PEERS, default=current_peers)] = str
        fields[vol.Optional(CONF_POLL_INTERVAL, default=current_interval)] = vol.All(
            vol.Coerce(int),
            vol.Range(min=MIN_POLL_INTERVAL_MINUTES, max=MAX_POLL_INTERVAL_MINUTES),
        )
        return self.async_show_form(
            step_id="init",
            data_schema=vol.Schema(fields),
            errors=errors,
        )
