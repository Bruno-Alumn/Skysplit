package io.github.brunoalumn.skysplit.ui.radar

import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.RadarFrame
import io.github.brunoalumn.skysplit.core.model.WindUnit
import io.github.brunoalumn.skysplit.data.network.RadarPreloadPolicy
import io.github.brunoalumn.skysplit.ui.sheets.deduplicateSearchResults
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RadarMathTest {

    @Test
    fun `web mercator projection round trips accurately across hemispheres`() {
        val points = listOf(
            GeoPoint(0.0, 0.0),
            GeoPoint(52.52, 13.405),
            GeoPoint(35.6762, 139.6503),
            GeoPoint(-33.8688, 151.2093),
            GeoPoint(-23.5505, -46.6333),
            GeoPoint(64.1466, -21.9426),
        )
        for (zoom in listOf(3.0, 6.5, 9.25, 12.0)) {
            for (pt in points) {
                val tile = RadarMath.latLonToWorldTile(pt.latitude, pt.longitude, zoom)
                val restored = RadarMath.worldTileToLatLon(tile.x, tile.y, zoom)
                assertEquals(pt.latitude, restored.latitude, 1e-6, "lat mismatch at zoom=$zoom")
                assertEquals(pt.longitude, restored.longitude, 1e-6, "lon mismatch at zoom=$zoom")
            }
        }
    }

    @Test
    fun `origin at equator and prime meridian maps to exact world center`() {
        val tile = RadarMath.latLonToWorldTile(0.0, 0.0, 4.0)
        assertEquals(8.0, tile.x, 1e-9)
        assertEquals(8.0, tile.y, 1e-9)
    }

    @Test
    fun `zoomAroundFocalPoint keeps focal coordinate pinned on screen`() {
        val startCenter = GeoPoint(48.8566, 2.3522)
        val tileSizePx = 256f
        val focalOffsetX = 120f
        val focalOffsetY = -85f

        val oldCenterTile = RadarMath.latLonToWorldTile(startCenter.latitude, startCenter.longitude, 7.0)
        val focalGeoBefore = RadarMath.worldTileToLatLon(
            oldCenterTile.x + focalOffsetX / tileSizePx,
            oldCenterTile.y + focalOffsetY / tileSizePx,
            7.0,
        )

        val (newCenter, newZoom) = RadarMath.zoomAroundFocalPoint(
            center = startCenter,
            currentZoom = 7.0,
            targetZoom = 9.0,
            focalOffsetFromCenterPxX = focalOffsetX,
            focalOffsetFromCenterPxY = focalOffsetY,
            tileDrawSizePx = tileSizePx,
        )

        assertEquals(9.0, newZoom, 1e-9)
        val (screenX, screenY) = RadarMath.geoToScreenOffset(
            point = focalGeoBefore,
            center = newCenter,
            zoom = newZoom,
            viewportWidthPx = 1000f,
            viewportHeightPx = 1000f,
            tileDrawSizePx = tileSizePx,
        )
        assertEquals(500f + focalOffsetX, screenX, 0.5f)
        assertEquals(500f + focalOffsetY, screenY, 0.5f)
    }

    @Test
    fun `panCenter moves west when dragging east`() {
        val center = GeoPoint(51.5074, -0.1278)
        val panned = RadarMath.panCenter(
            center = center,
            zoom = 7.0,
            dragPxX = 256f,
            dragPxY = 0f,
            tileDrawSizePx = 256f,
        )
        assertTrue(panned.longitude < center.longitude)
        assertEquals(center.latitude, panned.latitude, 1e-6)
    }

    @Test
    fun `computeVisibleTiles returns bounded visible tiles and disjoint 1-tile prefetch ring`() {
        val grid = RadarMath.computeVisibleTiles(
            center = GeoPoint(52.52, 13.405),
            zoom = 7.35,
            viewportWidthPx = 800f,
            viewportHeightPx = 1200f,
            tileDrawSizePx = 256f,
            maxTileZoom = 12,
            includePrefetchRing = true,
        )
        assertEquals(7, grid.tileZoom)
        assertTrue(grid.visible.isNotEmpty())
        assertTrue(grid.visible.size <= 25)
        assertTrue(grid.prefetch.isNotEmpty())

        val visibleCoords = grid.visible.map { it.coord }.toSet()
        assertTrue(grid.prefetch.none { it in visibleCoords })
        assertTrue(grid.visible.all { it.coord.x in 0 until 128 && it.coord.y in 0 until 128 })
    }

    @Test
    fun `computeVisibleTiles respects RainViewer max zoom cap and wraps antimeridian`() {
        val grid = RadarMath.computeVisibleTiles(
            center = GeoPoint(10.0, 179.9),
            zoom = 10.5,
            viewportWidthPx = 600f,
            viewportHeightPx = 600f,
            tileDrawSizePx = 256f,
            maxTileZoom = RadarMath.RAINVIEWER_MAX_ZOOM,
        )
        assertEquals(RadarMath.RAINVIEWER_MAX_ZOOM, grid.tileZoom)
        val xValues = grid.visible.map { it.coord.x }.toSet()
        assertTrue(0 in xValues || 127 in xValues)
        assertTrue(grid.visible.all { it.coord.x in 0 until 128 })
    }

    @Test
    fun `tile url builders format OSM and RainViewer endpoints cleanly`() {
        val coord = TileCoord(z = 7, x = 68, y = 42)
        assertEquals(
            "https://tile.openstreetmap.org/7/68/42.png",
            RadarMath.osmTileUrl(coord),
        )
        assertEquals(
            "https://tilecache.rainviewer.com/v2/radar/1700000000/512/7/68/42/2/1_1.png",
            RadarMath.rainViewerTileUrl(
                host = "https://tilecache.rainviewer.com/",
                framePath = "/v2/radar/1700000000",
                coord = coord,
            ),
        )
    }

    @Test
    fun `formatRadarTimestamp distinguishes past, live now, and forecast frames`() {
        val baseSec = 1_700_000_000L
        val frames = listOf(
            RadarFrame(epochSeconds = baseSec - 2400L, path = "/p1", isForecast = false),
            RadarFrame(epochSeconds = baseSec, path = "/p2", isForecast = false),
            RadarFrame(epochSeconds = baseSec + 1200L, path = "/f1", isForecast = true),
        )
        val nowMillis = baseSec * 1000L + 5 * 60_000L

        val pastLabel = RadarMath.formatRadarTimestamp(frames, 0, nowMillis, "UTC", use24Hour = true)
        assertNotNull(pastLabel)
        assertEquals("40 min ago", pastLabel!!.relativeText)
        assertFalse(pastLabel.isForecast)
        assertFalse(pastLabel.isNow)

        val nowLabel = RadarMath.formatRadarTimestamp(frames, 1, nowMillis, "UTC", use24Hour = true)
        assertNotNull(nowLabel)
        assertEquals("Now", nowLabel!!.relativeText)
        assertTrue(nowLabel.isNow)
        assertFalse(nowLabel.isForecast)

        val forecastLabel = RadarMath.formatRadarTimestamp(frames, 2, nowMillis, "UTC", use24Hour = true)
        assertNotNull(forecastLabel)
        assertEquals("+20 min", forecastLabel!!.relativeText)
        assertTrue(forecastLabel.isForecast)
        assertFalse(forecastLabel.isNow)
    }

    @Test
    fun `wind formatting converts SI meters per second and cardinal directions`() {
        assertEquals("N", RadarMath.windDirectionCardinal(0.0))
        assertEquals("NE", RadarMath.windDirectionCardinal(45.0))
        assertEquals("NW", RadarMath.windDirectionCardinal(315.0))
        assertEquals("N", RadarMath.windDirectionCardinal(355.0))
        assertEquals(180.0, RadarMath.downwindBearingDegrees(0.0), 1e-6)
        assertEquals(90.0, RadarMath.downwindBearingDegrees(270.0), 1e-6)

        assertEquals("36 km/h", RadarMath.formatWindSpeed(10.0, WindUnit.KMH))
        assertEquals("22 mph", RadarMath.formatWindSpeed(10.0, WindUnit.MPH))
        assertEquals("19 kt", RadarMath.formatWindSpeed(10.0, WindUnit.KNOTS))
        assertEquals("10 m/s", RadarMath.formatWindSpeed(10.0, WindUnit.MS))
    }

    @Test
    fun `deduplicateSearchResults collapses identical city entries while keeping distinct locations`() {
        val dupA = City(id = "1", name = "Springfield", region = "Illinois", country = "USA", latitude = 39.7817, longitude = -89.6501)
        val dupB = City(id = "2", name = "Springfield", region = "Illinois", country = "USA", latitude = 39.7820, longitude = -89.6502)
        val distinct = City(id = "3", name = "Springfield", region = "Missouri", country = "USA", latitude = 37.2090, longitude = -93.2923)

        val result = deduplicateSearchResults(listOf(dupA, dupB, distinct))
        assertEquals(2, result.size)
        assertEquals("1", result[0].id)
        assertEquals("3", result[1].id)
    }

    @Test
    fun `adjacentFrameIndices preloads neighbors only on Wi-Fi`() {
        assertEquals(emptyList<Int>(), RadarMath.adjacentFrameIndices(frameCount = 12, activeIndex = 5, allowWifiPreload = false))
        assertEquals(listOf(6, 4, 7), RadarMath.adjacentFrameIndices(frameCount = 12, activeIndex = 5, allowWifiPreload = true))
        assertEquals(listOf(0, 10, 1), RadarMath.adjacentFrameIndices(frameCount = 12, activeIndex = 11, allowWifiPreload = true))
        assertEquals(listOf(1), RadarMath.adjacentFrameIndices(frameCount = 2, activeIndex = 0, allowWifiPreload = true))
        assertEquals(emptyList<Int>(), RadarMath.adjacentFrameIndices(frameCount = 1, activeIndex = 0, allowWifiPreload = true))

        assertTrue(RadarPreloadPolicy.allowsAdjacentPreload(hasInternet = true, isWifiOrEthernet = true, isNotMetered = true))
        assertFalse(RadarPreloadPolicy.allowsAdjacentPreload(hasInternet = true, isWifiOrEthernet = false, isNotMetered = true))
        assertFalse(RadarPreloadPolicy.allowsAdjacentPreload(hasInternet = true, isWifiOrEthernet = true, isNotMetered = false))
        assertFalse(RadarPreloadPolicy.allowsAdjacentPreload(hasInternet = false, isWifiOrEthernet = true, isNotMetered = true))
    }

    @Test
    fun `compact relative offsets and calibrated intensity scale format cleanly`() {
        assertEquals("-2h", RadarMath.formatCompactRelativeOffset(-120))
        assertEquals("-1h30m", RadarMath.formatCompactRelativeOffset(-90))
        assertEquals("-40m", RadarMath.formatCompactRelativeOffset(-40))
        assertEquals("Now", RadarMath.formatCompactRelativeOffset(0))
        assertEquals("+20m", RadarMath.formatCompactRelativeOffset(20))
        assertEquals("+1h", RadarMath.formatCompactRelativeOffset(60))

        assertEquals(10, RadarMath.UNIVERSAL_BLUE_BANDS.size)
        assertEquals(4, RadarMath.CALIBRATED_INTENSITY_STOPS.size)
        assertEquals("mm/h", RadarMath.precipRateUnitLabel(PrecipUnit.MM))
        assertEquals("in/h", RadarMath.precipRateUnitLabel(PrecipUnit.INCHES))
    }

    @Test
    fun `geoToTilePixel and Universal Blue pixel estimator classify echoes accurately`() {
        val (coord, px, py) = RadarMath.geoToTilePixel(GeoPoint(0.0, 0.0), tileZoom = 7, tileSizePx = 512)
        assertEquals(TileCoord(z = 7, x = 64, y = 64), coord)
        assertEquals(0, px)
        assertEquals(0, py)

        assertNull(RadarMath.estimateRateMmHFromPixel(0x00000000))
        assertEquals(0.5, RadarMath.estimateRateMmHFromPixel(0xFF00A3E0.toInt()))
        assertEquals(2.5, RadarMath.estimateRateMmHFromPixel(0xFF005588.toInt()))
        assertEquals(8.0, RadarMath.estimateRateMmHFromPixel(0xFFFFAA00.toInt()))
        assertEquals(25.0, RadarMath.estimateRateMmHFromPixel(0xFFC10000.toInt()))
        assertEquals(50.0, RadarMath.estimateRateMmHFromPixel(0xFFFF77FF.toInt()))
    }

    @Test
    fun `computeRangeRings adapts dynamically to zoom and metric vs imperial units`() {
        val density = 3f
        val tilePx = RadarMath.BASE_TILE_DP * density
        val metric = RadarMath.computeRangeRings(
            latitude = 47.37,
            zoom = 7.0,
            tileDrawSizePx = tilePx,
            density = density,
            useImperial = false,
        )
        assertNotNull(metric)
        assertTrue(metric!!.innerMeters < metric.outerMeters)
        assertTrue(metric.innerLabel.endsWith(" km"))
        assertTrue(metric.outerLabel.endsWith(" km"))
        assertTrue(metric.innerRadiusPx < metric.outerRadiusPx)

        val imperial = RadarMath.computeRangeRings(
            latitude = 40.71,
            zoom = 7.0,
            tileDrawSizePx = tilePx,
            density = density,
            useImperial = true,
        )
        assertNotNull(imperial)
        assertTrue(imperial!!.innerLabel.endsWith(" mi"))
        assertTrue(imperial.outerLabel.endsWith(" mi"))

        // Zooming in selects smaller ground-distance rings
        val zoomedIn = RadarMath.computeRangeRings(
            latitude = 47.37,
            zoom = 10.0,
            tileDrawSizePx = tilePx,
            density = density,
            useImperial = false,
        )
        assertNotNull(zoomedIn)
        assertTrue(zoomedIn!!.outerMeters < metric.outerMeters)
    }

    @Test
    fun `estimateStormTrack detects coherent cell drift and rejects dry or stationary frames`() {
        val n = 24
        fun blobGrid(cx: Int, cy: Int): DoubleArray {
            val g = DoubleArray(n * n)
            for (y in 0 until n) {
                for (x in 0 until n) {
                    val d2 = (x - cx) * (x - cx) + (y - cy) * (y - cy)
                    if (d2 <= 9) g[y * n + x] = 2.0 / (1.0 + d2 * 0.25)
                }
            }
            return g
        }

        // Cell shifts +2 east, -2 north over 1200 s with 5000 m per cell -> NE (~45°), speed ~11.785 m/s
        val prev = blobGrid(10, 12)
        val currNE = blobGrid(12, 10)
        val track = RadarMath.estimateStormTrack(
            prevGrid = prev,
            currGrid = currNE,
            gridSize = n,
            metersPerCell = 5_000.0,
            deltaSeconds = 1_200.0,
        )
        assertNotNull(track)
        assertEquals(45.0, track!!.bearingToDegrees, 1.0)
        assertEquals(kotlin.math.hypot(2.0, 2.0) * 5_000.0 / 1_200.0, track.speedMs, 0.05)
        assertTrue(track.correlation > 0.9)

        // Stationary cell -> null
        assertNull(RadarMath.estimateStormTrack(prev, prev, n, 5_000.0, 1_200.0))

        // Dry frames -> null
        val empty = DoubleArray(n * n)
        assertNull(RadarMath.estimateStormTrack(empty, empty, n, 5_000.0, 1_200.0))
    }

    @Test
    fun `placeCityPins projects visible saved cities and prevents overlaps`() {
        val paris = GeoPoint(48.8566, 2.3522)
        val candidates = listOf(
            // Nearly overlapping active city -> skipped
            RadarCityPinCandidate("near", GeoPoint(48.86, 2.36), "Near"),
            // Distinct nearby city inside viewport -> placed
            RadarCityPinCandidate("rouen", GeoPoint(49.4432, 1.0999), "Rouen"),
            // Very close to Rouen -> skipped to prevent overlap
            RadarCityPinCandidate("rouen_dup", GeoPoint(49.45, 1.11), "RouenDup"),
            // Far offscreen city -> skipped
            RadarCityPinCandidate("tokyo", GeoPoint(35.6762, 139.6503), "Tokyo"),
        )
        val placed = RadarMath.placeCityPins(
            candidates = candidates,
            activeMarkerPoint = paris,
            center = paris,
            zoom = 7.0,
            viewportWidthPx = 1080f,
            viewportHeightPx = 1920f,
            tileDrawSizePx = 768f,
            minSpacingX = 240f,
            minSpacingY = 96f,
        )
        assertEquals(1, placed.size)
        assertEquals("rouen", placed.first().id)
        assertEquals("Rouen", placed.first().payload)
    }

    @Test
    fun `radar math guards NaN and Infinity cleanly without throwing or propagating NaN`() {
        assertEquals(RadarMath.DEFAULT_ZOOM.toDouble(), RadarMath.clampZoom(Double.NaN))
        assertEquals(RadarMath.DEFAULT_ZOOM, RadarMath.clampZoom(Float.POSITIVE_INFINITY))
        assertEquals(0.0, RadarMath.clampLatitude(Double.NaN))
        assertEquals(0.0, RadarMath.wrapLongitude(Double.NEGATIVE_INFINITY))
        assertEquals("N", RadarMath.windDirectionCardinal(Double.NaN))
        assertEquals(0.0, RadarMath.downwindBearingDegrees(Double.POSITIVE_INFINITY))
        assertEquals(0.0, RadarMath.convertWindSpeed(Double.NaN, WindUnit.KMH))
        assertEquals("0 km/h", RadarMath.formatWindSpeed(Double.NaN, WindUnit.KMH))

        val poisoned = DoubleArray(24 * 24) { if (it == 0) Double.NaN else 1.0 }
        val clean = DoubleArray(24 * 24) { 1.0 }
        assertNull(RadarMath.estimateStormTrack(poisoned, clean, 24, 5_000.0, 1_200.0))
        assertNull(RadarMath.estimateStormTrack(clean, clean, 24, Double.NaN, 1_200.0))

        // Non-finite viewport / drag / focal arguments stay safe without propagating NaN
        val paris = GeoPoint(48.8566, 2.3522)
        assertEquals(paris, RadarMath.panCenter(paris, 7.0, Float.NaN, 10f, 256f))
        assertEquals(paris, RadarMath.zoomAroundFocalPoint(paris, 7.0, 8.0, Float.NaN, 0f, 256f).first)
        assertTrue(RadarMath.computeVisibleTiles(paris, 7.0, Float.NaN, 800f, 256f).visible.isEmpty())
        assertNull(RadarMath.computeRangeRings(48.85, 7.0, Float.NaN, 3f, false))
    }

    @Test
    fun `computeWindVectorVisuals scales smoothly from breeze to hurricane and bounds to viewport`() {
        assertNull(RadarMath.computeWindVectorVisuals(0.1, 1080f, 3f))
        assertNull(RadarMath.computeWindVectorVisuals(Double.NaN, 1080f, 3f))
        assertNull(RadarMath.computeWindVectorVisuals(10.0, 0f, 3f))

        val breeze = RadarMath.computeWindVectorVisuals(3.0, 1080f, 3f)!!
        val gale = RadarMath.computeWindVectorVisuals(20.0, 1080f, 3f)!!
        val hurricane = RadarMath.computeWindVectorVisuals(45.0, 1080f, 3f)!!
        val superTyphoon = RadarMath.computeWindVectorVisuals(80.0, 1080f, 3f)!!

        assertTrue(breeze.cycleSpeed < gale.cycleSpeed)
        assertTrue(gale.cycleSpeed < hurricane.cycleSpeed)
        assertTrue(hurricane.cycleSpeed <= 1.15f)
        assertTrue(superTyphoon.cycleSpeed <= 1.15f)
        assertTrue(breeze.baseStreakPx < hurricane.baseStreakPx)
        assertTrue(superTyphoon.baseStreakPx <= 64f * 3f + 0.01f)
        assertTrue(superTyphoon.travelPx <= 132f * 3f + 0.01f)

        // Small tabletop viewport clamps streak and travel strictly inside pane
        val compact = RadarMath.computeWindVectorVisuals(50.0, 200f, 3f)!!
        assertTrue(compact.baseStreakPx <= 200f * 0.26f + 0.01f)
        assertTrue(compact.travelPx <= 200f * 0.24f + 0.01f)
        assertTrue(compact.baseStreakPx >= 10f)
    }

    @Test
    fun `formatRadarTimestamp supports repeated calls across timezones and 12h vs 24h cleanly`() {
        val baseSec = 1_700_000_000L // 2023-11-14T22:13:20Z
        val frames = listOf(
            RadarFrame(epochSeconds = baseSec, path = "/p1", isForecast = false),
        )
        val utc24 = RadarMath.formatRadarTimestamp(frames, 0, baseSec * 1000L, "UTC", use24Hour = true)!!
        val utc12 = RadarMath.formatRadarTimestamp(frames, 0, baseSec * 1000L, "UTC", use24Hour = false)!!
        val tokyo24 = RadarMath.formatRadarTimestamp(frames, 0, baseSec * 1000L, "Asia/Tokyo", use24Hour = true)!!
        assertEquals("22:13", utc24.clockText)
        assertTrue(utc12.clockText.contains("10:13"))
        assertEquals("07:13", tokyo24.clockText)
    }

    @Test
    fun `normalizeFrames sorts deduplicates drops invalid paths and enforces monotonic past to forecast`() {
        val t = 1_700_000_000L
        val raw = listOf(
            // Unsorted, duplicate epoch colliding between past and forecast, invalid paths, forecast before past
            RadarFrame(epochSeconds = t + 600L, path = "/v2/radar/f1", isForecast = true),
            RadarFrame(epochSeconds = t, path = "/v2/radar/dup_forecast", isForecast = true),
            RadarFrame(epochSeconds = t - 600L, path = "/v2/radar/p1", isForecast = false),
            RadarFrame(epochSeconds = t, path = "/v2/radar/p2", isForecast = false),
            RadarFrame(epochSeconds = t - 1200L, path = "/v2/radar/stale_fc", isForecast = true),
            RadarFrame(epochSeconds = 0L, path = "/v2/radar/zero", isForecast = false),
            RadarFrame(epochSeconds = -50L, path = "/v2/radar/neg", isForecast = false),
            RadarFrame(epochSeconds = t + 1200L, path = "", isForecast = true),
            RadarFrame(epochSeconds = t + 1800L, path = "/v2/radar/../escape", isForecast = true),
            RadarFrame(epochSeconds = t + 2400L, path = "/v2/radar/has space", isForecast = true),
            RadarFrame(epochSeconds = t + 3000L, path = "no-leading-slash", isForecast = true),
            RadarFrame(epochSeconds = t + 600L, path = "/v2/radar/f1_dup", isForecast = true),
        )
        val normalized = RadarMath.normalizeFrames(raw)
        assertEquals(3, normalized.size)
        assertEquals(t - 600L, normalized[0].epochSeconds)
        assertFalse(normalized[0].isForecast)
        assertEquals(t, normalized[1].epochSeconds)
        assertFalse(normalized[1].isForecast)
        assertEquals("/v2/radar/p2", normalized[1].path, "Observed frame must win over colliding forecast frame")
        assertEquals(t + 600L, normalized[2].epochSeconds)
        assertTrue(normalized[2].isForecast)

        // Empty and 1-frame manifests normalize cleanly
        assertTrue(RadarMath.normalizeFrames(emptyList()).isEmpty())
        val single = RadarMath.normalizeFrames(listOf(RadarFrame(t, "/v2/radar/only", isForecast = false)))
        assertEquals(1, single.size)
    }

    @Test
    fun `resolveFrameIndexAfterRefresh preserves scrubbed timestamp snaps Now and clamps 0 or 1 frame manifests`() {
        val t = 1_700_000_000L
        val oldFrames = listOf(
            RadarFrame(t - 1200L, "/p0", isForecast = false),
            RadarFrame(t - 600L, "/p1", isForecast = false),
            RadarFrame(t, "/p2", isForecast = false), // prev latestPastIndex = 2
            RadarFrame(t + 600L, "/f1", isForecast = true),
        )
        val newFrames = listOf(
            RadarFrame(t - 600L, "/p1", isForecast = false),
            RadarFrame(t, "/p2", isForecast = false),
            RadarFrame(t + 600L, "/p3", isForecast = false), // new latestPastIndex = 2
            RadarFrame(t + 1200L, "/f2", isForecast = true),
        )

        // 1. Paused on previous Now -> snaps to new Now (index 2)
        assertEquals(
            2,
            RadarMath.resolveFrameIndexAfterRefresh(oldFrames, previousIndex = 2, newFrames = newFrames, wasPlaying = false),
        )

        // 2. Paused on manually scrubbed past frame (t - 600s) -> stays on t - 600s (now index 0)
        assertEquals(
            0,
            RadarMath.resolveFrameIndexAfterRefresh(oldFrames, previousIndex = 1, newFrames = newFrames, wasPlaying = false),
        )

        // 3. Paused on frame that rolled off the window (t - 1200s) -> clamps cleanly to nearest (index 0)
        assertEquals(
            0,
            RadarMath.resolveFrameIndexAfterRefresh(oldFrames, previousIndex = 0, newFrames = newFrames, wasPlaying = false),
        )

        // 4. Actively playing on t -> keeps t (index 1) for smooth continuity
        assertEquals(
            1,
            RadarMath.resolveFrameIndexAfterRefresh(oldFrames, previousIndex = 2, newFrames = newFrames, wasPlaying = true),
        )

        // 5. Empty or 1-frame new manifest -> always safe index 0
        assertEquals(
            0,
            RadarMath.resolveFrameIndexAfterRefresh(oldFrames, previousIndex = 3, newFrames = emptyList(), wasPlaying = true),
        )
        assertEquals(
            0,
            RadarMath.resolveFrameIndexAfterRefresh(oldFrames, previousIndex = 3, newFrames = listOf(newFrames[0]), wasPlaying = false),
        )
    }

    @Test
    fun `formatRadarTimestamp handles forecast-only manifests and scrubberXForFraction mirrors in RTL`() {
        val t = 1_700_000_000L
        val forecastOnly = listOf(
            RadarFrame(epochSeconds = t + 600L, path = "/f1", isForecast = true),
        )
        val label = RadarMath.formatRadarTimestamp(forecastOnly, 0, nowMillis = t * 1000L, timeZoneId = "UTC", use24Hour = true)
        assertNotNull(label)
        assertTrue(label!!.isForecast)
        assertFalse(label.isNow)
        assertEquals("+10 min", label.relativeText)

        assertNull(RadarMath.formatRadarTimestamp(emptyList(), 0, t * 1000L, "UTC", use24Hour = true))
        assertNull(RadarMath.formatRadarTimestamp(forecastOnly, 5, t * 1000L, "UTC", use24Hour = true))

        // LTR vs RTL scrubber coordinate mapping
        assertEquals(0f, RadarMath.scrubberXForFraction(0f, 200f, isRtl = false), 1e-4f)
        assertEquals(200f, RadarMath.scrubberXForFraction(1f, 200f, isRtl = false), 1e-4f)
        assertEquals(200f, RadarMath.scrubberXForFraction(0f, 200f, isRtl = true), 1e-4f)
        assertEquals(0f, RadarMath.scrubberXForFraction(1f, 200f, isRtl = true), 1e-4f)
        assertEquals(50f, RadarMath.scrubberXForFraction(0.75f, 200f, isRtl = true), 1e-4f)
        assertEquals(0f, RadarMath.scrubberXForFraction(Float.NaN, 200f, isRtl = true), 1e-4f)

        // RTL Universal Blue legend band mirroring & natural spoken storm-track / wind direction phrasing
        assertEquals(0, RadarMath.legendBandIndexForPosition(0, 10, isRtl = false))
        assertEquals(9, RadarMath.legendBandIndexForPosition(9, 10, isRtl = false))
        assertEquals(9, RadarMath.legendBandIndexForPosition(0, 10, isRtl = true))
        assertEquals(0, RadarMath.legendBandIndexForPosition(9, 10, isRtl = true))

        assertEquals("northeast", RadarMath.windDirectionSpoken(45.0))
        assertEquals("northwest", RadarMath.windDirectionSpoken(315.0))
        assertEquals("north", RadarMath.windDirectionSpoken(Double.NaN))
        val trackSpoken = RadarMath.buildStormTrackA11ySummary(45.0, 10.0, WindUnit.KMH)
        assertEquals("Storm cells moving toward northeast at 36 km/h", trackSpoken)
        assertFalse(trackSpoken.contains("→") || trackSpoken.contains("·"))
    }

    @Test
    fun `polar clamping, extreme zoom guards, South Pole tile pixel, and antimeridian city pins stay finite and on-screen`() {
        // 1. Polar latitudes clamp cleanly to ±85.05112878 without Infinity/NaN
        for (extremeLat in listOf(-95.0, -90.0, -RadarMath.MAX_MERCATOR_LAT, RadarMath.MAX_MERCATOR_LAT, 90.0, 95.0)) {
            val world = RadarMath.latLonToWorldTile(extremeLat, 0.0, 7.0)
            assertTrue(world.x.isFinite() && world.y.isFinite(), "Non-finite world tile for lat=$extremeLat: $world")
            assertTrue(world.y in 0.0..128.0, "Out-of-range y=${world.y} for lat=$extremeLat")
            val restored = RadarMath.worldTileToLatLon(world.x, world.y, 7.0)
            assertTrue(restored.latitude in -RadarMath.MAX_MERCATOR_LAT..RadarMath.MAX_MERCATOR_LAT)
            assertTrue(restored.latitude.isFinite() && restored.longitude.isFinite())
        }

        // 2. South Pole maps to the bottom edge (py = tileSizePx - 1) of the southernmost tile, not py = 0
        val (southCoord, _, southPy) = RadarMath.geoToTilePixel(GeoPoint(-90.0, 0.0), tileZoom = 7, tileSizePx = 512)
        assertEquals(127, southCoord.y)
        assertEquals(511, southPy, "South Pole must map to bottom pixel of southernmost tile")
        val (northCoord, _, northPy) = RadarMath.geoToTilePixel(GeoPoint(90.0, 0.0), tileZoom = 7, tileSizePx = 512)
        assertEquals(0, northCoord.y)
        assertEquals(0, northPy)

        // 3. Non-finite or huge zoom / tile coords never produce Infinity or NaN
        val hugeZoomTile = RadarMath.latLonToWorldTile(48.85, 2.35, 1000.0)
        assertTrue(hugeZoomTile.x.isFinite() && hugeZoomTile.y.isFinite(), "Huge zoom overflowed: $hugeZoomTile")
        val nanZoomTile = RadarMath.latLonToWorldTile(48.85, 2.35, Double.NaN)
        assertTrue(nanZoomTile.x.isFinite() && nanZoomTile.y.isFinite(), "NaN zoom leaked: $nanZoomTile")
        val nanInverse = RadarMath.worldTileToLatLon(Double.NaN, Double.POSITIVE_INFINITY, Double.NaN)
        assertTrue(nanInverse.latitude.isFinite() && nanInverse.longitude.isFinite())

        // 4. placeCityPins never lets NaN coordinates slip past bounds checks
        val fiji = GeoPoint(-18.1416, 178.4419)
        val tonga = GeoPoint(-21.1790, -175.1982)
        val chukotka = GeoPoint(64.7337, 177.5089)
        val aleutians = GeoPoint(51.8800, -176.6581)
        val nanPlaced = RadarMath.placeCityPins(
            candidates = listOf(RadarCityPinCandidate("tonga", tonga, "Tonga")),
            activeMarkerPoint = fiji,
            center = fiji,
            zoom = 5.0,
            viewportWidthPx = 1080f,
            viewportHeightPx = 1920f,
            tileDrawSizePx = Float.NaN,
            minSpacingX = 120f,
            minSpacingY = 60f,
        )
        assertTrue(nanPlaced.isEmpty(), "Non-finite tileDrawSizePx must not place pins: $nanPlaced")
        val nanSpacingPlaced = RadarMath.placeCityPins(
            candidates = listOf(RadarCityPinCandidate("tonga", tonga, "Tonga")),
            activeMarkerPoint = fiji,
            center = fiji,
            zoom = 5.0,
            viewportWidthPx = 1080f,
            viewportHeightPx = 1920f,
            tileDrawSizePx = 768f,
            minSpacingX = Float.NaN,
            minSpacingY = 60f,
        )
        assertTrue(nanSpacingPlaced.isEmpty(), "Non-finite spacing must be rejected cleanly")

        // 5. Antimeridian city pins: centered on Fiji (178.44°E), Tonga (-175.20°W) renders ON-SCREEN to the east
        val pacificPins = RadarMath.placeCityPins(
            candidates = listOf(RadarCityPinCandidate("tonga", tonga, "Nuku'alofa")),
            activeMarkerPoint = fiji,
            center = fiji,
            zoom = 5.0,
            viewportWidthPx = 1080f,
            viewportHeightPx = 1920f,
            tileDrawSizePx = 768f,
            minSpacingX = 120f,
            minSpacingY = 60f,
        )
        assertEquals(1, pacificPins.size, "Tonga must render on-screen across the antimeridian from Fiji")
        assertTrue(pacificPins[0].screenX > 540f, "Tonga lies east of Fiji across ±180°: x=${pacificPins[0].screenX}")

        // Centered on Anadyr/Chukotka (177.51°E), Aleutians/Adak (-176.66°W) and Provideniya (-173.23°W) wrap cleanly across ±180°
        val beringPins = RadarMath.placeCityPins(
            candidates = listOf(
                RadarCityPinCandidate("adak", aleutians, "Adak"),
                RadarCityPinCandidate("provideniya", GeoPoint(64.4244, -173.2267), "Provideniya"),
            ),
            activeMarkerPoint = chukotka,
            center = chukotka,
            zoom = 3.0,
            viewportWidthPx = 1080f,
            viewportHeightPx = 1920f,
            tileDrawSizePx = 768f,
            minSpacingX = 120f,
            minSpacingY = 60f,
        )
        assertEquals(2, beringPins.size, "Aleutians & Provideniya must render on-screen across the antimeridian from Chukotka")
        assertTrue(beringPins.all { it.screenX > 540f }, "Both cross-dateline cities lie east of Anadyr: $beringPins")
    }

    @Test
    fun `isManifestExpired and shouldAutoRefreshManifest detect 30m expiry and enforce cooldown safely`() {
        val baseSec = 1_700_000_000L
        val frames = listOf(
            RadarFrame(epochSeconds = baseSec - 600L, path = "/v2/radar/p1", isForecast = false),
            RadarFrame(epochSeconds = baseSec, path = "/v2/radar/p2", isForecast = false),
            RadarFrame(epochSeconds = baseSec + 600L, path = "/v2/radar/f1", isForecast = true),
        )
        // Empty manifest is not "expired" (handled by initial empty fetch)
        assertFalse(RadarMath.isManifestExpired(emptyList(), baseSec * 1000L + 60 * 60_000L))

        // 24 min past latest observed frame -> live ("Now") and NOT expired
        val at24m = baseSec * 1000L + 24L * 60_000L
        assertFalse(RadarMath.isManifestExpired(frames, at24m))
        assertTrue(RadarMath.formatRadarTimestamp(frames, 1, at24m, "UTC", use24Hour = true)!!.isNow)

        // 26 min past latest observed frame -> no longer "Now" ("Latest"), still under 30m expiry
        val at26m = baseSec * 1000L + 26L * 60_000L
        assertFalse(RadarMath.isManifestExpired(frames, at26m))
        assertFalse(RadarMath.formatRadarTimestamp(frames, 1, at26m, "UTC", use24Hour = true)!!.isNow)

        // 30 min past latest observed frame -> expired!
        val at30m = baseSec * 1000L + 30L * 60_000L
        assertTrue(RadarMath.isManifestExpired(frames, at30m))
        assertTrue(RadarMath.shouldAutoRefreshManifest(frames, nowMillis = at30m, lastRefreshAttemptMillis = 0L))

        // The clock was set back by half an hour or more, as on iOS and Mac
        val setBack29m = baseSec * 1000L - 29L * 60_000L
        assertFalse(RadarMath.isManifestExpired(frames, setBack29m))
        val setBack30m = baseSec * 1000L - 30L * 60_000L
        assertTrue(RadarMath.isManifestExpired(frames, setBack30m))
        // They are asked for again, but not called expired
        assertFalse(RadarMath.areImagesOld(frames, setBack30m))
        assertFalse(RadarMath.areImagesOld(frames, at26m))
        assertTrue(RadarMath.areImagesOld(frames, at30m))
        assertFalse(RadarMath.areImagesOld(emptyList(), at30m))
        assertTrue(RadarMath.shouldAutoRefreshManifest(frames, nowMillis = setBack30m, lastRefreshAttemptMillis = at24m))
        // Forecasts alone are in the future, and not expired because of that
        val forecasts = (1L..6L).map { RadarFrame(baseSec + it * 600L, "/v2/radar/f$it", isForecast = true) }
        assertFalse(RadarMath.isManifestExpired(forecasts, baseSec * 1000L))
        assertTrue(RadarMath.isManifestExpired(forecasts, baseSec * 1000L + 40L * 60_000L))

        // Within cooldown (2 min after attempt) -> debounced (no refresh loop)
        assertFalse(
            RadarMath.shouldAutoRefreshManifest(
                frames = frames,
                nowMillis = at30m + 2L * 60_000L,
                lastRefreshAttemptMillis = at30m,
            ),
        )
        // Past 5-min cooldown -> refreshes again
        assertTrue(
            RadarMath.shouldAutoRefreshManifest(
                frames = frames,
                nowMillis = at30m + 5L * 60_000L,
                lastRefreshAttemptMillis = at30m,
            ),
        )
        // Backward clock jump (now < lastRefreshAttemptMillis) recovers cleanly instead of locking forever
        assertTrue(
            RadarMath.shouldAutoRefreshManifest(
                frames = frames,
                nowMillis = at30m,
                lastRefreshAttemptMillis = at30m + 60_000L,
            ),
        )
    }

    @Test
    fun `unified radar HUD formatting and scrubber Now fraction clamp cleanly`() {
        assertEquals("11 km/h NE", RadarMath.formatRadarHudWindLabel(3.05, 45.0, WindUnit.KMH))
        assertEquals("22 mph W", RadarMath.formatRadarHudWindLabel(10.0, 270.0, WindUnit.MPH))

        val baseSec = 1_700_000_000L
        val frames = listOf(
            RadarFrame(epochSeconds = baseSec - 600L, path = "/p1", isForecast = false),
            RadarFrame(epochSeconds = baseSec, path = "/p2", isForecast = false),
            RadarFrame(epochSeconds = baseSec + 600L, path = "/f1", isForecast = true),
        )
        val nowLabel = RadarMath.formatRadarTimestamp(frames, 1, baseSec * 1000L, "UTC", use24Hour = true)!!
        val combinedCd = RadarMath.buildRadarHudA11ySummary(
            timestampLabel = nowLabel,
            isLoading = false,
            cityName = "Madrid",
            windSpeedMs = 3.05,
            windDirectionDeg = 45.0,
            windUnit = WindUnit.KMH,
        )
        assertTrue(combinedCd.contains("Now"))
        assertTrue(combinedCd.contains("Wind 11 km/h from northeast"))

        val timeOnlyCd = RadarMath.buildRadarHudA11ySummary(
            timestampLabel = nowLabel,
            isLoading = false,
            cityName = "Madrid",
            windSpeedMs = null,
            windDirectionDeg = null,
            windUnit = WindUnit.KMH,
        )
        assertFalse(timeOnlyCd.contains("Wind"))

        // Scrubber Now label fraction: proportional inside track and clamped away from endpoints
        assertEquals(0.5f, RadarMath.computeScrubberNowLabelFraction(latestPastIndex = 0, frameCount = 1), 1e-4f)
        assertEquals(0.75f, RadarMath.computeScrubberNowLabelFraction(latestPastIndex = 12, frameCount = 17), 1e-4f)
        // Very late latestPastIndex (e.g. 14/15 = 0.933) clamps to maxEdgeFraction 0.76 so it never collides with end label
        assertEquals(0.76f, RadarMath.computeScrubberNowLabelFraction(latestPastIndex = 14, frameCount = 16), 1e-4f)
        // Very early latestPastIndex (e.g. 1/15 = 0.067) clamps to minEdgeFraction 0.24 so it never collides with start label
        assertEquals(0.24f, RadarMath.computeScrubberNowLabelFraction(latestPastIndex = 1, frameCount = 16), 1e-4f)
    }

    @Test
    fun `radar 2-pill controls, active pin readout, storm-aware placement, and graticule lines behave deterministically`() {
        // 1. Two Maps-style pills separated by 10dp with >=48dp touch targets
        val withOtherCities = RadarMath.controlPillGroups(hasOtherCities = true)
        assertEquals(
            listOf(RadarControlItem.WIND, RadarControlItem.RANGE_RINGS, RadarControlItem.CITY_PINS),
            withOtherCities.layersPill,
        )
        assertEquals(
            listOf(RadarControlItem.ZOOM_IN, RadarControlItem.ZOOM_OUT, RadarControlItem.RECENTER),
            withOtherCities.navigationPill,
        )
        assertEquals(10, withOtherCities.pillGapDp)
        assertTrue(withOtherCities.minTouchTargetDp >= 48)

        val singleCity = RadarMath.controlPillGroups(hasOtherCities = false)
        assertEquals(listOf(RadarControlItem.WIND, RadarControlItem.RANGE_RINGS), singleCity.layersPill)
        assertEquals(3, singleCity.navigationPill.size)

        // 2. Haloed active city + temperature pin readout & southward storm arrow avoidance
        assertEquals("Madrid · 8°", RadarMath.formatActivePinReadout("Madrid", "8°"))
        assertEquals("Madrid", RadarMath.formatActivePinReadout("Madrid", null))
        assertEquals("Madrid", RadarMath.formatActivePinReadout("  Madrid ", "   "))
        assertNull(RadarMath.formatActivePinReadout("   ", "8°"))
        assertTrue(RadarMath.shouldPlacePinLabelAbove(180.0))
        assertTrue(RadarMath.shouldPlacePinLabelAbove(150.0))
        assertFalse(RadarMath.shouldPlacePinLabelAbove(45.0))
        assertFalse(RadarMath.shouldPlacePinLabelAbove(null))
        assertFalse(RadarMath.shouldPlacePinLabelAbove(Double.NaN))

        // 3. Cartographic fallback graticule adapts cleanly to zoom and stays finite inside viewport
        val madrid = GeoPoint(40.4168, -3.7038)
        val z7 = RadarMath.computeGraticuleLines(madrid, zoom = 7.0, viewportWidthPx = 1080f, viewportHeightPx = 1920f, tileDrawSizePx = 768f)
        assertEquals(2.0, z7.stepDegrees, 1e-9)
        assertTrue(z7.meridianXs.isNotEmpty() && z7.parallelYs.isNotEmpty())
        assertTrue(z7.meridianXs.all { it.isFinite() && it in -2f..1082f })
        assertTrue(z7.parallelYs.all { it.isFinite() && it in -2f..1922f })

        val z11 = RadarMath.computeGraticuleLines(madrid, zoom = 11.0, viewportWidthPx = 1080f, viewportHeightPx = 1920f, tileDrawSizePx = 768f)
        assertTrue(z11.stepDegrees < z7.stepDegrees)
        assertTrue(z11.meridianXs.isNotEmpty() && z11.parallelYs.isNotEmpty())

        val invalid = RadarMath.computeGraticuleLines(madrid, zoom = 7.0, viewportWidthPx = Float.NaN, viewportHeightPx = 1920f, tileDrawSizePx = 768f)
        assertTrue(invalid.meridianXs.isEmpty() && invalid.parallelYs.isEmpty())
    }

    @Test
    fun `radar 2x font-scale helpers preserve exact 1x defaults and prevent HUD collisions at 2x`() {
        // 1. Font scale capping leaves 1.0x completely unchanged and bounds 2.0x cleanly
        assertEquals(13f, RadarMath.scaledHudFontSp(13f, systemFontScale = 1.0f, maxEffectiveScale = 1.50f), 1e-4f)
        assertEquals(13f, RadarMath.scaledHudFontSp(13f, systemFontScale = 1.30f, maxEffectiveScale = 1.50f), 1e-4f)
        assertEquals(13f * 1.50f, RadarMath.scaledHudFontSp(13f, systemFontScale = 2.0f, maxEffectiveScale = 1.50f) * 2.0f, 1e-3f)
        assertEquals(1.0f, RadarMath.effectiveHudScale(1.0f, 1.45f), 1e-4f)
        assertEquals(1.45f, RadarMath.effectiveHudScale(2.0f, 1.45f), 1e-4f)
        assertEquals(1.0f, RadarMath.effectiveHudScale(Float.NaN, 1.45f), 1e-4f)

        // 2. Top-left HUD stays single-row at 1.0x and on 701dp foldable at 2.0x, stacks cleanly on phone at 2.0x
        assertFalse(RadarMath.shouldStackTopHud(availableWidthDp = 319f, systemFontScale = 1.0f, hasWindReadout = true))
        assertTrue(RadarMath.shouldStackTopHud(availableWidthDp = 319f, systemFontScale = 2.0f, hasWindReadout = true))
        assertTrue(RadarMath.shouldStackTopHud(availableWidthDp = 268f, systemFontScale = 2.0f, hasWindReadout = true))
        assertFalse(RadarMath.shouldStackTopHud(availableWidthDp = 609f, systemFontScale = 2.0f, hasWindReadout = true))
        assertFalse(RadarMath.shouldStackTopHud(availableWidthDp = 268f, systemFontScale = 2.0f, hasWindReadout = false))

        // 3. Bottom scrubber clearance preserves 86dp at 1.0x and exact 16dp gap above GlassNavBar at 2.0x
        assertEquals(86f, RadarMath.bottomScrubberClearanceDp(systemFontScale = 1.0f, usesSideRail = false), 1e-4f)
        assertEquals(58f * 1.55f + 28f, RadarMath.bottomScrubberClearanceDp(systemFontScale = 2.0f, usesSideRail = false), 1e-3f)
        assertEquals(16f, RadarMath.bottomScrubberClearanceDp(systemFontScale = 2.0f, usesSideRail = true), 1e-4f)

        // 4. Scrubber Play / 1x button tonal circle stays 34dp at 1.0x and expands cleanly to 42dp at 2.0x
        assertEquals(34f, RadarMath.scrubberButtonCircleDp(1.0f), 1e-4f)
        assertEquals(42f, RadarMath.scrubberButtonCircleDp(2.0f), 1e-4f)

        // 5. Scrubber Now label placement never collides with -2h or +30m in LTR or RTL
        val ltrOffset = RadarMath.computeScrubberNowLabelOffsetPx(
            trackWidthPx = 650f,
            nowFraction = 0.76f,
            startLabelWidthPx = 90f,
            nowLabelWidthPx = 110f,
            endLabelWidthPx = 140f,
            minGapPx = 16f,
            isRtl = false,
        )
        assertNotNull(ltrOffset)
        assertTrue(ltrOffset!! >= 90f + 16f - 0.1f)
        assertTrue(ltrOffset + 110f <= 650f - 140f - 16f + 0.1f)

        val rtlOffset = RadarMath.computeScrubberNowLabelOffsetPx(
            trackWidthPx = 650f,
            nowFraction = 0.76f,
            startLabelWidthPx = 90f,
            nowLabelWidthPx = 110f,
            endLabelWidthPx = 140f,
            minGapPx = 16f,
            isRtl = true,
        )
        assertNotNull(rtlOffset)
        assertTrue(rtlOffset!! >= 140f + 16f - 0.1f)
        assertTrue(rtlOffset + 110f <= 650f - 90f - 16f + 0.1f)

        // Ultra-tight track where all 3 cannot fit -> gracefully omits middle Now caption
        assertNull(
            RadarMath.computeScrubberNowLabelOffsetPx(
                trackWidthPx = 300f,
                nowFraction = 0.5f,
                startLabelWidthPx = 100f,
                nowLabelWidthPx = 110f,
                endLabelWidthPx = 120f,
                minGapPx = 16f,
            ),
        )

        // 6. Precipitation intensity legend switches to balanced 2x2 grid when single row would overflow
        assertFalse(RadarMath.shouldUseTwoRowIntensityLegend(availableWidthPx = 900f, totalStopsWidthPx = 680f, stopCount = 4, minGapPx = 16f))
        assertTrue(RadarMath.shouldUseTwoRowIntensityLegend(availableWidthPx = 680f, totalStopsWidthPx = 760f, stopCount = 4, minGapPx = 16f))

        // 7. Inner range-ring label collision guard hides inner label only when it would collide with outer ring or pin readout
        assertTrue(
            RadarMath.shouldDrawInnerRingLabel(
                innerRadiusPx = 168f,
                outerRadiusPx = 336f,
                innerLabelHeightPx = 42f,
                outerLabelHeightPx = 42f,
                pinTopClearancePx = 40f,
                minGapPx = 10f,
            ),
        )
        assertFalse(
            RadarMath.shouldDrawInnerRingLabel(
                innerRadiusPx = 90f,
                outerRadiusPx = 135f,
                innerLabelHeightPx = 44f,
                outerLabelHeightPx = 44f,
                pinTopClearancePx = 40f,
                minGapPx = 10f,
            ),
        )
        assertFalse(
            RadarMath.shouldDrawInnerRingLabel(
                innerRadiusPx = 110f,
                outerRadiusPx = 280f,
                innerLabelHeightPx = 44f,
                outerLabelHeightPx = 44f,
                pinTopClearancePx = 95f, // e.g. pin readout placed above pin for southward storm vector
                minGapPx = 10f,
            ),
        )
    }

    @Test
    fun `piecewise scrubber layout, 12h endpoint clocks, and Imperial Minneapolis rings align cleanly`() {
        // 1. Piecewise linear scrubber caps past segment at 0.63 when forecast frames exist and round-trips every frame
        val count = 16
        val latestPast = 12
        val nowFrac = RadarMath.scrubberTrackFraction(latestPast, count, latestPast, hasForecast = true)
        assertEquals(RadarMath.MAX_SCRUBBER_PAST_FRACTION, nowFrac, 1e-4f)
        for (i in 0 until count) {
            val frac = RadarMath.scrubberTrackFraction(i, count, latestPast, hasForecast = true)
            assertEquals(
                i,
                RadarMath.scrubberFrameIndexForFraction(frac, count, latestPast, hasForecast = true),
                "Piecewise scrubber must round-trip frame $i",
            )
        }
        // Without forecast frames, track stays uniform linear
        assertEquals(
            0.5f,
            RadarMath.scrubberTrackFraction(6, frameCount = 13, latestPastIndex = 12, hasForecast = false),
            1e-4f,
        )

        // 2. Endpoint 12h clock uses non-breaking space before AM/PM; 24h stays HH:mm
        val noonUtcSec = 1_797_940_800L // 12:00 UTC
        val clock12 = RadarMath.formatScrubberEndpointClock(noonUtcSec, "UTC", use24Hour = false)
        assertTrue(clock12.contains("\u00A0"), "Expected non-breaking space before meridiem in: $clock12")
        assertEquals("12:00", RadarMath.formatScrubberEndpointClock(noonUtcSec, "UTC", use24Hour = true))

        // 3. Adaptive label tier selects Tier 0 on wide tracks, Tier 1 (clock-only) on phone, Tier 2 on ultra-narrow
        val tiers = listOf(210f to 220f, 130f to 135f, 65f to 80f)
        assertEquals(
            0,
            RadarMath.selectScrubberLabelTier(
                trackWidthPx = 800f,
                nowFraction = 0.63f,
                hasForecast = true,
                tierWidthsPx = tiers,
                nowLabelWidthPx = 64f,
                minGapPx = 16f,
            ),
        )
        assertEquals(
            1,
            RadarMath.selectScrubberLabelTier(
                trackWidthPx = 560f,
                nowFraction = 0.63f,
                hasForecast = true,
                tierWidthsPx = tiers,
                nowLabelWidthPx = 64f,
                minGapPx = 16f,
            ),
        )
        assertEquals(
            2,
            RadarMath.selectScrubberLabelTier(
                trackWidthPx = 280f,
                nowFraction = 0.63f,
                hasForecast = true,
                tierWidthsPx = tiers,
                nowLabelWidthPx = 64f,
                minGapPx = 16f,
            ),
        )

        // 4. Imperial Minneapolis zoom 7 rings pick 30 mi / 60 mi and 42 mph NW formats with zero km/mm
        val mplsRings = RadarMath.computeRangeRings(
            latitude = 44.9778,
            zoom = 7.0,
            tileDrawSizePx = RadarMath.BASE_TILE_DP * 3f,
            density = 3f,
            useImperial = true,
        )
        assertNotNull(mplsRings)
        assertEquals("30 mi", mplsRings!!.innerLabel)
        assertEquals("60 mi", mplsRings.outerLabel)
        assertEquals("42 mph NW", RadarMath.formatRadarHudWindLabel(18.78, 315.0, WindUnit.MPH))
        assertEquals("2.0+", RadarMath.CALIBRATED_INTENSITY_STOPS.last().inPerHourLabel)

        // 5. Right-edge endInsetPx keeps saved city pins from sliding underneath Maps right-edge control pills
        val mpls = GeoPoint(44.9778, -93.2650)
        val duluth = GeoPoint(46.7867, -92.1005)
        val pinsNearRightControl = RadarMath.placeCityPins(
            candidates = listOf(RadarCityPinCandidate("duluth", duluth, "Duluth")),
            activeMarkerPoint = mpls,
            center = mpls,
            zoom = 7.0,
            viewportWidthPx = 1080f,
            viewportHeightPx = 2400f,
            tileDrawSizePx = RadarMath.BASE_TILE_DP * 3f,
            minSpacingX = 264f,
            minSpacingY = 108f,
            edgeInsetPx = 144f,
            topInsetPx = 336f,
            bottomInsetPx = 744f,
            endInsetPx = 366f,
        )
        assertTrue(pinsNearRightControl.isEmpty(), "Pin overlapping right-edge control pills must be skipped: $pinsNearRightControl")
    }

    @Test
    fun `rangeRingLabelAzimuthDegrees rotates cleanly away from northward storm vectors`() {
        // Default / non-colliding bearings keep ring labels cleanly at due North (0°)
        assertEquals(0.0, RadarMath.rangeRingLabelAzimuthDegrees(null), 1e-6)
        assertEquals(0.0, RadarMath.rangeRingLabelAzimuthDegrees(Double.NaN), 1e-6)
        assertEquals(0.0, RadarMath.rangeRingLabelAzimuthDegrees(Double.POSITIVE_INFINITY), 1e-6)
        assertEquals(0.0, RadarMath.rangeRingLabelAzimuthDegrees(40.0), 1e-6)
        assertEquals(0.0, RadarMath.rangeRingLabelAzimuthDegrees(55.0), 1e-6)
        assertEquals(0.0, RadarMath.rangeRingLabelAzimuthDegrees(180.0), 1e-6)
        assertEquals(0.0, RadarMath.rangeRingLabelAzimuthDegrees(320.0), 1e-6)

        // Due North and NNE storm vectors (< 40° East of North) rotate labels to NW (315°)
        assertEquals(315.0, RadarMath.rangeRingLabelAzimuthDegrees(0.0), 1e-6)
        assertEquals(315.0, RadarMath.rangeRingLabelAzimuthDegrees(360.0), 1e-6)
        assertEquals(315.0, RadarMath.rangeRingLabelAzimuthDegrees(15.0), 1e-6)
        assertEquals(315.0, RadarMath.rangeRingLabelAzimuthDegrees(39.0), 1e-6)

        // NNW storm vectors (< 40° West of North) rotate labels to NE (45°)
        assertEquals(45.0, RadarMath.rangeRingLabelAzimuthDegrees(321.0), 1e-6)
        assertEquals(45.0, RadarMath.rangeRingLabelAzimuthDegrees(345.0), 1e-6)
        assertEquals(45.0, RadarMath.rangeRingLabelAzimuthDegrees(-10.0), 1e-6)

        // Exhaustive check: across all 360 integer storm bearings, angular separation is always >= 40°
        for (deg in 0 until 360) {
            val azimuth = RadarMath.rangeRingLabelAzimuthDegrees(deg.toDouble())
            val diff = kotlin.math.abs(azimuth - deg.toDouble()).let { d -> minOf(d, 360.0 - d) }
            assertTrue(diff >= 40.0 - 1e-6, "Bearing $deg° collided with ring label azimuth $azimuth° (sep=$diff°)")
        }
    }
}
