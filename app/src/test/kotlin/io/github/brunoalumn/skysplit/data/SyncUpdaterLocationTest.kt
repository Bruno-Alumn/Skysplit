package io.github.brunoalumn.skysplit.data

import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.engine.HourlyObservation
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.OutdoorPreset
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.PressureUnit
import io.github.brunoalumn.skysplit.core.model.SyncPeer
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.model.WindUnit
import io.github.brunoalumn.skysplit.core.sync.SyncBundle
import io.github.brunoalumn.skysplit.core.sync.SyncCities
import io.github.brunoalumn.skysplit.core.sync.SyncCity
import io.github.brunoalumn.skysplit.core.sync.SyncCryptoException
import io.github.brunoalumn.skysplit.core.sync.SyncEnvelope
import io.github.brunoalumn.skysplit.core.sync.SyncPreferences
import io.github.brunoalumn.skysplit.core.sync.SyncSession
import io.github.brunoalumn.skysplit.core.sync.SyncUnits
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import org.junit.jupiter.api.Assertions.assertThrows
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
import kotlinx.coroutines.launch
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
    fun `a peer that trickles bytes or never answers is given up in time`() = runBlocking {
        java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1")).use { slowPeer ->
            val trickle = Thread {
                runCatching {
                    while (true) {
                        val client = slowPeer.accept()
                        Thread {
                            runCatching {
                                while (true) {
                                    client.getOutputStream().write('A'.code)
                                    Thread.sleep(50)
                                }
                            }
                        }.apply { isDaemon = true }.start()
                    }
                }
            }.apply { isDaemon = true }
            trickle.start()

            // Each byte comes in time, but the whole answer doesn't.
            val start = System.nanoTime()
            val failure = runCatching {
                SyncTcpTransport.exchangeWithVerifiedPeer("127.0.0.1", slowPeer.localPort, timeoutMillis = 300) { "hello" }
            }.exceptionOrNull()
            assertTrue(failure is java.net.SocketTimeoutException, "$failure")
            assertTrue((System.nanoTime() - start) / 1_000_000L < 6_000L)

            // Leaving doesn't wait for the peer either.
            val left = System.nanoTime()
            val exchange = launch(Dispatchers.IO) {
                SyncTcpTransport.exchangeWithVerifiedPeer("127.0.0.1", slowPeer.localPort, timeoutMillis = 30_000) { "hello" }
            }
            kotlinx.coroutines.delay(300)
            exchange.cancel()
            exchange.join()
            assertTrue((System.nanoTime() - left) / 1_000_000L < 10_000L)
        }
    }

    @Test
    fun `TCP server refuses more connections than it can serve and closes the open ones when stopped`() = runBlocking {
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = SyncTcpServer(port = 0, scope = serverScope) { _, _ -> null }
        val sockets = ArrayList<java.net.Socket>()
        fun isClosed(socket: java.net.Socket): Boolean = runCatching { socket.getInputStream().read() == -1 }
            .getOrElse { it !is java.net.SocketTimeoutException }
        try {
            val port = server.start().getOrThrow()
            repeat(17) { sockets += java.net.Socket("127.0.0.1", port).apply { soTimeout = 2_000 } }
            assertTrue(isClosed(sockets.last()))
            sockets.first().soTimeout = 200
            assertFalse(isClosed(sockets.first()))
            server.stop()
            sockets.first().soTimeout = 2_000
            assertTrue(isClosed(sockets.first()))
            // A connection cut off by stop() does not keep its place, whenever that happens.
            repeat(40) {
                java.net.Socket("127.0.0.1", server.start().getOrThrow()).close()
                server.stop()
            }
            val again = java.net.Socket("127.0.0.1", server.start().getOrThrow()).apply { soTimeout = 200 }
            sockets += again
            assertFalse(isClosed(again))
        } finally {
            server.stop()
            sockets.forEach { it.close() }
            serverScope.cancel()
        }
    }

    @Test
    fun `closing settings keeps a typed passphrase and leaves a saved one alone`() {
        fun keep(draft: String, saved: String) = io.github.brunoalumn.skysplit.ui.sheets.passphraseToKeep(draft, saved)
        assertEquals("new", keep(" new ", saved = "old"))
        assertEquals("", keep("", saved = "old"))
        assertEquals(null, keep("old", saved = "old"))
        assertEquals(null, keep("", saved = ""))
    }

    @Test
    fun `fast typing is not undone by its own echo, and the owner of a field can still change it`() {
        val echo = io.github.brunoalumn.skysplit.ui.sheets.TextEcho("")
        assertTrue(echo.isTyped("a"))
        assertTrue(echo.isTyped("ab"))
        assertFalse(echo.isFromOutside("a"))
        assertTrue(echo.isTyped("abc"))
        assertFalse(echo.isFromOutside("abc"))
        // The Clear button, then the field reports the same empty text
        assertTrue(echo.isFromOutside(""))
        assertFalse(echo.isTyped(""))
        // A letter deleted before the owner answered is still reported
        assertTrue(echo.isTyped("x"))
        assertTrue(echo.isTyped(""))
        assertFalse(echo.isFromOutside("x"))
        assertFalse(echo.isFromOutside(""))
        assertTrue(echo.isFromOutside("generated"))
        // Text the owner never answered is not remembered for ever
        repeat(200) { assertTrue(echo.isTyped("text $it")) }
        assertFalse(echo.isFromOutside("text 150"))
        assertTrue(echo.isFromOutside("text 0"))
    }

    @Test
    fun `two-letter qualifiers are codes or words, and one known qualifier is better than none`() {
        fun city(name: String, region: String, country: String, code: String) =
            City(id = "$name-$code", name = name, region = region, country = country, countryCode = code, latitude = 1.0, longitude = 1.0, timeZoneId = "UTC")
        val ohio = city("Toledo", "Ohio", "United States", "US")
        val spain = city("Toledo", "Castilla-La Mancha", "Spain", "ES")
        fun search(vararg qualifiers: String) =
            io.github.brunoalumn.skysplit.data.network.ForecastClient.filterByQualifiers(listOf(ohio, spain), qualifiers.toList())
        assertEquals(listOf(spain), search("es"))
        assertEquals(listOf(ohio), search("ohio", "usa"))
        assertEquals(listOf(ohio), search("oh"))
        assertEquals(listOf(spain), search("la"))
        val kentucky = city("Toledo", "Kentucky", "United States", "US")
        assertEquals(
            listOf(kentucky),
            io.github.brunoalumn.skysplit.data.network.ForecastClient.filterByQualifiers(listOf(spain, kentucky), listOf("ky")),
        )
        assertEquals(listOf(ohio, spain), search("in"))
        assertEquals(listOf(ohio, spain), search())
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
    fun `the order of the saved cities syncs without echo`() {
        val madrid = City("es:mad", "Madrid", country = "Spain", countryCode = "ES", latitude = 40.4168, longitude = -3.7038, timeZoneId = "Europe/Madrid")
        val oslo = City("no:osl", "Oslo", country = "Norway", countryCode = "NO", latitude = 59.9139, longitude = 10.7522, timeZoneId = "Europe/Oslo")
        val start = PersistedAppState(savedCities = listOf(madrid, oslo))
        val same = start.copy(syncSections = SyncBundleBridge.buildOutgoing(start, resolvedClock24h = true, nowMillis = 1_000L).second)
        assertFalse(SyncBundleBridge.hasPendingLocalChanges(same, resolvedClock24h = true))

        val moved = same.copy(savedCities = listOf(oslo, madrid))
        assertTrue(SyncBundleBridge.hasPendingLocalChanges(moved, resolvedClock24h = true))
        val (sent, _) = SyncBundleBridge.buildOutgoing(moved, resolvedClock24h = true, nowMillis = 2_000L)
        val (local, sections) = SyncBundleBridge.buildOutgoing(same, resolvedClock24h = true, nowMillis = 3_000L)
        val merge = SyncBundle.merge(local = local, remote = sent, acceptApiKeys = false)
        val received = SyncBundleBridge.applyMerged(same, merge.bundle, merge.adopted, sections)
        assertEquals(listOf(oslo, madrid), received.savedCities)
        assertFalse(SyncBundleBridge.hasPendingLocalChanges(received, resolvedClock24h = true))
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

    @Test
    fun `SyncBundleBridge wires pressureUnit, prevents echo on clamped NaN prefs, dedups antimeridian cities, and hardens host and frame parsing`() {
        // 1. PressureUnit sync round-trip + legacy peer omitting pressure/precipitation/clock24h preserves local settings
        val localState = PersistedAppState(
            settings = AppSettings(
                tempUnit = TempUnit.CELSIUS,
                windUnit = WindUnit.KMH,
                precipUnit = PrecipUnit.INCHES,
                pressureUnit = PressureUnit.MMHG,
                clockFormat = ClockFormat.H12,
            ),
            savedCities = listOf(
                City("es:malaga", "Málaga", country = "Spain", countryCode = "ES", latitude = 36.7213, longitude = -4.4214, timeZoneId = "Europe/Madrid"),
            ),
        )
        val (localBundle, baseSections) = SyncBundleBridge.buildOutgoing(localState, resolvedClock24h = false, nowMillis = 10_000L)
        assertEquals("mmhg", localBundle.units?.pressure)

        // Legacy peer omits pressure, precipitation, clock24h -> local values are preserved, no echo loop!
        val legacyUnitsRemote = SyncBundle(
            units = SyncUnits(updatedAt = 20_000L, temperature = "F", speed = "mph", precipitation = null, clock24h = null, pressure = null),
        )
        val mergeLegacy = SyncBundle.merge(localBundle, legacyUnitsRemote, acceptApiKeys = false)
        val afterLegacy = SyncBundleBridge.applyMerged(localState, mergeLegacy.bundle, mergeLegacy.adopted, baseSections)
        assertEquals(TempUnit.FAHRENHEIT, afterLegacy.settings.tempUnit)
        assertEquals(WindUnit.MPH, afterLegacy.settings.windUnit)
        assertEquals(PrecipUnit.INCHES, afterLegacy.settings.precipUnit)
        assertEquals(PressureUnit.MMHG, afterLegacy.settings.pressureUnit)
        assertEquals(ClockFormat.H12, afterLegacy.settings.clockFormat)
        assertFalse(SyncBundleBridge.hasPendingLocalChanges(afterLegacy, resolvedClock24h = false))

        // Modern peer updates pressureUnit to inHg + sends NaN/out-of-range alert thresholds & diacritic/antimeridian duplicate cities
        val modernRemote = SyncBundle(
            units = SyncUnits(updatedAt = 30_000L, temperature = "C", speed = "km/h", precipitation = "mm", clock24h = true, pressure = "inhg"),
            preferences = SyncPreferences(
                updatedAt = 30_000L,
                alertRainThresholdMm = Double.NaN,
                alertTempSpreadC = Double.POSITIVE_INFINITY,
                quietHoursStartHour = -2,
                quietHoursEndHour = 27,
                radarSpeed = 9,
            ),
            cities = SyncCities(
                updatedAt = 30_000L,
                items = listOf(
                    SyncCity("Malaga", "Spain", 36.7220, -4.4210, "Europe/Madrid"),
                    SyncCity("FijiEast", "Fiji", -16.85, 179.996, "Pacific/Fiji"),
                    SyncCity("FijiWest", "Fiji", -16.85, -179.996, "Pacific/Fiji"),
                ),
            ),
        )
        val mergeModern = SyncBundle.merge(localBundle, modernRemote, acceptApiKeys = false)
        val afterModern = SyncBundleBridge.applyMerged(afterLegacy, mergeModern.bundle, mergeModern.adopted, afterLegacy.syncSections)
        assertEquals(PressureUnit.INHG, afterModern.settings.pressureUnit)
        assertTrue(afterModern.settings.alertRainThresholdMm.isFinite())
        assertTrue(afterModern.settings.alertTempSpreadC.isFinite())
        assertEquals(22, afterModern.settings.quietHoursStartHour)
        assertEquals(3, afterModern.settings.quietHoursEndHour)
        assertEquals(2, afterModern.settings.radarPlaybackSpeed)
        // Existing Málaga preserved by diacritic-folded match; antimeridian pair collapsed to 1 -> 2 total cities
        assertEquals(2, afterModern.savedCities.size)
        assertEquals("es:malaga", afterModern.savedCities[0].id)
        // Fingerprints computed from sanitized state -> ZERO echo sync!
        assertFalse(SyncBundleBridge.hasPendingLocalChanges(afterModern, resolvedClock24h = true))

        // 2. normalizePeerHost rejects control chars, whitespace, >255 chars, bad ports/brackets
        assertEquals("", SyncBundleBridge.normalizePeerHost("100.88.14.2\r\nEvil"))
        assertEquals("", SyncBundleBridge.normalizePeerHost("100.88.14.2 bad"))
        assertEquals("", SyncBundleBridge.normalizePeerHost("a".repeat(260) + ".ts.net"))
        assertEquals("", SyncBundleBridge.normalizePeerHost("100.88.14.2:notaport"))
        assertEquals("", SyncBundleBridge.normalizePeerHost("[fd7a:115c:a1e0::1"))
        assertEquals("100.88.14.2", SyncBundleBridge.normalizePeerHost("100.88.14.2:47835"))
        assertEquals("fd7a:115c:a1e0::1", SyncBundleBridge.normalizePeerHost("[fd7a:115c:a1e0::1]:47835"))

        // 3. Peer list cap enforced at MAX_SYNC_PEERS (32)
        var peers = (0 until SyncBundle.MAX_SYNC_PEERS).map { i ->
            SyncPeer(host = "100.64.0.${i + 1}", deviceName = "Peer$i", lastSyncMillis = (i + 1) * 1_000L)
        }
        peers = SyncBundleBridge.upsertIncomingTailscalePeer(
            peers = peers,
            remoteHost = "100.64.1.99",
            deviceName = "NewPeer",
            nowMillis = 99_000L,
            wasSyncExchange = true,
        )
        assertEquals(SyncBundle.MAX_SYNC_PEERS, peers.size)
        assertTrue(peers.any { it.host == "100.64.1.99" })
        assertFalse(peers.any { it.host == "100.64.0.1" }) // oldest evicted

        // 4. readFrameLine accepts exact MAX_FRAME_BYTES + CRLF, rejects MAX_FRAME_BYTES + 1, rejects bad UTF-8
        val exactPayload = ByteArray(SyncTcpTransport.MAX_FRAME_BYTES) { 'A'.code.toByte() }
        val exactWithCrlf = exactPayload + byteArrayOf('\r'.code.toByte(), '\n'.code.toByte())
        val readExact = SyncTcpTransport.readFrameLine(BufferedInputStream(ByteArrayInputStream(exactWithCrlf)))
        assertEquals(SyncTcpTransport.MAX_FRAME_BYTES, readExact?.length)

        val tooBig = ByteArray(SyncTcpTransport.MAX_FRAME_BYTES + 1) { 'A'.code.toByte() } + byteArrayOf('\n'.code.toByte())
        val tooBigEx = assertThrows(SyncCryptoException::class.java) {
            SyncTcpTransport.readFrameLine(BufferedInputStream(ByteArrayInputStream(tooBig)))
        }
        assertEquals(SyncCryptoException.Reason.FRAME_TOO_LARGE, tooBigEx.reason)

        val badUtf8Line = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), '\n'.code.toByte())
        val badUtf8Ex = assertThrows(SyncCryptoException::class.java) {
            SyncTcpTransport.readFrameLine(BufferedInputStream(ByteArrayInputStream(badUtf8Line)))
        }
        assertEquals(SyncCryptoException.Reason.MALFORMED_FRAME, badUtf8Ex.reason)

        // 5. ReleaseCheck.isCheckDue overflow safety
        assertTrue(ReleaseCheck.isCheckDue(lastCheckedMillis = Long.MIN_VALUE, nowMillis = 1_700_000_000_000L))
        assertTrue(ReleaseCheck.isCheckDue(lastCheckedMillis = Long.MAX_VALUE, nowMillis = 1_700_000_000_000L))
    }

    @Test
    fun `v2_16_16 SkysplitSettingsPolicy sync sections, fixed-offset timezones, and mutation-time LWW stamping`() {
        val base = AppSettings()
        assertEquals(
            emptySet<io.github.brunoalumn.skysplit.core.sync.SyncSection>(),
            SkysplitSettingsPolicy.changedSyncSections(base, base),
        )
        // Local-only fields do not trigger sync
        assertEquals(
            emptySet<io.github.brunoalumn.skysplit.core.sync.SyncSection>(),
            SkysplitSettingsPolicy.changedSyncSections(
                base,
                base.copy(
                    themeMode = io.github.brunoalumn.skysplit.core.model.ThemeMode.DARK,
                    autoCheckUpdates = false,
                    homeAssistantApiEnabled = true,
                    radarRangeRings = false,
                ),
            ),
        )
        // pressureUnit triggers UNITS
        assertEquals(
            setOf(io.github.brunoalumn.skysplit.core.sync.SyncSection.UNITS),
            SkysplitSettingsPolicy.changedSyncSections(base, base.copy(pressureUnit = PressureUnit.INHG)),
        )
        // All 16 synced preference fields trigger PREFERENCES
        val prefMutations: List<AppSettings> = listOf(
            base.copy(outdoorPreset = io.github.brunoalumn.skysplit.core.model.OutdoorPreset.RUNNING),
            base.copy(customOutdoorThresholds = io.github.brunoalumn.skysplit.core.model.CustomOutdoorThresholds(minTempC = 10.0)),
            base.copy(radarWindOverlay = !base.radarWindOverlay),
            base.copy(radarCityPins = !base.radarCityPins),
            base.copy(radarPlaybackSpeed = 2),
            base.copy(divergenceAlertsEnabled = !base.divergenceAlertsEnabled),
            base.copy(divergenceStrictMode = !base.divergenceStrictMode),
            base.copy(rainStartingAlertsEnabled = !base.rainStartingAlertsEnabled),
            base.copy(severeWeatherAlertsEnabled = !base.severeWeatherAlertsEnabled),
            base.copy(alertRainThresholdMm = 5.0),
            base.copy(alertTempSpreadC = 7.5),
            base.copy(quietHoursEnabled = !base.quietHoursEnabled),
            base.copy(quietHoursStartHour = 23),
            base.copy(quietHoursEndHour = 6),
            base.copy(weightConsensusByAccuracy = !base.weightConsensusByAccuracy),
            base.copy(showAirQuality = !base.showAirQuality),
            base.copy(aqiScale = io.github.brunoalumn.skysplit.core.model.AqiScale.US),
        )
        for (mutated in prefMutations) {
            assertEquals(
                setOf(io.github.brunoalumn.skysplit.core.sync.SyncSection.PREFERENCES),
                SkysplitSettingsPolicy.changedSyncSections(base, mutated),
            )
        }

        // Fixed-offset timezones round-trip cleanly and reject invalid offsets
        assertEquals("UTC+05:30", SyncCity.validateTimeZoneId("UTC+05:30"))
        assertEquals("GMT+05:45", SyncCity.validateTimeZoneId("GMT+05:45"))
        assertEquals("", SyncCity.validateTimeZoneId("GMT+99:99"))
        assertEquals(19_800_000, io.github.brunoalumn.skysplit.core.engine.ForecastAligner.resolveTimeZone("UTC+05:30").rawOffset)
        assertEquals(20_700_000, io.github.brunoalumn.skysplit.core.engine.ForecastAligner.resolveTimeZone("GMT+05:45").rawOffset)

        // Mutation-time stamping: local edit at t1 loses LWW to remote edit at t2 > t1 even when synced at t3 > t2
        val t1 = 1_750_000_100_000L
        val t2 = 1_750_000_200_000L
        val t3 = 1_750_000_300_000L
        val localAtT1 = PersistedAppState(settings = base.copy(pressureUnit = PressureUnit.INHG))
        val (_, stampedAtT1) = SyncBundleBridge.buildOutgoing(localAtT1, resolvedClock24h = true, nowMillis = t1)
        val localAtT3 = localAtT1.copy(syncSections = stampedAtT1)
        val (bundleAtT3, _) = SyncBundleBridge.buildOutgoing(localAtT3, resolvedClock24h = true, nowMillis = t3)
        assertEquals(t1, bundleAtT3.units?.updatedAt)
        val remoteAtT2 = SyncBundle(
            units = SyncUnits(updatedAt = t2, temperature = "C", speed = "km/h", precipitation = "mm", pressure = "mmHg", clock24h = true),
        )
        val merged = SyncBundle.merge(bundleAtT3, remoteAtT2, acceptApiKeys = false)
        assertEquals("mmHg", merged.bundle.units?.pressure)
    }
}
