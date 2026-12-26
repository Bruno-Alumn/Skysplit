package io.github.brunoalumn.skysplit.ui.sheets

import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.SyncPeer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SyncUiFormattersTest {

    private val now = 1_782_000_000_000L

    private val madrid = City(
        id = "madrid",
        name = "Madrid",
        country = "Spain",
        countryCode = "ES",
        latitude = 40.4168,
        longitude = -3.7038,
        timeZoneId = "Europe/Madrid",
    )

    private val london = City(
        id = "london",
        name = "London",
        country = "United Kingdom",
        countryCode = "GB",
        latitude = 51.5074,
        longitude = -0.1278,
        timeZoneId = "Europe/London",
    )

    @Test
    fun `formatRelativeSyncAge handles just now, minutes, hours, days, and future clock skew`() {
        assertEquals("", formatRelativeSyncAge(0L, now))
        assertEquals("just now", formatRelativeSyncAge(now - 15_000L, now))
        assertEquals("just now", formatRelativeSyncAge(now + 30_000L, now))
        assertEquals("5m ago", formatRelativeSyncAge(now - 5L * 60_000L, now))
        assertEquals("3h ago", formatRelativeSyncAge(now - 3L * 3_600_000L, now))
        assertEquals("2d ago", formatRelativeSyncAge(now - 2L * 86_400_000L, now))
    }

    @Test
    fun `formatSyncPeerStatus shows both latency and last-synced relative age when online`() {
        val peer = SyncPeer(
            host = "100.64.10.2",
            deviceName = "MacBook Pro",
            lastSyncMillis = now - 4L * 60_000L,
            latencyMillis = 14L,
            lastError = null,
        )
        val status = formatSyncPeerStatus(peer, now)
        assertEquals(PeerReachability.ONLINE, status.reachability)
        assertEquals("Online · 14 ms", status.statusBadge)
        assertEquals("Synced 4m ago", status.lastSyncedLabel)
        assertNull(status.errorDetail)
        assertTrue(status.contentDescription.contains("MacBook Pro"))
        assertTrue(status.contentDescription.contains("Online · 14 ms"))
        assertTrue(status.contentDescription.contains("Synced 4m ago"))
    }

    @Test
    fun `formatSyncPeerStatus shows offline with humanized error and preserves last sync age`() {
        val peer = SyncPeer(
            host = "100.64.10.9",
            deviceName = "Pixel Tablet",
            lastSyncMillis = now - 2L * 3_600_000L,
            latencyMillis = null,
            lastError = "Connection refused",
        )
        val status = formatSyncPeerStatus(peer, now)
        assertEquals(PeerReachability.OFFLINE, status.reachability)
        assertEquals("Offline", status.statusBadge)
        assertEquals("Synced 2h ago", status.lastSyncedLabel)
        assertEquals("Skysplit isn't listening on this device — open it to sync", status.errorDetail)
    }

    @Test
    fun `formatSyncPeerStatus handles unknown never-checked peer and passphrase errors`() {
        val fresh = SyncPeer(host = "100.64.0.5")
        val freshStatus = formatSyncPeerStatus(fresh, now)
        assertEquals(PeerReachability.UNKNOWN, freshStatus.reachability)
        assertEquals("Not checked", freshStatus.statusBadge)
        assertNull(freshStatus.lastSyncedLabel)
        assertNull(freshStatus.errorDetail)

        assertEquals(
            "Passphrase mismatch — check both devices",
            humanizeSyncError("AEAD decrypt failed: bad passphrase"),
        )
        assertEquals(
            "Timed out — check that Tailscale is connected on both devices",
            humanizeSyncError("Socket timed out after 5s"),
        )
        val sanitizedUnknown = humanizeSyncError("Unexpected error token=super-secret-99 https://host/sync?api_key=abc")
        assertFalse(sanitizedUnknown.contains("super-secret-99"))
        assertFalse(sanitizedUnknown.contains("api_key=abc"))
    }

    @Test
    fun `formatTailnetLastSyncSummary reports freshest sync and online ratio`() {
        assertNull(formatTailnetLastSyncSummary(emptyList(), now))

        val peers = listOf(
            SyncPeer(host = "100.64.1.1", lastSyncMillis = now - 12L * 60_000L, latencyMillis = 12L),
            SyncPeer(host = "100.64.1.2", lastSyncMillis = now - 2L * 60_000L, lastError = "Timed out"),
        )
        assertEquals("Last synced 2m ago · 1/2 online", formatTailnetLastSyncSummary(peers, now))

        val unchecked = listOf(SyncPeer(host = "100.64.1.3"))
        assertEquals("1 device", formatTailnetLastSyncSummary(unchecked, now))
    }

    @Test
    fun `resolveAemetModelStatus distinguishes Spain vs non-Spain and key sync source`() {
        val madridActiveSynced = resolveAemetModelStatus(
            activeCity = madrid,
            isModelEnabled = true,
            hasAemetKey = true,
            aemetKeySyncedFromPeer = "MacBook Pro",
            isSyncEnabled = true,
        )
        assertEquals(AemetRowTone.ACTIVE, madridActiveSynced.tone)
        assertEquals("Active for Madrid · Synced from MacBook Pro", madridActiveSynced.summary)
        assertFalse(madridActiveSynced.showConfigureKeyAction)

        val madridMissingKey = resolveAemetModelStatus(
            activeCity = madrid,
            isModelEnabled = true,
            hasAemetKey = false,
            aemetKeySyncedFromPeer = null,
            isSyncEnabled = true,
        )
        assertEquals(AemetRowTone.ATTENTION, madridMissingKey.tone)
        assertTrue(madridMissingKey.summary.contains("Needs AEMET key for Madrid"))
        assertTrue(madridMissingKey.showConfigureKeyAction)

        val londonWithKey = resolveAemetModelStatus(
            activeCity = london,
            isModelEnabled = true,
            hasAemetKey = true,
            aemetKeySyncedFromPeer = null,
            isSyncEnabled = true,
        )
        assertEquals(AemetRowTone.NEUTRAL, londonWithKey.tone)
        assertEquals("Standby for London · Key saved", londonWithKey.summary)
        assertFalse(londonWithKey.showConfigureKeyAction)

        val londonNoKey = resolveAemetModelStatus(
            activeCity = london,
            isModelEnabled = true,
            hasAemetKey = false,
            aemetKeySyncedFromPeer = null,
            isSyncEnabled = true,
        )
        assertEquals(AemetRowTone.NEUTRAL, londonNoKey.tone)
        assertEquals("Spain only · Skipped for London", londonNoKey.summary)
        assertFalse(londonNoKey.showConfigureKeyAction)

        val madridDisabled = resolveAemetModelStatus(
            activeCity = madrid,
            isModelEnabled = false,
            hasAemetKey = true,
            aemetKeySyncedFromPeer = null,
            isSyncEnabled = false,
        )
        assertEquals(AemetRowTone.NEUTRAL, madridDisabled.tone)
        assertEquals("Available for Madrid · Turned off", madridDisabled.summary)
        assertFalse(madridDisabled.showConfigureKeyAction)
    }
}
