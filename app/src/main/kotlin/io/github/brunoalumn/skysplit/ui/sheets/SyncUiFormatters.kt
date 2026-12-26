package io.github.brunoalumn.skysplit.ui.sheets

import androidx.compose.runtime.Immutable
import io.github.brunoalumn.skysplit.core.model.AemetCoverage
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.SyncPeer
import io.github.brunoalumn.skysplit.data.network.SecretRedactor

@Immutable
internal enum class PeerReachability {
    ONLINE,
    OFFLINE,
    UNKNOWN,
}

@Immutable
internal data class PeerStatusDisplay(
    val reachability: PeerReachability,
    val statusBadge: String,
    val lastSyncedLabel: String?,
    val errorDetail: String?,
    val contentDescription: String,
)

@Immutable
internal enum class AemetRowTone {
    ACTIVE,
    ATTENTION,
    NEUTRAL,
}

@Immutable
internal data class AemetRowStatus(
    val summary: String,
    val tone: AemetRowTone,
    val showConfigureKeyAction: Boolean,
)

/**
 * Formats relative age concisely for Tailscale Sync UI (`just now`, `4m ago`, `2h ago`, `3d ago`).
 */
internal fun formatRelativeSyncAge(timestampMillis: Long, nowMillis: Long): String {
    if (timestampMillis <= 0L) return ""
    val diffSec = ((nowMillis - timestampMillis).coerceAtLeast(0L)) / 1_000L
    return when {
        diffSec < 60L -> "just now"
        diffSec < 3_600L -> "${diffSec / 60L}m ago"
        diffSec < 86_400L -> "${diffSec / 3_600L}h ago"
        else -> "${diffSec / 86_400L}d ago"
    }
}

/**
 * Formats a [SyncPeer]'s reachability, latency, relative last-synced timestamp, and any actionable
 * error message cleanly for `SettingsSheet` and TalkBack.
 */
internal fun formatSyncPeerStatus(
    peer: SyncPeer,
    nowMillis: Long,
): PeerStatusDisplay {
    val label = peer.deviceName.ifBlank { peer.host }
    val cleanError = peer.lastError?.trim()?.takeIf { it.isNotEmpty() }
    val lastSyncedAge = peer.lastSyncMillis
        ?.takeIf { it > 0L }
        ?.let { formatRelativeSyncAge(it, nowMillis) }
        ?.takeIf { it.isNotEmpty() }
    val lastSyncedLabel = lastSyncedAge?.let { "Synced $it" }

    val reachability: PeerReachability
    val statusBadge: String
    when {
        cleanError != null -> {
            reachability = PeerReachability.OFFLINE
            statusBadge = "Offline"
        }
        peer.latencyMillis != null -> {
            reachability = PeerReachability.ONLINE
            statusBadge = "Online · ${peer.latencyMillis.coerceAtLeast(0L)} ms"
        }
        peer.lastSyncMillis != null && peer.lastSyncMillis > 0L -> {
            reachability = PeerReachability.ONLINE
            statusBadge = "Online"
        }
        else -> {
            reachability = PeerReachability.UNKNOWN
            statusBadge = "Not checked"
        }
    }

    val actionableError = cleanError?.let(::humanizeSyncError)

    val spoken = buildString {
        append(label)
        if (peer.deviceName.isNotBlank() && peer.host.isNotBlank()) {
            append(", ")
            append(peer.host)
        }
        append(". ")
        append(statusBadge)
        if (lastSyncedLabel != null) {
            append(". ")
            append(lastSyncedLabel)
        }
        if (actionableError != null) {
            append(". ")
            append(actionableError)
        }
    }

    return PeerStatusDisplay(
        reachability = reachability,
        statusBadge = statusBadge,
        lastSyncedLabel = lastSyncedLabel,
        errorDetail = actionableError,
        contentDescription = spoken,
    )
}

/**
 * Summarizes the freshest peer sync timestamp and device count for the Tailscale status card.
 */
internal fun formatTailnetLastSyncSummary(
    peers: List<SyncPeer>,
    nowMillis: Long,
): String? {
    if (peers.isEmpty()) return null
    val freshestMillis = peers.mapNotNull { it.lastSyncMillis?.takeIf { ts -> ts > 0L } }.maxOrNull()
    val onlineCount = peers.count {
        it.lastError.isNullOrBlank() && (it.latencyMillis != null || (it.lastSyncMillis ?: 0L) > 0L)
    }
    val devicePart = if (peers.size == 1) {
        if (onlineCount == 1) "1 device online" else "1 device"
    } else if (onlineCount > 0) {
        "$onlineCount/${peers.size} online"
    } else {
        "${peers.size} devices"
    }
    return if (freshestMillis != null) {
        "Last synced ${formatRelativeSyncAge(freshestMillis, nowMillis)} · $devicePart"
    } else {
        devicePart
    }
}

/**
 * Turns low-level socket/sync failure text into calm, actionable user copy.
 */
internal fun humanizeSyncError(rawError: String): String {
    val trimmed = rawError.trim()
    if (trimmed.isEmpty()) return trimmed
    val lower = trimmed.lowercase()
    return when {
        "passphrase" in lower || "decrypt" in lower || "auth" in lower || "mac" in lower ->
            "Passphrase mismatch — check both devices"
        "refused" in lower ->
            "Skysplit isn't listening on this device — open it to sync"
        "timed out" in lower || "timeout" in lower ->
            "Timed out — check that Tailscale is connected on both devices"
        "unreachable" in lower || "no route" in lower ->
            "Unreachable — verify Tailscale is connected"
        else -> SecretRedactor.sanitizeErrorMessage(trimmed, fallback = "Sync failed")
    }
}

/**
 * Resolves clear, unmistakable availability and key-sync status copy for the AEMET model row in
 * `ModelsSheet`, differentiating Spanish vs non-Spanish cities cleanly.
 */
internal fun resolveAemetModelStatus(
    activeCity: City?,
    isModelEnabled: Boolean,
    hasAemetKey: Boolean,
    aemetKeySyncedFromPeer: String?,
    isSyncEnabled: Boolean,
): AemetRowStatus {
    val peerName = aemetKeySyncedFromPeer?.trim()?.takeIf { it.isNotEmpty() }
    val keySourceLabel = when {
        !hasAemetKey -> null
        peerName != null -> "Synced from $peerName"
        else -> "Key saved"
    }

    if (activeCity == null) {
        return when {
            !isModelEnabled -> AemetRowStatus(
                summary = "Spain only · Turned off",
                tone = AemetRowTone.NEUTRAL,
                showConfigureKeyAction = false,
            )
            hasAemetKey -> AemetRowStatus(
                summary = "Spain only · ${keySourceLabel.orEmpty()}",
                tone = AemetRowTone.NEUTRAL,
                showConfigureKeyAction = false,
            )
            else -> AemetRowStatus(
                summary = if (isSyncEnabled) {
                    "Spain only · Add key or sync over Tailscale"
                } else {
                    "Spain only · Add AEMET key in Settings"
                },
                tone = AemetRowTone.NEUTRAL,
                showConfigureKeyAction = true,
            )
        }
    }

    val inSpain = AemetCoverage.isInSpain(activeCity)
    if (!inSpain) {
        val summary = when {
            !isModelEnabled -> "Spain only · Not used for ${activeCity.name}"
            hasAemetKey -> "Standby for ${activeCity.name} · ${keySourceLabel.orEmpty()}"
            else -> "Spain only · Skipped for ${activeCity.name}"
        }
        return AemetRowStatus(
            summary = summary,
            tone = AemetRowTone.NEUTRAL,
            showConfigureKeyAction = false,
        )
    }

    // Active city IS in Spain
    return when {
        !isModelEnabled -> AemetRowStatus(
            summary = if (hasAemetKey) {
                "Available for ${activeCity.name} · Turned off"
            } else {
                "Available for ${activeCity.name} · Needs AEMET key"
            },
            tone = AemetRowTone.NEUTRAL,
            showConfigureKeyAction = !hasAemetKey,
        )
        !hasAemetKey -> AemetRowStatus(
            summary = if (isSyncEnabled) {
                "Needs AEMET key for ${activeCity.name} · Syncs over Tailscale"
            } else {
                "Needs AEMET key for ${activeCity.name}"
            },
            tone = AemetRowTone.ATTENTION,
            showConfigureKeyAction = true,
        )
        else -> AemetRowStatus(
            summary = "Active for ${activeCity.name} · ${keySourceLabel.orEmpty()}",
            tone = AemetRowTone.ACTIVE,
            showConfigureKeyAction = false,
        )
    }
}
