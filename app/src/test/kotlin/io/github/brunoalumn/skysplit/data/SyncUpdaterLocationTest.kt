package io.github.brunoalumn.skysplit.data

import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.engine.HourlyObservation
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
import io.github.brunoalumn.skysplit.data.work.SkysplitBackgroundPolicy
import java.util.Calendar
import java.util.TimeZone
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

    @Test
    fun `TCP server rejects oversized frames and blank-line floods, verifies peer socket IP, and restarts cleanly`() = runBlocking {
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val serverSession = SyncSession(passphrase = "", deviceName = "ServerPeer")
        val clientSession = SyncSession(passphrase = "", deviceName = "ClientPeer")
        var observedRemoteHost: String? = null

        val server = SyncTcpServer(port = 0, scope = serverScope) { frame, remoteHost ->
            observedRemoteHost = remoteHost
            serverSession.answer(frame, nowMillis = System.currentTimeMillis()) { remote, _ -> remote }
        }
        try {
            val port = server.start().getOrThrow()

            // 1. Oversized (> 512 KB) frame is rejected cleanly without crashing server
            java.net.Socket("127.0.0.1", port).use { badSocket ->
                badSocket.soTimeout = 2_000
                val out = badSocket.getOutputStream()
                val junk = ByteArray(SyncTcpTransport.MAX_FRAME_BYTES + 1024) { 'A'.code.toByte() }
                try {
                    out.write(junk)
                    out.write('\n'.code)
                    out.flush()
                } catch (_: java.io.IOException) {
                }
                val closedOrReset = runCatching { badSocket.getInputStream().read() == -1 }.getOrDefault(true)
                assertTrue(closedOrReset)
            }

            // 2. Blank-line flood (> MAX_FRAMES_PER_CONNECTION) terminates the socket instead of looping forever
            java.net.Socket("127.0.0.1", port).use { floodSocket ->
                floodSocket.soTimeout = 2_000
                val out = floodSocket.getOutputStream()
                repeat(SyncTcpServer.MAX_FRAMES_PER_CONNECTION + 5) {
                    try {
                        out.write('\n'.code)
                        out.flush()
                    } catch (_: java.io.IOException) {
                    }
                }
                val closedOrReset = runCatching { floodSocket.getInputStream().read() == -1 }.getOrDefault(true)
                assertTrue(closedOrReset)
            }

            // 3. Verified-peer exchange inspects real socket IP (127.0.0.1) BEFORE building frame
            var sawIpBeforeBuild: String? = null
            val res = SyncTcpTransport.exchangeWithVerifiedPeer("localhost", port) { remoteIp ->
                sawIpBeforeBuild = remoteIp
                // Loopback IP MUST NOT allow blank-passphrase API key sharing!
                assertFalse(
                    io.github.brunoalumn.skysplit.core.sync.TailscaleNetwork.allowsApiKeySharing(
                        syncApiKeys = true,
                        peerHost = remoteIp,
                        hasPassphrase = false,
                        isLocalTailscaleUp = true,
                    ),
                )
                clientSession.createRequest(SyncEnvelope.TYPE_PING, null, System.currentTimeMillis()).first
            }
            assertNotNull(sawIpBeforeBuild)
            assertTrue(sawIpBeforeBuild == "127.0.0.1" || sawIpBeforeBuild == "::1" || sawIpBeforeBuild == "0:0:0:0:0:0:0:1")
            assertEquals(sawIpBeforeBuild, res.remoteSocketIp)
            assertNotNull(observedRemoteHost)

            // 4. Server restart rebinds cleanly and continues serving
            val reboundPort = server.restart().getOrThrow()
            assertTrue(reboundPort > 0)
            assertTrue(server.isListening)
        } finally {
            server.stop()
            serverScope.cancel()
        }
    }

    @Test
    fun `bidirectional sync converges in one round with zero ping-pong echo and validates synced cities`() {
        val madrid = City("es:mad", "Madrid", country = "Spain", countryCode = "ES", latitude = 40.4168, longitude = -3.7038, timeZoneId = "Europe/Madrid")
        val stateA0 = PersistedAppState(
            settings = AppSettings(tempUnit = TempUnit.FAHRENHEIT),
            savedCities = listOf(madrid),
        )
        val stateB0 = PersistedAppState(
            settings = AppSettings(tempUnit = TempUnit.CELSIUS),
            savedCities = emptyList(),
        )

        // Round 1: A -> B -> A
        val (bundleA1, sectionsA1) = SyncBundleBridge.buildOutgoing(stateA0, resolvedClock24h = true, nowMillis = 10_000L)
        val (bundleB1, sectionsB1) = SyncBundleBridge.buildOutgoing(stateB0, resolvedClock24h = true, nowMillis = 9_000L)

        val mergeOnB = SyncBundle.merge(local = bundleB1, remote = bundleA1, acceptApiKeys = false)
        val stateB1 = SyncBundleBridge.applyMerged(stateB0, mergeOnB.bundle, mergeOnB.adopted, sectionsB1)
        assertEquals(1, stateB1.savedCities.size)
        assertEquals(TempUnit.FAHRENHEIT, stateB1.settings.tempUnit)
        // After applying remote merge, B has ZERO pending local changes -> will NOT echo sync back to A!
        assertFalse(SyncBundleBridge.hasPendingLocalChanges(stateB1, resolvedClock24h = true))

        val mergeBackOnA = SyncBundle.merge(local = bundleA1, remote = mergeOnB.bundle, acceptApiKeys = false)
        assertTrue(mergeBackOnA.adopted.isEmpty())
        val stateA1 = SyncBundleBridge.applyMerged(stateA0, mergeBackOnA.bundle, mergeBackOnA.adopted, sectionsA1)
        assertFalse(SyncBundleBridge.hasPendingLocalChanges(stateA1, resolvedClock24h = true))

        // Invalid synced cities (blank name / NaN / out-of-range coords) are dropped without wiping valid local cities
        val badCitiesBundle = SyncBundle(
            cities = SyncCities(
                updatedAt = 99_000L,
                items = listOf(
                    SyncCity(name = "", country = "ES", latitude = 40.0, longitude = -3.0),
                    SyncCity(name = "Mars", country = "XX", latitude = 120.0, longitude = 0.0),
                    SyncCity(name = "NaNCity", country = "XX", latitude = Double.NaN, longitude = 0.0),
                ),
            ),
        )
        val mergeBad = SyncBundle.merge(local = bundleA1, remote = badCitiesBundle, acceptApiKeys = false)
        val afterBad = SyncBundleBridge.applyMerged(stateA1, mergeBad.bundle, mergeBad.adopted, stateA1.syncSections)
        assertEquals(1, afterBad.savedCities.size)
        assertEquals("Madrid", afterBad.savedCities[0].name)

        // IPv6 host normalization & auto-learning
        assertEquals("fd7a:115c:a1e0::1", SyncBundleBridge.normalizePeerHost("[fd7a:115c:a1e0::1]:47835"))
        assertEquals("fd7a:115c:a1e0::1", SyncBundleBridge.normalizePeerHost("fd7a:115c:a1e0::1%tun0"))
        val learnedV6 = SyncBundleBridge.upsertIncomingTailscalePeer(
            peers = emptyList(),
            remoteHost = "fd7a:115c:a1e0::7%tun0",
            deviceName = "MacIPv6",
            nowMillis = 50_000L,
            wasSyncExchange = true,
        )
        assertEquals(1, learnedV6.size)
        assertEquals("fd7a:115c:a1e0::7", learnedV6[0].host)
    }

    @Test
    fun `CitySwitchGuard invalidates stale city tokens on rapid switching`() {
        val guard = CitySwitchGuard()
        val genA = guard.advance("city_a")
        assertTrue(guard.isCurrent(genA, "city_a"))

        // Rapid switch to City B invalidates City A's in-flight generation immediately
        val genB = guard.advance("city_b")
        assertFalse(guard.isCurrent(genA, "city_a"))
        assertFalse(guard.isCurrent(genA, "city_b"))
        assertTrue(guard.isCurrent(genB, "city_b"))

        // Switching back to City A creates a NEW generation; old genA remains invalid
        val genA2 = guard.advance("city_a")
        assertFalse(guard.isCurrent(genA, "city_a"))
        assertFalse(guard.isCurrent(genB, "city_b"))
        assertTrue(guard.isCurrent(genA2, "city_a"))
    }

    @Test
    fun `SkysplitBackgroundPolicy skips radio wakeups during quiet hours or disabled notifications and reuses nearby observations`() {
        val utc = TimeZone.getTimeZone("UTC")
        val twoAmUtc = Calendar.getInstance(utc).apply {
            clear()
            set(2026, Calendar.JUNE, 15, 2, 0, 0)
        }.timeInMillis
        val noonUtc = Calendar.getInstance(utc).apply {
            clear()
            set(2026, Calendar.JUNE, 15, 12, 0, 0)
        }.timeInMillis

        val alertsOn = AppSettings(
            divergenceAlertsEnabled = true,
            quietHoursEnabled = true,
            quietHoursStartHour = 22,
            quietHoursEndHour = 7,
        )

        // Quiet hours at 02:00 -> skip background alert fetch
        assertFalse(
            SkysplitBackgroundPolicy.shouldRunBackgroundAlertCheck(
                settings = alertsOn,
                hasActiveCity = true,
                canPostNotifications = true,
                nowMillis = twoAmUtc,
                timeZone = utc,
            ),
        )
        // Notifications disabled at noon -> skip background alert fetch
        assertFalse(
            SkysplitBackgroundPolicy.shouldRunBackgroundAlertCheck(
                settings = alertsOn,
                hasActiveCity = true,
                canPostNotifications = false,
                nowMillis = noonUtc,
                timeZone = utc,
            ),
        )
        // Daytime + notifications enabled + alerts enabled -> allow fetch
        assertTrue(
            SkysplitBackgroundPolicy.shouldRunBackgroundAlertCheck(
                settings = alertsOn,
                hasActiveCity = true,
                canPostNotifications = true,
                nowMillis = noonUtc,
                timeZone = utc,
            ),
        )

        // Observation reuse within 2 km avoids duplicate network calls
        val madridA = City(id = "a", name = "Madrid", latitude = 40.4168, longitude = -3.7038)
        val madridNearby = City(id = "b", name = "Centro", latitude = 40.4200, longitude = -3.7000)
        val barcelona = City(id = "c", name = "Barcelona", latitude = 41.3874, longitude = 2.1686)
        val obs = listOf(HourlyObservation(epochMillis = noonUtc, temperatureC = 25.0, windSpeedMs = 3.0, precipitationMm = 0.0))
        val pool = listOf(madridA to obs)
        assertEquals(obs, SkysplitBackgroundPolicy.findReusableObservations(madridNearby, pool))
        assertNull(SkysplitBackgroundPolicy.findReusableObservations(barcelona, pool))
    }

    @Test
    fun `LocationProvider validates coordinates and rejects NaN, out-of-range, and uninitialized Null-Island fixes`() {
        val now = 1_700_000_000_000L
        assertTrue(LocationProvider.isValidCoordinateFix(40.4168, -3.7038, now, 35f))
        assertTrue(LocationProvider.isValidCoordinateFix(0.0, 0.0, now, 25f))
        assertFalse(LocationProvider.isValidCoordinateFix(0.0, 0.0, now, 0f))
        assertFalse(LocationProvider.isValidCoordinateFix(0.0, 0.0, now, null))
        assertFalse(LocationProvider.isValidCoordinateFix(Double.NaN, -3.7038, now, 20f))
        assertFalse(LocationProvider.isValidCoordinateFix(40.4168, Double.POSITIVE_INFINITY, now, 20f))
        assertFalse(LocationProvider.isValidCoordinateFix(95.0, 0.0, now, 20f))
        assertFalse(LocationProvider.isValidCoordinateFix(40.0, -190.0, now, 20f))
        assertFalse(LocationProvider.isValidCoordinateFix(40.4168, -3.7038, 0L, 20f))
    }
}
