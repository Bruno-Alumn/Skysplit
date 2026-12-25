package io.github.brunoalumn.skysplit.data

import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.OutdoorPreset
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.model.WindUnit
import io.github.brunoalumn.skysplit.core.sync.SyncBundle
import io.github.brunoalumn.skysplit.core.sync.SyncCities
import io.github.brunoalumn.skysplit.core.sync.SyncCity
import io.github.brunoalumn.skysplit.core.sync.SyncEnvelope
import io.github.brunoalumn.skysplit.core.sync.SyncSession
import io.github.brunoalumn.skysplit.core.sync.SyncUnits
import io.github.brunoalumn.skysplit.core.updater.ReleaseCheck
import io.github.brunoalumn.skysplit.data.location.LocationProvider
import io.github.brunoalumn.skysplit.data.store.PersistedAppState
import io.github.brunoalumn.skysplit.data.sync.SyncBundleBridge
import io.github.brunoalumn.skysplit.data.sync.SyncTcpServer
import io.github.brunoalumn.skysplit.data.sync.SyncTcpTransport
import io.github.brunoalumn.skysplit.data.updater.AppUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SyncUpdaterLocationTest {

    @Test
    fun `tailscale TCP server and client complete encrypted PING and SYNC_EXCHANGE over loopback`() = runBlocking {
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val passphrase = "test-shared-passphrase"
        val serverSession = SyncSession(passphrase = passphrase, deviceName = "MacPeer")
        val clientSession = SyncSession(passphrase = passphrase, deviceName = "AndroidPhone")

        val remoteCity = SyncCity(
            name = "Oslo",
            country = "Norway",
            latitude = 59.9139,
            longitude = 10.7522,
            timeZone = "Europe/Oslo",
        )
        val serverBundle = SyncBundle(
            cities = SyncCities(updatedAt = 2_000L, items = listOf(remoteCity)),
            units = SyncUnits(updatedAt = 2_000L, temperature = "C", speed = "km/h", precipitation = "mm", clock24h = true),
        )

        val server = SyncTcpServer(port = 0, scope = serverScope) { frame, _ ->
            serverSession.answer(frame, nowMillis = System.currentTimeMillis()) { remote, _ ->
                SyncBundle.merge(local = serverBundle, remote = remote, acceptApiKeys = false).bundle
            }
        }

        try {
            val port = server.start().getOrThrow()
            assertTrue(port > 0)
            assertTrue(server.isListening)

            // 1. Encrypted PING -> PONG
            val now1 = System.currentTimeMillis()
            val (pingFrame, pingReq) = clientSession.createRequest(SyncEnvelope.TYPE_PING, null, now1)
            val pongFrame = SyncTcpTransport.exchange("127.0.0.1", port, pingFrame)
            val pong = clientSession.openReply(pongFrame, pingReq, System.currentTimeMillis())
            assertEquals(SyncEnvelope.TYPE_PONG, pong.type)
            assertEquals("MacPeer", pong.from)

            // 2. Encrypted SYNC_EXCHANGE -> SYNC_ACK with merged bundle
            val now2 = System.currentTimeMillis()
            val clientBundle = SyncBundle(
                cities = SyncCities(updatedAt = 1_000L, items = emptyList()),
            )
            val (syncFrame, syncReq) = clientSession.createRequest(SyncEnvelope.TYPE_SYNC_EXCHANGE, clientBundle, now2)
            val ackFrame = SyncTcpTransport.exchange("127.0.0.1", port, syncFrame)
            val ack = clientSession.openReply(ackFrame, syncReq, System.currentTimeMillis())
            assertEquals(SyncEnvelope.TYPE_SYNC_ACK, ack.type)
            assertEquals(1, ack.bundle?.cities?.items?.size)
            assertEquals("Oslo", ack.bundle?.cities?.items?.first()?.name)
        } finally {
            server.stop()
            assertFalse(server.isListening)
            serverScope.cancel()
        }
    }

    @Test
    fun `SyncBundleBridge applies newer remote sections and normalizes pasted peer hosts`() {
        val localState = PersistedAppState(
            settings = AppSettings(tempUnit = TempUnit.CELSIUS, windUnit = WindUnit.KMH),
            savedCities = emptyList(),
        )
        val (localBundle, baseSections) = SyncBundleBridge.buildOutgoing(localState, resolvedClock24h = true, nowMillis = 1_000L)

        val remoteBundle = SyncBundle(
            cities = SyncCities(
                updatedAt = 5_000L,
                items = listOf(SyncCity("Lisbon", "Portugal", 38.7223, -9.1393, "Europe/Lisbon")),
            ),
            units = SyncUnits(updatedAt = 5_000L, temperature = "F", speed = "mph", precipitation = "in", clock24h = false),
        )
        val merged = SyncBundle.merge(localBundle, remoteBundle, acceptApiKeys = false)
        val updated = SyncBundleBridge.applyMerged(localState, merged.bundle, merged.adopted, baseSections)

        assertEquals(1, updated.savedCities.size)
        assertEquals("Lisbon", updated.savedCities.first().name)
        assertEquals(TempUnit.FAHRENHEIT, updated.settings.tempUnit)
        assertEquals(WindUnit.MPH, updated.settings.windUnit)
        assertEquals(ClockFormat.H12, updated.settings.clockFormat)

        assertEquals("100.88.14.2", SyncBundleBridge.normalizePeerHost(" https://100.88.14.2:47835/ "))
        assertEquals("mac.tail123.ts.net", SyncBundleBridge.normalizePeerHost("mac.tail123.ts.net"))
    }

    @Test
    fun `AppUpdater validates APK packageName, versionCode, filename, and 24h auto-check interval`() {
        assertNull(
            AppUpdater.validateApkArchive(
                archivePackageName = "io.github.brunoalumn.skysplit",
                archiveVersionCode = 20100L,
                expectedPackageName = "io.github.brunoalumn.skysplit",
                currentVersionCode = 20000L,
            ),
        )
        assertNotNull(
            AppUpdater.validateApkArchive(
                archivePackageName = "com.evil.spoof",
                archiveVersionCode = 99999L,
                expectedPackageName = "io.github.brunoalumn.skysplit",
                currentVersionCode = 20000L,
            ),
        )
        assertNotNull(
            AppUpdater.validateApkArchive(
                archivePackageName = "io.github.brunoalumn.skysplit",
                archiveVersionCode = 20000L,
                expectedPackageName = "io.github.brunoalumn.skysplit",
                currentVersionCode = 20000L,
            ),
        )
        assertEquals("skysplit-arm64-v8a.apk", AppUpdater.sanitizedApkName("https://gh/skysplit-arm64-v8a.apk", "2.1.0"))
        assertFalse(
            ReleaseCheck.isCheckDue(
                lastCheckedMillis = 10_000L,
                nowMillis = 10_000L + 12L * 3_600_000L,
                intervalMillis = AppUpdater.AUTO_CHECK_INTERVAL_MILLIS,
            ),
        )
        assertTrue(
            ReleaseCheck.isCheckDue(
                lastCheckedMillis = 10_000L,
                nowMillis = 10_000L + 24L * 3_600_000L,
                intervalMillis = AppUpdater.AUTO_CHECK_INTERVAL_MILLIS,
            ),
        )
    }

    @Test
    fun `LocationProvider resolves timezone default cities and share summary formats cleanly`() {
        val madrid = LocationProvider.defaultCityForTimeZone("Europe/Madrid")
        assertEquals("Madrid", madrid.name)
        assertEquals("ES", madrid.countryCode)

        val nyc = LocationProvider.defaultCityForTimeZone("America/New_York")
        assertEquals("New York", nyc.name)

        val tokyo = LocationProvider.defaultCityForTimeZone("Asia/Tokyo")
        assertEquals("Tokyo", tokyo.name)

        val now = 1_766_534_400_000L
        val ecmwf = ModelForecast(
            model = WeatherModel.ECMWF,
            fetchedAtMillis = now,
            points = listOf(ForecastPoint(now, temperatureC = 18.0, windSpeedMs = 4.0, windDirectionDeg = 270.0, precipitationMm = 0.0)),
        )
        val gfs = ModelForecast(
            model = WeatherModel.GFS,
            fetchedAtMillis = now,
            points = listOf(ForecastPoint(now, temperatureC = 20.0, windSpeedMs = 4.0, windDirectionDeg = 270.0, precipitationMm = 0.0)),
        )
        val comparison = ConsensusEngine.compute(
            city = madrid,
            modelForecasts = mapOf(WeatherModel.ECMWF to ecmwf, WeatherModel.GFS to gfs),
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            outdoorPreset = OutdoorPreset.GENERAL,
            nowMillis = now,
        )
        val summary = SkysplitViewModel.buildShareSummaryText(comparison, AppSettings())
        assertTrue(summary.contains("Skysplit · Madrid"))
        assertTrue(summary.contains("19°C"))
    }

    @Test
    fun `Tailscale Sync defaults ON, auto-learns incoming 100-64-0-0 peers, and freely exchanges AEMET key with blank passphrase`() = runBlocking {
        // Default-ON and legacy migration rules
        val fresh = PersistedAppState()
        assertTrue(fresh.syncEnabled)
        assertTrue(fresh.syncApiKeys)
        assertTrue(fresh.effectiveSyncEnabled)

        val legacyPre213 = PersistedAppState(syncEnabled = false, syncEnabledUserOverride = false)
        assertTrue(legacyPre213.effectiveSyncEnabled)

        val explicitlyDisabled = PersistedAppState(syncEnabled = false, syncEnabledUserOverride = true)
        assertFalse(explicitlyDisabled.effectiveSyncEnabled)

        // Auto-learn incoming 100.x.y.z peer (including ::ffff: mapped IPv6), ignore non-Tailscale LAN IP
        val learned1 = SyncBundleBridge.upsertIncomingTailscalePeer(
            peers = emptyList(),
            remoteHost = "::ffff:100.91.42.7",
            deviceName = "Bruno MacBook",
            nowMillis = 10_000L,
            wasSyncExchange = true,
        )
        assertEquals(1, learned1.size)
        assertEquals("100.91.42.7", learned1[0].host)
        assertEquals("Bruno MacBook", learned1[0].deviceName)
        assertEquals(10_000L, learned1[0].lastSyncMillis)

        // Duplicate ping updates existing peer without creating duplicate entry
        val learned2 = SyncBundleBridge.upsertIncomingTailscalePeer(
            peers = learned1,
            remoteHost = "100.91.42.7",
            deviceName = "Bruno MacBook Pro",
            nowMillis = 20_000L,
            wasSyncExchange = false,
        )
        assertEquals(1, learned2.size)
        assertEquals("Bruno MacBook Pro", learned2[0].deviceName)
        assertEquals(10_000L, learned2[0].lastSyncMillis)

        // Non-Tailscale LAN IP is NOT auto-learned
        val ignoredLan = SyncBundleBridge.upsertIncomingTailscalePeer(
            peers = learned2,
            remoteHost = "192.168.1.55",
            deviceName = "RandomHost",
            nowMillis = 30_000L,
            wasSyncExchange = true,
        )
        assertEquals(1, ignoredLan.size)

        // Loopback TCP exchange with BLANK passphrase freely shares AEMET key from Mac to Android
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val macSession = SyncSession(passphrase = "", deviceName = "MacStudio")
        val androidSession = SyncSession(passphrase = "", deviceName = "Pixel")
        val macState = PersistedAppState()
        val (macBundle, _) = SyncBundleBridge.buildOutgoing(
            state = macState,
            resolvedClock24h = true,
            nowMillis = 5_000L,
            aemetApiKey = "eyJhbGciOiJIUzI1NiJ9.aemet-live-key",
            aemetKeyUpdatedAt = 5_000L,
            includeApiKeys = true,
        )
        val server = SyncTcpServer(port = 0, scope = serverScope) { frame, _ ->
            macSession.answer(frame, nowMillis = System.currentTimeMillis()) { remote, _ ->
                SyncBundle.merge(local = macBundle, remote = remote, acceptApiKeys = true).bundle
            }
        }
        try {
            val port = server.start().getOrThrow()
            val (androidOutgoing, _) = SyncBundleBridge.buildOutgoing(
                state = PersistedAppState(),
                resolvedClock24h = true,
                nowMillis = 4_000L,
                aemetApiKey = "",
                aemetKeyUpdatedAt = 0L,
                includeApiKeys = true,
            )
            val now = System.currentTimeMillis()
            val (frame, req) = androidSession.createRequest(SyncEnvelope.TYPE_SYNC_EXCHANGE, androidOutgoing, now)
            val replyFrame = SyncTcpTransport.exchange("127.0.0.1", port, frame)
            val reply = androidSession.openReply(replyFrame, req, System.currentTimeMillis())
            assertEquals(SyncEnvelope.TYPE_SYNC_ACK, reply.type)
            assertEquals("eyJhbGciOiJIUzI1NiJ9.aemet-live-key", reply.bundle?.apiKeys?.keys?.get("aemet"))
        } finally {
            server.stop()
            serverScope.cancel()
        }
    }
}
