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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.breezyweather.domain.radar.RadarCamera
import org.breezyweather.domain.radar.RadarFrame
import org.breezyweather.domain.radar.RadarTimeline
import org.breezyweather.domain.radar.RateLimiter
import org.breezyweather.domain.radar.TileId
import org.breezyweather.domain.radar.WorldPoint
import org.breezyweather.sources.radar.json.RainViewerResult
import org.breezyweather.sources.radar.toTimeline
import org.junit.jupiter.api.Test
import java.io.IOException

class RadarTest {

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
}
