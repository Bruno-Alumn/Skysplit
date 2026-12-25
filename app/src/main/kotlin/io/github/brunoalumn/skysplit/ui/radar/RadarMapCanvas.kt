package io.github.brunoalumn.skysplit.ui.radar

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.brunoalumn.skysplit.core.model.RadarFrame
import io.github.brunoalumn.skysplit.core.model.RadarState
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln

/**
 * Full-bleed Web Mercator slippy-map canvas displaying OSM base tiles (with true-dark color matrix
 * inversion/desaturation in dark mode), RainViewer precipitation tiles, and a high-contrast marker.
 */
@Composable
internal fun RadarMapCanvas(
    center: GeoPoint,
    zoom: Float,
    markerPoint: GeoPoint?,
    markerLabel: String,
    radarState: RadarState,
    getCachedTile: (String) -> Bitmap?,
    onRequestTiles: (visibleUrls: List<String>, prefetchUrls: List<String>) -> Unit,
    onTransform: (newCenter: GeoPoint, newZoom: Float) -> Unit,
    onDoubleTapZoom: (focalOffsetFromCenterPxX: Float, focalOffsetFromCenterPxY: Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val tileDrawSizePx = with(density) { RadarMath.BASE_TILE_DP.dp.toPx() }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }

    val latestCenter by rememberUpdatedState(center)
    val latestZoom by rememberUpdatedState(zoom)
    val latestOnTransform by rememberUpdatedState(onTransform)
    val latestOnDoubleTapZoom by rememberUpdatedState(onDoubleTapZoom)
    val latestGetCachedTile by rememberUpdatedState(getCachedTile)
    val latestOnRequestTiles by rememberUpdatedState(onRequestTiles)

    // Reuse ImageBitmap wrappers by URL + Bitmap identity to avoid per-frame allocations.
    val imageBitmapCache = remember {
        object : LinkedHashMap<String, Pair<Bitmap, ImageBitmap>>(96, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, Pair<Bitmap, ImageBitmap>>?,
            ): Boolean = size > 180
        }
    }

    val darkOsmColorFilter = remember { buildDarkOsmColorFilter() }
    val lightOsmColorFilter = remember { buildLightOsmColorFilter() }

    val osmTileSet = remember(center, zoom, viewportSize, tileDrawSizePx) {
        RadarMath.computeVisibleTiles(
            center = center,
            zoom = zoom.toDouble(),
            viewportWidthPx = viewportSize.width.toFloat(),
            viewportHeightPx = viewportSize.height.toFloat(),
            tileDrawSizePx = tileDrawSizePx,
            maxTileZoom = RadarMath.MAX_ZOOM.toInt(),
            includePrefetchRing = true,
        )
    }

    val radarTileSet = remember(center, zoom, viewportSize, tileDrawSizePx) {
        RadarMath.computeVisibleTiles(
            center = center,
            zoom = zoom.toDouble(),
            viewportWidthPx = viewportSize.width.toFloat(),
            viewportHeightPx = viewportSize.height.toFloat(),
            tileDrawSizePx = tileDrawSizePx,
            maxTileZoom = RadarMath.RAINVIEWER_MAX_ZOOM,
            includePrefetchRing = true,
        )
    }

    val activeFrame: RadarFrame? = radarState.activeFrame

    // Smooth GPU-friendly crossfade between outgoing and incoming radar frames.
    var previousFrame by remember { mutableStateOf<RadarFrame?>(null) }
    var lastFramePath by remember { mutableStateOf<String?>(null) }
    val crossfadeAnim = remember { Animatable(1f) }

    LaunchedEffect(activeFrame?.path, radarState.playbackSpeed) {
        val nextPath = activeFrame?.path
        if (nextPath != null && lastFramePath != null && nextPath != lastFramePath) {
            previousFrame = radarState.frames.firstOrNull { it.path == lastFramePath }
            lastFramePath = nextPath
            val durationMs = if (radarState.playbackSpeed >= 2) 110 else 185
            crossfadeAnim.snapTo(0f)
            crossfadeAnim.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = durationMs, easing = LinearOutSlowInEasing),
            )
            previousFrame = null
        } else {
            lastFramePath = nextPath
            previousFrame = null
            crossfadeAnim.snapTo(1f)
        }
    }

    val adjacentFrames: List<RadarFrame> = remember(
        radarState.frames,
        radarState.activeFrameIndex,
        radarState.isWifiPreloadEnabled,
    ) {
        RadarMath.adjacentFrameIndices(
            frameCount = radarState.frames.size,
            activeIndex = radarState.activeFrameIndex,
            allowWifiPreload = radarState.isWifiPreloadEnabled,
        ).mapNotNull { idx -> radarState.frames.getOrNull(idx) }
    }

    val visibleUrls = remember(osmTileSet, radarTileSet, radarState.host, activeFrame) {
        buildList {
            for (tile in osmTileSet.visible) {
                add(RadarMath.osmTileUrl(tile.coord))
            }
            if (radarState.host.isNotBlank() && activeFrame != null) {
                for (tile in radarTileSet.visible) {
                    add(RadarMath.rainViewerTileUrl(radarState.host, activeFrame.path, tile.coord))
                }
            }
        }
    }

    val prefetchUrls = remember(
        osmTileSet,
        radarTileSet,
        radarState.host,
        activeFrame,
        adjacentFrames,
        radarState.isWifiPreloadEnabled,
    ) {
        buildList {
            for (coord in osmTileSet.prefetch) {
                add(RadarMath.osmTileUrl(coord))
            }
            // Preload adjacent animation frames and radar pan ring on unmetered Wi-Fi only.
            if (radarState.isWifiPreloadEnabled && radarState.host.isNotBlank() && activeFrame != null) {
                for (adj in adjacentFrames) {
                    if (adj.path != activeFrame.path) {
                        for (tile in radarTileSet.visible) {
                            add(RadarMath.rainViewerTileUrl(radarState.host, adj.path, tile.coord))
                        }
                    }
                }
                for (coord in radarTileSet.prefetch) {
                    add(RadarMath.rainViewerTileUrl(radarState.host, activeFrame.path, coord))
                }
            }
        }
    }

    LaunchedEffect(visibleUrls, prefetchUrls) {
        if (visibleUrls.isNotEmpty() || prefetchUrls.isNotEmpty()) {
            latestOnRequestTiles(visibleUrls, prefetchUrls)
        }
    }

    val canvasBackground = if (colors.isDark) Color(0xFF0A0D12) else Color(0xFFECEEF1)
    val tileVersionState = rememberUpdatedState(radarState.tileVersion)

    Canvas(
        modifier = modifier
            .background(canvasBackground)
            .clipToBounds()
            .onSizeChanged { viewportSize = it }
            .semantics {
                contentDescription = if (markerLabel.isNotBlank()) {
                    "Precipitation radar map centered near $markerLabel"
                } else {
                    "Precipitation radar map"
                }
            }
            .pointerInput(tileDrawSizePx) {
                detectTapGestures(
                    onDoubleTap = { tapOffset ->
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        latestOnDoubleTapZoom(tapOffset.x - cx, tapOffset.y - cy)
                    },
                )
            }
            .pointerInput(tileDrawSizePx) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var currentCenter = latestCenter
                    var currentZoom = latestZoom.toDouble()
                    var gestureMoved = false

                    while (true) {
                        val event = awaitPointerEvent()
                        val pressedChanges = event.changes.filter { it.pressed }
                        if (pressedChanges.isEmpty()) break

                        val zoomFactor = event.calculateZoom()
                        val panDelta = event.calculatePan()
                        val centroid = event.calculateCentroid(useCurrent = true)

                        val hasZoom = abs(zoomFactor - 1f) > 0.0005f
                        val hasPan = panDelta != Offset.Zero

                        if (hasZoom || hasPan) {
                            gestureMoved = true
                            if (hasZoom && centroid != Offset.Unspecified) {
                                val deltaZoom = ln(zoomFactor.toDouble()) / ln(2.0)
                                val focalX = centroid.x - size.width / 2f
                                val focalY = centroid.y - size.height / 2f
                                val (zoomedCenter, zoomedLevel) = RadarMath.zoomAroundFocalPoint(
                                    center = currentCenter,
                                    currentZoom = currentZoom,
                                    targetZoom = currentZoom + deltaZoom,
                                    focalOffsetFromCenterPxX = focalX,
                                    focalOffsetFromCenterPxY = focalY,
                                    tileDrawSizePx = tileDrawSizePx,
                                )
                                currentCenter = zoomedCenter
                                currentZoom = zoomedLevel
                            }
                            if (hasPan) {
                                currentCenter = RadarMath.panCenter(
                                    center = currentCenter,
                                    zoom = currentZoom,
                                    dragPxX = panDelta.x,
                                    dragPxY = panDelta.y,
                                    tileDrawSizePx = tileDrawSizePx,
                                )
                            }
                            latestOnTransform(currentCenter, currentZoom.toFloat())
                            event.changes.forEach { change ->
                                if (change.positionChanged()) change.consume()
                            }
                        } else if (gestureMoved) {
                            event.changes.forEach { change ->
                                if (change.positionChanged()) change.consume()
                            }
                        }
                    }
                }
            },
    ) {
        // Read tileVersion snapshot state in DrawScope (non-eliminable under R8) so Compose
        // invalidates and redraws immediately as newly fetched bitmaps arrive in cache.
        if (tileVersionState.value < 0L) return@Canvas

        val osmFilter = if (colors.isDark) darkOsmColorFilter else lightOsmColorFilter

        fun resolveImageBitmap(url: String): ImageBitmap? {
            val bitmap = latestGetCachedTile(url) ?: return null
            if (bitmap.isRecycled) return null
            val cached = imageBitmapCache[url]
            if (cached != null && cached.first === bitmap) {
                return cached.second
            }
            val wrapped = bitmap.asImageBitmap()
            imageBitmapCache[url] = bitmap to wrapped
            return wrapped
        }

        // 1. OSM base map tiles
        for (tile in osmTileSet.visible) {
            val url = RadarMath.osmTileUrl(tile.coord)
            val image = resolveImageBitmap(url) ?: continue
            val left = floor(tile.leftPx).toInt()
            val top = floor(tile.topPx).toInt()
            val right = ceil(tile.leftPx + tile.sizePx).toInt()
            val bottom = ceil(tile.topPx + tile.sizePx).toInt()
            drawImage(
                image = image,
                dstOffset = IntOffset(left, top),
                dstSize = IntSize((right - left).coerceAtLeast(1), (bottom - top).coerceAtLeast(1)),
                colorFilter = osmFilter,
                filterQuality = FilterQuality.Medium,
            )
        }

        // 2. RainViewer precipitation overlay tiles with smooth frame crossfade + flicker-free fallback
        if (radarState.host.isNotBlank() && activeFrame != null) {
            val radarAlpha = if (colors.isDark) 0.80f else 0.72f
            val blend = crossfadeAnim.value.coerceIn(0f, 1f)
            val outgoing = previousFrame?.takeIf { it.path != activeFrame.path }

            for (tile in radarTileSet.visible) {
                val left = floor(tile.leftPx).toInt()
                val top = floor(tile.topPx).toInt()
                val right = ceil(tile.leftPx + tile.sizePx).toInt()
                val bottom = ceil(tile.topPx + tile.sizePx).toInt()
                val dstOffset = IntOffset(left, top)
                val dstSize = IntSize((right - left).coerceAtLeast(1), (bottom - top).coerceAtLeast(1))

                val activeUrl = RadarMath.rainViewerTileUrl(radarState.host, activeFrame.path, tile.coord)
                val activeImage = resolveImageBitmap(activeUrl)
                val activeIsReady = activeImage != null
                val activeHasRain = activeImage != null && !(activeImage.width <= 1 && activeImage.height <= 1)

                val prevImage = outgoing?.let {
                    resolveImageBitmap(RadarMath.rainViewerTileUrl(radarState.host, it.path, tile.coord))
                }
                val prevHasRain = prevImage != null && !(prevImage.width <= 1 && prevImage.height <= 1)

                if (!activeIsReady) {
                    // Hold previous frame at full alpha while the incoming tile decodes to prevent flicker.
                    if (prevHasRain) {
                        drawImage(
                            image = prevImage,
                            dstOffset = dstOffset,
                            dstSize = dstSize,
                            alpha = radarAlpha,
                            filterQuality = FilterQuality.Medium,
                        )
                    }
                } else {
                    if (prevHasRain && blend < 0.99f) {
                        drawImage(
                            image = prevImage,
                            dstOffset = dstOffset,
                            dstSize = dstSize,
                            alpha = radarAlpha * (1f - blend),
                            filterQuality = FilterQuality.Medium,
                        )
                    }
                    if (activeHasRain) {
                        val incomingAlpha = if (outgoing != null && blend < 0.99f) radarAlpha * blend else radarAlpha
                        drawImage(
                            image = activeImage,
                            dstOffset = dstOffset,
                            dstSize = dstSize,
                            alpha = incomingAlpha,
                            filterQuality = FilterQuality.Medium,
                        )
                    }
                }
            }
        }

        // 3. High-contrast city / current-location marker (#0D1014 core + crisp white ring + halo)
        if (markerPoint != null && size.width > 0f && size.height > 0f) {
            val (mx, my) = RadarMath.geoToScreenOffset(
                point = markerPoint,
                center = center,
                zoom = zoom.toDouble(),
                viewportWidthPx = size.width,
                viewportHeightPx = size.height,
                tileDrawSizePx = tileDrawSizePx,
            )
            val margin = 48.dp.toPx()
            if (mx in -margin..(size.width + margin) && my in -margin..(size.height + margin)) {
                val pos = Offset(mx, my)
                val haloRadius = 16.dp.toPx()
                val ringRadius = 7.5.dp.toPx()
                val coreRadius = 4.5.dp.toPx()

                // Subtle outer halo so the marker stays legible over both snow-white and true-dark map areas
                drawCircle(
                    color = if (colors.isDark) Color.White.copy(alpha = 0.16f) else Color(0xFF0D1014).copy(alpha = 0.12f),
                    radius = haloRadius,
                    center = pos,
                )
                drawCircle(
                    color = Color.Black.copy(alpha = 0.28f),
                    radius = ringRadius + 1.5.dp.toPx(),
                    center = pos,
                )
                drawCircle(
                    color = Color.White,
                    radius = ringRadius,
                    center = pos,
                )
                drawCircle(
                    color = Color(0xFF0D1014),
                    radius = coreRadius,
                    center = pos,
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.22f),
                    radius = haloRadius,
                    center = pos,
                    style = Stroke(width = 1.dp.toPx()),
                )
            }
        }
    }
}

/**
 * Sleek OLED true-dark map matrix: inverts luminance while rotating hue 180° (keeping water
 * deep midnight slate-blue and land true-dark obsidian), then desaturates so radar colors pop.
 */
private fun buildDarkOsmColorFilter(): ColorFilter {
    // 1) Invert + 180° luminance-preserving hue rotation: c' = 255 - 2*Y + c
    val rY = 0.2126f
    val gY = 0.7152f
    val bY = 0.0722f
    val invertHueRotate = ColorMatrix(
        floatArrayOf(
            1f - 2f * rY, -2f * gY, -2f * bY, 0f, 255f,
            -2f * rY, 1f - 2f * gY, -2f * bY, 0f, 255f,
            -2f * rY, -2f * gY, 1f - 2f * bY, 0f, 255f,
            0f, 0f, 0f, 1f, 0f,
        ),
    )

    // 2) Desaturate to editorial dark slate so map greens/yellows never compete with radar data
    val desaturate = ColorMatrix().apply { setToSaturation(0.28f) }

    // 3) Slightly deepen background luminance for OLED elegance while preserving road & label contrast
    val deepen = ColorMatrix(
        floatArrayOf(
            0.86f, 0f, 0f, 0f, -6f,
            0f, 0.87f, 0f, 0f, -4f,
            0f, 0f, 0.90f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        ),
    )

    val combined = ColorMatrix()
    combined.timesAssign(deepen)
    combined.timesAssign(desaturate)
    combined.timesAssign(invertHueRotate)
    return ColorFilter.colorMatrix(combined)
}

/**
 * Gently muted light-mode OSM filter so paper minimalism lets RainViewer precipitation stand out.
 */
private fun buildLightOsmColorFilter(): ColorFilter {
    val muted = ColorMatrix().apply { setToSaturation(0.55f) }
    val lift = ColorMatrix(
        floatArrayOf(
            0.96f, 0f, 0f, 0f, 8f,
            0f, 0.96f, 0f, 0f, 8f,
            0f, 0f, 0.96f, 0f, 8f,
            0f, 0f, 0f, 1f, 0f,
        ),
    )
    val combined = ColorMatrix()
    combined.timesAssign(lift)
    combined.timesAssign(muted)
    return ColorFilter.colorMatrix(combined)
}
