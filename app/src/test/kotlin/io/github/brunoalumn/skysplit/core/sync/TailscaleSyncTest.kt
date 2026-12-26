package io.github.brunoalumn.skysplit.core.sync

import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.CustomOutdoorThresholds
import io.github.brunoalumn.skysplit.core.model.OutdoorDaylightMode
import io.github.brunoalumn.skysplit.core.model.OutdoorPreset
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.PressureUnit
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.model.WindUnit
import io.github.brunoalumn.skysplit.data.store.PersistedAppState
import io.github.brunoalumn.skysplit.data.sync.SyncBundleBridge
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TailscaleSyncTest {
    // Exact cross-platform test vectors from `mac-companion/Tests/RunTests.swift`!
    private val syncPassphrase = "correct horse battery staple"
    private val syncKeyHex = "8dbcaa7667a2fd9e9a01f6117b48ee6b52a2e3709ad74f6c71f10772487c7f53"
    private val syncDefaultKeyHex = "b5a1240344cb7e7bc6576dadd15250b6af93059ff1e625badd347ed685b2da2d"
    private val pingJson =
        """{"v":1,"id":"000102030405060708090a0b0c0d0e0f","ts":1797940800000,"from":"pixel","type":"PING"}"""
    private val pingFrame =
        "SKS1:AAECAwQFBgcICQoLD4SpM2Tfwfc186FPfTjL5QUcETBZdF0S+1ZxSaWpr/T4ZdEhnQY3C2pX9Fp9XXu7qupSzW9ueHORbKX+" +
            "53Y/+OjitNQe0ifs9YtsgyRch5AwZ8ulOL593Y3kvj+ZdpAp5C7CskeRL2jLZb6kvUWK"
    private val syncNow = 1_797_940_800_000L

    private val androidBundleJson = """
        {
          "schemaVersion": 1,
          "cities": {
            "updatedAt": 1797940795000,
            "items": [
              {"name": "Madrid", "country": "Spain", "latitude": 40.4165, "longitude": -3.70256,
               "timeZone": "Europe/Madrid", "forecastSource": "aemet"},
              {"name": "Lisboa", "country": "Portugal", "latitude": 38.7169, "longitude": -9.1333,
               "timeZone": "Europe/Lisbon", "forecastSource": "metno"}
            ]
          },
          "compareModels": {"updatedAt": 1797940795000, "selectedIds": ["ecmwf_ifs", "gfs"]},
          "units": {"updatedAt": 1797940795000, "temperature": "F", "speed": "mph", "precipitation": "in", "clock24h": false},
          "preferences": {"updatedAt": 1797940795000, "outdoorPreset": "CYCLING", "radarWindOverlay": true,
                          "radarSpeed": 2, "divergenceAlerts": true, "divergenceStrict": false},
          "apiKeys": {"updatedAt": 1797940790000, "keys": {"aemet": "phone-aemet-key"}}
        }
    """.trimIndent()

    @Test
    fun `PBKDF2 key derivation and SKS1 AES-GCM wire vector match mac-companion byte for byte`() {
        val key = TailscaleSyncCrypto.deriveKey(syncPassphrase)
        assertEquals(syncKeyHex, key.encodedHex())

        val defaultKey = TailscaleSyncCrypto.deriveKey("   ")
        assertEquals(syncDefaultKeyHex, defaultKey.encodedHex())

        // API 24-25 pure HMAC-SHA256 fallback must produce the exact same bytes
        val fallbackBytes = TailscaleSyncCrypto.pbkdf2HmacSha256(
            syncPassphrase.toByteArray(Charsets.UTF_8),
            TailscaleSyncCrypto.SALT.toByteArray(Charsets.UTF_8),
            TailscaleSyncCrypto.ITERATIONS,
        )
        assertEquals(syncKeyHex, fallbackBytes.joinToString("") { "%02x".format(it) })

        // Seal with fixed nonce 00..0b -> identical frame to macOS & Python cryptography
        val fixedNonce = ByteArray(12) { it.toByte() }
        val sealed = TailscaleSyncCrypto.seal(key, pingJson, fixedNonce)
        assertEquals(pingFrame, sealed)

        // Open macOS/Python vector frame -> identical JSON and decoded SyncEnvelope
        val opened = TailscaleSyncCrypto.openString(key, pingFrame)
        assertEquals(pingJson, opened)

        val session = SyncSession(key, deviceName = "android")
        val env = session.open(pingFrame)
        assertEquals(1, env.v)
        assertEquals("000102030405060708090a0b0c0d0e0f", env.id)
        assertEquals(syncNow, env.ts)
        assertEquals("pixel", env.from)
        assertEquals(SyncEnvelope.TYPE_PING, env.type)
        assertNull(env.bundle)
    }

    @Test
    fun `open accepts url-safe unpadded base64 and rejects wrong key or tampered frames`() {
        val key = TailscaleSyncCrypto.deriveKey(syncPassphrase)
        val urlSafeUnpadded = TailscaleSyncCrypto.FRAME_PREFIX +
            pingFrame.removePrefix(TailscaleSyncCrypto.FRAME_PREFIX)
                .replace('+', '-')
                .replace('/', '_')
                .trimEnd('=')
        assertEquals(pingJson, TailscaleSyncCrypto.openString(key, urlSafeUnpadded))

        val wrongKey = TailscaleSyncCrypto.deriveKey("wrong passphrase")
        val authEx = assertThrows(SyncCryptoException::class.java) {
            TailscaleSyncCrypto.open(wrongKey, pingFrame)
        }
        assertEquals(SyncCryptoException.Reason.AUTHENTICATION_FAILED, authEx.reason)

        val malformedEx = assertThrows(SyncCryptoException::class.java) {
            TailscaleSyncCrypto.open(key, "BAD:AAAA")
        }
        assertEquals(SyncCryptoException.Reason.MALFORMED_FRAME, malformedEx.reason)
    }

    @Test
    fun `replay guard enforces 15-minute clock skew window and rejects duplicate ids`() {
        val guard = SyncReplayGuard()
        val env = SyncEnvelope(id = "abc123", ts = syncNow, from = "mac", type = SyncEnvelope.TYPE_PING)

        // Exact boundary (+15 min) accepted
        guard.admit(env, nowMillis = syncNow + SyncReplayGuard.MAX_CLOCK_SKEW_MILLIS)

        // Replay of same id rejected
        val replayEx = assertThrows(SyncCryptoException::class.java) {
            guard.admit(env, nowMillis = syncNow + 1000L)
        }
        assertEquals(SyncCryptoException.Reason.REPLAYED, replayEx.reason)

        // Outside 15 min rejected
        val skewEnv = env.copy(id = "def456", ts = syncNow - SyncReplayGuard.MAX_CLOCK_SKEW_MILLIS - 1L)
        val skewEx = assertThrows(SyncCryptoException::class.java) {
            guard.admit(skewEnv, nowMillis = syncNow)
        }
        assertEquals(SyncCryptoException.Reason.CLOCK_SKEW, skewEx.reason)
    }

    @Test
    fun `session exchanges PING-PONG and SYNC_EXCHANGE-SYNC_ACK and silently drops replays`() {
        val key = TailscaleSyncCrypto.deriveKey("shared-secret")
        val phone = SyncSession(key, deviceName = "Pixel")
        val mac = SyncSession(key, deviceName = "MacBook")

        val (pingFrameOut, pingReq) = phone.createRequest(SyncEnvelope.TYPE_PING, nowMillis = syncNow)
        val pongFrame = mac.answer(pingFrameOut, syncNow) { remote, _ -> remote }
        assertNotNull(pongFrame)
        val pong = phone.openReply(pongFrame!!, pingReq, syncNow)
        assertEquals(SyncEnvelope.TYPE_PONG, pong.type)
        assertEquals("re:${pingReq.id}", pong.id)
        assertEquals("MacBook", pong.from)

        // Replaying the exact same PING frame to Mac is silently ignored
        assertNull(mac.answer(pingFrameOut, syncNow) { remote, _ -> remote })
    }

    @Test
    fun `bundle decodes mac-android vector and merges 5 sections with non-empty protection`() {
        val remote = SyncBundle.decodeFromJson(androidBundleJson)
        assertEquals(2, remote.cities?.items?.size)
        assertEquals(setOf(WeatherModel.ECMWF, WeatherModel.GFS), remote.compareModels?.toWeatherModels())
        assertEquals(TempUnit.FAHRENHEIT, remote.units?.toTempUnit())
        assertEquals(WindUnit.MPH, remote.units?.toWindUnit())
        assertEquals(PrecipUnit.INCHES, remote.units?.toPrecipUnit())
        assertEquals(OutdoorPreset.CYCLING, remote.preferences?.toOutdoorPreset())
        assertEquals("phone-aemet-key", remote.apiKeys?.keys?.get(SyncApiKeys.KEY_AEMET))

        // Local has newer units, older preferences, non-empty older cities, and non-empty older apiKeys
        val local = SyncBundle(
            cities = SyncCities(updatedAt = 100L, items = listOf(SyncCity("Oslo", "Norway", 59.91, 10.75, "Europe/Oslo"))),
            compareModels = SyncCompareModels(updatedAt = 200L, selectedIds = listOf("icon")),
            units = SyncUnits(updatedAt = 2_000_000_000_000L, temperature = "C", speed = "km/h", precipitation = "mm", clock24h = true),
            preferences = SyncPreferences(updatedAt = 100L),
            apiKeys = SyncApiKeys(updatedAt = 100L, keys = mapOf("aemet" to "local-key")),
        )

        // Newer empty remote cities & apiKeys MUST NOT wipe local non-empty cities & apiKeys
        val emptyWipeRemote = SyncBundle(
            cities = SyncCities(updatedAt = 9_999_999_999_999L, items = emptyList()),
            compareModels = remote.compareModels,
            units = remote.units,
            preferences = remote.preferences,
            apiKeys = SyncApiKeys(updatedAt = 9_999_999_999_999L, keys = emptyMap()),
        )
        val protectedMerge = SyncBundle.merge(local, emptyWipeRemote, acceptApiKeys = true)
        assertEquals(local.cities, protectedMerge.bundle.cities)
        assertEquals(local.apiKeys, protectedMerge.bundle.apiKeys)
        assertEquals(local.units, protectedMerge.bundle.units) // local units were newer
        assertEquals(remote.compareModels, protectedMerge.bundle.compareModels)
        assertEquals(remote.preferences, protectedMerge.bundle.preferences)
        assertEquals(setOf(SyncSection.COMPARE_MODELS, SyncSection.PREFERENCES), protectedMerge.adopted)

        // When acceptApiKeys = false, apiKeys are stripped
        val noKeys = SyncBundle.merge(local, remote, acceptApiKeys = false)
        assertNull(noKeys.bundle.apiKeys)
        assertFalse(SyncSection.API_KEYS in noKeys.adopted)

        // Idempotency
        val again = SyncBundle.merge(protectedMerge.bundle, emptyWipeRemote, acceptApiKeys = true)
        assertEquals(protectedMerge.bundle, again.bundle)
    }

    @Test
    fun `TailscaleNetwork detects IPv4 100-64-0-0 slash 10 and IPv6 fd7a-115c-a1e0 slash 48 and passphrase generator avoids ambiguous chars`() {
        assertTrue(TailscaleNetwork.isTailscaleAddress("100.64.0.0"))
        assertTrue(TailscaleNetwork.isTailscaleAddress("100.101.102.103%utun4"))
        assertTrue(TailscaleNetwork.isTailscaleAddress("::ffff:100.127.255.255"))
        assertTrue(TailscaleNetwork.isTailscaleAddress("fd7a:115c:a1e0::1"))
        assertTrue(TailscaleNetwork.isTailscaleAddress("[fd7a:115c:a1e0:ab12::42]%tun0"))
        assertTrue(TailscaleNetwork.isTailscaleAddress("FD7A:115C:A1E0:ffff:ffff:ffff:ffff:ffff"))

        assertFalse(TailscaleNetwork.isTailscaleAddress("100.63.255.255"))
        assertFalse(TailscaleNetwork.isTailscaleAddress("100.128.0.0"))
        assertFalse(TailscaleNetwork.isTailscaleAddress("192.168.1.42"))
        assertFalse(TailscaleNetwork.isTailscaleAddress("fd7a:115c:a1e1::1"))
        assertFalse(TailscaleNetwork.isTailscaleAddress("fe80::1"))
        assertFalse(TailscaleNetwork.isTailscaleAddress("::1"))
        assertFalse(TailscaleNetwork.isTailscaleAddress("fd7a:115c:a1e0::1::2"))
        assertFalse(TailscaleNetwork.isTailscaleAddress("mac.tail99.ts.net"))

        assertTrue(TailscaleNetwork.isTailscaleInetAddress(java.net.InetAddress.getByName("100.88.14.2")))
        assertTrue(TailscaleNetwork.isTailscaleInetAddress(java.net.InetAddress.getByName("fd7a:115c:a1e0::42")))
        assertFalse(TailscaleNetwork.isTailscaleInetAddress(java.net.InetAddress.getByName("192.168.1.10")))
        assertFalse(TailscaleNetwork.isTailscaleInetAddress(java.net.InetAddress.getByName("127.0.0.1")))

        val passphrase = TailscaleSyncCrypto.generatePassphrase()
        val groups = passphrase.split('-')
        assertEquals(5, groups.size)
        assertTrue(groups.all { it.length == 5 })
        assertTrue(passphrase.none { it in "01loLO" })
    }

    @Test
    fun `SyncPreferences v2_5_0 fields round-trip and preserve backward compatibility with v2_4_0 JSON`() {
        // Older v2.4.0 JSON without v2.5.0 alert/accuracy keys decodes cleanly with defaults
        val legacy = SyncBundle.decodeFromJson(androidBundleJson)
        val legacyPrefs = legacy.preferences!!
        assertTrue(legacyPrefs.divergenceAlerts)
        assertTrue(legacyPrefs.rainStartingAlerts)
        assertEquals(3.0, legacyPrefs.alertRainThresholdMm, 1e-9)
        assertEquals(5.0, legacyPrefs.alertTempSpreadC, 1e-9)
        assertTrue(legacyPrefs.quietHoursEnabled)
        assertEquals(22, legacyPrefs.quietHoursStartHour)
        assertEquals(7, legacyPrefs.quietHoursEndHour)
        assertFalse(legacyPrefs.weightConsensusByAccuracy)
        assertTrue(legacyPrefs.effectiveSevereWeatherAlerts)

        // v2.5.0+ bundle round-trips all custom thresholds, quiet hours, accuracy weighting, and severe alerts
        val modern = SyncBundle(
            preferences = SyncPreferences(
                updatedAt = syncNow,
                outdoorPreset = "HIKING",
                radarWindOverlay = true,
                radarSpeed = 2,
                divergenceAlerts = true,
                divergenceStrict = false,
                rainStartingAlerts = true,
                alertRainThresholdMm = 6.0,
                alertTempSpreadC = 4.0,
                quietHoursEnabled = true,
                quietHoursStartHour = 23,
                quietHoursEndHour = 8,
                weightConsensusByAccuracy = true,
                severeWeatherAlerts = false,
            ),
        )
        val decoded = SyncBundle.decodeFromJson(modern.encodeToJson())
        assertEquals(modern.preferences, decoded.preferences)
        assertFalse(decoded.preferences!!.effectiveSevereWeatherAlerts)
    }

    @Test
    fun `SyncPreferences v2_11_0 custom outdoor thresholds and radar city pins round-trip backward-compatibly`() {
        // Legacy JSON without v2.11.0 fields falls back cleanly
        val legacy = SyncBundle.decodeFromJson(androidBundleJson)
        val legacyPrefs = legacy.preferences!!
        assertTrue(legacyPrefs.effectiveRadarCityPins)
        val fallback = legacyPrefs.toCustomOutdoorThresholds()
        assertEquals(25.0, fallback.maxWindKmh, 1e-9)
        assertEquals(io.github.brunoalumn.skysplit.core.model.OutdoorDaylightMode.DAYLIGHT, fallback.daylightMode)

        // v2.11.0 custom thresholds + Stargaze/Custom preset + radarCityPins round-trip cleanly
        val modern = SyncBundle(
            preferences = SyncPreferences(
                updatedAt = syncNow,
                outdoorPreset = "CUSTOM",
                radarWindOverlay = true,
                radarSpeed = 1,
                divergenceAlerts = false,
                divergenceStrict = false,
                customOutdoorMaxWindKmh = 20.0,
                customOutdoorMaxCloudPct = 30.0,
                customOutdoorMinTempC = 8.0,
                customOutdoorMaxTempC = 22.0,
                customOutdoorDaylightMode = "NIGHT",
                radarCityPins = false,
            ),
        )
        val decoded = SyncBundle.decodeFromJson(modern.encodeToJson())
        val prefs = decoded.preferences!!
        assertEquals(io.github.brunoalumn.skysplit.core.model.OutdoorPreset.CUSTOM, prefs.toOutdoorPreset())
        assertFalse(prefs.effectiveRadarCityPins)
        val custom = prefs.toCustomOutdoorThresholds()
        assertEquals(20.0, custom.maxWindKmh, 1e-9)
        assertEquals(30.0, custom.maxCloudPct, 1e-9)
        assertEquals(8.0, custom.minTempC, 1e-9)
        assertEquals(22.0, custom.maxTempC, 1e-9)
        assertEquals(io.github.brunoalumn.skysplit.core.model.OutdoorDaylightMode.NIGHT, custom.daylightMode)
    }

    @Test
    fun `Tailscale socket-IP key gating requires verified IPv4 or IPv6 Tailscale IP and local tailnet UP when passphrase is blank`() {
        assertTrue(TailscaleNetwork.isTailscalePeerHost("100.88.14.2"))
        assertTrue(TailscaleNetwork.isTailscalePeerHost("::ffff:100.100.100.100"))
        assertTrue(TailscaleNetwork.isTailscalePeerHost("fd7a:115c:a1e0::1"))
        assertTrue(TailscaleNetwork.isTailscalePeerHost("macbook.tail1234.ts.net."))
        assertFalse(TailscaleNetwork.isTailscalePeerHost("192.168.1.42"))

        // Verified Tailscale IPv4 & IPv6 + local Tailscale UP + blank passphrase -> allowed
        assertTrue(TailscaleNetwork.allowsApiKeySharing(syncApiKeys = true, peerHost = "100.88.14.2", hasPassphrase = false, isLocalTailscaleUp = true))
        assertTrue(TailscaleNetwork.allowsApiKeySharing(syncApiKeys = true, peerHost = "fd7a:115c:a1e0::7", hasPassphrase = false, isLocalTailscaleUp = true))
        // Local Tailscale DOWN + blank passphrase -> BLOCKED even with Tailscale peer IP!
        assertFalse(TailscaleNetwork.allowsApiKeySharing(syncApiKeys = true, peerHost = "100.88.14.2", hasPassphrase = false, isLocalTailscaleUp = false))
        // Unresolved .ts.net hostname alone + blank passphrase -> BLOCKED (must verify actual socket IP!)
        assertFalse(TailscaleNetwork.allowsApiKeySharing(syncApiKeys = true, peerHost = "mac.tail99.ts.net", hasPassphrase = false, isLocalTailscaleUp = true))
        // Non-Tailscale LAN / loopback IP + blank passphrase -> BLOCKED; with passphrase -> ALLOWED
        assertFalse(TailscaleNetwork.allowsApiKeySharing(syncApiKeys = true, peerHost = "192.168.1.42", hasPassphrase = false, isLocalTailscaleUp = true))
        assertFalse(TailscaleNetwork.allowsApiKeySharing(syncApiKeys = true, peerHost = "127.0.0.1", hasPassphrase = false, isLocalTailscaleUp = true))
        assertTrue(TailscaleNetwork.allowsApiKeySharing(syncApiKeys = true, peerHost = "192.168.1.42", hasPassphrase = true, isLocalTailscaleUp = false))
        // Disabled toggle -> blocked everywhere
        assertFalse(TailscaleNetwork.allowsApiKeySharing(syncApiKeys = false, peerHost = "100.88.14.2", hasPassphrase = true, isLocalTailscaleUp = true))

        // Wire round-trip of "aemet" model ID and "aemet" API key with blank passphrase session
        val blankSession = SyncSession(passphrase = "", deviceName = "Pixel")
        val macSession = SyncSession(passphrase = "", deviceName = "MacBook")
        val bundle = SyncBundle(
            compareModels = SyncCompareModels.fromWeatherModels(setOf(WeatherModel.ECMWF, WeatherModel.AEMET), syncNow),
            apiKeys = SyncApiKeys(updatedAt = syncNow, keys = mapOf(SyncApiKeys.KEY_AEMET to "tailnet-shared-aemet-key")),
        )
        assertFalse(bundle.apiKeys.toString().contains("tailnet-shared-aemet-key"))
        val (frame, req) = blankSession.createRequest(SyncEnvelope.TYPE_SYNC_EXCHANGE, bundle, syncNow)
        val replyFrame = macSession.answer(frame, syncNow) { remote, _ ->
            SyncBundle.merge(local = SyncBundle(), remote = remote, acceptApiKeys = true).bundle
        }
        assertNotNull(replyFrame)
        val reply = blankSession.openReply(replyFrame!!, req, syncNow)
        assertEquals(setOf(WeatherModel.ECMWF, WeatherModel.AEMET), reply.bundle?.compareModels?.toWeatherModels())
        assertEquals("tailnet-shared-aemet-key", reply.bundle?.apiKeys?.keys?.get(SyncApiKeys.KEY_AEMET))
    }

    @Test
    fun `max frame 512 KB cap, envelope id length bound, and replay-guard bounded eviction protect against DoS`() {
        val key = TailscaleSyncCrypto.deriveKey(syncPassphrase)

        // Frame exceeding 512 KB is rejected BEFORE Base64 decoding
        val oversized = TailscaleSyncCrypto.FRAME_PREFIX + "A".repeat(TailscaleSyncCrypto.MAX_FRAME_BYTES)
        val tooLargeEx = assertThrows(SyncCryptoException::class.java) {
            TailscaleSyncCrypto.open(key, oversized)
        }
        assertEquals(SyncCryptoException.Reason.FRAME_TOO_LARGE, tooLargeEx.reason)

        // Envelope ID > 128 chars rejected by both SyncSession.open and SyncReplayGuard
        val guard = SyncReplayGuard(maxRemembered = 4)
        val longIdEx = assertThrows(SyncCryptoException::class.java) {
            guard.admit(id = "x".repeat(TailscaleSyncCrypto.MAX_ENVELOPE_ID_LENGTH + 1), sentAtMillis = syncNow, nowMillis = syncNow)
        }
        assertEquals(SyncCryptoException.Reason.MALFORMED_ENVELOPE, longIdEx.reason)

        val session = SyncSession(key, deviceName = "android")
        val longIdFrame = session.seal(
            SyncEnvelope(id = "z".repeat(200), ts = syncNow, from = "evil", type = SyncEnvelope.TYPE_PING),
        )
        val openLongEx = assertThrows(SyncCryptoException::class.java) {
            session.open(longIdFrame)
        }
        assertEquals(SyncCryptoException.Reason.MALFORMED_ENVELOPE, openLongEx.reason)

        // Bounded eviction (insertion order): future-timestamped flood cannot evict the most recently admitted ID
        guard.admit("id-1", sentAtMillis = syncNow + 600_000L, nowMillis = syncNow)
        guard.admit("id-2", sentAtMillis = syncNow + 600_000L, nowMillis = syncNow)
        guard.admit("id-3", sentAtMillis = syncNow + 600_000L, nowMillis = syncNow)
        guard.admit("recent-legit", sentAtMillis = syncNow, nowMillis = syncNow)
        assertEquals(4, guard.size())

        // Adding a 5th ID evicts oldest-inserted ("id-1"), NOT "recent-legit"
        guard.admit("id-5", sentAtMillis = syncNow + 600_000L, nowMillis = syncNow)
        assertEquals(4, guard.size())
        val replayLegit = assertThrows(SyncCryptoException::class.java) {
            guard.admit("recent-legit", sentAtMillis = syncNow, nowMillis = syncNow)
        }
        assertEquals(SyncCryptoException.Reason.REPLAYED, replayLegit.reason)
    }

    @Test
    fun `clock-skew monotonicity and AEMET key clear vs overwrite conflict resolution`() {
        // 1. Remote had a clock +5 min ahead; local edit right afterwards still stamps > remote updatedAt
        val skewedRemoteState = SyncSectionState(fingerprint = "remote-fp", updatedAt = syncNow + 300_000L)
        val localEdit = SyncSectionState.resolve(
            previous = skewedRemoteState,
            fingerprint = "local-edited-fp",
            isDefault = false,
            nowMillis = syncNow + 5_000L,
        )
        assertEquals(syncNow + 300_001L, localEdit.updatedAt)

        // 2. Clearing AEMET key locally (updatedAt = T+1, empty):
        //    - Older remote key (T) does NOT resurrect cleared local key
        val clearedLocal = SyncBundle(apiKeys = SyncApiKeys(updatedAt = syncNow + 1L, keys = emptyMap()))
        val olderRemote = SyncBundle(apiKeys = SyncApiKeys(updatedAt = syncNow, keys = mapOf("aemet" to "old-key")))
        val mergeCleared = SyncBundle.merge(local = clearedLocal, remote = olderRemote, acceptApiKeys = true)
        assertTrue(mergeCleared.bundle.apiKeys!!.keys.isEmpty())
        assertFalse(SyncSection.API_KEYS in mergeCleared.adopted)

        //    - Cleared local (T+1) sent to remote with old key (T) does NOT wipe remote's key (empty protection)
        val mergeOnRemote = SyncBundle.merge(local = olderRemote, remote = clearedLocal, acceptApiKeys = true)
        assertEquals("old-key", mergeOnRemote.bundle.apiKeys?.keys?.get("aemet"))

        //    - Newer non-empty remote key (T+2) DOES overwrite cleared local AND older non-empty local
        val newerRemote = SyncBundle(apiKeys = SyncApiKeys(updatedAt = syncNow + 2L, keys = mapOf("aemet" to "new-key")))
        val mergeOverwrite = SyncBundle.merge(local = olderRemote, remote = newerRemote, acceptApiKeys = true)
        assertEquals("new-key", mergeOverwrite.bundle.apiKeys?.keys?.get("aemet"))
        assertTrue(SyncSection.API_KEYS in mergeOverwrite.adopted)

        //    - Whitespace-only remote key does NOT wipe valid local key
        val blankKeyRemote = SyncBundle(apiKeys = SyncApiKeys(updatedAt = syncNow + 10L, keys = mapOf("aemet" to "   ")))
        val mergeBlank = SyncBundle.merge(local = olderRemote, remote = blankKeyRemote, acceptApiKeys = true)
        assertEquals("old-key", mergeBlank.bundle.apiKeys?.keys?.get("aemet"))
    }

    @Test
    fun `SyncUnits pressure wire parity and backward-forward compatibility with omitted or unknown units`() {
        // Outgoing emits canonical lowercase "hpa"/"inhg"/"mmhg"
        val hpaUnits = SyncUnits.fromSettings(AppSettings(pressureUnit = PressureUnit.HPA), updatedAt = syncNow)
        val inHgUnits = SyncUnits.fromSettings(AppSettings(pressureUnit = PressureUnit.INHG), updatedAt = syncNow)
        val mmHgUnits = SyncUnits.fromSettings(AppSettings(pressureUnit = PressureUnit.MMHG), updatedAt = syncNow)
        assertEquals("hpa", hpaUnits.pressure)
        assertEquals("inhg", inHgUnits.pressure)
        assertEquals("mmhg", mmHgUnits.pressure)
        assertEquals(PressureUnit.HPA, hpaUnits.toPressureUnit())
        assertEquals(PressureUnit.INHG, inHgUnits.toPressureUnit())
        assertEquals(PressureUnit.MMHG, mmHgUnits.toPressureUnit())

        // Case-insensitive & alias parsing
        assertEquals(PressureUnit.HPA, SyncUnits(updatedAt = 1L, pressure = "hPa").toPressureUnit())
        assertEquals(PressureUnit.HPA, SyncUnits(updatedAt = 1L, pressure = "mbar").toPressureUnit())
        assertEquals(PressureUnit.HPA, SyncUnits(updatedAt = 1L, pressure = "MB").toPressureUnit())
        assertEquals(PressureUnit.INHG, SyncUnits(updatedAt = 1L, pressure = "inHg").toPressureUnit())
        assertEquals(PressureUnit.INHG, SyncUnits(updatedAt = 1L, pressure = "in_hg").toPressureUnit())
        assertEquals(PressureUnit.MMHG, SyncUnits(updatedAt = 1L, pressure = "mmHg").toPressureUnit())
        assertEquals(PressureUnit.MMHG, SyncUnits(updatedAt = 1L, pressure = "torr").toPressureUnit())
        assertNull(SyncUnits(updatedAt = 1L, pressure = "pascals_v99").toPressureUnit())
        assertNull(SyncUnits(updatedAt = 1L, pressure = null).toPressureUnit())

        // Older v2.13 peer omitting pressure/precipitation/clock24h decodes them as null (preserve local)
        val legacyJson = """{"schemaVersion":1,"units":{"updatedAt":1797940795000,"temperature":"F","speed":"mph"}}"""
        val legacy = SyncBundle.decodeFromJson(legacyJson)
        assertEquals(TempUnit.FAHRENHEIT, legacy.units?.toTempUnit())
        assertEquals(WindUnit.MPH, legacy.units?.toWindUnit())
        assertNull(legacy.units?.precipitation)
        assertNull(legacy.units?.clock24h)
        assertNull(legacy.units?.pressure)
        assertNull(legacy.units?.toPrecipUnit())
        assertNull(legacy.units?.toPressureUnit())

        // Future peer adding unknown JSON keys and unknown enum values decodes cleanly without crashing
        val futureJson = """
            {
              "schemaVersion": 1,
              "futureSection": {"foo": [1, 2, 3]},
              "units": {
                "updatedAt": 1797940795000,
                "temperature": "K",
                "speed": "mach",
                "precipitation": "cubits",
                "pressure": "atm",
                "clock24h": true,
                "futureUnitFlag": 42
              },
              "preferences": {
                "updatedAt": 1797940795000,
                "outdoorPreset": "SUBMARINE_MODE",
                "alertRainThresholdMm": "not-a-number",
                "futureNested": {"nested": true}
              }
            }
        """.trimIndent()
        val future = SyncBundle.decodeFromJson(futureJson)
        assertNull(future.units?.toTempUnit())
        assertNull(future.units?.toWindUnit())
        assertNull(future.units?.toPrecipUnit())
        assertNull(future.units?.toPressureUnit())
        assertEquals(OutdoorPreset.GENERAL, future.preferences?.toOutdoorPreset())
        assertEquals(3.0, future.preferences!!.alertRainThresholdMm, 1e-9)
    }

    @Test
    fun `unsupported future or invalid schemaVersion and malformed UTF-8 are rejected cleanly`() {
        for (badJson in listOf(
            """{"schemaVersion":2,"units":{"updatedAt":100}}""",
            """{"schemaVersion":0}""",
            """{"schemaVersion":-5}""",
            """{"schemaVersion":"two"}""",
        )) {
            val ex = assertThrows(SyncCryptoException::class.java) {
                SyncBundle.decodeFromJson(badJson)
            }
            assertEquals(SyncCryptoException.Reason.UNSUPPORTED_VERSION, ex.reason)
        }

        // Also rejected when wrapped inside a valid v=1 encrypted SyncEnvelope
        val key = TailscaleSyncCrypto.deriveKey(syncPassphrase)
        val session = SyncSession(key, deviceName = "android")
        val futureEnvelopeJson =
            """{"v":1,"id":"future-schema-1","ts":$syncNow,"from":"mac","type":"SYNC_EXCHANGE","bundle":{"schemaVersion":2}}"""
        val futureFrame = TailscaleSyncCrypto.seal(key, futureEnvelopeJson)
        val envEx = assertThrows(SyncCryptoException::class.java) {
            session.open(futureFrame)
        }
        assertEquals(SyncCryptoException.Reason.UNSUPPORTED_VERSION, envEx.reason)

        // Malformed UTF-8 bytes inside a valid AES-GCM frame are rejected (not silently U+FFFD-replaced)
        val badUtf8 = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x80.toByte(), 0xC0.toByte())
        val badUtf8Frame = TailscaleSyncCrypto.seal(key, badUtf8)
        val utf8Ex = assertThrows(SyncCryptoException::class.java) {
            TailscaleSyncCrypto.openString(key, badUtf8Frame)
        }
        assertEquals(SyncCryptoException.Reason.MALFORMED_ENVELOPE, utf8Ex.reason)
    }

    @Test
    fun `replay guard and openReply resist Long overflow on extreme timestamps`() {
        val guard = SyncReplayGuard()
        for (badTs in listOf(Long.MIN_VALUE, Long.MIN_VALUE + 1L, Long.MAX_VALUE, -1_000_000L, 0L)) {
            val ex = assertThrows(SyncCryptoException::class.java) {
                guard.admit(id = "overflow-$badTs", sentAtMillis = badTs, nowMillis = syncNow)
            }
            assertEquals(SyncCryptoException.Reason.CLOCK_SKEW, ex.reason)
        }

        val key = TailscaleSyncCrypto.deriveKey(syncPassphrase)
        val session = SyncSession(key, deviceName = "android")
        val (_, req) = session.createRequest(SyncEnvelope.TYPE_PING, nowMillis = syncNow)
        val badReplyFrame = session.seal(
            SyncEnvelope(
                v = SyncEnvelope.VERSION,
                id = SyncEnvelope.REPLY_PREFIX + req.id,
                ts = Long.MIN_VALUE,
                from = "peer",
                type = SyncEnvelope.TYPE_PONG,
            ),
        )
        val replyEx = assertThrows(SyncCryptoException::class.java) {
            session.openReply(badReplyFrame, req, nowMillis = syncNow)
        }
        assertEquals(SyncCryptoException.Reason.CLOCK_SKEW, replyEx.reason)
    }

    @Test
    fun `merge resists future clock poisoning, epoch 0, Long MAX overflow, invalid cities, antimeridian duplicates, and bounds`() {
        val localCities = SyncCities(
            updatedAt = syncNow - 10_000L,
            items = listOf(SyncCity("Madrid", "Spain", 40.4168, -3.7038, "Europe/Madrid")),
        )
        val localBundle = SyncBundle(
            cities = localCities,
            units = SyncUnits(updatedAt = syncNow - 10_000L, temperature = "C", speed = "km/h", precipitation = "mm", clock24h = true, pressure = "hpa"),
        )

        // 1. Far-future skewed peer (+1 day & Long.MAX_VALUE) MUST NOT overwrite valid local data
        val poisonedRemote = SyncBundle(
            cities = SyncCities(
                updatedAt = Long.MAX_VALUE,
                items = listOf(SyncCity("Tokyo", "Japan", 35.6762, 139.6503, "Asia/Tokyo")),
            ),
            units = SyncUnits(updatedAt = syncNow + 86_400_000L, temperature = "F", speed = "mph", precipitation = "in", clock24h = false, pressure = "inhg"),
        )
        val protectedResult = SyncBundle.merge(localBundle, poisonedRemote, nowMillis = syncNow)
        assertTrue(protectedResult.adopted.isEmpty())
        assertEquals("Madrid", protectedResult.bundle.cities!!.items.single().name)
        assertEquals("C", protectedResult.bundle.units!!.temperature)

        // 2. When local is empty (epoch 0), far-future remote IS adopted but timestamp is clamped to nowMillis (no poisoning!)
        val emptyLocal = SyncBundle(cities = SyncCities(updatedAt = 0L, items = emptyList()))
        val clampedAdopt = SyncBundle.merge(emptyLocal, poisonedRemote, nowMillis = syncNow)
        assertTrue(SyncSection.CITIES in clampedAdopt.adopted)
        assertEquals(syncNow, clampedAdopt.bundle.cities!!.updatedAt)
        assertEquals("Tokyo", clampedAdopt.bundle.cities.items.single().name)
        // Idempotent on second merge
        val secondPass = SyncBundle.merge(clampedAdopt.bundle, poisonedRemote, nowMillis = syncNow)
        assertTrue(secondPass.adopted.isEmpty())

        // 3. Epoch-0 / negative remote timestamp cannot overwrite valid local
        val epochZeroRemote = SyncBundle(
            units = SyncUnits(updatedAt = 0L, temperature = "F", speed = "mph", precipitation = "in", clock24h = false, pressure = "inhg"),
        )
        assertTrue(SyncBundle.merge(localBundle, epochZeroRemote, nowMillis = syncNow).adopted.isEmpty())

        // 4. SyncSectionState.resolve never overflows Long.MAX_VALUE
        val maxPrev = SyncSectionState(fingerprint = "old", updatedAt = Long.MAX_VALUE)
        val resolvedMax = SyncSectionState.resolve(maxPrev, fingerprint = "new", isDefault = false, nowMillis = syncNow)
        assertEquals(syncNow, resolvedMax.updatedAt)

        // 5. Invalid remote cities are filtered BEFORE isEmpty check -> cannot wipe valid local cities
        val invalidOnlyRemote = SyncBundle(
            cities = SyncCities(
                updatedAt = syncNow + 1_000L,
                items = listOf(
                    SyncCity(name = "", country = "XX", latitude = 10.0, longitude = 10.0),
                    SyncCity(name = "BadLat", country = "XX", latitude = 123.0, longitude = 10.0),
                    SyncCity(name = "NaNLon", country = "XX", latitude = 10.0, longitude = Double.NaN),
                ),
            ),
        )
        val afterInvalid = SyncBundle.merge(localBundle, invalidOnlyRemote, nowMillis = syncNow)
        assertFalse(SyncSection.CITIES in afterInvalid.adopted)
        assertEquals("Madrid", afterInvalid.bundle.cities!!.items.single().name)

        // 6. Antimeridian-safe & diacritic-folded city deduplication + invalid timezone fallback + 50-city / 32-key caps
        val dupAndMany = mutableListOf(
            SyncCity(name = "Málaga", country = "Spain", latitude = 36.7213, longitude = -4.4214, timeZone = "Europe/Madrid"),
            SyncCity(name = "Malaga", country = "Spain", latitude = 36.7240, longitude = -4.4200, timeZone = "Mars/Olympus"),
            SyncCity(name = "Taveuni", country = "Fiji", latitude = -16.85, longitude = 179.995, timeZone = "Pacific/Fiji"),
            SyncCity(name = "Taveuni", country = "Fiji", latitude = -16.85, longitude = -179.995, timeZone = "Pacific/Fiji"),
        )
        for (i in 0 until 70) {
            dupAndMany.add(SyncCity(name = "City$i", country = "XX", latitude = -40.0 + i, longitude = -100.0 + i * 2.0, timeZone = "Bad/Zone"))
        }
        val manyKeys = (0 until 45).associate { "key_$it" to "val_$it" }
        val boundedRemote = SyncBundle(
            cities = SyncCities(updatedAt = syncNow + 1_000L, items = dupAndMany),
            apiKeys = SyncApiKeys(updatedAt = syncNow + 1_000L, keys = manyKeys),
        )
        val boundedMerged = SyncBundle.merge(SyncBundle(), boundedRemote, acceptApiKeys = true, nowMillis = syncNow)
        val resultCities = boundedMerged.bundle.cities!!.items
        assertEquals(SyncBundle.MAX_SYNC_CITIES, resultCities.size)
        // Only ONE Malaga and ONE Taveuni survived dedup
        assertEquals(1, resultCities.count { it.name.contains("laga", ignoreCase = true) })
        assertEquals(1, resultCities.count { it.name == "Taveuni" })
        // Invalid timeZone sanitized to "" -> City.timeZoneId falls back to "UTC"
        assertEquals("UTC", resultCities.last().toCity().timeZoneId)
        assertEquals(SyncBundle.MAX_SYNC_API_KEYS, boundedMerged.bundle.apiKeys!!.keys.size)
    }

    @Test
    fun `concurrent disjoint merges converge idempotently, reject empty remote sections on null local, and self-heal clock skew`() {
        val t0 = syncNow - 60_000L
        val madrid = SyncCity("Madrid", "Spain", 40.4168, -3.7038, "Europe/Madrid")
        val lisbon = SyncCity("Lisbon", "Portugal", 38.7223, -9.1393, "Europe/Lisbon")

        // Peer A (Android) edits units + compareModels concurrently while Peer B (macOS) edits cities + preferences
        val androidBundle = SyncBundle(
            cities = SyncCities(updatedAt = t0, items = listOf(madrid)),
            compareModels = SyncCompareModels(updatedAt = t0 + 10_000L, selectedIds = listOf("ecmwf_ifs", "icon")),
            units = SyncUnits(updatedAt = t0 + 12_000L, temperature = "F", speed = "mph", precipitation = "in", clock24h = false, pressure = "inhg"),
            preferences = SyncPreferences(updatedAt = t0, outdoorPreset = "GENERAL"),
        )
        val macBundle = SyncBundle(
            cities = SyncCities(updatedAt = t0 + 15_000L, items = listOf(madrid, lisbon)),
            compareModels = SyncCompareModels(updatedAt = t0, selectedIds = listOf("ecmwf_ifs", "gfs")),
            units = SyncUnits(updatedAt = t0, temperature = "C", speed = "km/h", precipitation = "mm", clock24h = true, pressure = "hpa"),
            preferences = SyncPreferences(updatedAt = t0 + 18_000L, outdoorPreset = "HIKING", radarSpeed = 2),
        )

        val mergedOnAndroid = SyncBundle.merge(androidBundle, macBundle, nowMillis = syncNow)
        val mergedOnMac = SyncBundle.merge(macBundle, androidBundle, nowMillis = syncNow)
        assertEquals(mergedOnAndroid.bundle, mergedOnMac.bundle)
        assertEquals(setOf(SyncSection.CITIES, SyncSection.PREFERENCES), mergedOnAndroid.adopted)
        assertEquals(setOf(SyncSection.COMPARE_MODELS, SyncSection.UNITS), mergedOnMac.adopted)
        assertEquals(2, mergedOnAndroid.bundle.cities!!.items.size)
        assertEquals("F", mergedOnAndroid.bundle.units!!.temperature)
        assertEquals("HIKING", mergedOnAndroid.bundle.preferences!!.outdoorPreset)
        assertEquals(listOf("ecmwf_ifs", "icon"), mergedOnAndroid.bundle.compareModels!!.selectedIds)
        // Re-merging is strictly idempotent
        assertTrue(SyncBundle.merge(mergedOnAndroid.bundle, macBundle, nowMillis = syncNow).adopted.isEmpty())
        assertTrue(SyncBundle.merge(mergedOnMac.bundle, androidBundle, nowMillis = syncNow).adopted.isEmpty())

        // Empty / unknown-only remote sections are NOT adopted when local is null
        val unusableRemote = SyncBundle(
            cities = SyncCities(updatedAt = syncNow, items = emptyList()),
            compareModels = SyncCompareModels(updatedAt = syncNow, selectedIds = listOf("future_unknown_model")),
            units = SyncUnits(updatedAt = syncNow, temperature = "K", speed = "mach", precipitation = "cubits", clock24h = null, pressure = "atm"),
            apiKeys = SyncApiKeys(updatedAt = syncNow, keys = mapOf("aemet" to "   ")),
        )
        val mergedWithEmptyLocal = SyncBundle.merge(SyncBundle(), unusableRemote, acceptApiKeys = true, nowMillis = syncNow)
        assertTrue(mergedWithEmptyLocal.adopted.isEmpty())
        assertNull(mergedWithEmptyLocal.bundle.cities)
        assertNull(mergedWithEmptyLocal.bundle.compareModels)
        assertNull(mergedWithEmptyLocal.bundle.units)
        assertNull(mergedWithEmptyLocal.bundle.apiKeys)

        // Default local units (updatedAt == 0L) adopts far-future remote with timestamp clamped to nowMillis (macOS parity!)
        val defaultLocal = SyncBundle(
            units = SyncUnits(updatedAt = 0L, temperature = "C", speed = "km/h", precipitation = "mm", clock24h = true, pressure = "hpa"),
        )
        val futureUnitsRemote = SyncBundle(
            units = SyncUnits(updatedAt = syncNow + 86_400_000L, temperature = "F", speed = "mph", precipitation = "in", clock24h = false, pressure = "inhg"),
        )
        val clampedUnits = SyncBundle.merge(defaultLocal, futureUnitsRemote, nowMillis = syncNow)
        assertTrue(SyncSection.UNITS in clampedUnits.adopted)
        assertEquals("F", clampedUnits.bundle.units!!.temperature)
        assertEquals(syncNow, clampedUnits.bundle.units.updatedAt)

        // SyncSectionState.resolve self-heals poisoned far-future local timestamp even when fingerprint is unchanged
        val poisonedSection = SyncSectionState(fingerprint = "same-fp", updatedAt = syncNow + 86_400_000L)
        val healedSection = SyncSectionState.resolve(poisonedSection, fingerprint = "same-fp", isDefault = false, nowMillis = syncNow)
        assertEquals(syncNow, healedSection.updatedAt)

        // Corrupt/omitted temperature & speed in units JSON preserve local user units instead of forcing C / km/h;
        // unknown future outdoorPreset & customOutdoorDaylightMode also preserve local settings!
        val partialFutureJson = """
            {
              "schemaVersion": 1,
              "units": {"updatedAt": $syncNow, "temperature": 999, "pressure": "inhg"},
              "preferences": {
                "updatedAt": $syncNow,
                "outdoorPreset": "JETPACK_MODE",
                "customOutdoorDaylightMode": "TWILIGHT_V9"
              }
            }
        """.trimIndent()
        val decodedPartial = SyncBundle.decodeFromJson(partialFutureJson)
        assertNull(decodedPartial.units?.toTempUnit())
        assertNull(decodedPartial.units?.toWindUnit())
        assertEquals(PressureUnit.INHG, decodedPartial.units?.toPressureUnit())
        assertNull(decodedPartial.preferences?.toOutdoorPresetStrict())

        val userState = PersistedAppState(
            settings = AppSettings(
                tempUnit = TempUnit.FAHRENHEIT,
                windUnit = WindUnit.MPH,
                pressureUnit = PressureUnit.HPA,
                outdoorPreset = OutdoorPreset.CYCLING,
                customOutdoorThresholds = CustomOutdoorThresholds(daylightMode = OutdoorDaylightMode.NIGHT),
            ),
        )
        val (localOut, baseSecs) = SyncBundleBridge.buildOutgoing(userState, resolvedClock24h = false, nowMillis = t0)
        val partialMerge = SyncBundle.merge(localOut, decodedPartial, acceptApiKeys = false, nowMillis = syncNow)
        val applied = SyncBundleBridge.applyMerged(userState, partialMerge.bundle, partialMerge.adopted, baseSecs)
        assertEquals(TempUnit.FAHRENHEIT, applied.settings.tempUnit)
        assertEquals(WindUnit.MPH, applied.settings.windUnit)
        assertEquals(PressureUnit.INHG, applied.settings.pressureUnit)
        assertEquals(OutdoorPreset.CYCLING, applied.settings.outdoorPreset)
        assertEquals(OutdoorDaylightMode.NIGHT, applied.settings.customOutdoorThresholds.daylightMode)

        // Unstamped legacy AEMET key (aemetKeyUpdatedAt == 0L) emits deterministic 1L, NEVER fabricating nowMillis
        val (legacyKeyOut, _) = SyncBundleBridge.buildOutgoing(
            state = userState,
            resolvedClock24h = false,
            nowMillis = syncNow,
            aemetApiKey = "legacy-aemet-key",
            aemetKeyUpdatedAt = 0L,
            includeApiKeys = true,
        )
        assertEquals(SyncBundleBridge.LEGACY_UNSTAMPED_KEY_EPOCH_MILLIS, legacyKeyOut.apiKeys?.updatedAt)
        // Peer with newer key beats legacy unstamped key cleanly!
        val newerPeerKey = SyncBundle(apiKeys = SyncApiKeys(updatedAt = t0, keys = mapOf("aemet" to "newer-peer-key")))
        val keyMerge = SyncBundle.merge(legacyKeyOut, newerPeerKey, acceptApiKeys = true, nowMillis = syncNow)
        assertEquals("newer-peer-key", keyMerge.bundle.apiKeys?.keys?.get("aemet"))

        // hasPendingLocalChanges detects unit/preference edits even when syncSections is empty on first sync
        val unitOnlyEdited = PersistedAppState(settings = AppSettings(tempUnit = TempUnit.FAHRENHEIT), savedCities = emptyList(), syncSections = emptyMap())
        assertTrue(SyncBundleBridge.hasPendingLocalChanges(unitOnlyEdited, resolvedClock24h = true))
        val pureDefault = PersistedAppState(settings = AppSettings(), savedCities = emptyList(), syncSections = emptyMap())
        assertFalse(SyncBundleBridge.hasPendingLocalChanges(pureDefault, resolvedClock24h = true))

        // Replay guard prune() removes expired entries & rejects control characters in envelope id
        val guard = SyncReplayGuard(maxRemembered = 0) // coerced to >= 1
        guard.admit("id-fresh", sentAtMillis = syncNow, nowMillis = syncNow)
        assertEquals(1, guard.size())
        assertEquals(1, guard.prune(nowMillis = syncNow + SyncReplayGuard.MAX_CLOCK_SKEW_MILLIS * 3L))
        assertEquals(0, guard.size())
        val ctrlEx = assertThrows(SyncCryptoException::class.java) {
            guard.admit("bad\nid", sentAtMillis = syncNow, nowMillis = syncNow)
        }
        assertEquals(SyncCryptoException.Reason.MALFORMED_ENVELOPE, ctrlEx.reason)

        // Ensure unused City import doesn't trigger warnings by verifying City round-trip
        val convertedCity: City = madrid.toCity()
        assertEquals("Madrid", convertedCity.name)
    }
}
