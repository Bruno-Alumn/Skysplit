/*
 * This file is part of Skysplit, a fork of Breezy Weather.
 *
 * Skysplit is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by the
 * Free Software Foundation, version 3 of the License.
 *
 * Skysplit is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Skysplit. If not, see <https://www.gnu.org/licenses/>.
 */

package org.breezyweather.radar

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.breezyweather.common.di.LEGACY_RADAR_CACHE_DIRECTORY
import org.breezyweather.common.di.createRadarClient
import org.breezyweather.common.di.createRadarTileCache
import org.breezyweather.common.di.deleteLegacyRadarCache
import org.breezyweather.domain.radar.RadarCamera
import org.breezyweather.domain.radar.RadarFlight
import org.breezyweather.domain.radar.RadarFrame
import org.breezyweather.domain.radar.RadarTimeline
import org.breezyweather.domain.radar.RateLimiter
import org.breezyweather.domain.radar.TileId
import org.breezyweather.domain.radar.WindParticles
import org.breezyweather.domain.radar.WindStream
import org.breezyweather.domain.radar.WorldPoint
import org.breezyweather.sources.radar.RadarRepository
import org.breezyweather.sources.radar.RadarTileDiskCache
import org.breezyweather.sources.radar.json.RainViewerResult
import org.breezyweather.sources.radar.toTimeline
import org.breezyweather.ui.compare.radar.RadarPreferences
import org.breezyweather.ui.compare.radar.RadarViewModel
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

class RadarTest {

    @TempDir
    lateinit var directory: File

    private var now = START

    private fun camera(latitude: Double, longitude: Double, zoom: Double = 7.0) =
        RadarCamera(WorldPoint.of(latitude, longitude), zoom)

    @Test
    fun `coordinates to tiles`() {
        // From the documentation of OpenStreetMap
        WorldPoint.of(51.51202, 0.02435).toTile(17) shouldBe TileId(17, 65544, 43582)
        WorldPoint.of(48.8566, 2.3522).toTile(7) shouldBe TileId(7, 64, 44)
        WorldPoint.of(-33.8688, 151.2093).toTile(5) shouldBe TileId(5, 29, 19)
        WorldPoint.of(0.0, 0.0).toTile(1) shouldBe TileId(1, 1, 1)
        WorldPoint.of(12.0, 34.0).toTile(0) shouldBe TileId(0, 0, 0)
    }

    @Test
    fun `poles and date line stay on the map`() {
        WorldPoint.of(90.0, 180.0).toTile(3) shouldBe TileId(3, 0, 0)
        WorldPoint.of(-90.0, -180.0).toTile(3) shouldBe TileId(3, 0, 7)
        WorldPoint.of(-90.0, 179.9).toTile(3) shouldBe TileId(3, 7, 7)
    }

    @Test
    fun `tiles to coordinates`() {
        listOf(48.8566 to 2.3522, -33.8688 to 151.2093, 64.1 to -21.9).forEach { (latitude, longitude) ->
            val point = WorldPoint.of(latitude, longitude)
            point.latitude shouldBe (latitude plusOrMinus 1e-9)
            point.longitude shouldBe (longitude plusOrMinus 1e-9)
        }
    }

    @Test
    fun `visible tiles fill the map`() {
        val tiles = camera(48.8566, 2.3522).getVisibleTiles(7, 1000.0, 600.0, 256.0)
        tiles.first().id shouldBe TileId(7, 64, 44)
        tiles.minOf { it.left }.let { it <= 0 && it > -256 } shouldBe true
        tiles.minOf { it.top }.let { it <= 0 && it > -256 } shouldBe true
        tiles.maxOf { it.left + it.size }.let { it >= 1000 && it < 1256 } shouldBe true
        tiles.maxOf { it.top + it.size }.let { it >= 600 && it < 856 } shouldBe true
        tiles.map { it.id }.distinct().size shouldBe tiles.size
        tiles.forEach { it.size shouldBe (256.0 plusOrMinus 1e-9) }
    }

    @Test
    fun `the world is round`() {
        val tiles = camera(0.0, 179.9, 3.0).getVisibleTiles(3, 300.0, 100.0, 256.0)
        tiles.map { it.id } shouldContainExactlyInAnyOrder
            listOf(TileId(3, 7, 3), TileId(3, 0, 3), TileId(3, 7, 4), TileId(3, 0, 4))
        // Just on the other side
        val (x, _) = camera(0.0, 179.0, 3.0).offsetOf(WorldPoint.of(0.0, -179.0), 256.0)
        x shouldBe (2.0 / 360 * 256 * 8 plusOrMinus 1e-6)
    }

    @Test
    fun `nothing beyond the poles`() {
        camera(85.0, 0.0, 3.0).getVisibleTiles(3, 200.0, 2000.0, 256.0).minOf { it.id.y } shouldBe 0
        camera(0.0, 0.0).getVisibleTiles(7, 0.0, 0.0, 256.0) shouldBe emptyList()
    }

    @Test
    fun `panning follows the finger`() {
        val before = camera(48.8566, 2.3522)
        val after = before.panBy(100.0, -50.0, 256.0)
        val (x, y) = after.offsetOf(before.center, 256.0)
        x shouldBe (100.0 plusOrMinus 1e-6)
        y shouldBe (-50.0 plusOrMinus 1e-6)
    }

    @Test
    fun `zooming keeps what is under the fingers`() {
        val before = camera(48.8566, 2.3522)
        val focus = before.panBy(-120.0, -80.0, 256.0).center
        before.offsetOf(focus, 256.0).first shouldBe (120.0 plusOrMinus 1e-6)

        val after = before.zoomBy(1.7, 120.0, 80.0, 256.0)
        val (x, y) = after.offsetOf(focus, 256.0)
        x shouldBe (120.0 plusOrMinus 1e-6)
        y shouldBe (80.0 plusOrMinus 1e-6)
    }

    @Test
    fun `zoom is limited, without moving the map`() {
        val before = camera(48.8566, 2.3522, RadarCamera.MAX_ZOOM)
        before.zoomBy(3.0, 200.0, 200.0, 256.0).let {
            it.zoom shouldBe RadarCamera.MAX_ZOOM
            it.center.x shouldBe (before.center.x plusOrMinus 1e-12)
        }
        before.zoomTo(0.0, tileSize = 256.0).zoom shouldBe RadarCamera.MIN_ZOOM
    }

    @Test
    fun `positions on the screen and places are the opposite of each other`() {
        val camera = camera(48.8566, 2.3522, 8.4)
        camera.pointAt(0.0, 0.0, 256.0) shouldBe camera.center
        listOf(140.0 to -90.0, -612.5 to 300.0, 0.0 to 77.0).forEach { (x, y) ->
            val (backX, backY) = camera.offsetOf(camera.pointAt(x, y, 256.0), 256.0)
            backX shouldBe (x plusOrMinus 1e-6)
            backY shouldBe (y plusOrMinus 1e-6)
        }
        // On the other side of the 180th meridian
        camera(0.0, 179.0, 3.0).pointAt(2.0 / 360 * 256 * 8, 0.0, 256.0).longitude shouldBe (-179.0 plusOrMinus 1e-6)
    }

    @Test
    fun `pinching keeps what is between the fingers there`() {
        val before = camera(48.8566, 2.3522)
        val under = before.pointAt(140.0, -90.0, 256.0)

        // Fingers went from (140, -90) to (170, -70) while getting away from each other
        val after = before.transformBy(30.0, 20.0, 1.6, 170.0, -70.0, 256.0)
        val (x, y) = after.offsetOf(under, 256.0)
        x shouldBe (170.0 plusOrMinus 1e-6)
        y shouldBe (-70.0 plusOrMinus 1e-6)
        after.zoom shouldBe (7.0 + ln(1.6) / ln(2.0) plusOrMinus 1e-9)

        // Whereas from the center of the map, it would go away from the fingers
        before.zoomBy(1.6, 0.0, 0.0, 256.0).offsetOf(under, 256.0).first shouldBe (140.0 * 1.6 plusOrMinus 1e-6)
    }

    @Test
    fun `a pinch made of many small moves does not drift`() {
        val before = camera(-33.8688, 151.2093, 5.0)
        var centroidX = 100.0
        var centroidY = 50.0
        val under = before.pointAt(centroidX, centroidY, 256.0)

        var camera = before
        repeat(60) { step ->
            // Not a straight line, and fingers get closer at the end
            val panX = 3.0 + step % 4
            val panY = -2.0 + step % 3
            centroidX += panX
            centroidY += panY
            camera = camera.transformBy(panX, panY, if (step < 40) 1.03 else 0.99, centroidX, centroidY, 256.0)
        }
        val (x, y) = camera.offsetOf(under, 256.0)
        x shouldBe (centroidX plusOrMinus 1e-6)
        y shouldBe (centroidY plusOrMinus 1e-6)
        camera.zoom shouldBe (5.0 + (40 * ln(1.03) + 20 * ln(0.99)) / ln(2.0) plusOrMinus 1e-9)
    }

    @Test
    fun `pinching beyond the limit only moves the map`() {
        val before = camera(48.8566, 2.3522, RadarCamera.MAX_ZOOM)
        val under = before.pointAt(140.0, -90.0, 256.0)
        val after = before.transformBy(30.0, 20.0, 2.5, 170.0, -70.0, 256.0)
        after.zoom shouldBe RadarCamera.MAX_ZOOM
        val (x, y) = after.offsetOf(under, 256.0)
        x shouldBe (170.0 plusOrMinus 1e-6)
        y shouldBe (-70.0 plusOrMinus 1e-6)

        // Fingers that are at the same place don’t say anything about the zoom
        listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY).forEach {
            before.zoomBy(it, 10.0, 10.0, 256.0) shouldBe before
            before.transformBy(30.0, 20.0, it, 170.0, -70.0, 256.0) shouldBe before.panBy(30.0, 20.0, 256.0)
        }
    }

    @Test
    fun `tapping twice zooms in around the finger`() {
        val before = camera(48.8566, 2.3522, 6.0)
        val under = before.pointAt(-200.0, 310.0, 256.0)
        // As the animation does it
        listOf(0.25, 0.5, 1.0).forEach { progress ->
            val after = before.zoomTo(6.0 + progress, -200.0, 310.0, 256.0)
            val (x, y) = after.offsetOf(under, 256.0)
            x shouldBe (-200.0 plusOrMinus 1e-6)
            y shouldBe (310.0 plusOrMinus 1e-6)
            after.zoom shouldBe 6.0 + progress
        }
    }

    @Test
    fun `going back to a location nearby is a straight line`() {
        val location = WorldPoint.of(48.8566, 2.3522)
        val start = RadarCamera(location, 9.3).panBy(300.0, -200.0, 256.0)
        start.isCenteredOn(location, 256.0) shouldBe false

        val flight = RadarFlight(start, location, start.zoom, 1500.0, 256.0)
        flight.dip shouldBe 0.0
        flight.cameraAt(0.0).let {
            it.zoom shouldBe start.zoom
            it.isCenteredOn(start.center, 256.0, 1e-6) shouldBe true
        }
        flight.cameraAt(0.5).let {
            val (x, y) = it.offsetOf(location, 256.0)
            x shouldBe (150.0 plusOrMinus 1e-6)
            y shouldBe (-100.0 plusOrMinus 1e-6)
            it.zoom shouldBe (start.zoom plusOrMinus 1e-9)
        }
        // Beyond the end as well, which a spring may do
        listOf(1.0, 1.2).forEach {
            flight.cameraAt(it).isCenteredOn(location, 256.0, 1e-6) shouldBe true
            flight.cameraAt(it).zoom shouldBe (start.zoom plusOrMinus 1e-9)
        }
    }

    @Test
    fun `going back to a location far away zooms out on the way`() {
        val paris = WorldPoint.of(48.8566, 2.3522)
        val start = camera(-33.8688, 151.2093, 8.0)
        val flight = RadarFlight(start, paris, 6.0, 1500.0, 256.0)
        (flight.dip > 0) shouldBe true

        val cameras = (0..40).map { flight.cameraAt(it / 40.0) }
        cameras.first().zoom shouldBe 8.0
        cameras.last().zoom shouldBe (6.0 plusOrMinus 1e-9)
        cameras.last().isCenteredOn(paris, 256.0, 1e-6) shouldBe true
        // Lower than both ends in the middle, but never beyond the limit
        cameras[20].zoom shouldBe (7.0 - flight.dip plusOrMinus 1e-9)
        (cameras.minOf { it.zoom } >= RadarCamera.MIN_ZOOM) shouldBe true
        (cameras[20].zoom < 6.0) shouldBe true

        // Always forward, and faster on the map when it’s zoomed out as the speed on the screen is the same
        val remaining = cameras.map { hypot(paris.x - it.center.x, paris.y - it.center.y) }
        remaining.zipWithNext().all { (before, after) -> after < before } shouldBe true
        val steps = remaining.zipWithNext { before, after -> before - after }
        (steps[20] > steps[0] * 4) shouldBe true
        (steps[20] > steps[39] * 2) shouldBe true

        // Not enough levels to zoom out by
        val low = RadarFlight(camera(-33.8688, 151.2093, 3.5), paris, 3.5, 300.0, 256.0)
        low.dip shouldBe (0.5 plusOrMinus 1e-9)
        low.cameraAt(0.5).zoom shouldBe (RadarCamera.MIN_ZOOM plusOrMinus 1e-9)
    }

    @Test
    fun `going back to a location takes the shortest way around the world`() {
        // From Tokyo to San Francisco
        val flight = RadarFlight(camera(35.68, 139.69, 6.0), WorldPoint.of(37.77, -122.42), 6.0, 1500.0, 256.0)
        val longitudes = (1..9).map { flight.cameraAt(it / 10.0).center.longitude }
        // Above the Pacific, not above Europe
        longitudes.all { abs(it) > 122 } shouldBe true
        flight.cameraAt(1.0).center.longitude shouldBe (-122.42 plusOrMinus 1e-6)
    }

    @Test
    fun `radar tiles are limited wherever the map is`() {
        listOf(3.0, 5.3, 7.0, 8.9, 11.0).forEach { zoom ->
            listOf(1080.0 to 1500.0, 2248.0 to 2400.0, 600.0 to 400.0).forEach { (width, height) ->
                val camera = camera(48.8566, 2.3522, zoom)
                val tileZoom = camera.getTileZoom(RadarTimeline.MAX_TILE_ZOOM, 9, width, height, 420.0)
                tileZoom shouldBeLessThanOrEqual RadarTimeline.MAX_TILE_ZOOM
                (0..10).forEach { step ->
                    camera.panBy(step * 97.0, step * 53.0, 420.0)
                        .getVisibleTiles(tileZoom, width, height, 420.0).size shouldBeLessThanOrEqual 9
                }
            }
        }
        camera(48.8566, 2.3522, 11.0).getTileZoom(7, 9, 1080.0, 1500.0, 420.0) shouldBe 7
    }

    private fun parse(text: String) = Json { ignoreUnknownKeys = true }.decodeFromString<RainViewerResult>(text)

    @Test
    fun `parses the answer of RainViewer`() {
        val timeline = parse(
            """{"version":"2.0","generated":1781740800,"host":"https://tilecache.rainviewer.com",
            "radar":{"past":[{"time":1781740200,"path":"/v2/radar/b"},{"time":1781739600,"path":"/v2/radar/a"}],
            "nowcast":[]},"satellite":{"infrared":[]}}"""
        ).toTimeline()

        timeline.frames shouldBe listOf(
            RadarFrame(1781739600000L, "/v2/radar/a"),
            RadarFrame(1781740200000L, "/v2/radar/b")
        )
        timeline.latestIndex shouldBe 1
        timeline.offsetInMinutes(0) shouldBe -10
        timeline.getTileUrl(timeline.frames[1], TileId(6, 33, 22)) shouldBe
            "https://tilecache.rainviewer.com/v2/radar/b/512/6/33/22/2/1_1.png"
    }

    @Test
    fun `forecast frames are after the past ones`() {
        val timeline = parse(
            """{"host":"https://tilecache.rainviewer.com","radar":{"past":[{"time":600,"path":"/a"}],
            "nowcast":[{"time":1200,"path":"/b"},{"time":1800,"path":"/c"}]}}"""
        ).toTimeline()
        timeline.frames.map { it.isForecast } shouldBe listOf(false, true, true)
        timeline.latestIndex shouldBe 0
        timeline.offsetInMinutes(2) shouldBe 20
        timeline.isLive(600_000L + 10 * 60_000L) shouldBe true
        timeline.isLive(600_000L + 60 * 60_000L) shouldBe false
    }

    @Test
    fun `an answer without any frame is an error`() {
        shouldThrow<IOException> { parse("{}").toTimeline() }
        shouldThrow<IOException> { parse("""{"host":"https://a.b","radar":{"past":[]}}""").toTimeline() }
        // Would send the location in clear
        shouldThrow<IOException> {
            parse("""{"host":"http://a.b","radar":{"past":[{"time":1,"path":"/a"}]}}""").toTimeline()
        }
    }

    @Test
    fun `frames around the current one are loaded first`() {
        fun timeline(size: Int) = RadarTimeline("https://a.b", List(size) { RadarFrame(it * 600_000L, "/$it") })

        // The animation starts again from the first one after the last one
        timeline(6).getLoadingOrder(5) shouldBe listOf(5, 0, 4, 1, 2, 3)
        timeline(6).getLoadingOrder(2) shouldBe listOf(2, 3, 1, 4, 5, 0)
        timeline(13).getLoadingOrder(12).take(3) shouldBe listOf(12, 0, 11)
        timeline(13).getLoadingOrder(12).sorted() shouldBe (0..12).toList()
        timeline(2).getLoadingOrder(1) shouldBe listOf(1, 0)
        timeline(1).getLoadingOrder(0) shouldBe listOf(0)
    }

    private fun cache(maxSize: Long = 1_000L) = RadarTileDiskCache(directory, maxSize) { now }

    private fun tile(size: Int, content: Int = 1) = ByteArray(size) { content.toByte() }

    private fun tileFiles() = directory.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".tile") }

    @Test
    fun `tiles are still there after starting again`() {
        val cache = cache()
        cache.get(MAP_TILE) shouldBe null
        cache.put(MAP_TILE, tile(100, 7), HOUR)
        cache.put(RADAR_TILE, tile(50, 9), HOUR)
        cache.get(MAP_TILE)?.toList() shouldBe tile(100, 7).toList()

        val restarted = cache()
        restarted.count shouldBe 2
        restarted.size shouldBe 150L
        restarted.get(MAP_TILE)?.toList() shouldBe tile(100, 7).toList()
        restarted.get(RADAR_TILE)?.toList() shouldBe tile(50, 9).toList()
        restarted.get("https://tile.openstreetmap.org/7/64/45.png") shouldBe null
        // Nothing else, such as a file that is being written
        directory.listFiles().orEmpty().size shouldBe 2
    }

    @Test
    fun `tiles of the radar expire long before those of the map`() {
        val cache = cache()
        cache.put(MAP_TILE, tile(100), RadarTileDiskCache.MAP_TIME_TO_LIVE)
        cache.put(RADAR_TILE, tile(100), RadarTileDiskCache.RADAR_TIME_TO_LIVE)

        now += 20 * 60_000L - 1
        cache.get(RADAR_TILE) shouldNotBe null
        now += 1
        cache.get(RADAR_TILE) shouldBe null
        cache.get(MAP_TILE) shouldNotBe null
        // Not only ignored
        tileFiles().size shouldBe 1
        cache.size shouldBe 100L

        now = START + 7 * 24 * HOUR - 1
        cache.get(MAP_TILE) shouldNotBe null
        now += 1
        cache.get(MAP_TILE) shouldBe null
        tileFiles().size shouldBe 0
        cache.size shouldBe 0L
    }

    @Test
    fun `expired tiles are removed when starting again`() {
        cache().let {
            it.put(MAP_TILE, tile(100), RadarTileDiskCache.MAP_TIME_TO_LIVE)
            it.put(RADAR_TILE, tile(100), RadarTileDiskCache.RADAR_TIME_TO_LIVE)
        }
        now += HOUR
        val restarted = cache()
        restarted.count shouldBe 1
        restarted.size shouldBe 100L
        tileFiles().size shouldBe 1
        restarted.get(RADAR_TILE) shouldBe null
        // Reading it doesn’t make it live longer
        now = START + 7 * 24 * HOUR - 1
        restarted.get(MAP_TILE) shouldNotBe null
        now += 1
        restarted.get(MAP_TILE) shouldBe null
    }

    @Test
    fun `tiles are not trusted when the clock went backwards`() {
        val cache = cache()
        cache.put(RADAR_TILE, tile(100), RadarTileDiskCache.RADAR_TIME_TO_LIVE)
        // Nothing tells how old it is: it could be kept forever
        now -= HOUR
        cache.get(RADAR_TILE) shouldBe null
        cache().count shouldBe 0
    }

    @Test
    fun `least recently used tiles are removed when there are too many of them`() {
        val cache = cache(maxSize = 300)
        listOf("a", "b", "c").forEach {
            cache.put(it, tile(100), HOUR)
            now += 1_000
        }
        cache.size shouldBe 300L
        // The oldest one, but used since then
        cache.get("a") shouldNotBe null
        now += 1_000

        cache.put("d", tile(100), HOUR)
        cache.get("b") shouldBe null
        cache.size shouldBe 300L
        tileFiles().size shouldBe 3
        listOf("a", "c", "d").forEach { cache.get(it) shouldNotBe null }

        // Several of them if needed
        now += 1_000
        cache.put("e", tile(250), HOUR)
        cache.count shouldBe 1
        cache.size shouldBe 250L
        tileFiles().size shouldBe 1
        cache.get("e") shouldNotBe null
    }

    @Test
    fun `the order tiles were used in is kept after starting again`() {
        cache(maxSize = 300).let { cache ->
            listOf("a", "b", "c").forEach {
                cache.put(it, tile(100), HOUR)
                now += 1_000
            }
            listOf("b", "a").forEach {
                cache.get(it) shouldNotBe null
                now += 1_000
            }
        }

        val restarted = cache(maxSize = 300)
        restarted.put("d", tile(100), HOUR)
        restarted.get("c") shouldBe null
        now += 1_000
        restarted.put("e", tile(100), HOUR)
        restarted.get("b") shouldBe null
        listOf("a", "d", "e").forEach {
            restarted.get(it) shouldNotBe null
            now += 1_000
        }

        // A smaller limit applies to what is already there
        cache(maxSize = 100).let {
            it.count shouldBe 1
            it.get("e") shouldNotBe null
        }
    }

    @Test
    fun `expired tiles are removed first when there are too many of them`() {
        val cache = cache(maxSize = 300)
        cache.put("map 1", tile(100), RadarTileDiskCache.MAP_TIME_TO_LIVE)
        now += 1_000
        cache.put("map 2", tile(100), RadarTileDiskCache.MAP_TIME_TO_LIVE)
        now += 1_000
        // The most recently used one
        cache.put("radar", tile(100), RadarTileDiskCache.RADAR_TIME_TO_LIVE)

        now += HOUR
        cache.put("map 3", tile(100), RadarTileDiskCache.MAP_TIME_TO_LIVE)
        cache.count shouldBe 3
        listOf("map 1", "map 2", "map 3").forEach { cache.get(it) shouldNotBe null }
    }

    @Test
    fun `a tile replaces the previous one, unless it is too big`() {
        val cache = cache(maxSize = 300)
        cache.put("a", tile(100, 1), HOUR)
        cache.put("a", tile(120, 2), HOUR)
        cache.size shouldBe 120L
        cache.get("a")?.toList() shouldBe tile(120, 2).toList()
        tileFiles().size shouldBe 1

        cache.put("b", tile(301), HOUR)
        cache.get("b") shouldBe null
        cache.get("a") shouldNotBe null
        // Better nothing than the previous one
        cache.put("a", tile(301), HOUR)
        cache.get("a") shouldBe null

        cache.put("c", tile(10), HOUR)
        cache.remove("c")
        cache.get("c") shouldBe null
        cache.put("d", tile(10), 0)
        cache.get("d") shouldBe null
        cache.size shouldBe 0L
        tileFiles().size shouldBe 0
    }

    @Test
    fun `files that are not tiles don't break anything`() {
        File(directory, "0123abcd.tmp").writeBytes(tile(40))
        File(directory, "0123abcd_zz.tile").writeBytes(tile(40))
        File(directory, "0123abcd_!_1.tile").writeBytes(tile(40))
        File(directory, "notes.txt").writeText("Not a tile")
        File(directory, "folder.tile").mkdir()

        val cache = cache()
        cache.count shouldBe 0
        cache.size shouldBe 0L
        // What an interrupted launch left is removed, the rest is none of its business
        directory.list().orEmpty().toList() shouldContainExactlyInAnyOrder listOf("notes.txt", "folder.tile")

        // When the system frees space
        cache.put(MAP_TILE, tile(100), HOUR)
        tileFiles().forEach { it.delete() }
        cache.get(MAP_TILE) shouldBe null
        cache.size shouldBe 0L
        directory.deleteRecursively()
        cache.put(MAP_TILE, tile(100), HOUR)
        cache.get(MAP_TILE) shouldNotBe null
        cache().get(MAP_TILE) shouldNotBe null
    }

    @Test
    fun `wind goes away from where it comes from`() {
        // From the north, so to the bottom of the map
        listOf(
            0.0 to (0.0 to 1.0),
            90.0 to (-1.0 to 0.0),
            180.0 to (0.0 to -1.0),
            270.0 to (1.0 to 0.0),
            225.0 to (sqrt(0.5) to -sqrt(0.5)),
            360.0 to (0.0 to 1.0)
        ).forEach { (direction, expected) ->
            val stream = WindStream(direction, 5.0)
            stream.x shouldBe (expected.first plusOrMinus 1e-9)
            stream.y shouldBe (expected.second plusOrMinus 1e-9)
        }
        (0..360 step 7).forEach {
            val stream = WindStream(it.toDouble(), 5.0)
            hypot(stream.x, stream.y) shouldBe (1.0 plusOrMinus 1e-9)
        }
    }

    @Test
    fun `stronger wind is drawn faster, up to a point`() {
        val paces = listOf(0.3, 1.0, 5.0, 12.0, 30.0).map { WindStream(0.0, it).pace }
        paces.zipWithNext().all { (slower, faster) -> faster > slower } shouldBe true
        (paces.first() > 0) shouldBe true
        // A quarter of the speed is half as fast, so that a breeze can be seen
        WindStream(0.0, 7.5).pace shouldBe (0.5 plusOrMinus 1e-9)
        WindStream(0.0, 30.0).pace shouldBe 1.0
        WindStream(0.0, 80.0).pace shouldBe 1.0
        WindStream(0.0, 5.0).isCalm shouldBe false

        listOf(0.0, 0.29, -3.0, Double.NaN).forEach {
            WindStream(0.0, it).isCalm shouldBe true
            WindStream(0.0, it).pace shouldBe 0.0
        }
    }

    @Test
    fun `particles follow the wind, and appear again somewhere else`() {
        val particles = WindParticles(24, seed = 3)
        val particle = WindParticles.Particle()
        val velocityX = 0.21
        val velocityY = -0.13
        val step = 0.01

        // Distance on a map that has no edge
        fun wrap(distance: Double) = (distance + 0.5).mod(1.0) - 0.5

        val paces = (0 until particles.count).map { index ->
            var jumps = 0
            var maxOpacity = 0.0
            val paces = mutableListOf<Double>()
            particles.locate(index, 0.0, velocityX, velocityY, particle)
            // Two lives
            for (number in 1..(2 * WindParticles.LIFETIME / step).roundToInt()) {
                val previousX = particle.x
                val previousY = particle.y
                particles.locate(index, number * step, velocityX, velocityY, particle)
                (particle.x in 0.0..1.0 && particle.y in 0.0..1.0) shouldBe true
                (particle.opacity in 0.0..1.0) shouldBe true
                maxOpacity = maxOf(maxOpacity, particle.opacity)

                val paceX = wrap(particle.x - previousX) / (velocityX * step)
                val paceY = wrap(particle.y - previousY) / (velocityY * step)
                if (abs(paceX - paceY) < 1e-6) {
                    paces.add(paceX)
                } else {
                    jumps++
                    // It can’t be seen when it does
                    (particle.opacity < 0.02) shouldBe true
                }
            }
            jumps shouldBe 2
            (maxOpacity > 0.99) shouldBe true
            // Always the same for a given particle
            (paces.max() - paces.min() < 1e-6) shouldBe true
            (paces.first() in WindParticles.MIN_PACE..WindParticles.MAX_PACE) shouldBe true
            paces.first()
        }
        // Some are faster than others, otherwise it would look like a picture that is moved
        (paces.max() - paces.min() > 0.3) shouldBe true
    }

    @Test
    fun `particles only depend on the time`() {
        fun locate(particles: WindParticles, index: Int, time: Double) = WindParticles.Particle().let {
            particles.locate(index, time, 0.2, 0.1, it)
            Triple(it.x, it.y, it.opacity)
        }

        val particles = WindParticles(32, seed = 1)
        val later = (0 until 32).map { locate(particles, it, 12.34) }
        // Whatever was asked before, and with another instance
        (0 until 32).forEach { locate(particles, it, 99.9) }
        (0 until 32).map { locate(particles, it, 12.34) } shouldBe later
        (0 until 32).map { locate(WindParticles(32, seed = 1), it, 12.34) } shouldBe later
        (0 until 32).map { locate(WindParticles(32, seed = 2), it, 12.34) } shouldNotBe later

        // All over the map, not at the same time
        later.map { it.first }.distinct().size shouldBe 32
        (later.maxOf { it.first } - later.minOf { it.first } > 0.5) shouldBe true
        (later.maxOf { it.second } - later.minOf { it.second } > 0.5) shouldBe true
        (later.maxOf { it.third } - later.minOf { it.third } > 0.5) shouldBe true

        // The wind changes where they are, not when they appear
        (0 until 32).map { index ->
            WindParticles.Particle().also { particles.locate(index, 12.34, -0.4, 0.0, it) }.opacity
        } shouldBe later.map { it.third }
    }

    @Test
    fun `tiles are only kept once on the device`() {
        // No cache of HTTP responses next to the one of tiles
        createRadarClient().cache shouldBe null

        val legacyCache = File(directory, LEGACY_RADAR_CACHE_DIRECTORY).apply { mkdirs() }
        File(legacyCache, "journal").writeText("libcore.io.DiskLruCache")
        File(directory, "compare").mkdirs()
        createRadarTileCache(directory).put(MAP_TILE, tile(100, 7), HOUR)

        deleteLegacyRadarCache(directory)
        legacyCache.exists() shouldBe false
        // Nothing else is removed
        directory.list().orEmpty().toList() shouldContainExactlyInAnyOrder
            listOf("compare", RadarTileDiskCache.DIRECTORY_NAME)
        createRadarTileCache(directory).get(MAP_TILE)?.toList() shouldBe tile(100, 7).toList()

        // Nothing to remove the next time
        deleteLegacyRadarCache(directory)
        createRadarTileCache(directory).count shouldBe 1
    }

    /**
     * What is kept on the device between two launches
     */
    private class MemoryStore : RadarPreferences.Store {
        val values = HashMap<String, Any>()

        override fun getBoolean(key: String, defaultValue: Boolean) = values[key] as? Boolean ?: defaultValue

        override fun putBoolean(key: String, value: Boolean) {
            values[key] = value
        }

        override fun getInt(key: String, defaultValue: Int) = values[key] as? Int ?: defaultValue

        override fun putInt(key: String, value: Int) {
            values[key] = value
        }
    }

    @Test
    fun `wind is displayed at normal speed until something else is chosen`() {
        val preferences = RadarPreferences(MemoryStore())
        preferences.isWindVisible shouldBe true
        preferences.playbackSpeed shouldBe 1
    }

    @Test
    fun `what was chosen on the radar is still there after starting again`() {
        val store = MemoryStore()
        RadarPreferences(store).apply {
            isWindVisible = false
            playbackSpeed = 2
        }
        RadarPreferences(store).apply {
            isWindVisible shouldBe false
            playbackSpeed shouldBe 2
            // One of them doesn’t change the other one
            isWindVisible = true
        }
        RadarPreferences(store).apply {
            isWindVisible shouldBe true
            playbackSpeed shouldBe 2
            playbackSpeed = 1
        }
        RadarPreferences(store).playbackSpeed shouldBe 1
    }

    @Test
    fun `a speed that does not exist is never kept`() {
        val store = MemoryStore()
        store.putInt(RadarPreferences.KEY_PLAYBACK_SPEED, 7)
        RadarPreferences(store).playbackSpeed shouldBe 1

        RadarPreferences(store).playbackSpeed = 2
        RadarPreferences(store).playbackSpeed = 0
        store.values[RadarPreferences.KEY_PLAYBACK_SPEED] shouldBe 1
        // Something else was saved with this name
        store.values[RadarPreferences.KEY_PLAYBACK_SPEED] = "fast"
        store.values[RadarPreferences.KEY_WIND_VISIBLE] = 0
        RadarPreferences(store).playbackSpeed shouldBe 1
        RadarPreferences(store).isWindVisible shouldBe true
    }

    @Test
    fun `speeds follow each other, back to the first one`() {
        RadarPreferences.SPEEDS shouldBe listOf(1, 2)
        RadarPreferences.nextSpeed(1) shouldBe 2
        RadarPreferences.nextSpeed(2) shouldBe 1
        RadarPreferences.nextSpeed(7) shouldBe 1
    }

    @Test
    fun `the radar opens with what was chosen the last time`() {
        val store = MemoryStore()
        val repository = mockk<RadarRepository>(relaxed = true)
        RadarViewModel(repository, RadarPreferences(store)).apply {
            isWindVisible shouldBe true
            playbackSpeed shouldBe 1

            isWindVisible = false
            playbackSpeed = 2
            // At once, without waiting for the next launch
            isWindVisible shouldBe false
            playbackSpeed shouldBe 2
            // Not a speed
            playbackSpeed = 5
            playbackSpeed shouldBe 1
            playbackSpeed = 2
        }
        RadarViewModel(repository, RadarPreferences(store)).apply {
            isWindVisible shouldBe false
            playbackSpeed shouldBe 2
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `requests wait when there are too many of them`() = runTest {
        val limiter = RateLimiter(3, 1_000L) { currentTime }
        val times = List(7) {
            limiter.acquire()
            currentTime
        }
        times shouldBe listOf(0L, 0L, 0L, 1_000L, 1_000L, 1_000L, 2_000L)
    }

    companion object {
        // 2026-06-18
        private const val START = 1_781_740_800_000L
        private const val HOUR = 3_600_000L
        private const val MAP_TILE = "https://tile.openstreetmap.org/7/64/44.png"
        private const val RADAR_TILE = "https://tilecache.rainviewer.com/v2/radar/b/512/6/33/22/2/1_1.png"
    }
}
