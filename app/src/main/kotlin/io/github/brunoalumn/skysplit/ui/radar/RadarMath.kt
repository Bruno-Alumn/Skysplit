package io.github.brunoalumn.skysplit.ui.radar

import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.RadarFrame
import io.github.brunoalumn.skysplit.core.model.WindUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asinh
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan

data class GeoPoint(
    val latitude: Double,
    val longitude: Double,
)

data class TilePoint(
    val x: Double,
    val y: Double,
)

data class TileCoord(
    val z: Int,
    val x: Int,
    val y: Int,
)

data class VisibleTile(
    val coord: TileCoord,
    val leftPx: Float,
    val topPx: Float,
    val sizePx: Float,
)

data class VisibleTileSet(
    val tileZoom: Int,
    val visible: List<VisibleTile>,
    val prefetch: List<TileCoord>,
)

data class RadarTimestampLabel(
    val primaryText: String,
    val relativeText: String,
    val clockText: String,
    val isForecast: Boolean,
    val isNow: Boolean,
    val offsetMinutes: Int = 0,
)

data class RadarIntensityStop(
    val label: String,
    val dbzLabel: String,
    val mmPerHourLabel: String,
    val inPerHourLabel: String,
    val colorArgb: Long,
)

data class RadarRangeRings(
    val innerMeters: Double,
    val outerMeters: Double,
    val innerLabel: String,
    val outerLabel: String,
    val innerRadiusPx: Float,
    val outerRadiusPx: Float,
)

data class StormTrackEstimate(
    /** Direction storm cells are moving TOWARD in degrees (`[0, 360)`). */
    val bearingToDegrees: Double,
    /** Estimated cell motion speed in m/s. */
    val speedMs: Double,
    /** Normalized cross-correlation peak in `[0, 1]`. */
    val correlation: Double,
)

data class RadarCityPinCandidate<T>(
    val id: String,
    val point: GeoPoint,
    val payload: T,
)

data class PlacedRadarCityPin<T>(
    val id: String,
    val screenX: Float,
    val screenY: Float,
    val payload: T,
)

data class RadarWindVectorVisuals(
    val cycleSpeed: Float,
    val travelPx: Float,
    val baseStreakPx: Float,
    val intensityFraction: Float,
)

/** Projected screen coordinates for the subtle cartographic lat/lon graticule drawn behind OSM tiles. */
data class RadarGraticuleLines(
    val stepDegrees: Double,
    val meridianXs: List<Float>,
    val parallelYs: List<Float>,
)

/** Logical control identifiers split across the two Maps-style right-edge pills. */
enum class RadarControlItem {
    WIND,
    RANGE_RINGS,
    CITY_PINS,
    ZOOM_IN,
    ZOOM_OUT,
    RECENTER,
}

data class RadarControlPillGroups(
    val layersPill: List<RadarControlItem>,
    val navigationPill: List<RadarControlItem>,
    val pillGapDp: Int = 10,
    val minTouchTargetDp: Int = 48,
)

object RadarMath {
    const val MIN_ZOOM: Float = 3f
    const val MAX_ZOOM: Float = 12f
    const val DEFAULT_ZOOM: Float = 7f
    const val BASE_TILE_DP: Float = 256f
    const val MAX_MERCATOR_LAT: Double = 85.05112878

    /** RainViewer free public radar tiles are served up to zoom 7 (512 px tiles stay sharp beyond z=7). */
    const val RAINVIEWER_MAX_ZOOM: Int = 7
    const val RAINVIEWER_TILE_SIZE: Int = 512
    const val RAINVIEWER_COLOR_SCHEME: Int = 2
    const val RAINVIEWER_OPTIONS: String = "1_1"
    const val MAX_LIVE_AGE_MILLIS: Long = 25L * 60_000L
    const val MAX_MANIFEST_EXPIRED_AGE_MILLIS: Long = 30L * 60_000L
    const val MANIFEST_AUTO_REFRESH_COOLDOWN_MILLIS: Long = 5L * 60_000L
    const val EXPIRED_FRAME_REFRESH_DEBOUNCE_MILLIS: Long = 30_000L
    private const val TILE_POLL_MILLIS: Long = 16L
    private const val MAX_SAFE_WORLD_ZOOM: Double = 22.0

    private const val OSM_TILE_HOST = "https://tile.openstreetmap.org"
    private val CARDINAL_DIRECTIONS = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    private val CARDINAL_DIRECTIONS_SPOKEN = arrayOf(
        "north",
        "northeast",
        "east",
        "southeast",
        "south",
        "southwest",
        "west",
        "northwest",
    )

    private val radarDateFormatCache = object : ThreadLocal<HashMap<String, SimpleDateFormat>>() {
        override fun initialValue(): HashMap<String, SimpleDateFormat> = HashMap(8)
    }

    private val radarDateScratch = object : ThreadLocal<Date>() {
        override fun initialValue(): Date = Date()
    }

    private fun formatRadarClock(pattern: String, timeZoneId: String, epochMillis: Long): String {
        val tzKey = timeZoneId.ifBlank { "UTC" }
        val locale = Locale.getDefault()
        val key = "$pattern|$tzKey|${locale.toLanguageTag()}"
        val map = radarDateFormatCache.get()!!
        val sdf = map.getOrPut(key) {
            if (map.size >= 16) map.clear()
            SimpleDateFormat(pattern, locale).apply {
                timeZone = io.github.brunoalumn.skysplit.core.engine.ForecastAligner.resolveTimeZone(tzKey)
            }
        }
        val date = radarDateScratch.get()!!
        date.time = epochMillis
        return sdf.format(date)
    }

    /** RainViewer Color Scheme 2 ("Universal Blue") stepped bands from 15 dBZ to 60 dBZ. */
    val UNIVERSAL_BLUE_BANDS: LongArray = longArrayOf(
        0xFF88DDEE,
        0xFF00A3E0,
        0xFF0077AA,
        0xFF005588,
        0xFFFFEE00,
        0xFFFFAA00,
        0xFFFF4400,
        0xFFC10000,
        0xFFFFAAFF,
        0xFFFF77FF,
    )

    /** Calibrated intensity stops matching RainViewer Universal Blue (Marshall-Palmer Z = 200 R^1.6). */
    val CALIBRATED_INTENSITY_STOPS: List<RadarIntensityStop> = listOf(
        RadarIntensityStop("Light", "20 dBZ", "0.5", "0.02", 0xFF00A3E0),
        RadarIntensityStop("Mod", "30 dBZ", "2.5", "0.10", 0xFF005588),
        RadarIntensityStop("Heavy", "40 dBZ", "12", "0.5", 0xFFFFAA00),
        RadarIntensityStop("Storm", "50+ dBZ", "50+", "2.0+", 0xFFC10000),
    )

    fun precipRateUnitLabel(unit: PrecipUnit): String = when (unit) {
        PrecipUnit.MM -> "mm/h"
        PrecipUnit.INCHES -> "in/h"
    }

    /**
     * The image that playback shows next. While the next one has not loaded, it repeats those since [loopStart], which
     * have, rather than to show a map without its rain.
     */
    fun nextPlaybackIndex(activeIndex: Int, frameCount: Int, isNextLoaded: Boolean, loopStart: Int): Int = when {
        isNextLoaded -> (activeIndex + 1) % frameCount
        loopStart in 0 until frameCount -> loopStart
        else -> activeIndex
    }

    /**
     * The path of the image that playback waits for while it repeats others, or null. A moved map ([hasMoved]) needs
     * other tiles, so that an earlier one is no longer worth its requests.
     */
    fun awaitedFramePath(awaited: String?, nextPath: String?, isNextLoaded: Boolean, hasMoved: Boolean): String? = when {
        !isNextLoaded -> nextPath
        hasMoved || awaited == nextPath -> null
        else -> awaited
    }

    /** Waits until all [urls] have loaded or failed, for up to [maxMillis] and as long as they are needed. */
    suspend fun awaitTiles(
        urls: List<String>,
        maxMillis: Long,
        isNeeded: () -> Boolean = { true },
        isSettled: (String) -> Boolean,
    ) {
        withTimeoutOrNull(maxMillis) {
            while (isNeeded() && !urls.all(isSettled)) delay(TILE_POLL_MILLIS)
        }
    }

    /**
     * Adjacent animation frame indices to preload around [activeIndex].
     * Returns an empty list on cellular/metered connections so radio battery and data are preserved.
     */
    fun adjacentFrameIndices(
        frameCount: Int,
        activeIndex: Int,
        allowWifiPreload: Boolean,
    ): List<Int> {
        if (!allowWifiPreload || frameCount < 2 || activeIndex !in 0 until frameCount) {
            return emptyList()
        }
        val candidates = intArrayOf(
            (activeIndex + 1) % frameCount,
            (activeIndex - 1 + frameCount) % frameCount,
            (activeIndex + 2) % frameCount,
        )
        val result = ArrayList<Int>(3)
        for (idx in candidates) {
            if (idx != activeIndex && idx !in result) {
                result.add(idx)
            }
        }
        return result
    }

    /**
     * Projects [point] to its containing slippy tile and exact pixel offset `(px, py)` inside a
     * `[tileSizePx] x [tileSizePx]` radar tile at [tileZoom].
     */
    fun geoToTilePixel(
        point: GeoPoint,
        tileZoom: Int = RAINVIEWER_MAX_ZOOM,
        tileSizePx: Int = RAINVIEWER_TILE_SIZE,
    ): Triple<TileCoord, Int, Int> {
        val safeTileSize = tileSizePx.coerceAtLeast(1)
        val z = tileZoom.coerceIn(MIN_ZOOM.toInt(), MAX_ZOOM.toInt())
        val tileCount = 1 shl z
        val world = latLonToWorldTile(point.latitude, point.longitude, z.toDouble())
        val tx = floor(world.x).toInt().let { ((it % tileCount) + tileCount) % tileCount }
        val ty = floor(world.y).toInt().coerceIn(0, tileCount - 1)
        val px = ((world.x - floor(world.x)) * safeTileSize).toInt().coerceIn(0, safeTileSize - 1)
        val py = ((world.y - ty) * safeTileSize).toInt().coerceIn(0, safeTileSize - 1)
        return Triple(TileCoord(z = z, x = tx, y = ty), px, py)
    }

    /**
     * Estimates rainfall intensity in mm/h from a RainViewer Universal Blue ARGB pixel.
     * Returns `null` when transparent (no precipitation echo).
     */
    fun estimateRateMmHFromPixel(argb: Int): Double? {
        val alpha = (argb ushr 24) and 0xFF
        if (alpha < 48) return null
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return when {
            r >= 180 && b >= 180 -> 50.0 // Magenta/violet extreme hail/storm (>50 dBZ)
            r >= 170 && g < 110 -> 25.0 // Red/deep orange storm (45-50 dBZ)
            r >= 200 && g >= 110 && b < 90 -> 8.0 // Yellow/amber heavy rain (35-45 dBZ)
            b >= 120 && r < 90 && g < 140 -> 2.5 // Deep blue moderate rain (25-35 dBZ)
            else -> 0.5 // Light cyan/blue drizzle/light rain (15-25 dBZ)
        }
    }

    /** Compact relative offset label for radar scrubber endpoints (`-2h`, `-40m`, `Now`, `+30m`). */
    fun formatCompactRelativeOffset(offsetMinutes: Int): String = when {
        offsetMinutes == 0 -> "Now"
        offsetMinutes < 0 -> {
            val mins = abs(offsetMinutes)
            when {
                mins < 60 -> "-${mins}m"
                mins % 60 == 0 -> "-${mins / 60}h"
                else -> "-${mins / 60}h${mins % 60}m"
            }
        }
        else -> {
            when {
                offsetMinutes < 60 -> "+${offsetMinutes}m"
                offsetMinutes % 60 == 0 -> "+${offsetMinutes / 60}h"
                else -> "+${offsetMinutes / 60}h${offsetMinutes % 60}m"
            }
        }
    }

    fun clampZoom(zoom: Double): Double =
        if (!zoom.isFinite()) DEFAULT_ZOOM.toDouble() else zoom.coerceIn(MIN_ZOOM.toDouble(), MAX_ZOOM.toDouble())

    fun clampZoom(zoom: Float): Float =
        if (!zoom.isFinite()) DEFAULT_ZOOM else zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)

    fun clampLatitude(latitude: Double): Double =
        if (!latitude.isFinite()) 0.0 else latitude.coerceIn(-MAX_MERCATOR_LAT, MAX_MERCATOR_LAT)

    fun wrapLongitude(longitude: Double): Double {
        if (!longitude.isFinite()) return 0.0
        var wrapped = ((longitude + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
        if (wrapped == -180.0 && longitude > 0.0) {
            wrapped = 180.0
        }
        return wrapped
    }

    /**
     * Converts geographic coordinates into continuous fractional Web Mercator tile coordinates
     * at [zoom], where both x and y lie in `[0, 2^zoom]`.
     */
    fun latLonToWorldTile(latitude: Double, longitude: Double, zoom: Double): TilePoint {
        val safeZoom = if (zoom.isFinite()) zoom.coerceIn(0.0, MAX_SAFE_WORLD_ZOOM) else DEFAULT_ZOOM.toDouble()
        val clampedLat = clampLatitude(latitude)
        val wrappedLon = wrapLongitude(longitude)
        val n = 2.0.pow(safeZoom)
        val x = (((wrappedLon + 180.0) / 360.0) * n).coerceIn(0.0, n)
        val latRad = Math.toRadians(clampedLat)
        val y = (1.0 - asinh(tan(latRad)) / PI) / 2.0 * n
        return TilePoint(x = x, y = y.coerceIn(0.0, n))
    }

    /**
     * Inverse Web Mercator projection from continuous fractional tile coordinates at [zoom]
     * back to geographic latitude/longitude.
     */
    fun worldTileToLatLon(tileX: Double, tileY: Double, zoom: Double): GeoPoint {
        val safeZoom = if (zoom.isFinite()) zoom.coerceIn(0.0, MAX_SAFE_WORLD_ZOOM) else DEFAULT_ZOOM.toDouble()
        val n = 2.0.pow(safeZoom)
        val safeX = if (tileX.isFinite()) tileX else 0.0
        val safeY = if (tileY.isFinite()) tileY else n / 2.0
        val wrappedX = ((safeX % n) + n) % n
        val clampedY = safeY.coerceIn(0.0, n)
        val lon = wrapLongitude(wrappedX / n * 360.0 - 180.0)
        val latRad = atan(sinh(PI * (1.0 - 2.0 * clampedY / n)))
        val lat = clampLatitude(Math.toDegrees(latRad))
        return GeoPoint(latitude = lat, longitude = lon)
    }

    /**
     * Translates the map center in response to a screen-space drag gesture (`+dragPxX` moves the
     * map content right, so the camera center moves west).
     */
    fun panCenter(
        center: GeoPoint,
        zoom: Double,
        dragPxX: Float,
        dragPxY: Float,
        tileDrawSizePx: Float,
    ): GeoPoint {
        if (!tileDrawSizePx.isFinite() || tileDrawSizePx <= 0f || !dragPxX.isFinite() || !dragPxY.isFinite()) {
            return center
        }
        val safeZoom = clampZoom(zoom)
        val n = 2.0.pow(safeZoom)
        val current = latLonToWorldTile(center.latitude, center.longitude, safeZoom)
        val nextX = current.x - dragPxX / tileDrawSizePx
        val nextY = (current.y - dragPxY / tileDrawSizePx).coerceIn(0.0, n)
        return worldTileToLatLon(nextX, nextY, safeZoom)
    }

    /**
     * Adjusts zoom from [currentZoom] to [targetZoom] while keeping the geographic point under
     * the focal offset (relative to the viewport center) pinned to the same screen pixel.
     */
    fun zoomAroundFocalPoint(
        center: GeoPoint,
        currentZoom: Double,
        targetZoom: Double,
        focalOffsetFromCenterPxX: Float,
        focalOffsetFromCenterPxY: Float,
        tileDrawSizePx: Float,
    ): Pair<GeoPoint, Double> {
        val safeCurrent = clampZoom(currentZoom)
        val clampedTarget = clampZoom(targetZoom)
        if (!tileDrawSizePx.isFinite() ||
            tileDrawSizePx <= 0f ||
            !focalOffsetFromCenterPxX.isFinite() ||
            !focalOffsetFromCenterPxY.isFinite() ||
            clampedTarget == safeCurrent
        ) {
            return center to clampedTarget
        }
        val centerAtOld = latLonToWorldTile(center.latitude, center.longitude, safeCurrent)
        val focalTileOldX = centerAtOld.x + focalOffsetFromCenterPxX / tileDrawSizePx
        val focalTileOldY = centerAtOld.y + focalOffsetFromCenterPxY / tileDrawSizePx
        val focalGeo = worldTileToLatLon(focalTileOldX, focalTileOldY, safeCurrent)

        val focalAtNew = latLonToWorldTile(focalGeo.latitude, focalGeo.longitude, clampedTarget)
        val newCenterX = focalAtNew.x - focalOffsetFromCenterPxX / tileDrawSizePx
        val newCenterY = focalAtNew.y - focalOffsetFromCenterPxY / tileDrawSizePx
        val newCenter = worldTileToLatLon(newCenterX, newCenterY, clampedTarget)
        return newCenter to clampedTarget
    }

    /**
     * Projects [point] onto screen pixels within a viewport centered on [center] at [zoom],
     * automatically choosing the shortest wrap across the antimeridian.
     */
    fun geoToScreenOffset(
        point: GeoPoint,
        center: GeoPoint,
        zoom: Double,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
        tileDrawSizePx: Float,
    ): Pair<Float, Float> {
        if (!viewportWidthPx.isFinite() || !viewportHeightPx.isFinite() || !tileDrawSizePx.isFinite() || tileDrawSizePx <= 0f) {
            return 0f to 0f
        }
        val safeZoom = clampZoom(zoom)
        val n = 2.0.pow(safeZoom)
        val centerTile = latLonToWorldTile(center.latitude, center.longitude, safeZoom)
        val targetTile = latLonToWorldTile(point.latitude, point.longitude, safeZoom)

        var dx = targetTile.x - centerTile.x
        if (dx > n / 2.0) dx -= n
        if (dx < -n / 2.0) dx += n
        val dy = targetTile.y - centerTile.y

        val screenX = viewportWidthPx / 2f + (dx * tileDrawSizePx).toFloat()
        val screenY = viewportHeightPx / 2f + (dy * tileDrawSizePx).toFloat()
        if (!screenX.isFinite() || !screenY.isFinite()) return 0f to 0f
        return screenX to screenY
    }

    /**
     * Computes only the tiles intersecting the viewport (plus an optional 1-tile ring prefetch)
     * for integer zoom `min(floor(zoom), maxTileZoom)`.
     */
    fun computeVisibleTiles(
        center: GeoPoint,
        zoom: Double,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
        tileDrawSizePx: Float,
        maxTileZoom: Int = MAX_ZOOM.toInt(),
        includePrefetchRing: Boolean = true,
    ): VisibleTileSet {
        if (!viewportWidthPx.isFinite() ||
            !viewportHeightPx.isFinite() ||
            !tileDrawSizePx.isFinite() ||
            viewportWidthPx <= 0f ||
            viewportHeightPx <= 0f ||
            tileDrawSizePx <= 0f
        ) {
            return VisibleTileSet(tileZoom = MIN_ZOOM.toInt(), visible = emptyList(), prefetch = emptyList())
        }
        val clampedZoom = clampZoom(zoom)
        val tileZoom = floor(clampedZoom).toInt().coerceIn(MIN_ZOOM.toInt(), maxTileZoom)
        val tileCount = 1 shl tileZoom
        val scale = 2.0.pow(clampedZoom - tileZoom)
        val scaledTilePx = (tileDrawSizePx * scale).toFloat()

        val centerAtTileZoom = latLonToWorldTile(center.latitude, center.longitude, tileZoom.toDouble())
        val halfWidthTiles = (viewportWidthPx / 2f) / scaledTilePx
        val halfHeightTiles = (viewportHeightPx / 2f) / scaledTilePx

        val minCol = floor(centerAtTileZoom.x - halfWidthTiles).toInt()
        val maxCol = ceil(centerAtTileZoom.x + halfWidthTiles).toInt() - 1
        val minRow = floor(centerAtTileZoom.y - halfHeightTiles).toInt().coerceIn(0, tileCount - 1)
        val maxRow = (ceil(centerAtTileZoom.y + halfHeightTiles).toInt() - 1).coerceIn(0, tileCount - 1)

        val visible = ArrayList<VisibleTile>()
        val visibleCoordSet = LinkedHashSet<TileCoord>()

        for (row in minRow..maxRow) {
            for (col in minCol..maxCol) {
                val wrappedCol = ((col % tileCount) + tileCount) % tileCount
                val leftPx = viewportWidthPx / 2f + ((col - centerAtTileZoom.x) * scaledTilePx).toFloat()
                val topPx = viewportHeightPx / 2f + ((row - centerAtTileZoom.y) * scaledTilePx).toFloat()
                val coord = TileCoord(z = tileZoom, x = wrappedCol, y = row)
                visible.add(
                    VisibleTile(
                        coord = coord,
                        leftPx = leftPx,
                        topPx = topPx,
                        sizePx = scaledTilePx,
                    ),
                )
                visibleCoordSet.add(coord)
            }
        }

        // The middle of the map loads first. The order only changes when another tile gets there, not at each pan.
        val middleCol = floor(centerAtTileZoom.x).toInt()
        val middleRow = floor(centerAtTileZoom.y).toInt()
        val columns = maxCol - minCol + 1
        val fromMiddle = visible.indices.sortedBy { i ->
            val dx = minCol + i % columns - middleCol
            val dy = minRow + i / columns - middleRow
            dx * dx + dy * dy
        }.map { visible[it] }

        val prefetch = ArrayList<TileCoord>()
        if (includePrefetchRing) {
            val prefetchSet = LinkedHashSet<TileCoord>()
            val ringMinRow = (minRow - 1).coerceAtLeast(0)
            val ringMaxRow = (maxRow + 1).coerceAtMost(tileCount - 1)
            val ringMinCol = minCol - 1
            val ringMaxCol = maxCol + 1
            for (row in ringMinRow..ringMaxRow) {
                for (col in ringMinCol..ringMaxCol) {
                    val isRingEdge = row < minRow || row > maxRow || col < minCol || col > maxCol
                    if (!isRingEdge) continue
                    val wrappedCol = ((col % tileCount) + tileCount) % tileCount
                    val coord = TileCoord(z = tileZoom, x = wrappedCol, y = row)
                    if (coord !in visibleCoordSet && prefetchSet.add(coord)) {
                        prefetch.add(coord)
                    }
                }
            }
        }

        return VisibleTileSet(
            tileZoom = tileZoom,
            visible = fromMiddle,
            prefetch = prefetch,
        )
    }

    fun osmTileUrl(coord: TileCoord): String =
        "$OSM_TILE_HOST/${coord.z}/${coord.x}/${coord.y}.png"

    fun rainViewerTileUrl(host: String, framePath: String, coord: TileCoord): String {
        val cleanHost = host.trimEnd('/')
        val cleanPath = if (framePath.startsWith("/")) framePath else "/$framePath"
        return "$cleanHost$cleanPath/$RAINVIEWER_TILE_SIZE/${coord.z}/${coord.x}/${coord.y}/$RAINVIEWER_COLOR_SCHEME/$RAINVIEWER_OPTIONS.png"
    }

    /**
     * Sorts & deduplicates RainViewer manifest frames chronologically by `epochSeconds`:
     * - Drops invalid timestamps (`<= 0`) or unsafe/blank tile paths.
     * - Deduplicates colliding timestamps, preferring observed (`!isForecast`) over forecast.
     * - Strips any forecast frame whose timestamp is `<=` the latest observed past frame.
     */
    fun normalizeFrames(frames: List<RadarFrame>): List<RadarFrame> {
        if (frames.isEmpty()) return emptyList()
        val byEpoch = LinkedHashMap<Long, RadarFrame>(frames.size)
        for (frame in frames) {
            if (frame.epochSeconds <= 0L || !isSafeFramePath(frame.path)) continue
            val existing = byEpoch[frame.epochSeconds]
            if (existing == null || (existing.isForecast && !frame.isForecast)) {
                byEpoch[frame.epochSeconds] = frame
            }
        }
        if (byEpoch.isEmpty()) return emptyList()
        val sorted = byEpoch.values.sortedWith(
            compareBy<RadarFrame> { it.epochSeconds }.thenBy { if (it.isForecast) 1 else 0 },
        )
        val latestPastEpoch = sorted.lastOrNull { !it.isForecast }?.epochSeconds
        return if (latestPastEpoch == null) {
            sorted
        } else {
            sorted.filter { !it.isForecast || it.epochSeconds > latestPastEpoch }
        }
    }

    /**
     * Resolves a safe active frame index after a manifest refresh:
     * - Returns `0` for empty manifests.
     * - If the user was on the previous "Now" (`latestPastIndex`) frame while paused (or had no
     *   prior frames), snaps cleanly to the new `latestPastIndex`.
     * - If the user was scrubbing a specific timestamp or actively playing, preserves the same
     *   `epochSeconds` (or clamps to the nearest timestamp if it rolled off the window).
     */
    fun resolveFrameIndexAfterRefresh(
        previousFrames: List<RadarFrame>,
        previousIndex: Int,
        newFrames: List<RadarFrame>,
        wasPlaying: Boolean,
    ): Int {
        if (newFrames.isEmpty()) return 0
        val newLatestPast = newFrames.indexOfLast { !it.isForecast }.coerceAtLeast(0)
        val prevFrame = previousFrames.getOrNull(previousIndex) ?: return newLatestPast
        val prevLatestPast = previousFrames.indexOfLast { !it.isForecast }.coerceAtLeast(0)
        if (!wasPlaying && previousIndex == prevLatestPast) {
            return newLatestPast
        }
        val exactIdx = newFrames.indexOfFirst { it.epochSeconds == prevFrame.epochSeconds }
        if (exactIdx >= 0) return exactIdx
        var nearestIdx = 0
        var bestDist = Long.MAX_VALUE
        for (i in newFrames.indices) {
            val dist = abs(newFrames[i].epochSeconds - prevFrame.epochSeconds)
            if (dist < bestDist) {
                bestDist = dist
                nearestIdx = i
            }
        }
        return nearestIdx.coerceIn(0, newFrames.lastIndex)
    }

    /** Maps a normalized `[0, 1]` scrubber fraction to physical X coordinate in LTR or RTL. */
    fun scrubberXForFraction(fraction: Float, widthPx: Float, isRtl: Boolean = false): Float {
        if (!fraction.isFinite() || !widthPx.isFinite() || widthPx <= 0f) return 0f
        val clamped = fraction.coerceIn(0f, 1f)
        return if (isRtl) widthPx * (1f - clamped) else widthPx * clamped
    }

    /**
     * Maximum track fraction occupied by past radar frames when forecast frames are present
     * (reserves 37% of the scrubber track for the forecast segment & 12-hour end timestamp,
     * matching macOS `RadarScrubberLayout.maxPastFraction`).
     */
    const val MAX_SCRUBBER_PAST_FRACTION: Float = 0.63f

    /**
     * Piecewise linear scrubber track projection placing the `"Now"` divider at most at
     * [MAX_SCRUBBER_PAST_FRACTION] when forecast frames exist so the `"Now"` tick, thumb, and
     * caption align cleanly without crowding `12h` endpoint timestamps (`12:30 PM`).
     */
    fun scrubberTrackFraction(
        index: Int,
        frameCount: Int,
        latestPastIndex: Int,
        hasForecast: Boolean,
    ): Float {
        if (frameCount <= 1) return 0.5f
        val last = frameCount - 1
        val clamped = index.coerceIn(0, last)
        if (!hasForecast || latestPastIndex <= 0 || latestPastIndex >= last) {
            return clamped.toFloat() / last.toFloat()
        }
        val nowFrac = minOf(latestPastIndex.toFloat() / last.toFloat(), MAX_SCRUBBER_PAST_FRACTION)
        return if (clamped <= latestPastIndex) {
            nowFrac * (clamped.toFloat() / latestPastIndex.toFloat())
        } else {
            val forecastSpan = (last - latestPastIndex).toFloat()
            nowFrac + (1f - nowFrac) * ((clamped - latestPastIndex).toFloat() / forecastSpan)
        }
    }

    /** Inverse mapping from normalized `[0, 1]` scrubber track fraction back to nearest frame index. */
    fun scrubberFrameIndexForFraction(
        fraction: Float,
        frameCount: Int,
        latestPastIndex: Int,
        hasForecast: Boolean,
    ): Int {
        if (frameCount <= 1) return 0
        val safeFrac = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
        val last = frameCount - 1
        if (!hasForecast || latestPastIndex <= 0 || latestPastIndex >= last) {
            return (safeFrac * last.toFloat()).roundToInt().coerceIn(0, last)
        }
        val nowFrac = minOf(latestPastIndex.toFloat() / last.toFloat(), MAX_SCRUBBER_PAST_FRACTION)
        return if (safeFrac <= nowFrac) {
            val ratio = safeFrac / nowFrac.coerceAtLeast(1e-6f)
            (ratio * latestPastIndex.toFloat()).roundToInt().coerceIn(0, latestPastIndex)
        } else {
            val ratio = (safeFrac - nowFrac) / (1f - nowFrac).coerceAtLeast(1e-6f)
            val offset = (ratio * (last - latestPastIndex).toFloat()).roundToInt()
            (latestPastIndex + offset).coerceIn(latestPastIndex, last)
        }
    }

    /**
     * Formats a compact scrubber endpoint clock label (`10:00\u00A0AM` in 12h, `10:00` in 24h)
     * with a non-breaking space before AM/PM so timestamps never wrap or strand meridiem tokens.
     */
    fun formatScrubberEndpointClock(
        epochSeconds: Long,
        timeZoneId: String,
        use24Hour: Boolean,
    ): String {
        val pattern = if (use24Hour) "HH:mm" else "h:mm\u00A0a"
        return formatRadarClock(pattern, timeZoneId, epochSeconds * 1000L)
    }

    /**
     * Selects the richest non-colliding scrubber endpoint label tier (`0` = offset + clock,
     * `1` = clock only, `2` = compact offset only) so `12h` AM/PM timestamps appear cleanly
     * whenever space allows without displacing `"Now"` off its vertical divider tick.
     */
    fun selectScrubberLabelTier(
        trackWidthPx: Float,
        nowFraction: Float,
        hasForecast: Boolean,
        tierWidthsPx: List<Pair<Float, Float>>,
        nowLabelWidthPx: Float,
        minGapPx: Float,
        isRtl: Boolean = false,
        maxNowShiftPx: Float = 10f,
    ): Int {
        if (tierWidthsPx.isEmpty()) return 0
        if (!trackWidthPx.isFinite() || trackWidthPx <= 0f) return tierWidthsPx.lastIndex
        val safeGap = if (minGapPx.isFinite()) minGapPx.coerceAtLeast(0f) else 0f
        val safeMaxShift = if (maxNowShiftPx.isFinite()) maxNowShiftPx.coerceAtLeast(0f) else 10f
        val targetNowLeft = scrubberXForFraction(nowFraction, trackWidthPx, isRtl) - nowLabelWidthPx / 2f

        for (tier in tierWidthsPx.indices) {
            val (startW, endW) = tierWidthsPx[tier]
            if (!startW.isFinite() || !endW.isFinite()) continue
            if (!hasForecast) {
                if (startW + endW + safeGap <= trackWidthPx) return tier
            } else {
                val placedNowLeft = computeScrubberNowLabelOffsetPx(
                    trackWidthPx = trackWidthPx,
                    nowFraction = nowFraction,
                    startLabelWidthPx = startW,
                    nowLabelWidthPx = nowLabelWidthPx,
                    endLabelWidthPx = endW,
                    minGapPx = safeGap,
                    isRtl = isRtl,
                )
                if (placedNowLeft != null && abs(placedNowLeft - targetNowLeft) <= safeMaxShift) {
                    return tier
                }
            }
        }
        return tierWidthsPx.lastIndex
    }

    /**
     * Returns an adjusted `.sp` font size so floating map HUD / cartographic text scales up
     * accessibly with [systemFontScale] while staying bounded at [maxEffectiveScale] (preserving
     * exact [baseSp] at `1.0x` and preventing map overlays from colliding or clipping at `2.0x`).
     */
    fun scaledHudFontSp(
        baseSp: Float,
        systemFontScale: Float,
        maxEffectiveScale: Float = 1.45f,
    ): Float {
        if (!baseSp.isFinite() || baseSp <= 0f) return 0f
        if (!systemFontScale.isFinite() || systemFontScale <= 1f) return baseSp
        val cap = if (maxEffectiveScale.isFinite()) maxEffectiveScale.coerceAtLeast(1f) else 1.45f
        return if (systemFontScale <= cap) baseSp else baseSp * (cap / systemFontScale)
    }

    /**
     * Effective visual multiplier actually rendered for a HUD element capped at [maxEffectiveScale].
     * Always `1f` when `systemFontScale <= 1f`.
     */
    fun effectiveHudScale(
        systemFontScale: Float,
        maxEffectiveScale: Float = 1.45f,
    ): Float {
        if (!systemFontScale.isFinite() || systemFontScale <= 1f) return 1f
        val cap = if (maxEffectiveScale.isFinite()) maxEffectiveScale.coerceAtLeast(1f) else 1.45f
        return systemFontScale.coerceIn(1f, cap)
    }

    /**
     * Determines whether the top-left unified frosted HUD (`Now · time | wind`) should adapt from
     * a single-row horizontal capsule into a calm 2-row stacked capsule so timestamp & wind never
     * truncate or collide with the right-edge 2-pill Maps controls.
     */
    fun shouldStackTopHud(
        availableWidthDp: Float,
        systemFontScale: Float,
        hasWindReadout: Boolean,
        isForecast: Boolean = false,
        maxEffectiveScale: Float = 1.50f,
        is12Hour: Boolean = false,
    ): Boolean {
        if (!hasWindReadout) return false
        if (!availableWidthDp.isFinite() || availableWidthDp <= 0f) return false
        val effScale = effectiveHudScale(systemFontScale, maxEffectiveScale)
        val baseSingleRowDp = when {
            isForecast && is12Hour -> 322f
            isForecast -> 296f
            is12Hour -> 254f
            else -> 232f
        }
        val requiredSingleRowDp = baseSingleRowDp * effScale
        return availableWidthDp < requiredSingleRowDp
    }

    /**
     * Bottom clearance (in dp) for the floating radar scrubber deck above `GlassNavBar` (or inset
     * beside `GlassRail`), preserving exact `86dp` at `1.0x` and exact `16dp` clearance at `2.0x`.
     */
    fun bottomScrubberClearanceDp(
        systemFontScale: Float,
        usesSideRail: Boolean,
    ): Float {
        if (usesSideRail) return 16f
        val safeScale = if (systemFontScale.isFinite()) systemFontScale.coerceIn(1f, 1.55f) else 1f
        return 58f * safeScale + 28f
    }

    /**
     * Inner tonal circle diameter (in dp) for Play/Pause and `1×`/`2×` speed controls inside their
     * `48dp` hit targets: `34dp` at `1.0x`, expanding cleanly up to `42dp` at `2.0x` so `1×`/`2×`
     * never clips against the circular edge.
     */
    fun scrubberButtonCircleDp(systemFontScale: Float): Float {
        val safeScale = if (systemFontScale.isFinite()) systemFontScale.coerceIn(1f, 2f) else 1f
        return (34f + (safeScale - 1f) * 8f).coerceIn(34f, 42f)
    }

    /**
     * Computes the exact physical left-offset (in px) for the `"Now"` scrubber caption so it stays
     * aligned with [nowFraction] while NEVER overlapping the start (`-2h`) or end (`+30m`) captions
     * in either LTR or RTL. Returns `null` only if the track is too narrow to fit all three labels.
     */
    fun computeScrubberNowLabelOffsetPx(
        trackWidthPx: Float,
        nowFraction: Float,
        startLabelWidthPx: Float,
        nowLabelWidthPx: Float,
        endLabelWidthPx: Float,
        minGapPx: Float,
        isRtl: Boolean = false,
    ): Float? {
        if (!trackWidthPx.isFinite() ||
            !nowFraction.isFinite() ||
            !startLabelWidthPx.isFinite() ||
            !nowLabelWidthPx.isFinite() ||
            !endLabelWidthPx.isFinite() ||
            !minGapPx.isFinite() ||
            trackWidthPx <= 0f ||
            nowLabelWidthPx <= 0f
        ) {
            return null
        }
        val safeStartW = startLabelWidthPx.coerceAtLeast(0f)
        val safeEndW = endLabelWidthPx.coerceAtLeast(0f)
        val safeGap = minGapPx.coerceAtLeast(0f)
        val leftEdgeLabelW = if (isRtl) safeEndW else safeStartW
        val rightEdgeLabelW = if (isRtl) safeStartW else safeEndW
        val minLeft = leftEdgeLabelW + safeGap
        val maxLeft = trackWidthPx - rightEdgeLabelW - nowLabelWidthPx - safeGap
        if (minLeft > maxLeft) return null
        val targetCenterX = scrubberXForFraction(nowFraction, trackWidthPx, isRtl)
        return (targetCenterX - nowLabelWidthPx / 2f).coerceIn(minLeft, maxLeft)
    }

    /**
     * Returns true when the 4 precipitation intensity stops (`Light 0.5 ... Storm 50+`) cannot fit
     * comfortably on one row without crowding or creating an orphan wrap, triggering a balanced
     * color-keyed 2×2 legend grid instead.
     */
    fun shouldUseTwoRowIntensityLegend(
        availableWidthPx: Float,
        totalStopsWidthPx: Float,
        stopCount: Int,
        minGapPx: Float,
    ): Boolean {
        if (!availableWidthPx.isFinite() ||
            !totalStopsWidthPx.isFinite() ||
            !minGapPx.isFinite() ||
            availableWidthPx <= 0f ||
            stopCount <= 1
        ) {
            return false
        }
        val requiredPx = totalStopsWidthPx + (stopCount - 1) * minGapPx.coerceAtLeast(0f)
        return requiredPx > availableWidthPx
    }

    /**
     * Returns true when the inner range-ring label (`50 km`) has clean vertical clearance from
     * both the outer ring label (`100 km`) above it and the center city pin / readout below it.
     */
    fun shouldDrawInnerRingLabel(
        innerRadiusPx: Float,
        outerRadiusPx: Float,
        innerLabelHeightPx: Float,
        outerLabelHeightPx: Float,
        pinTopClearancePx: Float,
        minGapPx: Float,
    ): Boolean {
        if (!innerRadiusPx.isFinite() ||
            !outerRadiusPx.isFinite() ||
            !innerLabelHeightPx.isFinite() ||
            !outerLabelHeightPx.isFinite() ||
            !pinTopClearancePx.isFinite() ||
            !minGapPx.isFinite() ||
            innerRadiusPx <= 0f
        ) {
            return false
        }
        val gap = minGapPx.coerceAtLeast(0f)
        val innerTopFromCenter = innerRadiusPx + innerLabelHeightPx / 2f
        val innerBottomFromCenter = innerRadiusPx - innerLabelHeightPx / 2f
        val outerBottomFromCenter = outerRadiusPx - outerLabelHeightPx / 2f
        val clearsOuter = outerBottomFromCenter - innerTopFromCenter >= gap
        val clearsPin = innerBottomFromCenter - pinTopClearancePx.coerceAtLeast(0f) >= gap
        return clearsOuter && clearsPin
    }

    /**
     * Computes the clamped horizontal fraction `[minEdgeFraction, maxEdgeFraction]` for placing the
     * `"Now"` caption underneath the scrubber track's past/forecast boundary without colliding with
     * the start (`-2h`) or end (`+30m`) endpoint captions.
     */
    fun computeScrubberNowLabelFraction(
        latestPastIndex: Int,
        frameCount: Int,
        minEdgeFraction: Float = 0.24f,
        maxEdgeFraction: Float = 0.76f,
    ): Float {
        if (frameCount <= 1) return 0.5f
        val safeMin = if (minEdgeFraction.isFinite()) minEdgeFraction.coerceIn(0f, 0.5f) else 0.24f
        val safeMax = if (maxEdgeFraction.isFinite()) maxEdgeFraction.coerceIn(0.5f, 1f) else 0.76f
        val safeIdx = latestPastIndex.coerceIn(0, frameCount - 1)
        val raw = safeIdx.toFloat() / (frameCount - 1).toFloat()
        return raw.coerceIn(safeMin, safeMax)
    }

    /** Formats compact wind readout for the unified top-left radar HUD capsule (`11 km/h NE`). */
    fun formatRadarHudWindLabel(
        windSpeedMs: Double,
        windDirectionDeg: Double,
        windUnit: WindUnit,
    ): String {
        val speedLabel = formatWindSpeed(windSpeedMs, windUnit)
        val cardinal = windDirectionCardinal(windDirectionDeg)
        return "$speedLabel $cardinal"
    }

    /** Natural spoken accessibility summary for the unified top-left radar HUD capsule. */
    fun buildRadarHudA11ySummary(
        timestampLabel: RadarTimestampLabel?,
        isLoading: Boolean,
        cityName: String?,
        windSpeedMs: Double?,
        windDirectionDeg: Double?,
        windUnit: WindUnit,
    ): String {
        val timePart = when {
            isLoading && timestampLabel == null -> "Loading radar"
            timestampLabel != null -> buildString {
                if (timestampLabel.isForecast) append("Forecast, ")
                append("${timestampLabel.relativeText}, ${timestampLabel.clockText}")
            }
            else -> cityName?.takeIf { it.isNotBlank() } ?: "Radar"
        }
        val windPart = if (windSpeedMs != null &&
            windDirectionDeg != null &&
            windSpeedMs.isFinite() &&
            windDirectionDeg.isFinite()
        ) {
            "Wind ${formatWindSpeed(windSpeedMs, windUnit)} from ${windDirectionSpoken(windDirectionDeg)}"
        } else {
            null
        }
        return if (windPart != null) "$timePart. $windPart" else timePart
    }

    private fun isSafeFramePath(path: String): Boolean =
        path.startsWith("/") && path.length > 1 && !path.contains("..") && !path.any { it.isWhitespace() }

    /**
     * Returns true once the latest observed RainViewer frame (or first frame if forecast-only)
     * has aged past [maxAgeMillis] (30 minutes by default), signaling stale/expired radar tiles.
     * Also when it is that far in the future, which means that the clock was set back.
     */
    fun isManifestExpired(
        frames: List<RadarFrame>,
        nowMillis: Long,
        maxAgeMillis: Long = MAX_MANIFEST_EXPIRED_AGE_MILLIS,
    ): Boolean {
        if (frames.isEmpty() || maxAgeMillis <= 0L) return false
        return abs(ageMillis(frames, nowMillis)) >= maxAgeMillis
    }

    /** Whether the images can be called expired on screen. They can't when only the clock is wrong. */
    fun areImagesOld(frames: List<RadarFrame>, nowMillis: Long): Boolean =
        frames.isNotEmpty() && ageMillis(frames, nowMillis) >= MAX_MANIFEST_EXPIRED_AGE_MILLIS

    private fun ageMillis(frames: List<RadarFrame>, nowMillis: Long): Long {
        val referenceFrame = frames.lastOrNull { !it.isForecast } ?: frames.first()
        return nowMillis - referenceFrame.epochSeconds * 1000L
    }

    /**
     * Returns true when an expired RainViewer manifest should trigger an automatic debounced
     * refresh without looping if the upstream feed remains delayed or offline.
     */
    fun shouldAutoRefreshManifest(
        frames: List<RadarFrame>,
        nowMillis: Long,
        lastRefreshAttemptMillis: Long,
        maxAgeMillis: Long = MAX_MANIFEST_EXPIRED_AGE_MILLIS,
        cooldownMillis: Long = MANIFEST_AUTO_REFRESH_COOLDOWN_MILLIS,
    ): Boolean {
        if (!isManifestExpired(frames, nowMillis, maxAgeMillis)) return false
        if (lastRefreshAttemptMillis > 0L) {
            val elapsed = nowMillis - lastRefreshAttemptMillis
            if (elapsed in 0L until cooldownMillis.coerceAtLeast(0L)) return false
        }
        return true
    }

    fun formatRadarTimestamp(
        frames: List<RadarFrame>,
        activeIndex: Int,
        nowMillis: Long,
        timeZoneId: String,
        use24Hour: Boolean,
    ): RadarTimestampLabel? {
        val frame = frames.getOrNull(activeIndex) ?: return null
        val rawLatestPastIndex = frames.indexOfLast { !it.isForecast }
        val hasPastFrame = rawLatestPastIndex >= 0
        val frameMillis = frame.epochSeconds * 1000L
        val referenceMillis = if (hasPastFrame) {
            frames[rawLatestPastIndex].epochSeconds * 1000L
        } else {
            nowMillis
        }
        val offsetMinutes = ((frameMillis - referenceMillis) / 60_000L).toInt()
        val isLiveNow = hasPastFrame &&
            !frame.isForecast &&
            activeIndex == rawLatestPastIndex &&
            abs(nowMillis - frameMillis) < MAX_LIVE_AGE_MILLIS

        val pattern = if (use24Hour) "HH:mm" else "h:mm a"
        val clockText = formatRadarClock(pattern, timeZoneId, frameMillis)

        val relativeText = when {
            isLiveNow -> "Now"
            frame.isForecast && offsetMinutes <= 0 -> "Forecast"
            offsetMinutes == 0 -> "Latest"
            offsetMinutes < 0 -> formatMinutesAgo(abs(offsetMinutes))
            else -> formatMinutesAhead(offsetMinutes)
        }

        return RadarTimestampLabel(
            primaryText = "$relativeText · $clockText",
            relativeText = relativeText,
            clockText = clockText,
            isForecast = frame.isForecast,
            isNow = isLiveNow,
            offsetMinutes = offsetMinutes,
        )
    }

    private fun formatMinutesAgo(minutes: Int): String = when {
        minutes < 60 -> "$minutes min ago"
        minutes % 60 == 0 -> "${minutes / 60}h ago"
        else -> "${minutes / 60}h ${minutes % 60}m ago"
    }

    private fun formatMinutesAhead(minutes: Int): String = when {
        minutes < 60 -> "+$minutes min"
        minutes % 60 == 0 -> "+${minutes / 60}h"
        else -> "+${minutes / 60}h ${minutes % 60}m"
    }

    /** Maps a visual left-to-right band slot index to the Universal Blue intensity index (mirrored in RTL). */
    fun legendBandIndexForPosition(position: Int, count: Int, isRtl: Boolean = false): Int {
        if (count <= 0) return 0
        val clamped = position.coerceIn(0, count - 1)
        return if (isRtl) (count - 1 - clamped) else clamped
    }

    fun windDirectionCardinal(degrees: Double): String {
        if (!degrees.isFinite()) return CARDINAL_DIRECTIONS[0]
        val normalized = ((degrees % 360.0) + 360.0) % 360.0
        val index = ((normalized + 22.5) / 45.0).toInt() % CARDINAL_DIRECTIONS.size
        return CARDINAL_DIRECTIONS[index]
    }

    fun windDirectionSpoken(degrees: Double): String {
        if (!degrees.isFinite()) return CARDINAL_DIRECTIONS_SPOKEN[0]
        val normalized = ((degrees % 360.0) + 360.0) % 360.0
        val index = ((normalized + 22.5) / 45.0).toInt() % CARDINAL_DIRECTIONS_SPOKEN.size
        return CARDINAL_DIRECTIONS_SPOKEN[index]
    }

    fun buildStormTrackA11ySummary(
        bearingToDegrees: Double,
        speedMs: Double,
        windUnit: WindUnit,
    ): String {
        val dir = windDirectionSpoken(bearingToDegrees)
        val speed = formatWindSpeed(speedMs, windUnit)
        return "Storm cells moving toward $dir at $speed"
    }

    fun convertWindSpeed(speedMs: Double, unit: WindUnit): Double {
        if (!speedMs.isFinite()) return 0.0
        return when (unit) {
            WindUnit.KMH -> speedMs * 3.6
            WindUnit.MPH -> speedMs * 2.23693629
            WindUnit.KNOTS -> speedMs * 1.94384449
            WindUnit.MS -> speedMs
        }
    }

    fun formatWindSpeed(speedMs: Double, unit: WindUnit): String {
        val converted = convertWindSpeed(speedMs, unit).coerceAtLeast(0.0)
        val rounded = converted.roundToInt()
        return "$rounded ${unit.symbol}"
    }

    /**
     * Meteorological wind direction is where wind blows FROM; particles flow downwind (+180°).
     */
    fun downwindBearingDegrees(fromDegrees: Double): Double =
        if (!fromDegrees.isFinite()) 0.0 else ((fromDegrees + 180.0) % 360.0 + 360.0) % 360.0

    /**
     * Computes bounded, smooth wind-flow streak geometry from light breeze (`0.2 m/s`) through
     * hurricane/typhoon speeds (`55+ m/s` / `200+ km/h`) without overflowing or vanishing on any viewport.
     */
    fun computeWindVectorVisuals(
        windSpeedMs: Double,
        viewportMinPx: Float,
        density: Float,
    ): RadarWindVectorVisuals? {
        if (!windSpeedMs.isFinite() ||
            windSpeedMs <= 0.15 ||
            !viewportMinPx.isFinite() ||
            viewportMinPx <= 0f ||
            !density.isFinite() ||
            density <= 0f
        ) {
            return null
        }
        val clampedMs = windSpeedMs.coerceIn(0.15, 55.0)
        // Smooth saturating curve: separates calm (2 m/s), gale (18 m/s), and hurricane (45+ m/s).
        val norm = sqrt((clampedMs - 0.15) / (55.0 - 0.15)).coerceIn(0.0, 1.0).toFloat()
        val cycleSpeed = (0.26f + norm * 0.89f).coerceIn(0.26f, 1.15f)
        val maxTravel = minOf(viewportMinPx * 0.24f, 132f * density).coerceAtLeast(12f * density)
        val minTravel = minOf(48f * density, maxTravel)
        val travelPx = (viewportMinPx * (0.14f + 0.08f * norm)).coerceIn(minTravel, maxTravel)
        val maxStreak = minOf(viewportMinPx * 0.26f, 64f * density).coerceAtLeast(10f * density)
        val minStreak = minOf(18f * density, maxStreak)
        val baseStreakPx = ((20f + 44f * norm) * density).coerceIn(minStreak, maxStreak)
        return RadarWindVectorVisuals(
            cycleSpeed = cycleSpeed,
            travelPx = travelPx,
            baseStreakPx = baseStreakPx,
            intensityFraction = norm,
        )
    }

    private const val EARTH_CIRCUMFERENCE_METERS = 40_075_016.68557849
    private const val METERS_PER_KM = 1_000.0
    private const val METERS_PER_MILE = 1_609.344

    private val METRIC_RING_PAIRS_KM = arrayOf(
        5 to 10,
        10 to 25,
        25 to 50,
        50 to 100,
        100 to 250,
        250 to 500,
    )

    private val IMPERIAL_RING_PAIRS_MI = arrayOf(
        3 to 6,
        5 to 15,
        15 to 30,
        30 to 60,
        60 to 150,
        150 to 300,
    )

    /** Ground meters represented by one screen pixel at [latitude] and [zoom]. */
    fun metersPerPixel(
        latitude: Double,
        zoom: Double,
        tileDrawSizePx: Float,
    ): Double {
        if (!tileDrawSizePx.isFinite() || tileDrawSizePx <= 0f) return 0.0
        val latRad = Math.toRadians(clampLatitude(latitude))
        val worldPx = tileDrawSizePx.toDouble() * 2.0.pow(clampZoom(zoom))
        return (EARTH_CIRCUMFERENCE_METERS * cos(latRad)).coerceAtLeast(1.0) / worldPx
    }

    /**
     * Picks two clean concentric range rings centered on [latitude] whose outer radius stays
     * visually calm around the city marker (`~72..185 dp`), respecting metric vs imperial units.
     */
    fun computeRangeRings(
        latitude: Double,
        zoom: Double,
        tileDrawSizePx: Float,
        density: Float,
        useImperial: Boolean,
    ): RadarRangeRings? {
        if (!tileDrawSizePx.isFinite() || !density.isFinite() || tileDrawSizePx <= 0f || density <= 0f) return null
        val mpp = metersPerPixel(latitude, zoom, tileDrawSizePx)
        if (mpp <= 0.0) return null

        val pairs = if (useImperial) IMPERIAL_RING_PAIRS_MI else METRIC_RING_PAIRS_KM
        val unitMeters = if (useImperial) METERS_PER_MILE else METERS_PER_KM
        val unitSuffix = if (useImperial) "mi" else "km"

        var bestPair = pairs[0]
        var bestDist = Double.POSITIVE_INFINITY
        val targetOuterDp = 128.0

        for (pair in pairs) {
            val outerPx = (pair.second * unitMeters) / mpp
            val outerDp = outerPx / density
            val diff = abs(outerDp - targetOuterDp)
            if (outerDp in 68.0..195.0 && diff < bestDist) {
                bestDist = diff
                bestPair = pair
            }
        }
        if (!bestDist.isFinite()) {
            // Fallback to closest ring pair within broad visible bounds
            for (pair in pairs) {
                val outerDp = ((pair.second * unitMeters) / mpp) / density
                val diff = abs(outerDp - targetOuterDp)
                if (diff < bestDist) {
                    bestDist = diff
                    bestPair = pair
                }
            }
        }

        val innerMeters = bestPair.first * unitMeters
        val outerMeters = bestPair.second * unitMeters
        val innerPx = (innerMeters / mpp).toFloat()
        val outerPx = (outerMeters / mpp).toFloat()
        val outerDp = outerPx / density
        if (outerDp < 32f || outerDp > 320f) return null

        return RadarRangeRings(
            innerMeters = innerMeters,
            outerMeters = outerMeters,
            innerLabel = "${bestPair.first} $unitSuffix",
            outerLabel = "${bestPair.second} $unitSuffix",
            innerRadiusPx = innerPx,
            outerRadiusPx = outerPx,
        )
    }

    /**
     * Estimates coherent storm-cell motion vector (`bearingToDegrees`, `speedMs`) from two
     * consecutive downsampled `gridSize × gridSize` radar reflectivity grids using 2D normalized
     * cross-correlation. Pure, deterministic, and zero-allocation beyond tiny loop vars.
     */
    fun estimateStormTrack(
        prevGrid: DoubleArray,
        currGrid: DoubleArray,
        gridSize: Int,
        metersPerCell: Double,
        deltaSeconds: Double,
        maxShiftCells: Int = 5,
    ): StormTrackEstimate? {
        val total = gridSize * gridSize
        if (gridSize < 8 || prevGrid.size < total || currGrid.size < total) return null
        if (!metersPerCell.isFinite() || metersPerCell <= 0.0 || !deltaSeconds.isFinite() || deltaSeconds < 120.0) {
            return null
        }

        var prevActive = 0
        var currActive = 0
        for (i in 0 until total) {
            val a = prevGrid[i]
            val b = currGrid[i]
            if (!a.isFinite() || !b.isFinite()) return null
            if (a > 0.05) prevActive++
            if (b > 0.05) currActive++
        }
        val prevFrac = prevActive.toDouble() / total
        val currFrac = currActive.toDouble() / total
        if (prevFrac < 0.015 || currFrac < 0.015 || prevFrac > 0.92 || currFrac > 0.92) return null

        var bestDx = 0
        var bestDy = 0
        var bestCorr = -1.0
        var zeroCorr = -1.0

        val shift = maxShiftCells.coerceIn(1, gridSize / 3)
        for (dy in -shift..shift) {
            for (dx in -shift..shift) {
                var dot = 0.0
                var normA = 0.0
                var normB = 0.0
                val yStart = maxOf(0, -dy)
                val yEnd = minOf(gridSize, gridSize - dy)
                val xStart = maxOf(0, -dx)
                val xEnd = minOf(gridSize, gridSize - dx)
                for (y in yStart until yEnd) {
                    val prevRow = y * gridSize
                    val currRow = (y + dy) * gridSize
                    for (x in xStart until xEnd) {
                        val a = prevGrid[prevRow + x]
                        val b = currGrid[currRow + x + dx]
                        dot += a * b
                        normA += a * a
                        normB += b * b
                    }
                }
                val denom = sqrt(normA * normB)
                val corr = if (denom > 1e-9) dot / denom else 0.0
                if (dx == 0 && dy == 0) zeroCorr = corr
                if (corr > bestCorr) {
                    bestCorr = corr
                    bestDx = dx
                    bestDy = dy
                }
            }
        }

        if (bestCorr < 0.52 || (bestDx == 0 && bestDy == 0)) return null
        // Require a meaningful improvement over stationary zero-shift to avoid jitter.
        if (bestCorr - zeroCorr < 0.025) return null

        val distanceMeters = hypot(bestDx.toDouble(), bestDy.toDouble()) * metersPerCell
        val speedMs = distanceMeters / deltaSeconds
        // Clamp out unrealistic noise (< 1.2 m/s ~ 4 km/h or > 55 m/s ~ 200 km/h)
        if (speedMs < 1.2 || speedMs > 55.0) return null

        // Screen/tile coords: +dx is East, +dy is South -> compass bearing: 0° = N, 90° = E
        val bearing = ((Math.toDegrees(atan2(bestDx.toDouble(), -bestDy.toDouble())) % 360.0) + 360.0) % 360.0
        return StormTrackEstimate(
            bearingToDegrees = bearing,
            speedMs = speedMs,
            correlation = bestCorr,
        )
    }

    /**
     * Projects saved-city pins into screen coordinates, skipping offscreen pins and pins that
     * would collide with the active city marker or an already-placed pin.
     */
    fun <T> placeCityPins(
        candidates: List<RadarCityPinCandidate<T>>,
        activeMarkerPoint: GeoPoint?,
        center: GeoPoint,
        zoom: Double,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
        tileDrawSizePx: Float,
        minSpacingX: Float,
        minSpacingY: Float,
        edgeInsetPx: Float = 24f,
        topInsetPx: Float = 72f,
        bottomInsetPx: Float = 140f,
        endInsetPx: Float = edgeInsetPx,
    ): List<PlacedRadarCityPin<T>> {
        if (candidates.isEmpty() ||
            !viewportWidthPx.isFinite() ||
            !viewportHeightPx.isFinite() ||
            !tileDrawSizePx.isFinite() ||
            !minSpacingX.isFinite() ||
            !minSpacingY.isFinite() ||
            !edgeInsetPx.isFinite() ||
            !endInsetPx.isFinite() ||
            !topInsetPx.isFinite() ||
            !bottomInsetPx.isFinite() ||
            !zoom.isFinite() ||
            viewportWidthPx <= 0f ||
            viewportHeightPx <= 0f ||
            tileDrawSizePx <= 0f ||
            minSpacingX < 0f ||
            minSpacingY < 0f
        ) {
            return emptyList()
        }

        val activePos = activeMarkerPoint?.let {
            geoToScreenOffset(it, center, zoom, viewportWidthPx, viewportHeightPx, tileDrawSizePx)
        }?.takeIf { it.first.isFinite() && it.second.isFinite() }
        val placed = ArrayList<PlacedRadarCityPin<T>>(candidates.size)
        val minX = edgeInsetPx
        val maxX = viewportWidthPx - endInsetPx
        val minY = topInsetPx
        val maxY = viewportHeightPx - bottomInsetPx
        if (minX >= maxX || minY >= maxY) return emptyList()

        for (candidate in candidates) {
            if (!candidate.point.latitude.isFinite() || !candidate.point.longitude.isFinite()) continue
            val (sx, sy) = geoToScreenOffset(
                point = candidate.point,
                center = center,
                zoom = zoom,
                viewportWidthPx = viewportWidthPx,
                viewportHeightPx = viewportHeightPx,
                tileDrawSizePx = tileDrawSizePx,
            )
            if (!sx.isFinite() || !sy.isFinite() || sx !in minX..maxX || sy !in minY..maxY) continue
            if (activePos != null &&
                abs(sx - activePos.first) < minSpacingX * 0.72f &&
                abs(sy - activePos.second) < minSpacingY * 1.15f
            ) {
                continue
            }
            var collides = false
            for (existing in placed) {
                if (abs(sx - existing.screenX) < minSpacingX && abs(sy - existing.screenY) < minSpacingY) {
                    collides = true
                    break
                }
            }
            if (!collides) {
                placed.add(
                    PlacedRadarCityPin(
                        id = candidate.id,
                        screenX = sx,
                        screenY = sy,
                        payload = candidate.payload,
                    ),
                )
            }
        }
        return placed
    }

    /**
     * Returns the two calm Maps-style right-edge control pill groups:
     * 1) Layers pill (`wind`, `rings`, optional `pin`), 2) Navigation pill (`+`, `−`, `recenter`),
     * separated by a clean `10.dp` gap while preserving `>= 48.dp` touch targets.
     */
    fun controlPillGroups(hasOtherCities: Boolean): RadarControlPillGroups = RadarControlPillGroups(
        layersPill = buildList {
            add(RadarControlItem.WIND)
            add(RadarControlItem.RANGE_RINGS)
            if (hasOtherCities) add(RadarControlItem.CITY_PINS)
        },
        navigationPill = listOf(
            RadarControlItem.ZOOM_IN,
            RadarControlItem.ZOOM_OUT,
            RadarControlItem.RECENTER,
        ),
        pillGapDp = 10,
        minTouchTargetDp = 48,
    )

    /** Formats the haloed active-city pin readout (`"Madrid · 8°"` or `"Madrid"`). */
    fun formatActivePinReadout(cityName: String?, tempText: String?): String? {
        val cleanCity = cityName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val cleanTemp = tempText?.trim()?.takeIf { it.isNotEmpty() }
        return if (cleanTemp != null) "$cleanCity · $cleanTemp" else cleanCity
    }

    /**
     * Places the center pin readout above the pin when a visible storm-track arrow points
     * roughly southward (`145°..215°`) so the arrow never strikes through the city label.
     */
    fun shouldPlacePinLabelAbove(stormTrackBearingDeg: Double?): Boolean {
        if (stormTrackBearingDeg == null || !stormTrackBearingDeg.isFinite()) return false
        val normalized = ((stormTrackBearingDeg % 360.0) + 360.0) % 360.0
        return normalized in 145.0..215.0
    }

    /**
     * Selects the compass azimuth (in degrees, `0° = North`, clockwise) for range-ring distance
     * labels (`30 mi` / `60 mi`, `50 km` / `100 km`). Defaults to due North (`0°`), and rotates
     * cleanly to an upper-quadrant shoulder (`315°` NW or `45°` NE) whenever a northward
     * storm-track vector (`within 40° of North`) would otherwise slice through the labels.
     */
    fun rangeRingLabelAzimuthDegrees(stormTrackBearingDeg: Double?): Double {
        if (stormTrackBearingDeg == null || !stormTrackBearingDeg.isFinite()) return 0.0
        val normalized = ((stormTrackBearingDeg % 360.0) + 360.0) % 360.0
        val distFromNorth = minOf(normalized, 360.0 - normalized)
        if (distFromNorth >= 40.0) return 0.0
        return if (normalized < 180.0) 315.0 else 45.0
    }

    /** Selects a clean geographic graticule degree spacing for [zoom] (~4–8 lines across viewport). */
    fun graticuleStepDegrees(zoom: Double): Double {
        val z = clampZoom(zoom)
        return when {
            z < 4.5 -> 10.0
            z < 6.0 -> 5.0
            z < 7.5 -> 2.0
            z < 9.0 -> 1.0
            z < 10.5 -> 0.5
            else -> 0.25
        }
    }

    /**
     * Computes Web Mercator hairline latitude/longitude graticule screen positions for the
     * fallback cartographic canvas behind OSM tiles so the Radar viewport never appears blank.
     */
    fun computeGraticuleLines(
        center: GeoPoint,
        zoom: Double,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
        tileDrawSizePx: Float,
    ): RadarGraticuleLines {
        val step = graticuleStepDegrees(zoom)
        if (!viewportWidthPx.isFinite() ||
            !viewportHeightPx.isFinite() ||
            !tileDrawSizePx.isFinite() ||
            viewportWidthPx <= 0f ||
            viewportHeightPx <= 0f ||
            tileDrawSizePx <= 0f
        ) {
            return RadarGraticuleLines(stepDegrees = step, meridianXs = emptyList(), parallelYs = emptyList())
        }
        val safeZoom = clampZoom(zoom)
        val n = 2.0.pow(safeZoom)
        val centerTile = latLonToWorldTile(center.latitude, center.longitude, safeZoom)
        val halfW = (viewportWidthPx / 2f) / tileDrawSizePx
        val halfH = (viewportHeightPx / 2f) / tileDrawSizePx

        // Longitude lines (uniform spacing in Web Mercator X)
        val minLonContinuous = ((centerTile.x - halfW) / n) * 360.0 - 180.0
        val maxLonContinuous = ((centerTile.x + halfW) / n) * 360.0 - 180.0
        val startLonIdx = ceil(minLonContinuous / step).toInt()
        val endLonIdx = floor(maxLonContinuous / step).toInt()
        val maxLines = 48
        val meridianXs = ArrayList<Float>()
        if (endLonIdx >= startLonIdx && (endLonIdx - startLonIdx) <= maxLines) {
            for (idx in startLonIdx..endLonIdx) {
                val lonCont = idx * step
                val tileX = ((lonCont + 180.0) / 360.0) * n
                val sx = viewportWidthPx / 2f + ((tileX - centerTile.x) * tileDrawSizePx).toFloat()
                if (sx.isFinite() && sx in -2f..(viewportWidthPx + 2f)) {
                    meridianXs.add(sx)
                }
            }
        }

        // Latitude lines (Web Mercator Y)
        val topGeo = worldTileToLatLon(centerTile.x, (centerTile.y - halfH).coerceIn(0.0, n), safeZoom)
        val bottomGeo = worldTileToLatLon(centerTile.x, (centerTile.y + halfH).coerceIn(0.0, n), safeZoom)
        val minLat = minOf(topGeo.latitude, bottomGeo.latitude).coerceAtLeast(-80.0)
        val maxLat = maxOf(topGeo.latitude, bottomGeo.latitude).coerceAtMost(80.0)
        val startLatIdx = ceil(minLat / step).toInt()
        val endLatIdx = floor(maxLat / step).toInt()
        val parallelYs = ArrayList<Float>()
        if (endLatIdx >= startLatIdx && (endLatIdx - startLatIdx) <= maxLines) {
            for (idx in startLatIdx..endLatIdx) {
                val lat = idx * step
                if (lat < -MAX_MERCATOR_LAT || lat > MAX_MERCATOR_LAT) continue
                val tile = latLonToWorldTile(lat, center.longitude, safeZoom)
                val sy = viewportHeightPx / 2f + ((tile.y - centerTile.y) * tileDrawSizePx).toFloat()
                if (sy.isFinite() && sy in -2f..(viewportHeightPx + 2f)) {
                    parallelYs.add(sy)
                }
            }
        }

        return RadarGraticuleLines(
            stepDegrees = step,
            meridianXs = meridianXs,
            parallelYs = parallelYs,
        )
    }
}
