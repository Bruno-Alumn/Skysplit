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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.brunoalumn.skysplit.core.model.RadarFrame
import io.github.brunoalumn.skysplit.core.model.RadarState
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sin

/** How long playback keeps the previous rain while an image is read from the disk. */
private const val MAX_RAIN_HOLD_MILLIS = 1_500L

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
    markerReadout: String?,
    radarState: RadarState,
    useImperialDistance: Boolean,
    getCachedTile: (String) -> Bitmap?,
    isTileSettled: (String) -> Boolean,
    onRequestTiles: (visibleUrls: List<String>, prefetchUrls: List<String>, awaitedUrls: List<String>) -> Unit,
    onTransform: (newCenter: GeoPoint, newZoom: Float) -> Unit,
    onDoubleTapZoom: (focalOffsetFromCenterPxX: Float, focalOffsetFromCenterPxY: Float) -> Unit,
    modifier: Modifier = Modifier,
    isScrubbing: Boolean = false,
    onBaseTilesReady: (Boolean) -> Unit = {},
    onNextFrameTiles: (path: String?, urls: List<String>) -> Unit = { _, _ -> },
    awaitedFramePath: String? = null,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val tileDrawSizePx = with(density) { RadarMath.BASE_TILE_DP.dp.toPx() }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }

    val ringDashEffect = remember(density) {
        with(density) { PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()), 0f) }
    }
    val trackDashEffect = remember(density) {
        with(density) { PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()), 0f) }
    }
    val ringStroke = remember(density, ringDashEffect) {
        with(density) { Stroke(width = 1.15.dp.toPx(), cap = StrokeCap.Round, pathEffect = ringDashEffect) }
    }
    val ringHaloStroke = remember(density, ringDashEffect) {
        with(density) { Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round, pathEffect = ringDashEffect) }
    }
    val stormHaloStroke = remember(density) {
        with(density) { Stroke(width = 4.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round) }
    }
    val stormTrackStroke = remember(density) {
        with(density) { Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round) }
    }
    val markerHaloStroke = remember(density) {
        with(density) { Stroke(width = 1.dp.toPx()) }
    }
    val stormArrowPath = remember { Path() }

    val rangeRings = remember(markerPoint, zoom, tileDrawSizePx, density.density, useImperialDistance, radarState.showRangeRings) {
        if (!radarState.showRangeRings || markerPoint == null) {
            null
        } else {
            RadarMath.computeRangeRings(
                latitude = markerPoint.latitude,
                zoom = zoom.toDouble(),
                tileDrawSizePx = tileDrawSizePx,
                density = density.density,
                useImperial = useImperialDistance,
            )
        }
    }
    val effectiveMapLabelScale = RadarMath.effectiveHudScale(density.fontScale, maxEffectiveScale = 1.40f)
    val ringLabelFontSp = RadarMath.scaledHudFontSp(10f, density.fontScale, maxEffectiveScale = 1.40f).sp
    val pinLabelFontSp = RadarMath.scaledHudFontSp(12f, density.fontScale, maxEffectiveScale = 1.40f).sp

    val ringLabelStyle = MaterialTheme.typography.labelSmall.copy(
        fontSize = ringLabelFontSp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum",
    )
    val ringLabelHaloStroke = remember(density, effectiveMapLabelScale) {
        with(density) { Stroke(width = (3f * effectiveMapLabelScale).dp.toPx(), join = StrokeJoin.Round) }
    }
    val measuredInnerRing = remember(rangeRings?.innerLabel, ringLabelStyle, density) {
        rangeRings?.innerLabel?.let { textMeasurer.measure(it, ringLabelStyle) }
    }
    val measuredOuterRing = remember(rangeRings?.outerLabel, ringLabelStyle, density) {
        rangeRings?.outerLabel?.let { textMeasurer.measure(it, ringLabelStyle) }
    }
    val pinLabelStyle = MaterialTheme.typography.labelMedium.copy(
        fontSize = pinLabelFontSp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum",
    )
    val pinLabelHaloStroke = remember(density, effectiveMapLabelScale) {
        with(density) { Stroke(width = (4f * effectiveMapLabelScale).dp.toPx(), join = StrokeJoin.Round) }
    }
    val measuredPinReadout = remember(markerReadout, pinLabelStyle, density) {
        markerReadout?.takeIf { it.isNotBlank() }?.let { textMeasurer.measure(it, pinLabelStyle) }
    }

    val latestCenter by rememberUpdatedState(center)
    val latestZoom by rememberUpdatedState(zoom)
    val latestOnTransform by rememberUpdatedState(onTransform)
    val latestOnDoubleTapZoom by rememberUpdatedState(onDoubleTapZoom)
    val latestGetCachedTile by rememberUpdatedState(getCachedTile)
    val latestIsTileSettled by rememberUpdatedState(isTileSettled)
    val latestOnRequestTiles by rememberUpdatedState(onRequestTiles)
    val latestOnBaseTilesReady by rememberUpdatedState(onBaseTilesReady)
    val latestOnNextFrameTiles by rememberUpdatedState(onNextFrameTiles)

    // Bounded ImageBitmap wrapper cache (capped tightly and pruned to active viewport tiles)
    // so Compose never retains evicted Bitmaps past TileCache's memory limit or background trim.
    val imageBitmapCache = remember { DrawnTileCache<Pair<Bitmap, ImageBitmap>>() }
    val lifecycleOwner = LocalLifecycleOwner.current
    var isLifecycleResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    var resumeGeneration by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    isLifecycleResumed = true
                    resumeGeneration++
                }
                Lifecycle.Event.ON_PAUSE -> {
                    isLifecycleResumed = false
                    latestOnRequestTiles(emptyList(), emptyList(), emptyList())
                }
                Lifecycle.Event.ON_STOP -> {
                    isLifecycleResumed = false
                    latestOnRequestTiles(emptyList(), emptyList(), emptyList())
                    imageBitmapCache.clear()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            latestOnRequestTiles(emptyList(), emptyList(), emptyList())
            imageBitmapCache.clear()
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

    val graticule = remember(center, zoom, viewportSize, tileDrawSizePx) {
        RadarMath.computeGraticuleLines(
            center = center,
            zoom = zoom.toDouble(),
            viewportWidthPx = viewportSize.width.toFloat(),
            viewportHeightPx = viewportSize.height.toFloat(),
            tileDrawSizePx = tileDrawSizePx,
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

    SideEffect {
        imageBitmapCache.fit(mapTiles = osmTileSet.visible.size, radarTiles = radarTileSet.visible.size)
    }

    val activeFrame: RadarFrame? = radarState.activeFrame

    // Smooth GPU-friendly crossfade between outgoing and incoming radar frames.
    // While rapidly scrubbing across uncached frames, retain the last frame that actually has a
    // cached tile in the viewport so precipitation does not flash blank mid-drag.
    var previousFrame by remember { mutableStateOf<RadarFrame?>(null) }
    var lastFramePath by remember { mutableStateOf<String?>(null) }
    val crossfadeAnim = remember { Animatable(1f) }
    val latestPlaybackSpeed by rememberUpdatedState(radarState.playbackSpeed)
    val latestRadarFrames by rememberUpdatedState(radarState.frames)
    val latestRadarHost by rememberUpdatedState(radarState.host)
    val latestRadarTileSet by rememberUpdatedState(radarTileSet)
    val latestIsPlaying by rememberUpdatedState(radarState.isPlaying)

    // Also images that left the memory, but were drawn just now.
    fun hasImages(frame: RadarFrame?): Boolean = frame != null && latestRadarHost.isNotBlank() &&
        latestRadarTileSet.visible.any { tile ->
            val url = RadarMath.rainViewerTileUrl(latestRadarHost, frame.path, tile.coord)
            latestGetCachedTile(url) != null || imageBitmapCache.containsKey(url)
        }

    LaunchedEffect(activeFrame?.path, isLifecycleResumed) {
        val nextPath = activeFrame?.path
        if (!isLifecycleResumed) {
            lastFramePath = nextPath
            previousFrame = null
            crossfadeAnim.snapTo(1f)
            return@LaunchedEffect
        }
        if (nextPath != null && lastFramePath != null && nextPath != lastFramePath) {
            val candidatePrev = latestRadarFrames.firstOrNull { it.path == lastFramePath }
            if (hasImages(candidatePrev) || previousFrame == null) {
                previousFrame = candidatePrev
            }
            lastFramePath = nextPath
            val durationMs = if (latestPlaybackSpeed >= 2) 110 else 185
            crossfadeAnim.snapTo(0f)
            // An image that left the memory comes back from the disk: the previous rain stays until then,
            // but not over an image that failed.
            if (latestIsPlaying && latestRadarHost.isNotBlank()) {
                val host = latestRadarHost
                val coords = latestRadarTileSet.visible.map { it.coord }
                val place = coords.toSet()
                RadarMath.awaitTiles(
                    urls = coords.map { RadarMath.rainViewerTileUrl(host, nextPath, it) },
                    maxMillis = MAX_RAIN_HOLD_MILLIS,
                    // Not after a pause, or once the map shows other tiles: nobody loads these anymore.
                    isNeeded = {
                        latestIsPlaying && latestRadarHost == host &&
                            latestRadarTileSet.visible.let { now -> now.size == coords.size && now.all { it.coord in place } }
                    },
                    isSettled = { latestIsTileSettled(it) },
                )
            }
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

    val osmVisibleWithUrls = remember(osmTileSet) {
        osmTileSet.visible.map { tile -> tile to RadarMath.osmTileUrl(tile.coord) }
    }

    val activeRadarVisibleWithUrls = remember(radarTileSet, radarState.host, activeFrame) {
        if (radarState.host.isNotBlank() && activeFrame != null) {
            radarTileSet.visible.map { tile ->
                tile to RadarMath.rainViewerTileUrl(radarState.host, activeFrame.path, tile.coord)
            }
        } else {
            emptyList()
        }
    }

    // The effect above comes a moment after the new image: until then the last one is still on screen.
    val isFrameSwapPending = activeFrame != null && lastFramePath != null && lastFramePath != activeFrame.path
    val outgoingFrame = remember(previousFrame, lastFramePath, radarState.frames, activeFrame) {
        val lastFrame = radarState.frames.firstOrNull { isFrameSwapPending && it.path == lastFramePath }
        (lastFrame?.takeIf(::hasImages) ?: previousFrame ?: lastFrame)
            ?.takeIf { activeFrame != null && it.path != activeFrame.path }
    }
    val outgoingRadarUrls = remember(radarTileSet, radarState.host, outgoingFrame) {
        if (radarState.host.isNotBlank() && outgoingFrame != null) {
            radarTileSet.visible.map { tile ->
                RadarMath.rainViewerTileUrl(radarState.host, outgoingFrame.path, tile.coord)
            }
        } else {
            emptyList()
        }
    }

    val visibleUrls = remember(osmVisibleWithUrls, activeRadarVisibleWithUrls) {
        buildList(osmVisibleWithUrls.size + activeRadarVisibleWithUrls.size) {
            for (i in osmVisibleWithUrls.indices) {
                add(osmVisibleWithUrls[i].second)
            }
            for (i in activeRadarVisibleWithUrls.indices) {
                add(activeRadarVisibleWithUrls[i].second)
            }
        }
    }

    // While playing, the next image is needed as much as this one. It stays requested when its turn comes.
    val nextFrame = if (radarState.isPlaying && radarState.frames.size >= 2) {
        radarState.frames[(radarState.activeFrameIndex + 1) % radarState.frames.size]
    } else {
        null
    }
    val nextFrameUrls = remember(radarTileSet, radarState.host, nextFrame) {
        if (radarState.host.isNotBlank() && nextFrame != null) {
            radarTileSet.visible.map { RadarMath.rainViewerTileUrl(radarState.host, nextFrame.path, it.coord) }
        } else {
            emptyList()
        }
    }

    // Its downloads would start again from the beginning at each turn otherwise, and never end on a slow connection.
    val awaitedUrls = remember(radarTileSet, radarState.host, radarState.isPlaying, radarState.frames, awaitedFramePath) {
        val awaited = radarState.frames.firstOrNull { radarState.isPlaying && it.path == awaitedFramePath }
        if (radarState.host.isNotBlank() && awaited != null) {
            radarTileSet.visible.map { RadarMath.rainViewerTileUrl(radarState.host, awaited.path, it.coord) }
        } else {
            emptyList()
        }
    }

    val prefetchUrls = remember(
        osmTileSet,
        radarTileSet,
        radarState.host,
        activeFrame,
        adjacentFrames,
        radarState.isWifiPreloadEnabled,
        radarState.isPlaying,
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
                // RainViewer allows few requests a minute: while playing, they are for what is on screen.
                if (!radarState.isPlaying) {
                    for (coord in radarTileSet.prefetch) {
                        add(RadarMath.rainViewerTileUrl(radarState.host, activeFrame.path, coord))
                    }
                }
            }
        }
    }

    LaunchedEffect(visibleUrls, outgoingRadarUrls) {
        if (imageBitmapCache.isNotEmpty()) {
            val retain = HashSet<String>(visibleUrls.size + outgoingRadarUrls.size)
            retain.addAll(visibleUrls)
            retain.addAll(outgoingRadarUrls)
            val iter = imageBitmapCache.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                if (entry.key !in retain || entry.value.first.isRecycled) {
                    iter.remove()
                }
            }
        }
    }

    LaunchedEffect(isLifecycleResumed, resumeGeneration, visibleUrls, nextFrameUrls, awaitedUrls, prefetchUrls, isScrubbing) {
        if (!isLifecycleResumed) {
            latestOnRequestTiles(emptyList(), emptyList(), emptyList())
        } else {
            val effectivePrefetch = if (isScrubbing) emptyList() else prefetchUrls
            if (visibleUrls.isNotEmpty() || effectivePrefetch.isNotEmpty()) {
                latestOnRequestTiles(visibleUrls + nextFrameUrls, effectivePrefetch, awaitedUrls)
            }
            latestOnNextFrameTiles(nextFrame?.path, nextFrameUrls)
        }
    }

    val canvasBackground = if (colors.isDark) Color(0xFF0B1017) else Color(0xFFEDF1F5)
    val tileVersionState = rememberUpdatedState(radarState.tileVersion)

    LaunchedEffect(osmVisibleWithUrls, radarState.tileVersion) {
        val anyLoaded = osmVisibleWithUrls.any { (_, url) ->
            val bmp = latestGetCachedTile(url)
            bmp != null && !bmp.isRecycled
        }
        latestOnBaseTilesReady(anyLoaded)
    }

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
                        if (event.changes.none { it.pressed }) break

                        val zoomFactor = event.calculateZoom()
                        val panDelta = event.calculatePan()
                        val centroid = event.calculateCentroid(useCurrent = true)

                        val hasZoom = zoomFactor.isFinite() && zoomFactor > 0f && abs(zoomFactor - 1f) > 0.0005f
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

        fun resolveImageBitmap(url: String, isOutgoing: Boolean = false): ImageBitmap? {
            val bitmap = latestGetCachedTile(url)
                // The image that is replaced may have left the memory for the new one.
                ?: if (isOutgoing) imageBitmapCache[url]?.first else null
            if (bitmap == null || bitmap.isRecycled) {
                imageBitmapCache.remove(url)
                return null
            }
            val cached = imageBitmapCache[url]
            if (cached != null && cached.first === bitmap) {
                return cached.second
            }
            val wrapped = bitmap.asImageBitmap()
            imageBitmapCache[url] = bitmap to wrapped
            return wrapped
        }

        // 0. Subtle cartographic graticule fallback behind OSM tiles so the canvas never looks blank
        if (graticule.meridianXs.isNotEmpty() || graticule.parallelYs.isNotEmpty()) {
            val gridLineColor = if (colors.isDark) {
                Color(0xFF8AA4C4).copy(alpha = 0.10f)
            } else {
                Color(0xFF1A2A3D).copy(alpha = 0.08f)
            }
            val tickColor = if (colors.isDark) {
                Color(0xFFAEC6E2).copy(alpha = 0.18f)
            } else {
                Color(0xFF1A2A3D).copy(alpha = 0.15f)
            }
            val gridStrokePx = 0.75.dp.toPx()
            val tickHalfPx = 3.dp.toPx()
            for (x in graticule.meridianXs) {
                drawLine(
                    color = gridLineColor,
                    start = Offset(x, 0f),
                    end = Offset(x, size.height),
                    strokeWidth = gridStrokePx,
                )
            }
            for (y in graticule.parallelYs) {
                drawLine(
                    color = gridLineColor,
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = gridStrokePx,
                )
            }
            for (x in graticule.meridianXs) {
                for (y in graticule.parallelYs) {
                    drawLine(
                        color = tickColor,
                        start = Offset(x - tickHalfPx, y),
                        end = Offset(x + tickHalfPx, y),
                        strokeWidth = gridStrokePx,
                    )
                    drawLine(
                        color = tickColor,
                        start = Offset(x, y - tickHalfPx),
                        end = Offset(x, y + tickHalfPx),
                        strokeWidth = gridStrokePx,
                    )
                }
            }
        }

        // 1. OSM base map tiles (precomputed URLs — zero string allocation per frame)
        for (i in osmVisibleWithUrls.indices) {
            val (tile, url) = osmVisibleWithUrls[i]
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
        if (activeRadarVisibleWithUrls.isNotEmpty()) {
            val radarAlpha = if (colors.isDark) 0.80f else 0.72f
            val blend = if (isFrameSwapPending) 0f else crossfadeAnim.value.coerceIn(0f, 1f)
            val hasOutgoing = outgoingRadarUrls.size == activeRadarVisibleWithUrls.size

            for (i in activeRadarVisibleWithUrls.indices) {
                val (tile, activeUrl) = activeRadarVisibleWithUrls[i]
                val left = floor(tile.leftPx).toInt()
                val top = floor(tile.topPx).toInt()
                val right = ceil(tile.leftPx + tile.sizePx).toInt()
                val bottom = ceil(tile.topPx + tile.sizePx).toInt()
                val dstOffset = IntOffset(left, top)
                val dstSize = IntSize((right - left).coerceAtLeast(1), (bottom - top).coerceAtLeast(1))

                val activeImage = resolveImageBitmap(activeUrl)
                val activeIsReady = activeImage != null
                val activeHasRain = activeImage != null && !(activeImage.width <= 1 && activeImage.height <= 1)

                val prevImage = if (hasOutgoing) resolveImageBitmap(outgoingRadarUrls[i], isOutgoing = true) else null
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
                        val incomingAlpha = if (hasOutgoing && blend < 0.99f) radarAlpha * blend else radarAlpha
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

        // 3. Subtle concentric city distance rings + storm-direction vector + high-contrast marker
        if (markerPoint != null && size.width > 0f && size.height > 0f) {
            val (mx, my) = RadarMath.geoToScreenOffset(
                point = markerPoint,
                center = center,
                zoom = zoom.toDouble(),
                viewportWidthPx = size.width,
                viewportHeightPx = size.height,
                tileDrawSizePx = tileDrawSizePx,
            )
            val pos = Offset(mx, my)

            // 3a. Concentric city distance rings (crisp dashed circles with haloed borderless north labels)
            if (rangeRings != null) {
                val ringStrokeColor = if (colors.isDark) {
                    Color.White.copy(alpha = 0.42f)
                } else {
                    colors.ink.copy(alpha = 0.34f)
                }
                val ringHaloColor = if (colors.isDark) {
                    Color.Black.copy(alpha = 0.56f)
                } else {
                    Color.White.copy(alpha = 0.52f)
                }
                val ringLabelColor = if (colors.isDark) Color(0xFFF0F4FA) else colors.ink.copy(alpha = 0.88f)
                val ringLabelHaloColor = if (colors.isDark) {
                    Color(0xFF0A0D12).copy(alpha = 0.92f)
                } else {
                    Color.White.copy(alpha = 0.94f)
                }

                val activeStormBearing = if (radarState.showRangeRings) radarState.stormTrack?.bearingToDegrees else null
                val ringLabelAzimuthDeg = RadarMath.rangeRingLabelAzimuthDegrees(activeStormBearing)
                val ringAzimuthRad = ringLabelAzimuthDeg * PI / 180.0
                val ringDirX = sin(ringAzimuthRad).toFloat()
                val ringDirY = (-cos(ringAzimuthRad)).toFloat()

                fun drawRing(
                    radiusPx: Float,
                    label: androidx.compose.ui.text.TextLayoutResult?,
                ) {
                    if (radiusPx < 14.dp.toPx()) return
                    drawCircle(color = ringHaloColor, radius = radiusPx, center = pos, style = ringHaloStroke)
                    drawCircle(color = ringStrokeColor, radius = radiusPx, center = pos, style = ringStroke)
                    if (label != null) {
                        val lx = mx + radiusPx * ringDirX - label.size.width / 2f
                        val ly = my + radiusPx * ringDirY - label.size.height / 2f
                        if (lx in 4f..(size.width - label.size.width - 4f) &&
                            ly in 4f..(size.height - label.size.height - 4f)
                        ) {
                            drawText(
                                textLayoutResult = label,
                                color = ringLabelHaloColor,
                                topLeft = Offset(lx, ly),
                                drawStyle = ringLabelHaloStroke,
                            )
                            drawText(
                                textLayoutResult = label,
                                color = ringLabelColor,
                                topLeft = Offset(lx, ly),
                                drawStyle = Fill,
                            )
                        }
                    }
                }

                val placePinAbove = RadarMath.shouldPlacePinLabelAbove(activeStormBearing)
                val pinTopClearancePx = if (placePinAbove && measuredPinReadout != null) {
                    7.4.dp.toPx() + 6.dp.toPx() + measuredPinReadout.size.height.toFloat()
                } else {
                    15.dp.toPx()
                }
                val showInnerLabel = measuredInnerRing != null && RadarMath.shouldDrawInnerRingLabel(
                    innerRadiusPx = rangeRings.innerRadiusPx,
                    outerRadiusPx = rangeRings.outerRadiusPx,
                    innerLabelHeightPx = measuredInnerRing.size.height.toFloat(),
                    outerLabelHeightPx = measuredOuterRing?.size?.height?.toFloat() ?: 0f,
                    pinTopClearancePx = pinTopClearancePx,
                    minGapPx = 4.dp.toPx(),
                )

                drawRing(rangeRings.outerRadiusPx, measuredOuterRing)
                drawRing(rangeRings.innerRadiusPx, if (showInnerLabel) measuredInnerRing else null)
            }

            // 3b. Storm-direction motion vector (observed cell motion with 30m / 60m projected ticks)
            val stormTrack = radarState.stormTrack
            if (radarState.showRangeRings &&
                stormTrack != null &&
                stormTrack.bearingToDegrees.isFinite() &&
                stormTrack.speedMs.isFinite() &&
                stormTrack.speedMs >= 0.0
            ) {
                val bearingRad = stormTrack.bearingToDegrees * PI / 180.0
                val dx = sin(bearingRad).toFloat()
                val dy = (-cos(bearingRad)).toFloat()
                val mpp = RadarMath.metersPerPixel(markerPoint.latitude, zoom.toDouble(), tileDrawSizePx)
                val projected60MinPx = if (mpp > 0.0) ((stormTrack.speedMs * 3600.0) / mpp).toFloat() else 0f
                val maxArrowPx = minOf(132.dp.toPx(), minOf(size.width, size.height) * 0.38f).coerceAtLeast(36.dp.toPx())
                val minArrowPx = minOf(44.dp.toPx(), maxArrowPx)
                val arrowLengthPx = projected60MinPx.coerceIn(minArrowPx, maxArrowPx)
                val startOffset = 14.dp.toPx()
                val startPt = Offset(mx + dx * startOffset, my + dy * startOffset)
                val endPt = Offset(mx + dx * (startOffset + arrowLengthPx), my + dy * (startOffset + arrowLengthPx))
                val midPt = Offset(
                    mx + dx * (startOffset + arrowLengthPx * 0.5f),
                    my + dy * (startOffset + arrowLengthPx * 0.5f),
                )

                val trackColor = colors.caution
                val haloColor = if (colors.isDark) Color.Black.copy(alpha = 0.72f) else Color.White.copy(alpha = 0.88f)

                drawLine(
                    color = haloColor,
                    start = startPt,
                    end = endPt,
                    strokeWidth = 4.2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = trackColor,
                    start = startPt,
                    end = endPt,
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                    pathEffect = trackDashEffect,
                )

                // 30-minute midpoint tick dot along the storm vector
                drawCircle(color = haloColor, radius = 3.5.dp.toPx(), center = midPt)
                drawCircle(color = trackColor, radius = 2.2.dp.toPx(), center = midPt)

                // Crisp geometric arrowhead at the 60-minute tip
                val headLen = 9.dp.toPx()
                val baseAngle = kotlin.math.atan2(dy.toDouble(), dx.toDouble())
                val wing1 = Offset(
                    endPt.x + (cos(baseAngle + PI - 0.52) * headLen).toFloat(),
                    endPt.y + (sin(baseAngle + PI - 0.52) * headLen).toFloat(),
                )
                val wing2 = Offset(
                    endPt.x + (cos(baseAngle + PI + 0.52) * headLen).toFloat(),
                    endPt.y + (sin(baseAngle + PI + 0.52) * headLen).toFloat(),
                )
                stormArrowPath.rewind()
                stormArrowPath.moveTo(wing1.x, wing1.y)
                stormArrowPath.lineTo(endPt.x, endPt.y)
                stormArrowPath.lineTo(wing2.x, wing2.y)
                drawPath(
                    path = stormArrowPath,
                    color = haloColor,
                    style = stormHaloStroke,
                )
                drawPath(
                    path = stormArrowPath,
                    color = trackColor,
                    style = stormTrackStroke,
                )
            }

            // 3c. High-contrast haloed city / current-location marker legible over bright & dark basemaps
            val margin = 48.dp.toPx()
            if (mx in -margin..(size.width + margin) && my in -margin..(size.height + margin)) {
                val haloRadius = 15.dp.toPx()
                val ringRadius = 7.4.dp.toPx()
                val coreRadius = 4.1.dp.toPx()

                // Ambient halo keeps marker anchored without obscuring underlying street labels
                drawCircle(
                    color = if (colors.isDark) Color.White.copy(alpha = 0.14f) else Color(0xFF0D1014).copy(alpha = 0.11f),
                    radius = haloRadius,
                    center = pos,
                )
                // Soft outer contrast shadow/rim so the white collar separates sharply on bright white tiles
                drawCircle(
                    color = if (colors.isDark) Color.Black.copy(alpha = 0.65f) else Color(0xFF0D1014).copy(alpha = 0.20f),
                    radius = ringRadius + 2.dp.toPx(),
                    center = pos,
                )
                if (!colors.isDark) {
                    drawCircle(
                        color = Color(0xFF0D1014).copy(alpha = 0.44f),
                        radius = ringRadius + 0.75.dp.toPx(),
                        center = pos,
                    )
                }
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
                    color = if (colors.isDark) Color.White.copy(alpha = 0.24f) else Color(0xFF0D1014).copy(alpha = 0.18f),
                    radius = haloRadius,
                    center = pos,
                    style = markerHaloStroke,
                )

                // Clean haloed city + temperature readout right below (or above if storm vector points south)
                if (measuredPinReadout != null) {
                    val placeAbove = RadarMath.shouldPlacePinLabelAbove(
                        if (radarState.showRangeRings) radarState.stormTrack?.bearingToDegrees else null,
                    )
                    val labelW = measuredPinReadout.size.width.toFloat()
                    val labelH = measuredPinReadout.size.height.toFloat()
                    val edgePad = 10.dp.toPx()
                    val pinGap = 6.dp.toPx()
                    val desiredX = mx - labelW / 2f
                    val desiredY = if (placeAbove) {
                        my - ringRadius - pinGap - labelH
                    } else {
                        my + ringRadius + pinGap
                    }
                    val maxX = (size.width - labelW - edgePad).coerceAtLeast(edgePad)
                    val maxY = (size.height - labelH - edgePad).coerceAtLeast(edgePad)
                    val drawX = desiredX.coerceIn(edgePad, maxX)
                    val drawY = desiredY.coerceIn(edgePad, maxY)
                    val pinTextColor = if (colors.isDark) Color(0xFFF5F7FA) else Color(0xFF0D1014)
                    val pinHaloColor = if (colors.isDark) {
                        Color(0xFF090D12).copy(alpha = 0.94f)
                    } else {
                        Color.White.copy(alpha = 0.96f)
                    }
                    drawText(
                        textLayoutResult = measuredPinReadout,
                        color = pinHaloColor,
                        topLeft = Offset(drawX, drawY),
                        drawStyle = pinLabelHaloStroke,
                    )
                    drawText(
                        textLayoutResult = measuredPinReadout,
                        color = pinTextColor,
                        topLeft = Offset(drawX, drawY),
                        drawStyle = Fill,
                    )
                }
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

/** What was drawn last, least recently used first. It holds at least what one drawing needs, see [fit]. */
internal class DrawnTileCache<V> : LinkedHashMap<String, V>(MIN_ENTRIES, 0.75f, true) {
    var limit = MIN_ENTRIES
        private set

    /** Makes room for the map and for two images of the radar, which are drawn together while one replaces the other. */
    fun fit(mapTiles: Int, radarTiles: Int) {
        limit = (mapTiles + 2 * radarTiles).coerceIn(MIN_ENTRIES, MAX_ENTRIES)
        if (size <= limit) return
        val eldest = entries.iterator()
        repeat(size - limit) {
            val _ = eldest.next()
            eldest.remove()
        }
    }

    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, V>?): Boolean = size > limit

    companion object {
        const val MIN_ENTRIES = 48
        const val MAX_ENTRIES = 144
    }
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
