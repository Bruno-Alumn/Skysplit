"""Diagnostics support for Skysplit with strict redaction of hosts and secrets."""

from __future__ import annotations

from dataclasses import asdict
import ipaddress
import math
import re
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
        "peer_urls",
        "configured_peers",
        "active_peer",
        "host",
        "hosts",
        "hostname",
        "hostnames",
        "ip",
        "ips",
        "ip_address",
        "ip_addresses",
        "url",
        "urls",
        "endpoint",
        "endpoints",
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
        "credentials",
        "credential",
        "latitude",
        "longitude",
        "lat",
        "lon",
        "lng",
        "coord",
        "coords",
        "coordinates",
        "coord_key",
        "coordkey",
        "city_id",
        "unique_id",
    }
)

# Patterns scrubbed from free-text strings (e.g. last_error, nested string lists).
_URL_RE = re.compile(r"\b(?:https?|wss?|ftp|file)://[^\s'\"<>)\]}]+", re.IGNORECASE)
_AUTH_TOKEN_RE = re.compile(
    r"\b(?:Bearer|Basic|Token)\s+[A-Za-z0-9._~+/=-]{4,}\b",
    re.IGNORECASE,
)
_KV_SECRET_RE = re.compile(
    r"(?i)\b(?:token|api_key|apikey|secret|passphrase|password|authorization)\s*[:=]\s*[^\s,;\"']+"
)
_BRACKETED_IPV6_RE = re.compile(r"\[[0-9a-fA-F:]{2,39}(?:%[^\]\s]+)?\](?::\d{1,5})?")
_IPV6_CANDIDATE_RE = re.compile(
    r"(?<![0-9a-fA-F:])[0-9a-fA-F]{0,4}:[0-9a-fA-F:]{1,38}(?:%[A-Za-z0-9_.-]+)?(?![0-9a-fA-F:])"
)
_IPV4_RE = re.compile(r"\b(?:\d{1,3}\.){3}\d{1,3}(?::\d{1,5})?\b")
_PRIVATE_HOST_RE = re.compile(
    r"\b[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?(?:\.[a-zA-Z0-9-]{1,63})*\.(?:ts\.net|local|lan|home\.arpa|internal)(?::\d{1,5})?\b",
    re.IGNORECASE,
)
_COORD_PAIR_RE = re.compile(r"(?<![\d.])-?\d{1,3}\.\d{2,}\s*,\s*-?\d{1,3}\.\d{2,}(?![\d.])")


def _redact_ipv6_match(match: re.Match[str]) -> str:
    token = match.group(0)
    if token.count(":") < 2:
        return token
    addr_part = token.split("%", 1)[0]
    try:
        ipaddress.IPv6Address(addr_part)
    except ValueError:
        return token
    return REDACTED


def _redact_string(text: str) -> str:
    """Scrub URLs, IPv4/IPv6 literals, private hostnames, coordinates, and tokens from free text."""
    out = _URL_RE.sub(REDACTED, text)
    out = _AUTH_TOKEN_RE.sub(REDACTED, out)
    out = _KV_SECRET_RE.sub(REDACTED, out)
    out = _BRACKETED_IPV6_RE.sub(REDACTED, out)
    out = _IPV6_CANDIDATE_RE.sub(_redact_ipv6_match, out)
    out = _IPV4_RE.sub(REDACTED, out)
    out = _PRIVATE_HOST_RE.sub(REDACTED, out)
    out = _COORD_PAIR_RE.sub(REDACTED, out)
    return out


def redact_sensitive_data(obj: Any) -> Any:
    """Recursively redact sensitive keys and sensitive string literals from nested structures."""
    if isinstance(obj, bool):
        return obj
    if isinstance(obj, float):
        return obj if math.isfinite(obj) else None
    if isinstance(obj, str):
        return _redact_string(obj)
    if isinstance(obj, dict):
        result: dict[str, Any] = {}
        for key, value in obj.items():
            key_lower = str(key).lower()
            if (
                key_lower in TO_REDACT
                or any(
                    marker in key_lower
                    for marker in ("token", "secret", "password", "passphrase", "api_key", "apikey", "credential", "auth")
                )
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
