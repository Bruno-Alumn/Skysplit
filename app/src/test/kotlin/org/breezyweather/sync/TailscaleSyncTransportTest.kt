/*
 * This file is part of Breezy Weather.
 *
 * Breezy Weather is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by the
 * Free Software Foundation, version 3 of the License.
 *
 * Breezy Weather is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Breezy Weather. If not, see <https://www.gnu.org/licenses/>.
 */

package org.breezyweather.sync

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.longs.shouldBeGreaterThanOrEqual
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldMatch
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import org.breezyweather.domain.sync.SyncBundle
import org.breezyweather.domain.sync.SyncCrypto
import org.breezyweather.domain.sync.SyncEnvelope
import org.breezyweather.domain.sync.SyncKey
import org.breezyweather.domain.sync.SyncSection
import org.breezyweather.sources.sync.SyncPeerError
import org.breezyweather.sources.sync.SyncPeerResult
import org.breezyweather.sources.sync.TailscaleSyncClient
import org.breezyweather.sources.sync.TailscaleSyncServer
import org.breezyweather.sources.sync.TailscaleSyncWire
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Real connections, between a client and a server that are both on this machine
 */
class TailscaleSyncTransportTest {

    private val loopback = InetAddress.getLoopbackAddress()
    private val key = SyncCrypto.deriveKey("shared passphrase")
    private val otherKey by lazy { SyncCrypto.deriveKey("another passphrase") }

    private val madrid = SyncBundle.City("Madrid", "Spain", 40.4165, -3.7026, "Europe/Madrid", "aemet")
    private val oslo = SyncBundle.City("Oslo", "Norway", 59.9127, 10.7461, "Europe/Oslo", "metno")

    /**
     * What the Mac has: newer units and keys
     */
    @Volatile
    private var macBundle = SyncBundle(
        cities = SyncBundle.Cities(100L, listOf(oslo)),
        compareModels = SyncBundle.CompareModels(100L, listOf("icon", "gem")),
        units = SyncBundle.Units(900L, temperature = "F", speed = "mph", precipitation = "in", clock24h = false),
        apiKeys = SyncBundle.ApiKeys(900L, mapOf("aemet" to "key-of-the-mac"))
    )

    /**
     * What the phone has: newer cities and models
     */
    private val phoneBundle = SyncBundle(
        cities = SyncBundle.Cities(500L, listOf(madrid, oslo)),
        compareModels = SyncBundle.CompareModels(500L, listOf("ecmwf_ifs", "gfs", "metno")),
        units = SyncBundle.Units(200L),
        apiKeys = SyncBundle.ApiKeys(200L, mapOf("aemet" to "old-key"))
    )

    private val received = CopyOnWriteArrayList<Pair<String, SyncBundle>>()
    private val servers = ArrayList<TailscaleSyncServer>()
    private val sockets = ArrayList<ServerSocket>()

    private fun startServer(
        key: () -> SyncKey? = { this.key },
        clock: () -> Long = System::currentTimeMillis,
        acceptApiKeys: Boolean = true,
    ): TailscaleSyncServer {
        val server = TailscaleSyncServer(
            key = key,
            deviceName = { "MacBook Pro" },
            onExchange = { remote, from, _ ->
                received.add(from to remote)
                SyncBundle.merge(macBundle, remote, acceptApiKeys).bundle.also { macBundle = it }
            },
            clock = clock,
            port = 0,
            bindAddress = loopback,
            readTimeoutMillis = 2_000
        )
        server.start()
        servers.add(server)
        return server
    }

    private fun client(server: TailscaleSyncServer, clock: () -> Long = System::currentTimeMillis) = client(
        server.localPort!!,
        clock
    )

    private fun client(port: Int, clock: () -> Long = System::currentTimeMillis) = TailscaleSyncClient(
        deviceName = { "Pixel" },
        clock = clock,
        defaultPort = port,
        connectTimeoutMillis = 2_000,
        readTimeoutMillis = 2_000
    )

    /**
     * Answers one connection with whatever [answer] makes of the request, as a device that is not this app would
     */
    private fun startFakeServer(answer: (SyncEnvelope) -> String?): Int {
        val serverSocket = ServerSocket(0, 1, loopback)
        sockets.add(serverSocket)
        thread(isDaemon = true) {
            try {
                serverSocket.accept().use { socket ->
                    val frame = TailscaleSyncWire.readFrame(socket.getInputStream()) ?: return@use
                    answer(SyncEnvelope.open(key, frame))?.let {
                        TailscaleSyncWire.writeFrame(socket.getOutputStream(), it)
                    }
                }
            } catch (_: IOException) {
                // Closed by the test
            }
        }
        return serverSocket.localPort
    }

    /**
     * @return lines that were answered, until the connection was closed by the server
     */
    private fun send(server: TailscaleSyncServer, vararg lines: String): List<String> {
        return Socket(loopback, server.localPort!!).use { socket ->
            socket.soTimeout = 5_000
            val answers = ArrayList<String>()
            try {
                lines.forEach { line ->
                    socket.getOutputStream().write(line.toByteArray())
                    socket.getOutputStream().flush()
                }
                socket.shutdownOutput()
            } catch (_: IOException) {
                // Closed by the server, which didn’t want more of it
            }
            val input = socket.getInputStream().bufferedReader()
            try {
                while (true) {
                    answers.add(input.readLine() ?: break)
                }
            } catch (_: IOException) {
                // Closed by the server while there was still something it had not read
            }
            answers
        }
    }

    @AfterEach
    fun stop() {
        servers.forEach { it.stop() }
        sockets.forEach { it.close() }
    }

    @Test
    fun `sync is a round trip that leaves both devices with the same sections`() {
        val server = startServer()

        val result = client(server).syncWithPeer("127.0.0.1", key, phoneBundle)

        val success = result.shouldBeInstanceOf<SyncPeerResult.Success<SyncBundle>>()
        success.from shouldBe "MacBook Pro"
        success.latencyMillis shouldBeGreaterThanOrEqual 0L

        // The Mac got what the phone has, and took what is newer
        received shouldContainExactly listOf("Pixel" to phoneBundle)
        val expected = SyncBundle(
            cities = phoneBundle.cities,
            compareModels = phoneBundle.compareModels,
            units = macBundle.units,
            apiKeys = SyncBundle.ApiKeys(900L, mapOf("aemet" to "key-of-the-mac"))
        )
        macBundle shouldBe expected
        expected.units.temperature shouldBe "F"

        // The phone got what both have, and takes what is newer
        success.value shouldBe expected
        val onPhone = SyncBundle.merge(phoneBundle, success.value, acceptApiKeys = true)
        onPhone.adopted shouldContainExactly setOf(SyncSection.UNITS, SyncSection.API_KEYS)
        onPhone.bundle shouldBe macBundle
        onPhone.changes.apiKeys shouldContainExactly setOf("aemet")
    }

    @Test
    fun `syncing again changes nothing`() {
        val server = startServer()
        val client = client(server)
        val first = client.syncWithPeer("127.0.0.1", key, phoneBundle)
            .shouldBeInstanceOf<SyncPeerResult.Success<SyncBundle>>()
        val merged = SyncBundle.merge(phoneBundle, first.value, acceptApiKeys = true).bundle

        val second = client.syncWithPeer("127.0.0.1", key, merged)
            .shouldBeInstanceOf<SyncPeerResult.Success<SyncBundle>>()

        second.value shouldBe merged
        SyncBundle.merge(merged, second.value, acceptApiKeys = true).adopted.shouldBeEmpty()
        received.size shouldBe 2
    }

    @Test
    fun `keys stay on the devices that don't share them`() {
        // The Mac doesn’t take keys, and the phone doesn’t send them
        val server = startServer(acceptApiKeys = false)
        macBundle = macBundle.withoutApiKeys()

        val result = client(server).syncWithPeer("127.0.0.1", key, phoneBundle.withoutApiKeys())
            .shouldBeInstanceOf<SyncPeerResult.Success<SyncBundle>>()

        received.single().second.apiKeys shouldBe null
        result.value.apiKeys shouldBe null
        macBundle.apiKeys shouldBe null
        result.value.toJson() shouldNotContain "old-key"
        received.single().second.toJson() shouldNotContain "old-key"
    }

    @Test
    fun `ping is answered with pong`() {
        val server = startServer()

        val result = client(server).pingPeer("127.0.0.1", key)

        val success = result.shouldBeInstanceOf<SyncPeerResult.Success<Long>>()
        success.from shouldBe "MacBook Pro"
        success.value shouldBe success.latencyMillis
        success.value shouldBeGreaterThanOrEqual 0L
        success.value shouldBeLessThan 2_000L
        // Nothing is exchanged
        received.shouldBeEmpty()
    }

    @Test
    fun `latency is the time between the request and its answer`() {
        val server = startServer()
        var nanos = 0L
        val client = TailscaleSyncClient(
            deviceName = { "Pixel" },
            // 42 ms pass each time the clock is read
            elapsedClock = { nanos.also { nanos += 42_000_000L } },
            defaultPort = server.localPort!!
        )
        client.pingPeer("127.0.0.1", key) shouldBe SyncPeerResult.Success(42L, "MacBook Pro", 42L)
    }

    @Test
    fun `frames are lines that anything with the passphrase can write and read`() {
        val server = startServer()
        // As written by another implementation: other order, other fields
        val request = "{\"type\":\"PING\",\"from\":\"swift\",\"ts\":${System.currentTimeMillis()}," +
            "\"id\":\"00112233445566778899aabbccddeeff\",\"v\":1,\"bundle\":null,\"platform\":\"macOS\"}"

        val answers = send(server, SyncCrypto.seal(key, request) + "\n")

        answers.size shouldBe 1
        answers[0] shouldStartWith "SKS1:"
        answers[0].removePrefix("SKS1:") shouldMatch "[A-Za-z0-9+/]+=*"
        val json = SyncCrypto.open(key, answers[0])
        json shouldMatch "\\{\"v\":1,\"id\":\"re:00112233445566778899aabbccddeeff\",\"ts\":\\d{13}," +
            "\"from\":\"MacBook Pro\",\"type\":\"PONG\"\\}"
    }

    @Test
    fun `exchange is answered with what both devices have`() {
        val server = startServer()
        val request = SyncEnvelope.request(SyncEnvelope.SYNC_EXCHANGE, "Pixel", System.currentTimeMillis(), phoneBundle)

        val answers = send(server, request.seal(key) + "\n")

        val answer = SyncEnvelope.open(key, answers.single())
        answer.id shouldBe "re:" + request.id
        answer.type shouldBe "SYNC_ACK"
        answer.from shouldBe "MacBook Pro"
        answer.v shouldBe 1
        answer.bundle shouldBe macBundle
        answer.bundle!!.cities shouldBe phoneBundle.cities
    }

    @Test
    fun `several requests are answered on the same connection`() {
        val server = startServer()
        fun ping() = SyncEnvelope.request(SyncEnvelope.PING, "Pixel", System.currentTimeMillis())
        val first = ping()
        val second = ping()

        val answers = send(server, first.seal(key) + "\n", second.seal(key) + "\n")

        answers.map { SyncEnvelope.open(key, it).id } shouldContainExactly listOf("re:" + first.id, "re:" + second.id)
    }

    @Test
    fun `devices without a passphrase sync, keys included`() {
        val server = startServer(key = { SyncCrypto.deriveKey("") })

        val result = client(server).syncWithPeer("127.0.0.1", SyncCrypto.deriveKey(""), phoneBundle)
            .shouldBeInstanceOf<SyncPeerResult.Success<SyncBundle>>()

        result.value.apiKeys?.keys shouldBe mapOf("aemet" to "key-of-the-mac")
        // A device that has a passphrase doesn’t talk to the ones that have none
        client(server).pingPeer("127.0.0.1", key) shouldBe SyncPeerResult.Failure(SyncPeerError.REJECTED)
    }

    @Test
    fun `another passphrase gets no answer`() {
        val server = startServer()

        client(server).syncWithPeer("127.0.0.1", otherKey, phoneBundle) shouldBe
            SyncPeerResult.Failure(SyncPeerError.REJECTED)
        client(server).pingPeer("127.0.0.1", otherKey) shouldBe SyncPeerResult.Failure(SyncPeerError.REJECTED)

        // Nothing was read from what could not be opened
        received.shouldBeEmpty()
        macBundle.cities.items shouldContainExactly listOf(oslo)
        // And it still answers devices of the user
        client(server).pingPeer("127.0.0.1", key).shouldBeInstanceOf<SyncPeerResult.Success<Long>>()
    }

    @Test
    fun `what is not a frame gets no answer`() {
        val server = startServer()
        send(server, "GET / HTTP/1.1\r\nHost: localhost\r\n\r\n").shouldBeEmpty()
        send(server, "SKS1:AAAA\n").shouldBeEmpty()
        send(server, "\n").shouldBeEmpty()
        send(server).shouldBeEmpty()
        // A request that this version doesn’t know, or without what it needs
        val now = System.currentTimeMillis()
        send(server, SyncEnvelope.request("SYNC_DELETE_EVERYTHING", "Pixel", now).seal(key) + "\n").shouldBeEmpty()
        send(server, SyncEnvelope.request(SyncEnvelope.SYNC_EXCHANGE, "Pixel", now).seal(key) + "\n").shouldBeEmpty()
        send(server, SyncEnvelope.request(SyncEnvelope.SYNC_ACK, "Pixel", now, phoneBundle).seal(key) + "\n")
            .shouldBeEmpty()
        received.shouldBeEmpty()
    }

    @Test
    fun `frame that is too long closes the connection`() {
        val server = startServer()
        send(server, "SKS1:" + "A".repeat(TailscaleSyncWire.MAX_FRAME_BYTES + 1024)).shouldBeEmpty()
        client(server).pingPeer("127.0.0.1", key).shouldBeInstanceOf<SyncPeerResult.Success<Long>>()
    }

    @Test
    fun `frame that is sent again gets no answer`() {
        val server = startServer()
        val frame = SyncEnvelope.request(SyncEnvelope.SYNC_EXCHANGE, "Pixel", System.currentTimeMillis(), phoneBundle)
            .seal(key) + "\n"

        send(server, frame).size shouldBe 1
        // Recorded by someone who can’t read it, and sent again
        send(server, frame).shouldBeEmpty()
        send(server, frame, frame).shouldBeEmpty()

        received.size shouldBe 1
    }

    @Test
    fun `devices whose clocks differ by more than 15 minutes don't sync`() {
        val server = startServer()
        val late = client(server, clock = { System.currentTimeMillis() - 901_000L })
        val early = client(server, clock = { System.currentTimeMillis() + 901_000L })

        late.syncWithPeer("127.0.0.1", key, phoneBundle) shouldBe SyncPeerResult.Failure(SyncPeerError.REJECTED)
        early.pingPeer("127.0.0.1", key) shouldBe SyncPeerResult.Failure(SyncPeerError.REJECTED)
        received.shouldBeEmpty()

        // Less than that is fine
        listOf(-880_000L, 880_000L).forEach { skew ->
            client(server, clock = { System.currentTimeMillis() + skew }).pingPeer("127.0.0.1", key)
                .shouldBeInstanceOf<SyncPeerResult.Success<Long>>()
        }
    }

    @Test
    fun `answer of a device whose clock is wrong is not used`() {
        val port = startFakeServer { request ->
            request.answer(SyncEnvelope.SYNC_ACK, "Mac", System.currentTimeMillis() + 1_000_000L, macBundle).seal(key)
        }
        client(port).syncWithPeer("127.0.0.1", key, phoneBundle) shouldBe SyncPeerResult.Failure(SyncPeerError.CLOCK)
    }

    @Test
    fun `answer to another request is not used`() {
        val now = System.currentTimeMillis()
        // Recorded earlier, and sent again
        val recorded = SyncEnvelope.request(SyncEnvelope.SYNC_EXCHANGE, "Pixel", now)
            .answer(SyncEnvelope.SYNC_ACK, "Mac", now, macBundle)
            .seal(key)
        client(startFakeServer { recorded }).syncWithPeer("127.0.0.1", key, phoneBundle) shouldBe
            SyncPeerResult.Failure(SyncPeerError.BAD_ANSWER)

        // The right request, but not what was asked
        val pong = startFakeServer { it.answer(SyncEnvelope.PONG, "Mac", now).seal(key) }
        client(pong).syncWithPeer("127.0.0.1", key, phoneBundle) shouldBe
            SyncPeerResult.Failure(SyncPeerError.BAD_ANSWER)
        val noBundle = startFakeServer { it.answer(SyncEnvelope.SYNC_ACK, "Mac", now).seal(key) }
        client(noBundle).syncWithPeer("127.0.0.1", key, phoneBundle) shouldBe
            SyncPeerResult.Failure(SyncPeerError.BAD_ANSWER)
        val garbage = startFakeServer { "HTTP/1.1 400 Bad Request" }
        client(garbage).pingPeer("127.0.0.1", key) shouldBe SyncPeerResult.Failure(SyncPeerError.BAD_ANSWER)
        // Sealed with another passphrase
        val impostor = startFakeServer { it.answer(SyncEnvelope.PONG, "Mac", now).seal(otherKey) }
        client(impostor).pingPeer("127.0.0.1", key) shouldBe SyncPeerResult.Failure(SyncPeerError.REJECTED)
    }

    @Test
    fun `device that doesn't listen is unreachable`() {
        val port = ServerSocket(0, 1, loopback).use { it.localPort }
        client(port).pingPeer("127.0.0.1", key) shouldBe SyncPeerResult.Failure(SyncPeerError.UNREACHABLE)
        client(port).syncWithPeer("127.0.0.1", key, phoneBundle) shouldBe
            SyncPeerResult.Failure(SyncPeerError.UNREACHABLE)
        client(port).pingPeer(" ", key) shouldBe SyncPeerResult.Failure(SyncPeerError.UNKNOWN_HOST)
    }

    @Test
    fun `device that doesn't answer in time is told so`() {
        val serverSocket = ServerSocket(0, 1, loopback)
        sockets.add(serverSocket)
        val client = TailscaleSyncClient(
            deviceName = { "Pixel" },
            defaultPort = serverSocket.localPort,
            readTimeoutMillis = 200
        )
        // Connected, as the system accepts for it, but nothing ever reads the request
        client.pingPeer("127.0.0.1", key) shouldBe SyncPeerResult.Failure(SyncPeerError.TIMEOUT)
    }

    @Test
    fun `server stops and starts again`() {
        val server = startServer()
        val port = server.localPort!!
        server.isRunning shouldBe true
        // Starting twice is the same as once
        server.start() shouldBe port

        server.stop()
        server.isRunning shouldBe false
        server.localPort shouldBe null
        client(port).pingPeer("127.0.0.1", key) shouldBe SyncPeerResult.Failure(SyncPeerError.UNREACHABLE)
        server.stop()

        server.start()
        server.isRunning shouldBe true
        client(server).pingPeer("127.0.0.1", key).shouldBeInstanceOf<SyncPeerResult.Success<Long>>()
    }

    @Test
    fun `nothing is answered without a passphrase`() {
        val server = startServer(key = { null })
        client(server).pingPeer("127.0.0.1", key) shouldBe SyncPeerResult.Failure(SyncPeerError.REJECTED)
        received.shouldBeEmpty()
    }

    @Test
    fun `port can be given with the name of the device`() {
        val server = startServer()
        val port = server.localPort!!
        // Not the port that is used by default
        client(1).pingPeer("127.0.0.1:$port", key).shouldBeInstanceOf<SyncPeerResult.Success<Long>>()

        TailscaleSyncWire.PORT shouldBe 47835
        TailscaleSyncWire.SERVICE_TYPE shouldBe "_skysplit-sync._tcp."
        TailscaleSyncWire.parsePeer("hotpes-macbook-pro") shouldBe ("hotpes-macbook-pro" to 47835)
        TailscaleSyncWire.parsePeer(" brunos-s24-ultra.tail1234.ts.net ") shouldBe
            ("brunos-s24-ultra.tail1234.ts.net" to 47835)
        TailscaleSyncWire.parsePeer("100.96.171.48:5000") shouldBe ("100.96.171.48" to 5000)
        TailscaleSyncWire.parsePeer("macbook:notaport") shouldBe ("macbook:notaport" to 47835)
        TailscaleSyncWire.parsePeer("fd7a:115c:a1e0::1") shouldBe ("fd7a:115c:a1e0::1" to 47835)
        TailscaleSyncWire.parsePeer("[fd7a:115c:a1e0::1]:5000") shouldBe ("fd7a:115c:a1e0::1" to 5000)
        TailscaleSyncWire.parsePeer("[fd7a:115c:a1e0::1]") shouldBe ("fd7a:115c:a1e0::1" to 47835)
    }

    @Test
    fun `address that was found is one that can be added`() {
        TailscaleSyncWire.formatPeer("192.168.1.20", 47835) shouldBe "192.168.1.20"
        TailscaleSyncWire.formatPeer("fe80::1%wlan0", 47835) shouldBe "fe80::1%wlan0"
        listOf("192.168.1.20" to 5000, "fd7a:115c:a1e0::1" to 5000, "fe80::1%wlan0" to 47835).forEach { (host, port) ->
            TailscaleSyncWire.parsePeer(TailscaleSyncWire.formatPeer(host, port)) shouldBe (host to port)
        }
    }

    @Test
    fun `frames are read line by line`() {
        val input = ByteArrayInputStream("SKS1:first\nSKS1:sécond\r\n\nlast".toByteArray())
        TailscaleSyncWire.readFrame(input) shouldBe "SKS1:first"
        TailscaleSyncWire.readFrame(input) shouldBe "SKS1:sécond\r"
        TailscaleSyncWire.readFrame(input) shouldBe ""
        // Not ended by a line break, as the connection was closed
        TailscaleSyncWire.readFrame(input) shouldBe "last"
        TailscaleSyncWire.readFrame(input) shouldBe null

        val output = ByteArrayOutputStream()
        TailscaleSyncWire.writeFrame(output, "SKS1:abc")
        output.toString("UTF-8") shouldEndWith "\n"
        output.toString("UTF-8") shouldBe "SKS1:abc\n"
    }

    @Test
    fun `api keys are stripped off-tailnet when disallowed`() {
        val server = startServer()
        val result = client(server).syncWithPeer("127.0.0.1", key, phoneBundle, allowApiKeysOffTailnet = false)
            .shouldBeInstanceOf<SyncPeerResult.Success<SyncBundle>>()

        // Loopback is not in Tailscale's 100.64.0.0/10 range: cities still merge, keys stay off the wire
        received.single().second.apiKeys shouldBe null
        result.value.apiKeys shouldBe null
        result.value.cities.items shouldContainExactly listOf(madrid, oslo)
    }
}
