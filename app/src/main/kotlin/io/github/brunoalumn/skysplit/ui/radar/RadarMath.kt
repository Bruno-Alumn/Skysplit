package io.github.brunoalumn.skysplit.ui.radar

import io.github.brunoalumn.skysplit.core.model.RadarFrame
import io.github.brunoalumn.skysplit.core.model.WindUnit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sinh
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

    private const val OSM_TILE_HOST = "https://tile.openstreetmap.org"
    private val CARDINAL_DIRECTIONS = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")

    fun clampZoom(zoom: Double): Double = zoom.coerceIn(MIN_ZOOM.toDouble(), MAX_ZOOM.toDouble())

    fun clampZoom(zoom: Float): Float = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)

    fun clampLatitude(latitude: Double): Double =
        latitude.coerceIn(-MAX_MERCATOR_LAT, MAX_MERCATOR_LAT)

    fun wrapLongitude(longitude: Double): Double {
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
        val clampedLat = clampLatitude(latitude)
        val wrappedLon = wrapLongitude(longitude)
        val n = 2.0.pow(zoom)
        val x = ((wrappedLon + 180.0) / 360.0) * n
        val latRad = Math.toRadians(clampedLat)
        val y = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n
        return TilePoint(x = x, y = y.coerceIn(0.0, n))
    }

    /**
     * Inverse Web Mercator projection from continuous fractional tile coordinates at [zoom]
     * back to geographic latitude/longitude.
     */
    fun worldTileToLatLon(tileX: Double, tileY: Double, zoom: Double): GeoPoint {
        val n = 2.0.pow(zoom)
        val wrappedX = ((tileX % n) + n) % n
        val clampedY = tileY.coerceIn(0.0, n)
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
        if (tileDrawSizePx <= 0f) return center
        val n = 2.0.pow(zoom)
        val current = latLonToWorldTile(center.latitude, center.longitude, zoom)
        val nextX = current.x - dragPxX / tileDrawSizePx
        val nextY = (current.y - dragPxY / tileDrawSizePx).coerceIn(0.0, n)
        return worldTileToLatLon(nextX, nextY, zoom)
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
        val clampedTarget = clampZoom(targetZoom)
        if (tileDrawSizePx <= 0f || clampedTarget == currentZoom) {
            return center to clampedTarget
        }
        val centerAtOld = latLonToWorldTile(center.latitude, center.longitude, currentZoom)
        val focalTileOldX = centerAtOld.x + focalOffsetFromCenterPxX / tileDrawSizePx
        val focalTileOldY = centerAtOld.y + focalOffsetFromCenterPxY / tileDrawSizePx
        val focalGeo = worldTileToLatLon(focalTileOldX, focalTileOldY, currentZoom)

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
        val n = 2.0.pow(zoom)
        val centerTile = latLonToWorldTile(center.latitude, center.longitude, zoom)
        val targetTile = latLonToWorldTile(point.latitude, point.longitude, zoom)

        var dx = targetTile.x - centerTile.x
        if (dx > n / 2.0) dx -= n
        if (dx < -n / 2.0) dx += n
        val dy = targetTile.y - centerTile.y

        val screenX = viewportWidthPx / 2f + (dx * tileDrawSizePx).toFloat()
        val screenY = viewportHeightPx / 2f + (dy * tileDrawSizePx).toFloat()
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
        if (viewportWidthPx <= 0f || viewportHeightPx <= 0f || tileDrawSizePx <= 0f) {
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
            visible = visible,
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

    fun formatRadarTimestamp(
        frames: List<RadarFrame>,
        activeIndex: Int,
        nowMillis: Long,
        timeZoneId: String,
        use24Hour: Boolean,
    ): RadarTimestampLabel? {
        val frame = frames.getOrNull(activeIndex) ?: return null
        val latestPastIndex = frames.indexOfLast { !it.isForecast }.coerceAtLeast(0)
        val latestPast = frames[latestPastIndex]
        val frameMillis = frame.epochSeconds * 1000L
        val latestPastMillis = latestPast.epochSeconds * 1000L
        val offsetMinutes = ((frameMillis - latestPastMillis) / 60_000L).toInt()
        val isLiveNow = !frame.isForecast &&
            activeIndex == latestPastIndex &&
            abs(nowMillis - frameMillis) < MAX_LIVE_AGE_MILLIS

        val pattern = if (use24Hour) "HH:mm" else "h:mm a"
        val formatter = SimpleDateFormat(pattern, Locale.getDefault()).apply {
            timeZone = TimeZone.getTimeZone(timeZoneId.ifBlank { "UTC" })
        }
        val clockText = formatter.format(Date(frameMillis))

        val relativeText = when {
            isLiveNow -> "Now"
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

    fun windDirectionCardinal(degrees: Double): String {
        val normalized = ((degrees % 360.0) + 360.0) % 360.0
        val index = ((normalized + 22.5) / 45.0).toInt() % CARDINAL_DIRECTIONS.size
        return CARDINAL_DIRECTIONS[index]
    }

    fun convertWindSpeed(speedMs: Double, unit: WindUnit): Double = when (unit) {
        WindUnit.KMH -> speedMs * 3.6
        WindUnit.MPH -> speedMs * 2.23693629
        WindUnit.KNOTS -> speedMs * 1.94384449
        WindUnit.MS -> speedMs
    }

    fun formatWindSpeed(speedMs: Double, unit: WindUnit): String {
        val converted = convertWindSpeed(speedMs, unit)
        val rounded = converted.roundToInt()
        return "$rounded ${unit.symbol}"
    }

    /**
     * Meteorological wind direction is where wind blows FROM; particles flow downwind (+180°).
     */
    fun downwindBearingDegrees(fromDegrees: Double): Double =
        ((fromDegrees + 180.0) % 360.0 + 360.0) % 360.0
}
