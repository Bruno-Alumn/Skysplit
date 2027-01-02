// SPDX-License-Identifier: LGPL-3.0-only
import AppKit
import SwiftUI

/// Rain radar of the last two hours around the city, over a map.
struct RadarSection: View {
    @ObservedObject var store: WeatherStore
    @ObservedObject var radar: RadarStore

    /// The radar only works while it can be seen and the Mac is awake/unlocked.
    private struct Session: Equatable {
        let cityID: Int?
        let isOpen: Bool
        let isSuspended: Bool
    }

    var body: some View {
        VStack(spacing: 10) {
            RadarMap(store: store, radar: radar)
            PlaybackPanel(radar: radar, labels: store.timeLabels)
            RadarLegend(
                precipitationUnit: store.precipitationUnit,
                hasMissingTiles: radar.hasMissingTiles,
                isTimelineStale: radar.isTimelineStale,
                onRetry: { radar.retry() }
            )
        }
        .padding(Theme.margin)
        .onDisappear { radar.deactivate() }
        .task(id: Session(cityID: store.city?.id, isOpen: store.isPopoverOpen, isSuspended: store.isSystemSuspended)) {
            guard store.isPopoverOpen, !store.isSystemSuspended, let city = store.city else { return }
            await radar.run(latitude: city.latitude, longitude: city.longitude)
        }
    }
}

// MARK: - Map

private struct RadarMap: View {
    @ObservedObject var store: WeatherStore
    @ObservedObject var radar: RadarStore

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @Environment(\.displayScale) private var displayScale
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var lastTranslation = CGSize.zero
    @State private var lastMagnification: CGFloat = 1
    @State private var displayedFrame = 0
    @State private var outgoingFrame: Int?
    @State private var crossfade: Double = 1.0

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        let showMapControls = RadarOverlayVisibility.showsMapControls(
            hasTimeline: radar.timeline != nil,
            hasFailed: radar.hasFailed,
            hasLoadedMapTiles: radar.hasLoadedMapTiles
        )
        GeometryReader { proxy in
            ZStack {
                RadarCanvas(
                    radar: radar,
                    scheme: scheme,
                    contrast: effectiveContrast,
                    displayScale: displayScale,
                    wind: radar.showWindOverlay ? wind?.stream : nil,
                    windSpeedMs: radar.showWindOverlay ? (wind?.speed ?? 0) : 0,
                    useImperialDistance: store.windUnit == .mph || store.precipitationUnit == .inches,
                    currentFrame: displayedFrame,
                    outgoingFrame: outgoingFrame,
                    crossfade: crossfade
                )
                .background(ScrollWheelReader { event, location in
                    scroll(event, at: location, in: proxy.size)
                })
                .contentShape(Rectangle())
                .gesture(drag)
                .simultaneousGesture(magnification)
                .onTapGesture(count: 2, coordinateSpace: .local) { location in
                    radar.zoomStep(1, focus: focus(location, in: proxy.size))
                }
                .accessibilityLabel("Rain radar around \(store.city?.name ?? "the city")")
                .accessibilityHint("Drag to pan, pinch to zoom, use left and right arrows to step frames, press Space to play or pause")
                if radar.showCityPins && showMapControls {
                    RadarCityPinsLayer(
                        camera: radar.camera,
                        location: radar.location,
                        tileSize: radar.tileSize,
                        viewportSize: proxy.size,
                        cities: store.switchableCities,
                        activeCityID: store.city?.id,
                        glances: store.cityGlances,
                        formatter: store.formatter,
                        onSelectCity: { target in
                            if target.isCurrentLocation {
                                store.useCurrentLocation()
                            } else {
                                store.select(target)
                            }
                        }
                    )
                    .equatable()
                    .environment(\.layoutDirection, .leftToRight)
                }
                overlays
                if radar.timeline == nil {
                    status
                }
            }
            .onAppear {
                displayedFrame = radar.frameIndex
                outgoingFrame = nil
                crossfade = 1.0
                radar.setViewport(proxy.size, scale: displayScale)
            }
            .onValueChange(of: radar.frameIndex) { nextFrame in
                guard nextFrame != displayedFrame else { return }
                if reduceMotion {
                    outgoingFrame = nil
                    displayedFrame = nextFrame
                    crossfade = 1.0
                } else {
                    outgoingFrame = displayedFrame
                    displayedFrame = nextFrame
                    crossfade = 0.0
                    let duration = radar.speed >= 2 ? 0.11 : 0.18
                    withAnimation(.easeOut(duration: duration)) {
                        crossfade = 1.0
                    }
                }
            }
            .onValueChange(of: proxy.size) { radar.setViewport($0, scale: displayScale) }
            .onValueChange(of: displayScale) { radar.setViewport(proxy.size, scale: $0) }
        }
        .clipShape(RoundedRectangle(cornerRadius: Theme.cornerRadius, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: Theme.cornerRadius, style: .continuous)
                .strokeBorder(
                    Theme.border(scheme, contrast: effectiveContrast),
                    lineWidth: effectiveContrast == .increased ? 1 : 0.5
                )
        )
    }

    // MARK: Gestures

    private var drag: some Gesture {
        DragGesture(minimumDistance: 1)
            .onChanged { value in
                radar.pan(
                    byX: value.translation.width - lastTranslation.width,
                    y: value.translation.height - lastTranslation.height
                )
                lastTranslation = value.translation
            }
            .onEnded { _ in lastTranslation = .zero }
    }

    private var magnification: some Gesture {
        MagnificationGesture()
            .onChanged { value in
                radar.zoom(by: Double(value / lastMagnification))
                lastMagnification = value
            }
            .onEnded { _ in lastMagnification = 1 }
    }

    /// Two fingers on a trackpad move the map, like in Maps. The wheel of a mouse zooms around the pointer.
    private func scroll(_ event: NSEvent, at location: CGPoint, in size: CGSize) -> Bool {
        if event.hasPreciseScrollingDeltas {
            radar.pan(byX: event.scrollingDeltaX, y: event.scrollingDeltaY)
        } else if event.scrollingDeltaY != 0 {
            radar.zoom(by: pow(2, event.scrollingDeltaY * 0.12), focus: focus(location, in: size))
        }
        return true
    }

    /// Relative to the center of the map.
    private func focus(_ location: CGPoint, in size: CGSize) -> CGPoint {
        CGPoint(x: location.x - size.width / 2, y: location.y - size.height / 2)
    }

    // MARK: What sits on the map

    /// Wind of the current hour, on which models agree.
    private var wind: (stream: WindStream, speed: Double, direction: Double)? {
        if let demo = store.demoWindOverride {
            let stream = WindStream(direction: demo.direction, speed: demo.speed)
            return stream.isCalm ? nil : (stream, demo.speed, demo.direction)
        }
        guard
            let now = store.comparison?.consensus.first,
            let speed = now[.wind]?.median,
            let direction = now.windDirection
        else { return nil }
        let stream = WindStream(direction: direction, speed: speed)
        return stream.isCalm ? nil : (stream, speed, direction)
    }

    private var overlays: some View {
        let _ = radar.revision
        let hasTimeline = radar.timeline != nil
        let hasFailed = radar.hasFailed
        let hasLoadedMapTiles = radar.hasLoadedMapTiles
        let showAttribution = RadarOverlayVisibility.showsAttribution(hasLoadedMapTiles: hasLoadedMapTiles)
        let showWindBadge = RadarOverlayVisibility.showsWindBadge(
            hasTimeline: hasTimeline,
            hasFailed: hasFailed,
            hasLoadedMapTiles: hasLoadedMapTiles
        )
        let showMapControls = RadarOverlayVisibility.showsMapControls(
            hasTimeline: hasTimeline,
            hasFailed: hasFailed,
            hasLoadedMapTiles: hasLoadedMapTiles
        )
        return ZStack {
            VStack(alignment: .leading, spacing: 0) {
                HStack(alignment: .top) {
                    if showMapControls {
                        TopLeftHudBar(
                            timeline: radar.timeline,
                            frameIndex: radar.frameIndex,
                            labels: store.timeLabels,
                            nowcast: store.rainNowcast,
                            stormTrack: radar.showRangeRings ? radar.stormTrack : nil,
                            stormSpeed: radar.stormTrack.map { store.formatter.detailed($0.speedMs, metric: .wind) }
                        )
                    }
                    Spacer(minLength: 8)
                    if showWindBadge, radar.showWindOverlay, let wind {
                        WindBadge(
                            speed: store.formatter.detailed(wind.speed, metric: .wind),
                            direction: wind.direction
                        )
                    }
                }
                Spacer(minLength: 0)
                HStack(alignment: .bottom) {
                    if showAttribution {
                        Attribution()
                    }
                    Spacer(minLength: 8)
                    if showMapControls {
                        MapButtons(store: store, radar: radar)
                    }
                }
            }
            .padding(8)
        }
    }

    private var status: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        let secondaryTint: Color = effectiveContrast == .increased ? Color.primary.opacity(0.80) : Color.secondary
        return VStack(spacing: 10) {
            if radar.hasFailed {
                Image(systemName: radar.isCaptivePortal ? "wifi.exclamationmark" : "icloud.slash")
                    .font(.system(size: 20, weight: .light))
                    .foregroundStyle(Theme.warning(scheme))
                    .accessibilityHidden(true)
                VStack(spacing: 3) {
                    Text(radar.isCaptivePortal ? "Network sign-in required"
                        : radar.isServerBusy ? "Radar server busy" : "Couldn't load radar")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(.primary)
                    Text(
                        radar.isCaptivePortal
                            ? "Open a browser to connect."
                            : radar.isServerBusy ? "Try again later." : "Check your connection and try again."
                    )
                        .font(.system(size: 11.5))
                        .foregroundStyle(secondaryTint)
                        .multilineTextAlignment(.center)
                }
                .accessibilityElement(children: .combine)
                Button("Try Again") { radar.retry() }
                    .buttonStyle(InstrumentButtonStyle())
                    .keyboardFocusRing(cornerRadius: Theme.controlRadius, demoTarget: .radarRetry)
                    .accessibilityHint("Retry loading the precipitation radar")
            } else {
                ProgressView().controlSize(.small)
                Text("Loading radar…")
                    .font(.system(size: 12))
                    .foregroundStyle(secondaryTint)
            }
        }
        .accessibilityElement(children: .contain)
        .padding(.horizontal, 18)
        .padding(.vertical, 14)
        .background(
            MapGlass.fill(scheme, reduceTransparency: true),
            in: RoundedRectangle(cornerRadius: Theme.cornerRadius, style: .continuous)
        )
        .overlay(
            RoundedRectangle(cornerRadius: Theme.cornerRadius, style: .continuous)
                .strokeBorder(
                    MapGlass.edge(scheme, contrast: effectiveContrast),
                    lineWidth: effectiveContrast == .increased ? 1 : 0.5
                )
        )
        .shadow(color: MapGlass.shadow(scheme), radius: 6, y: 2)
    }
}

/// The map, the rain (with smooth crossfade between frames), the wind and the city.
private struct RadarCanvas: View, Animatable {
    @ObservedObject var radar: RadarStore
    let scheme: ColorScheme
    let contrast: ColorSchemeContrast
    let displayScale: CGFloat
    let wind: WindStream?
    let windSpeedMs: Double
    let useImperialDistance: Bool
    let currentFrame: Int
    let outgoingFrame: Int?
    var crossfade: Double

    nonisolated var animatableData: Double {
        get { crossfade }
        set { crossfade = newValue }
    }

    private static let radarOpacity = 0.8
    private static let darkMapMatrix = buildMapMatrix(.dark)
    private static let lightMapMatrix = buildMapMatrix(.light)

    var body: some View {
        let _ = radar.revision
        Canvas(opaque: true) { context, size in
            // What shows through where the map isn't loaded yet.
            let background = scheme == .dark ? Color(hex: 0x1B1F24) : Color(hex: 0xE4E6E3)
            context.fill(Path(CGRect(origin: .zero, size: size)), with: .color(background))

            context.drawLayer { layer in
                layer.addFilter(.colorMatrix(Self.mapMatrix(scheme)))
                for tile in radar.mapTiles {
                    guard let image = radar.mapImage(tile.id) else { continue }
                    layer.draw(Image(decorative: image, scale: 1).interpolation(.high), in: rect(of: tile))
                }
            }

            let blend = min(max(crossfade, 0), 1)
            let prev = outgoingFrame != currentFrame ? outgoingFrame : nil
            let tiles = radar.radarTiles

            if let prev, blend < 0.99 {
                // Outgoing layer: full opacity for tiles whose incoming image isn't decoded yet, fading down otherwise.
                context.drawLayer { layer in
                    for tile in tiles {
                        let incomingTile = radar.exactRadarTile(tile.id, for: currentFrame)
                        guard case let .image(prevImage)? = radar.exactRadarTile(tile.id, for: prev) else { continue }
                        layer.opacity = incomingTile == nil ? Self.radarOpacity : Self.radarOpacity * (1.0 - blend)
                        layer.draw(Image(decorative: prevImage, scale: 1).interpolation(.medium), in: rect(of: tile))
                    }
                }
                // Incoming layer fading in smoothly.
                context.drawLayer { layer in
                    layer.opacity = Self.radarOpacity * blend
                    for tile in tiles {
                        guard case let .image(image)? = radar.exactRadarTile(tile.id, for: currentFrame) else { continue }
                        layer.draw(Image(decorative: image, scale: 1).interpolation(.medium), in: rect(of: tile))
                    }
                }
            } else {
                context.drawLayer { layer in
                    layer.opacity = Self.radarOpacity
                    for tile in tiles {
                        guard let image = radar.displayedRadarImage(tile.id) else { continue }
                        layer.draw(Image(decorative: image, scale: 1).interpolation(.medium), in: rect(of: tile))
                    }
                }
            }

            let hasLoadedMapTiles = radar.mapTiles.contains { radar.mapImage($0.id) != nil }
            let hideCenterOverlays = RadarOverlayVisibility.hidesCenterOverlays(
                hasTimeline: radar.timeline != nil,
                hasFailed: radar.hasFailed,
                hasLoadedMapTiles: hasLoadedMapTiles
            )
            if let location = radar.location, !hideCenterOverlays {
                let offset = radar.camera.offset(of: location, tileSize: radar.tileSize)
                let pin = CGPoint(x: size.width / 2 + offset.x, y: size.height / 2 + offset.y)
                if radar.showRangeRings,
                   let rings = radar.camera.rangeRings(for: location, tileSize: radar.tileSize, useImperial: useImperialDistance)
                {
                    // Pass the exact drawn wind arrow azimuth only when the wind overlay is visible and non-calm.
                    let windArrowBearing: Double? = (windSpeedMs > 0) ? wind?.arrowBearingDegrees : nil
                    let labelAzimuth = RadarRangeRings.labelAzimuthDegrees(
                        stormBearingDegrees: radar.stormTrack?.bearingToDegrees,
                        windArrowBearingDegrees: windArrowBearing
                    )
                    drawRangeRings(&context, rings, center: pin, labelAzimuthDegrees: labelAzimuth, in: size)
                }
                if radar.showRangeRings, let track = radar.stormTrack {
                    drawStormTrack(&context, track, from: pin, location: location)
                }
                if let wind {
                    drawWind(&context, wind, speedMs: windSpeedMs, from: pin, in: size)
                }
                drawPin(&context, at: pin)
            }
        }
    }

    private func drawRangeRings(
        _ context: inout GraphicsContext,
        _ rings: RadarRangeRings,
        center: CGPoint,
        labelAzimuthDegrees: Double,
        in size: CGSize
    ) {
        let isDark = scheme == .dark
        let increased = contrast == .increased
        let ringColor = isDark
            ? Color.white.opacity(increased ? 0.58 : 0.38)
            : Color.black.opacity(increased ? 0.52 : 0.32)
        let ringWidth: CGFloat = increased ? 1.25 : 1.0
        let labelColor = isDark
            ? Color.white.opacity(increased ? 1.0 : 0.92)
            : Color(hex: 0x161A20, opacity: increased ? 0.98 : 0.84)
        // Map-matched feathered backdrop softly quiets the dashed ring & OSM linework without a heavy pill box.
        let backdropHalo = isDark
            ? Color(hex: 0x1B2027, opacity: increased ? 0.78 : 0.62)
            : Color(hex: 0xECEEEB, opacity: increased ? 0.84 : 0.68)
        let labelHalo = isDark
            ? Color(hex: 0x13171D, opacity: increased ? 0.95 : 0.86)
            : Color(hex: 0xF5F6F4, opacity: increased ? 0.98 : 0.92)
        let haloOffsets: [(CGFloat, CGFloat)] = [
            (-1.15, 0), (1.15, 0), (0, -1.15), (0, 1.15),
            (-0.82, -0.82), (0.82, -0.82), (-0.82, 0.82), (0.82, 0.82),
        ]

        func drawOne(radius: CGFloat, label: String) {
            guard radius >= 14 else { return }
            let circle = Path(ellipseIn: CGRect(x: center.x - radius, y: center.y - radius, width: radius * 2, height: radius * 2))
            context.stroke(circle, with: .color(ringColor), style: StrokeStyle(lineWidth: ringWidth, dash: [4, 4]))

            let labelOffset = RadarRangeRings.labelOffset(radius: Double(radius), azimuthDegrees: labelAzimuthDegrees)
            let textPoint = CGPoint(x: center.x + CGFloat(labelOffset.dx), y: center.y + CGFloat(labelOffset.dy))
            let resolvedText = context.resolve(
                Text(label)
                    .font(.system(size: 9, weight: .semibold))
                    .monospacedDigit()
                    .styled(labelColor)
            )
            let textSize = resolvedText.measure(in: size)
            let bounds = CGRect(
                x: textPoint.x - textSize.width / 2 - 2,
                y: textPoint.y - textSize.height / 2 - 2,
                width: textSize.width + 4,
                height: textSize.height + 4
            )
            guard bounds.minX >= 4 && bounds.maxX <= size.width - 4 && bounds.minY >= 4 && bounds.maxY <= size.height - 4 else {
                return
            }

            // Soft feathered map-matched halo + borderless cartographic glyph outline.
            let backdropRect = CGRect(
                x: textPoint.x - textSize.width / 2 - 3.5,
                y: textPoint.y - textSize.height / 2 - 1.5,
                width: textSize.width + 7,
                height: textSize.height + 3
            )
            context.drawLayer { haloLayer in
                haloLayer.addFilter(.blur(radius: 2.6))
                haloLayer.fill(
                    Path(roundedRect: backdropRect, cornerRadius: backdropRect.height / 2),
                    with: .color(backdropHalo)
                )
            }

            let resolvedHalo = context.resolve(
                Text(label)
                    .font(.system(size: 9, weight: .semibold))
                    .monospacedDigit()
                    .styled(labelHalo)
            )
            for (dx, dy) in haloOffsets {
                context.draw(resolvedHalo, at: CGPoint(x: textPoint.x + dx, y: textPoint.y + dy), anchor: .center)
            }
            context.draw(resolvedText, at: textPoint, anchor: .center)
        }

        drawOne(radius: CGFloat(rings.outerRadiusPt), label: rings.outerLabel)
        drawOne(radius: CGFloat(rings.innerRadiusPt), label: rings.innerLabel)
    }

    private func drawStormTrack(_ context: inout GraphicsContext, _ track: StormTrack, from pin: CGPoint, location: WorldPoint) {
        guard track.bearingToDegrees.isFinite, track.speedMs.isFinite, track.speedMs >= 0 else { return }
        let angle = track.bearingToDegrees * .pi / 180
        let dx = sin(angle)
        let dy = -cos(angle)
        let mpp = radar.camera.metersPerPoint(latitude: location.latitude, tileSize: radar.tileSize)
        guard mpp.isFinite, mpp > 0 else { return }
        let projected60Min = (track.speedMs * 3600) / mpp
        let length = min(max(projected60Min, 34), 104)
        let startOffset = 13.0
        let start = CGPoint(x: pin.x + dx * startOffset, y: pin.y + dy * startOffset)
        let end = CGPoint(x: pin.x + dx * (startOffset + length), y: pin.y + dy * (startOffset + length))
        let mid = CGPoint(x: pin.x + dx * (startOffset + length * 0.5), y: pin.y + dy * (startOffset + length * 0.5))

        let baseAngle = atan2(dy, dx)
        func wing(_ side: Double) -> CGPoint {
            let a = baseAngle + .pi + side * 0.52
            return CGPoint(x: end.x + cos(a) * 7, y: end.y + sin(a) * 7)
        }

        var shaft = Path()
        shaft.move(to: start)
        shaft.addLine(to: end)

        var head = Path()
        head.move(to: wing(1))
        head.addLine(to: end)
        head.addLine(to: wing(-1))

        let isDark = scheme == .dark
        let halo = isDark ? Color.black.opacity(0.78) : Color.white.opacity(0.94)
        let accent = Theme.warning(scheme)

        context.stroke(shaft, with: .color(halo), style: StrokeStyle(lineWidth: 3.6, lineCap: .round))
        context.stroke(shaft, with: .color(accent), style: StrokeStyle(lineWidth: 1.75, lineCap: .round, dash: [4.5, 3.5]))

        let midDotHalo = Path(ellipseIn: CGRect(x: mid.x - 2.9, y: mid.y - 2.9, width: 5.8, height: 5.8))
        let midDot = Path(ellipseIn: CGRect(x: mid.x - 1.8, y: mid.y - 1.8, width: 3.6, height: 3.6))
        context.fill(midDotHalo, with: .color(halo))
        context.fill(midDot, with: .color(accent))

        context.stroke(head, with: .color(halo), style: StrokeStyle(lineWidth: 3.6, lineCap: .round, lineJoin: .round))
        context.stroke(head, with: .color(accent), style: StrokeStyle(lineWidth: 1.75, lineCap: .round, lineJoin: .round))
    }

    /// Edges are put on whole pixels, otherwise a line of the background shows between two tiles.
    private func rect(of tile: VisibleTile) -> CGRect {
        func snap(_ value: Double) -> CGFloat {
            (CGFloat(value) * displayScale).rounded() / displayScale
        }
        let left = snap(tile.left)
        let top = snap(tile.top)
        return CGRect(x: left, y: top, width: snap(tile.left + tile.size) - left, height: snap(tile.top + tile.size) - top)
    }

    private func drawPin(_ context: inout GraphicsContext, at point: CGPoint) {
        let isDark = scheme == .dark
        func circle(_ radius: CGFloat) -> Path {
            Path(ellipseIn: CGRect(x: point.x - radius, y: point.y - radius, width: radius * 2, height: radius * 2))
        }
        // Compact target pin with crisp collar edge so city map typography stays legible right beside it.
        context.fill(circle(7.2), with: .color(.black.opacity(isDark ? 0.42 : 0.16)))
        context.fill(circle(5.4), with: .color(isDark ? Color(hex: 0x0E1116) : .white))
        context.stroke(
            circle(5.4),
            with: .color(isDark ? Color.white.opacity(0.86) : Color.black.opacity(0.24)),
            lineWidth: isDark ? 1.15 : 0.75
        )
        context.fill(circle(3.3), with: .color(Theme.accent(scheme)))
    }

    /// An arrow that leaves the city the way the wind goes, scaled smoothly up to hurricane speeds (`55 m/s`)
    /// and bounded to viewport size so it never obscures nearby place names.
    private func drawWind(_ context: inout GraphicsContext, _ wind: WindStream, speedMs: Double, from pin: CGPoint, in size: CGSize) {
        guard wind.x.isFinite, wind.y.isFinite else { return }
        let safeSpeed = speedMs.isFinite ? min(max(speedMs, 0), 55.0) : 0
        let t = (safeSpeed / 55.0).squareRoot()
        let maxLen = max(min(size.width, size.height) * 0.20, 28)
        let reach = min(24 + 18 * t, maxLen)
        let startOffset = 13.0
        let start = CGPoint(x: pin.x + wind.x * startOffset, y: pin.y + wind.y * startOffset)
        let end = CGPoint(x: pin.x + wind.x * (startOffset + reach), y: pin.y + wind.y * (startOffset + reach))
        // Two short lines on each side of the direction, at the end.
        func barb(_ side: Double) -> CGPoint {
            let angle = atan2(wind.y, wind.x) + .pi + side * 0.48
            return CGPoint(x: end.x + cos(angle) * 7.5, y: end.y + sin(angle) * 7.5)
        }
        var arrow = Path()
        arrow.move(to: start)
        arrow.addLine(to: end)
        arrow.move(to: barb(1))
        arrow.addLine(to: end)
        arrow.addLine(to: barb(-1))

        let isDark = scheme == .dark
        // Refined outline keeps the vector crisp over Light & Dark basemaps without obscuring city text.
        context.stroke(
            arrow,
            with: .color(isDark ? .black.opacity(0.75) : .white.opacity(0.94)),
            style: StrokeStyle(lineWidth: 3.6, lineCap: .round, lineJoin: .round)
        )
        context.stroke(
            arrow,
            with: .color(isDark ? .white.opacity(0.95) : Color(hex: 0x151B24)),
            style: StrokeStyle(lineWidth: 1.75, lineCap: .round, lineJoin: .round)
        )
    }

    /// Colors of the map must be discreet, otherwise the rain is hard to see. In the dark theme, light becomes dark
    /// and the other way round. Same recipe as Skysplit for Android.
    static func mapMatrix(_ scheme: ColorScheme) -> ColorMatrix {
        scheme == .dark ? darkMapMatrix : lightMapMatrix
    }

    private static func buildMapMatrix(_ scheme: ColorScheme) -> ColorMatrix {
        let isDark = scheme == .dark
        let saturation: Float = isDark ? 0 : 0.3
        let scale: Float = isDark ? -0.8 : 0.85
        let offset: Float = (isDark ? 226 : 38) / 255
        let luminance: [Float] = [0.213, 0.715, 0.072]
        func row(_ index: Int) -> [Float] {
            (0..<3).map { column in
                scale * (luminance[column] * (1 - saturation) + (column == index ? saturation : 0))
            }
        }

        var matrix = ColorMatrix()
        let red = row(0)
        let green = row(1)
        let blue = row(2)
        (matrix.r1, matrix.r2, matrix.r3, matrix.r4, matrix.r5) = (red[0], red[1], red[2], 0, offset)
        (matrix.g1, matrix.g2, matrix.g3, matrix.g4, matrix.g5) = (green[0], green[1], green[2], 0, offset)
        // A bit of blue is easier on the eyes than pure gray.
        (matrix.b1, matrix.b2, matrix.b3, matrix.b4, matrix.b5) = (blue[0], blue[1], blue[2], 0, offset + (isDark ? 8 / 255 : 0))
        (matrix.a1, matrix.a2, matrix.a3, matrix.a4, matrix.a5) = (0, 0, 0, 1, 0)
        return matrix
    }
}

/// Hears the scroll wheel over the map without taking clicks and drags away from it.
private struct ScrollWheelReader: NSViewRepresentable {
    /// - Returns: whether the event was used, and must go no further.
    let onScroll: (_ event: NSEvent, _ location: CGPoint) -> Bool

    func makeNSView(context: Context) -> MonitorView {
        let view = MonitorView()
        view.onScroll = onScroll
        return view
    }

    func updateNSView(_ view: MonitorView, context: Context) {
        view.onScroll = onScroll
    }

    static func dismantleNSView(_ view: MonitorView, coordinator: ()) {
        view.stop()
    }

    final class MonitorView: NSView {
        var onScroll: ((NSEvent, CGPoint) -> Bool)?
        private var monitor: Any?

        override func viewDidMoveToWindow() {
            super.viewDidMoveToWindow()
            stop()
            guard window != nil else { return }
            monitor = NSEvent.addLocalMonitorForEvents(matching: .scrollWheel) { [weak self] event in
                guard let self, event.window === self.window else { return event }
                let point = self.convert(event.locationInWindow, from: nil)
                guard self.bounds.contains(point) else { return event }
                // Views of SwiftUI count from the top.
                let location = CGPoint(x: point.x, y: self.isFlipped ? point.y : self.bounds.height - point.y)
                return self.onScroll?(event, location) == true ? nil : event
            }
        }

        func stop() {
            if let monitor { NSEvent.removeMonitor(monitor) }
            monitor = nil
        }

        deinit {
            if let monitor { NSEvent.removeMonitor(monitor) }
        }

        override func hitTest(_ point: NSPoint) -> NSView? { nil }
    }
}

// MARK: - Badges and buttons

/// Surfaces that sit on the map. Scheme-aware and accessible under Reduced Transparency and Increase Contrast.
private enum MapGlass {
    static func fill(_ scheme: ColorScheme, reduceTransparency: Bool = false) -> Color {
        let opacity = reduceTransparency ? 0.98 : (scheme == .dark ? 0.88 : 0.92)
        return scheme == .dark
            ? Color(hex: 0x181B20, opacity: opacity)
            : Color(hex: 0xFFFFFF, opacity: opacity)
    }

    static func edge(_ scheme: ColorScheme, contrast: ColorSchemeContrast = .standard, isHovered: Bool = false) -> Color {
        if contrast == .increased {
            return scheme == .dark ? Color.white.opacity(0.45) : Color.black.opacity(0.35)
        }
        if isHovered {
            return scheme == .dark ? Color.white.opacity(0.36) : Color.black.opacity(0.28)
        }
        return scheme == .dark ? Color.white.opacity(0.16) : Color.black.opacity(0.14)
    }

    static func shadow(_ scheme: ColorScheme) -> Color {
        Color.black.opacity(scheme == .dark ? 0.45 : 0.14)
    }
}

private struct MapBadge<Content: View>: View {
    @ViewBuilder var content: Content

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.displayAccessibility) private var displayAccessibility

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        let effectiveReduceTransparency = displayAccessibility?.reduceTransparency ?? reduceTransparency
        content
            .font(.system(size: 11, weight: .medium))
            .monospacedDigit()
            .lineLimit(1)
            .padding(.horizontal, 8)
            .frame(height: 24)
            .background(MapGlass.fill(scheme, reduceTransparency: effectiveReduceTransparency), in: Capsule())
            .overlay(Capsule().strokeBorder(MapGlass.edge(scheme, contrast: effectiveContrast), lineWidth: effectiveContrast == .increased ? 1 : 0.5))
            .shadow(color: MapGlass.shadow(scheme), radius: 4, y: 1)
    }
}

/// Unified top-left frosted HUD container consolidating frame time, approaching-rain nowcast, and storm track
/// without nested capsules or stacked floating pill clutter.
private struct TopLeftHudBar: View {
    let timeline: RadarTimeline?
    let frameIndex: Int
    let labels: TimeLabels
    let nowcast: RainNowcast?
    let stormTrack: StormTrack?
    let stormSpeed: String?

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.displayAccessibility) private var displayAccessibility

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        let effectiveReduceTransparency = displayAccessibility?.reduceTransparency ?? reduceTransparency
        let frame = timeline?.frame(at: frameIndex)
        let hasAny = frame != nil || nowcast != nil || stormTrack != nil

        if hasAny {
            VStack(alignment: .leading, spacing: 0) {
                if let timeline, let frame {
                    let clamped = timeline.clampedIndex(frameIndex)
                    let isNow = !frame.isForecast && clamped == timeline.latestPastIndex && timeline.isLive(now: Date())
                    let secondaryTint: Color = effectiveContrast == .increased ? Color.primary.opacity(0.80) : Color.secondary
                    let dotColor: Color = if frame.isForecast {
                        Theme.warning(scheme)
                    } else if isNow {
                        Theme.color(for: .high, scheme: scheme)
                    } else {
                        effectiveContrast == .increased ? Color.primary.opacity(0.74) : Color.secondary.opacity(0.65)
                    }
                    HStack(spacing: 5) {
                        Circle()
                            .fill(dotColor)
                            .frame(width: 6, height: 6)
                        if frame.isForecast {
                            Text("FORECAST")
                                .font(.system(size: 9.5, weight: .bold))
                                .tracking(0.4)
                                .foregroundStyle(Theme.warning(scheme))
                        }
                        Text(FrameBadge.name(timeline, clamped))
                            .font(.system(size: 11, weight: .medium))
                        Text("·")
                            .font(.system(size: 11))
                            .foregroundStyle(secondaryTint)
                        Text(labels.time(frame.time))
                            .font(.system(size: 11, weight: .medium))
                            .foregroundStyle(secondaryTint)
                    }
                    .monospacedDigit()
                    .lineLimit(1)
                    .padding(.horizontal, 9)
                    .frame(height: 24)
                    .accessibilityElement(children: .combine)
                    .accessibilityAddTraits(.isHeader)
                }

                if let nowcast {
                    if frame != nil {
                        Rectangle()
                            .fill(MapGlass.edge(scheme, contrast: effectiveContrast))
                            .frame(height: effectiveContrast == .increased ? 1 : 0.5)
                    }
                    let countdown = ConsensusEngine.formatNowcastCountdown(
                        minutes: nowcast.minutesUntilStart,
                        approximate: nowcast.source == .models
                    )
                    HStack(spacing: 5) {
                        Image(systemName: "drop.fill")
                            .font(.system(size: 9, weight: .semibold))
                            .foregroundStyle(Theme.rain(scheme))
                        Text("Rain approaching \(countdown)")
                            .font(.system(size: 10.5, weight: .medium))
                            .foregroundStyle(.primary)
                    }
                    .monospacedDigit()
                    .lineLimit(1)
                    .padding(.horizontal, 9)
                    .frame(height: 22)
                    .accessibilityElement(children: .combine)
                }

                if let track = stormTrack, let speed = stormSpeed {
                    if frame != nil || nowcast != nil {
                        Rectangle()
                            .fill(MapGlass.edge(scheme, contrast: effectiveContrast))
                            .frame(height: effectiveContrast == .increased ? 1 : 0.5)
                    }
                    HStack(spacing: 5) {
                        Image(systemName: "arrow.up")
                            .font(.system(size: 9, weight: .bold))
                            .foregroundStyle(Theme.warning(scheme))
                            .rotationEffect(.degrees(track.bearingToDegrees.isFinite ? track.bearingToDegrees : 0))
                            .environment(\.layoutDirection, .leftToRight) // North-east is to the right in every language.
                        Text("Cells → \(track.compassDirection) · \(speed)")
                            .font(.system(size: 10.5, weight: .medium))
                            .foregroundStyle(.primary)
                    }
                    .monospacedDigit()
                    .lineLimit(1)
                    .padding(.horizontal, 9)
                    .frame(height: 22)
                    .help("Estimated precipitation cell motion from recent radar scans")
                    .accessibilityElement(children: .combine)
                    .accessibilityLabel("Storm cells moving toward \(track.compassDirection) at \(speed)")
                }
            }
            .fixedSize(horizontal: true, vertical: true)
            .background(
                MapGlass.fill(scheme, reduceTransparency: effectiveReduceTransparency),
                in: RoundedRectangle(cornerRadius: Theme.controlRadius + 2, style: .continuous)
            )
            .overlay(
                RoundedRectangle(cornerRadius: Theme.controlRadius + 2, style: .continuous)
                    .strokeBorder(
                        MapGlass.edge(scheme, contrast: effectiveContrast),
                        lineWidth: effectiveContrast == .increased ? 1 : 0.5
                    )
            )
            .shadow(color: MapGlass.shadow(scheme), radius: 4, y: 1)
        }
    }
}

/// Relative timestamp helper for radar frame labels.
private enum FrameBadge {
    static func name(_ timeline: RadarTimeline, _ frame: Int, now: Date = Date()) -> String {
        timeline.relativeLabel(at: frame, now: now)
    }
}

private struct WindBadge: View {
    let speed: String
    /// Where the wind comes from, in degrees.
    let direction: Double

    var body: some View {
        MapBadge {
            HStack(spacing: 5) {
                // The arrow points where the wind goes.
                Image(systemName: "location.north.fill")
                    .font(.system(size: 9, weight: .bold))
                    .rotationEffect(.degrees(direction.isFinite ? direction + 180 : 0))
                    .environment(\.layoutDirection, .leftToRight) // North-east is to the right in every language.
                Text("\(speed) \(WindStream.compassPoint(direction))")
            }
        }
        .help("Wind models agree on for this hour, and where it comes from")
        .accessibilityLabel("Wind: \(speed) from \(WindStream.compassPoint(direction))")
    }
}

/// Right-edge macOS Maps-style controls consolidated into 2 calm joined control pills:
/// 1) Layers pill (`Wind`, `Rings`, plus optional `City Pins`) with subtle monochrome tonal active states.
/// 2) Map Navigation pill (`+`, `−`, `Recenter`, `Location`) separated by crisp hairlines.
private struct MapButtons: View {
    @ObservedObject var store: WeatherStore
    @ObservedObject var radar: RadarStore

    var body: some View {
        let hasOtherCities = store.switchableCities.contains { $0.id != store.city?.id }
        VStack(spacing: 6) {
            MapControlPill {
                MapPillSegment(
                    symbol: "wind",
                    help: radar.showWindOverlay ? "Hide wind overlay" : "Show wind overlay",
                    isActive: radar.showWindOverlay,
                    isToggle: true,
                    demoTarget: .radarWindToggle
                ) {
                    radar.showWindOverlay.toggle()
                }
                MapPillDivider()
                MapPillSegment(
                    symbol: "circle.dashed",
                    help: radar.showRangeRings ? "Hide range rings and storm track" : "Show range rings and storm track",
                    isActive: radar.showRangeRings,
                    isToggle: true,
                    demoTarget: .radarRingsToggle
                ) {
                    radar.showRangeRings.toggle()
                }
                if hasOtherCities {
                    MapPillDivider()
                    MapPillSegment(
                        symbol: "mappin.and.ellipse",
                        help: radar.showCityPins ? "Hide saved city pins" : "Show saved city pins",
                        isActive: radar.showCityPins,
                        isToggle: true,
                        demoTarget: .radarCityPinsToggle
                    ) {
                        store.toggleRadarCityPins()
                    }
                }
            }

            MapControlPill {
                MapPillSegment(
                    symbol: "plus",
                    help: "Zoom in",
                    isEnabled: radar.canZoomIn,
                    demoTarget: radar.canZoomIn ? .radarZoomIn : nil
                ) {
                    radar.zoomStep(1)
                }
                MapPillDivider()
                MapPillSegment(
                    symbol: "minus",
                    help: "Zoom out",
                    isEnabled: radar.canZoomOut,
                    demoTarget: radar.canZoomOut ? .radarZoomOut : nil
                ) {
                    radar.zoomStep(-1)
                }
                MapPillDivider()
                if store.city?.isCurrentLocation == true {
                    MapPillSegment(
                        symbol: radar.isCenteredOnLocation ? "location.fill" : "location",
                        help: "Center on your location",
                        isActive: radar.isCenteredOnLocation,
                        demoTarget: .radarRecenter
                    ) {
                        radar.centerOnLocation()
                    }
                } else {
                    MapPillSegment(
                        symbol: "scope",
                        help: "Center on \(store.city?.name ?? "the city")",
                        isActive: radar.isCenteredOnLocation,
                        demoTarget: .radarRecenter
                    ) {
                        radar.centerOnLocation()
                    }
                    MapPillDivider()
                    MapPillSegment(
                        symbol: "location",
                        help: "Show the radar where you are",
                        demoTarget: .radarCurrentLocation
                    ) {
                        store.useCurrentLocation()
                    }
                }
            }
        }
    }
}

/// Frosted vertical joined pill matching macOS Maps instrument chrome.
private struct MapControlPill<Content: View>: View {
    @ViewBuilder var content: Content

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.displayAccessibility) private var displayAccessibility

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        let effectiveReduceTransparency = displayAccessibility?.reduceTransparency ?? reduceTransparency
        let shape = RoundedRectangle(cornerRadius: Theme.controlRadius + 2, style: .continuous)
        VStack(spacing: 0) {
            content
        }
        .clipShape(shape)
        .background(MapGlass.fill(scheme, reduceTransparency: effectiveReduceTransparency), in: shape)
        .overlay(
            shape.strokeBorder(
                MapGlass.edge(scheme, contrast: effectiveContrast),
                lineWidth: effectiveContrast == .increased ? 1 : 0.5
            )
        )
        .shadow(color: MapGlass.shadow(scheme), radius: 4, y: 1)
    }
}

private struct MapPillDivider: View {
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        Rectangle()
            .fill(MapGlass.edge(scheme, contrast: effectiveContrast))
            .frame(width: 18, height: effectiveContrast == .increased ? 1 : 0.5)
    }
}

private struct MapPillSegment: View {
    let symbol: String
    let help: String
    var isEnabled = true
    var isActive = false
    /// Toggle layers mute their glyph when off; navigation buttons stay crisp primary when enabled.
    var isToggle = false
    var demoTarget: FocusDemoTarget? = nil
    let action: () -> Void

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @State private var isHovered = false

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        let increased = effectiveContrast == .increased
        let iconColor: Color = {
            if isToggle && !isActive {
                return increased ? Color.primary.opacity(0.76) : Color.secondary.opacity(0.8)
            }
            return .primary
        }()
        let activeFillOpacity = increased
            ? (scheme == .dark ? 0.24 : 0.15)
            : (scheme == .dark ? 0.16 : 0.10)
        let hoverFillOpacity = scheme == .dark ? 0.10 : 0.065

        Button(action: action) {
            ZStack {
                if isActive {
                    RoundedRectangle(cornerRadius: 5.5, style: .continuous)
                        .fill(Color.primary.opacity(activeFillOpacity))
                        .overlay(
                            RoundedRectangle(cornerRadius: 5.5, style: .continuous)
                                .strokeBorder(
                                    increased ? MapGlass.edge(scheme, contrast: effectiveContrast) : Color.clear,
                                    lineWidth: 0.8
                                )
                        )
                        .padding(2.5)
                } else if isHovered && isEnabled {
                    RoundedRectangle(cornerRadius: 5.5, style: .continuous)
                        .fill(Color.primary.opacity(hoverFillOpacity))
                        .padding(2.5)
                }
                Image(systemName: symbol)
                    .font(.system(size: 11.5, weight: isActive ? .semibold : .medium))
                    .foregroundStyle(iconColor)
            }
            .frame(width: 28, height: 27)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .keyboardFocusRing(cornerRadius: 5.5, inset: 2.5, demoTarget: demoTarget)
        .disabled(!isEnabled)
        .opacity(isEnabled ? 1 : (increased ? 0.45 : 0.38))
        .onHover { isHovered = $0 && isEnabled }
        .help(help)
        .accessibilityLabel(help)
        .accessibilityAddTraits(isActive ? .isSelected : [])
    }
}

/// Both ask for their name to be shown on the map.
/// Rendered as a calm, borderless map-matched frosted veil (zero hard outline border or drop shadow)
/// so attribution stays crisply legible without competing with interactive map controls.
private struct Attribution: View {
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.displayAccessibility) private var displayAccessibility

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        let effectiveReduceTransparency = displayAccessibility?.reduceTransparency ?? reduceTransparency
        let isDark = scheme == .dark
        let increased = effectiveContrast == .increased
        let shape = RoundedRectangle(cornerRadius: 6, style: .continuous)

        let textTint: Color = if increased {
            isDark ? Color.white.opacity(0.94) : Color(hex: 0x11151C, opacity: 0.94)
        } else {
            isDark ? Color(hex: 0xE6EBF2, opacity: 0.84) : Color(hex: 0x1B2028, opacity: 0.78)
        }

        let veilTint: Color = if effectiveReduceTransparency {
            isDark ? Color(hex: 0x161A20, opacity: 0.88) : Color(hex: 0xECEEEB, opacity: 0.90)
        } else {
            isDark ? Color(hex: 0x181C22, opacity: 0.62) : Color(hex: 0xEBEEEB, opacity: 0.68)
        }

        HStack(spacing: 3) {
            Link("© OpenStreetMap", destination: URL(string: "https://www.openstreetmap.org/copyright")!)
                .keyboardFocusRing(cornerRadius: 3)
            Text("·")
            Link("RainViewer", destination: URL(string: "https://www.rainviewer.com/")!)
                .keyboardFocusRing(cornerRadius: 3)
        }
        .font(.system(size: 9.5, weight: increased ? .medium : .regular))
        .foregroundStyle(textTint)
        .tint(textTint)
        .padding(.horizontal, 7)
        .frame(height: 18)
        .background {
            if effectiveReduceTransparency {
                shape.fill(veilTint)
            } else {
                ZStack {
                    shape.fill(.ultraThinMaterial)
                    shape.fill(veilTint)
                }
            }
        }
    }
}

/// Interactive non-overlapping saved-city pins overlaid on the Radar map for 1-tap city hopping.
/// Conforms to `Equatable` so incoming radar tile `revision` ticks never re-project or re-diff pin buttons.
private struct RadarCityPinsLayer: View, Equatable {
    let camera: RadarCamera
    let location: WorldPoint?
    let tileSize: Double
    let viewportSize: CGSize
    let cities: [City]
    let activeCityID: Int?
    let glances: [Int: CityGlance]
    let formatter: UnitFormatter
    let onSelectCity: (City) -> Void

    static func == (lhs: RadarCityPinsLayer, rhs: RadarCityPinsLayer) -> Bool {
        lhs.camera == rhs.camera
            && lhs.location == rhs.location
            && lhs.tileSize == rhs.tileSize
            && lhs.viewportSize == rhs.viewportSize
            && lhs.cities == rhs.cities
            && lhs.activeCityID == rhs.activeCityID
            && lhs.glances == rhs.glances
            && lhs.formatter == rhs.formatter
    }

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.displayAccessibility) private var displayAccessibility

    private struct PinPayload {
        let city: City
        let tempText: String?
        let confidence: Confidence?
    }

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        let effectiveReduceTransparency = displayAccessibility?.reduceTransparency ?? reduceTransparency
        let candidates: [RadarCityPinCandidate<PinPayload>] = cities
            .filter { $0.id != activeCityID }
            .map { city in
                let glance = glances[city.id]
                let temp = glance?.temperature.map { formatter.temperature($0.median) }
                return RadarCityPinCandidate(
                    id: city.id,
                    point: WorldPoint(latitude: city.latitude, longitude: city.longitude),
                    payload: PinPayload(city: city, tempText: temp, confidence: glance?.confidence)
                )
            }
        let placed = camera.placeCityPins(
            candidates,
            activeLocation: location,
            viewportWidth: Double(viewportSize.width),
            viewportHeight: Double(viewportSize.height),
            tileSize: tileSize
        )

        ZStack(alignment: .topLeading) {
            ForEach(placed, id: \.id) { pin in
                let payload = pin.payload
                Button {
                    onSelectCity(payload.city)
                } label: {
                    HStack(spacing: 4) {
                        Circle()
                            .fill(payload.confidence.map { Theme.color(for: $0, scheme: scheme) } ?? Color.secondary)
                            .frame(width: 5.5, height: 5.5)
                        Text(payload.city.name)
                            .font(.system(size: 10, weight: .medium))
                            .lineLimit(1)
                            .truncationMode(.tail)
                        if let temp = payload.tempText {
                            Text(temp)
                                .font(.system(size: 10, weight: .semibold))
                                .monospacedDigit()
                        }
                    }
                    .foregroundStyle(.primary)
                    .padding(.horizontal, 7)
                    .frame(height: 21)
                    .frame(maxWidth: 118)
                    .fixedSize(horizontal: true, vertical: false)
                    .background(MapGlass.fill(scheme, reduceTransparency: effectiveReduceTransparency), in: Capsule())
                    .overlay(
                        Capsule().strokeBorder(
                            MapGlass.edge(scheme, contrast: effectiveContrast),
                            lineWidth: effectiveContrast == .increased ? 1 : 0.6
                        )
                    )
                    .shadow(color: MapGlass.shadow(scheme), radius: 3, y: 1)
                }
                .buttonStyle(.plain)
                .keyboardFocusRing(isCapsule: true)
                .position(x: CGFloat(pin.x), y: CGFloat(pin.y))
                .help("Switch radar to \(payload.city.name)\(payload.tempText.map { " · \($0)" } ?? "")")
                .accessibilityLabel("Switch radar to \(payload.city.name)\(payload.tempText.map { ", \($0)" } ?? "")")
            }
        }
        .frame(width: viewportSize.width, height: viewportSize.height)
    }
}

// MARK: - Playback

/// Everything to choose the image of the radar.
private struct PlaybackPanel: View {
    @ObservedObject var radar: RadarStore
    let labels: TimeLabels

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @State private var isPlayHovered = false
    @State private var isSpeedHovered = false

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        HStack(spacing: 9) {
            Button {
                radar.togglePlayback()
            } label: {
                Image(systemName: radar.isPlaying ? "pause.fill" : "play.fill")
                    .font(.system(size: 11, weight: .semibold))
                    .foregroundStyle(.primary)
                    .offset(x: radar.isPlaying ? 0 : 0.75)
                    .frame(width: 30, height: 26)
                    .background(
                        RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                            .fill(Theme.innerWash(scheme, isHovered: isPlayHovered))
                    )
                    .overlay(
                        RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                            .strokeBorder(
                                Theme.border(scheme, contrast: effectiveContrast),
                                lineWidth: effectiveContrast == .increased ? 1 : 0.5
                            )
                    )
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .keyboardFocusRing(cornerRadius: Theme.controlRadius, demoTarget: isAvailable ? .radarPlay : nil)
            .disabled(!isAvailable)
            .onHover { isPlayHovered = $0 && isAvailable }
            .help(radar.isPlaying ? "Pause (Space)" : "Play the last two hours (Space)")
            .accessibilityLabel(radar.isPlaying ? "Pause" : "Play")

            VStack(spacing: 2) {
                FrameScrubber(radar: radar)
                    .frame(height: 20)
                ScrubberAxisLabels(
                    timeline: radar.timeline,
                    firstLabel: firstLabel,
                    lastLabel: lastLabel
                )
                .frame(height: 12)
            }

            Button {
                radar.cycleSpeed()
            } label: {
                Text("\(radar.speed)x")
                    .font(.system(size: 11, weight: .semibold))
                    .monospacedDigit()
                    .foregroundStyle(.primary)
                    .frame(width: 32, height: 26)
                    .background(
                        RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                            .fill(Theme.innerWash(scheme, isHovered: isSpeedHovered))
                    )
                    .overlay(
                        RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                            .strokeBorder(
                                Theme.border(scheme, contrast: effectiveContrast),
                                lineWidth: effectiveContrast == .increased ? 1 : 0.5
                            )
                    )
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .keyboardFocusRing(cornerRadius: Theme.controlRadius, demoTarget: isAvailable ? .radarSpeed : nil)
            .disabled(!isAvailable)
            .onHover { isSpeedHovered = $0 && isAvailable }
            .help("Speed of the animation")
            .accessibilityLabel("Speed: \(radar.speed) times")
            .accessibilityHint("Click to cycle animation playback speed")
        }
        .padding(.horizontal, 9)
        .padding(.vertical, 8)
        .opacity(isAvailable ? 1 : (effectiveContrast == .increased ? 0.65 : 0.5))
        .card()
    }

    private var isAvailable: Bool {
        (radar.timeline?.frames.count ?? 0) > 1
    }

    private var firstLabel: String {
        guard let timeline = radar.timeline, let first = timeline.frame(at: 0) else { return "–" }
        return "\(timeline.compactOffsetLabel(at: 0)) · \(labels.time(first.time))"
    }

    private var lastLabel: String {
        guard let timeline = radar.timeline, let last = timeline.frame(at: timeline.latestIndex) else { return "–" }
        let idx = timeline.latestIndex
        return "\(timeline.compactOffsetLabel(at: idx)) · \(labels.time(last.time))"
    }
}

/// Positions the `"Now"` tick directly under `FrameScrubber`'s `pastEndX` (`x(latestPast)`),
/// keeping start and end tabular timestamps flush with the track ends without collision.
private struct ScrubberAxisLabels: View {
    let timeline: RadarTimeline?
    let firstLabel: String
    let lastLabel: String

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        let mutedTint: Color = effectiveContrast == .increased ? Color.primary.opacity(0.80) : .secondary
        let hasForecast = timeline?.hasForecast == true
        let count = timeline?.frames.count ?? 0
        let latestPast = timeline?.latestPastIndex ?? max(count - 1, 0)
        let thumbInset: CGFloat = 10
        let edgeInset: CGFloat = 4

        Canvas { context, size in
            guard size.width > 20 else { return }
            let cy = size.height / 2
            let first = context.resolve(
                Text(firstLabel)
                    .font(.system(size: 9.5))
                    .monospacedDigit()
                    .styled(mutedTint)
            )
            let last = context.resolve(
                Text(lastLabel)
                    .font(.system(size: 9.5, weight: hasForecast ? .medium : .regular))
                    .monospacedDigit()
                    .styled(hasForecast ? Theme.warning(scheme) : mutedTint)
            )
            let firstW = first.measure(in: CGSize(width: 140, height: 20)).width
            let lastW = last.measure(in: CGSize(width: 140, height: 20)).width

            let leftEdge = edgeInset
            let rightEdge = size.width - edgeInset
            context.draw(first, at: CGPoint(x: leftEdge, y: cy), anchor: .leading)
            context.draw(last, at: CGPoint(x: rightEdge, y: cy), anchor: .trailing)

            if hasForecast, count > 1 {
                let trackW = max(size.width - thumbInset * 2, 1)
                let nowFrac = RadarScrubberLayout.fraction(
                    for: latestPast,
                    count: count,
                    latestPast: latestPast,
                    hasForecast: true
                )
                let pastEndX = thumbInset + trackW * CGFloat(nowFrac)
                let now = context.resolve(
                    Text("Now")
                        .font(.system(size: 9.5, weight: .semibold))
                        .styled(Theme.color(for: .high, scheme: scheme))
                )
                let nowW = now.measure(in: CGSize(width: 60, height: 20)).width
                let minCenter = leftEdge + firstW + 6 + nowW / 2
                let maxCenter = rightEdge - lastW - 6 - nowW / 2
                if minCenter <= maxCenter {
                    let clampedCenter = min(max(pastEndX, minCenter), maxCenter)
                    context.draw(now, at: CGPoint(x: clampedCenter, y: cy), anchor: .center)
                }
            } else {
                let hint = context.resolve(
                    Text("← → to step")
                        .font(.system(size: 9.5))
                        .styled(mutedTint)
                )
                let hintW = hint.measure(in: CGSize(width: 100, height: 20)).width
                if leftEdge + firstW + lastW + hintW + 16 < rightEdge {
                    context.draw(hint, at: CGPoint(x: size.width / 2, y: cy), anchor: .center)
                }
            }
        }
        .environment(\.layoutDirection, .leftToRight)
        .accessibilityHidden(true)
    }
}

/// One mark per image, clearly separating past observations from dashed warm-amber forecast/nowcast frames.
private struct FrameScrubber: View {
    @ObservedObject var radar: RadarStore

    @FocusState private var isScrubberFocused: Bool
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    private static let thumbSize: CGFloat = 14
    private static let trackPadding: CGFloat = 3

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        let increased = effectiveContrast == .increased
        let frameCount = radar.timeline?.frames.count ?? 0
        let isInteractive = frameCount > 1

        GeometryReader { proxy in
            let accent = Theme.accent(scheme)
            let forecastTint = Theme.warning(scheme)
            let liveTint = Theme.color(for: .high, scheme: scheme)
            let timeline = radar.timeline
            let count = timeline?.frames.count ?? 0
            let latestPast = timeline?.latestPastIndex ?? max(count - 1, 0)
            let hasForecast = timeline?.hasForecast == true
            let safeIndex = timeline?.clampedIndex(radar.frameIndex) ?? 0
            let isInForecast = timeline?.frame(at: safeIndex)?.isForecast ?? false
            let inset = Self.thumbSize / 2 + Self.trackPadding
            let width = max(proxy.size.width - Self.thumbSize - Self.trackPadding * 2, 1)
            let x: (Int) -> CGFloat = { index in
                let frac = RadarScrubberLayout.fraction(
                    for: index,
                    count: count,
                    latestPast: latestPast,
                    hasForecast: hasForecast
                )
                return inset + width * CGFloat(frac)
            }

            ZStack(alignment: .leading) {
                Canvas { context, size in
                    let cy = size.height / 2
                    let startX = inset - 2
                    let endX = size.width - inset + 2
                    let pastEndX = hasForecast ? x(latestPast) : endX
                    let activeX = count > 0 ? x(min(radar.frameIndex, count - 1)) : startX

                    // Past track background
                    var pastTrack = Path()
                    pastTrack.move(to: CGPoint(x: startX, y: cy))
                    pastTrack.addLine(to: CGPoint(x: pastEndX, y: cy))
                    context.stroke(
                        pastTrack,
                        with: .color(Color.primary.opacity(increased ? 0.26 : 0.14)),
                        style: StrokeStyle(lineWidth: 3.5, lineCap: .round)
                    )

                    // Past active fill
                    if count > 0 && activeX > startX {
                        var pastFill = Path()
                        pastFill.move(to: CGPoint(x: startX, y: cy))
                        pastFill.addLine(to: CGPoint(x: min(activeX, pastEndX), y: cy))
                        context.stroke(
                            pastFill,
                            with: .color(accent),
                            style: StrokeStyle(lineWidth: 3.5, lineCap: .round)
                        )
                    }

                    // Forecast segment (dashed amber track) + crisp "Now" vertical divider
                    if hasForecast && pastEndX < endX - 1 {
                        var forecastTrack = Path()
                        forecastTrack.move(to: CGPoint(x: pastEndX + 3, y: cy))
                        forecastTrack.addLine(to: CGPoint(x: endX, y: cy))
                        context.stroke(
                            forecastTrack,
                            with: .color(forecastTint.opacity(increased ? (scheme == .dark ? 0.62 : 0.55) : (scheme == .dark ? 0.38 : 0.30))),
                            style: StrokeStyle(lineWidth: 3.5, lineCap: .round, dash: [4.5, 3])
                        )

                        if activeX > pastEndX {
                            var forecastFill = Path()
                            forecastFill.move(to: CGPoint(x: pastEndX + 2, y: cy))
                            forecastFill.addLine(to: CGPoint(x: activeX, y: cy))
                            context.stroke(
                                forecastFill,
                                with: .color(forecastTint),
                                style: StrokeStyle(lineWidth: 3.5, lineCap: .round)
                            )
                        }

                        var nowTick = Path()
                        nowTick.move(to: CGPoint(x: pastEndX, y: cy - 5.5))
                        nowTick.addLine(to: CGPoint(x: pastEndX, y: cy + 5.5))
                        context.stroke(
                            nowTick,
                            with: .color(liveTint),
                            style: StrokeStyle(lineWidth: 1.75, lineCap: .round)
                        )
                    }

                    // Frame marks (solid dots for past, outlined rings for forecast)
                    if let timeline, count > 0 {
                        for index in 0..<count {
                            if hasForecast && index == latestPast { continue }
                            let cx = x(index)
                            let dot = Path(ellipseIn: CGRect(x: cx - 1.75, y: cy - 1.75, width: 3.5, height: 3.5))
                            if timeline.frames[index].isForecast {
                                context.stroke(
                                    dot,
                                    with: .color(index <= radar.frameIndex ? Color.white : forecastTint),
                                    lineWidth: 1.1
                                )
                            } else {
                                context.fill(dot, with: .color(markColor(index, increased: increased)))
                            }
                        }
                    }
                }

                if count > 0 {
                    Circle()
                        .fill(Color.white)
                        .overlay(
                            Circle().strokeBorder(isInForecast ? forecastTint : accent, lineWidth: increased ? 2.5 : 2.25)
                        )
                        .shadow(color: .black.opacity(0.22), radius: 1.5, y: 0.5)
                        .frame(width: Self.thumbSize, height: Self.thumbSize)
                        .offset(x: x(safeIndex) - Self.thumbSize / 2)
                }
            }
            .environment(\.layoutDirection, .leftToRight)
            .frame(maxHeight: .infinity)
            .contentShape(Capsule(style: .circular))
            .gesture(
                DragGesture(minimumDistance: 0).onChanged { value in
                    guard count > 1 else { return }
                    let share = Double(min(max((value.location.x - inset) / width, 0), 1))
                    let frame = RadarScrubberLayout.frameIndex(
                        for: share,
                        count: count,
                        latestPast: latestPast,
                        hasForecast: hasForecast
                    )
                    if frame != radar.frameIndex || radar.isPlaying { radar.select(frame: frame) }
                }
            )
        }
        .focusable(isInteractive)
        .focused($isScrubberFocused)
        .keyboardFocusRing(
            isCapsule: true,
            inset: 0,
            isFocusedOverride: isScrubberFocused,
            demoTarget: isInteractive ? .radarScrubber : nil,
            tracksPlotFocus: true
        )
        .onMoveCommand { direction in
            switch direction {
            case .left:
                radar.step(-1)
            case .right:
                radar.step(1)
            default:
                break
            }
        }
        .onSpaceKeyPress {
            radar.togglePlayback()
        }
        .accessibilityElement()
        .accessibilityLabel("Time of the radar image")
        .accessibilityValue(accessibilityValue)
        .accessibilityHint("Use Left and Right arrows to step frames, Space to play or pause")
        .accessibilityAdjustableAction { direction in
            radar.step(direction == .increment ? 1 : -1)
        }
    }

    private func markColor(_ index: Int, increased: Bool) -> Color {
        if index <= radar.frameIndex { return .white.opacity(increased ? 0.90 : 0.75) }
        return Color.primary.opacity(radar.isFrameLoaded(index) ? (increased ? 0.72 : 0.55) : (increased ? 0.36 : 0.2))
    }

    private var accessibilityValue: String {
        guard let timeline = radar.timeline, let frame = timeline.frame(at: radar.frameIndex) else { return "" }
        let idx = timeline.clampedIndex(radar.frameIndex)
        let prefix = frame.isForecast ? "Forecast " : ""
        return prefix + FrameBadge.name(timeline, idx)
    }
}

// MARK: - Legend

/// Calibrated RainViewer Universal Blue scale showing dBZ reflectivity and rainfall rate (`mm/h` or `in/h`).
private struct RadarLegend: View {
    let precipitationUnit: PrecipitationUnit
    let hasMissingTiles: Bool
    var isTimelineStale = false
    var onRetry: (() -> Void)? = nil

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @State private var showDbz = false
    @State private var isUnitHovered = false

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        let rateSymbol = precipitationUnit.rateSymbol
        let rateSpoken = precipitationUnit.spokenRateName
        VStack(spacing: 4) {
            VStack(spacing: 3) {
                HStack(spacing: 0) {
                    ForEach(RadarIntensityScale.bands, id: \.self) { band in
                        Rectangle().fill(Color(hex: band))
                    }
                }
                .frame(height: 5)
                .clipShape(Capsule())
                .overlay(
                    Capsule()
                        .strokeBorder(
                            effectiveContrast == .increased ? Theme.border(scheme, contrast: effectiveContrast) : Color.clear,
                            lineWidth: 0.75
                        )
                )

                let mutedTint: Color = effectiveContrast == .increased ? Color.primary.opacity(0.80) : .secondary
                HStack(alignment: .firstTextBaseline, spacing: 0) {
                    ForEach(RadarIntensityScale.stops, id: \.label) { stop in
                        let tick = showDbz ? stop.dbzLabel : stop.rateLabel(for: precipitationUnit)
                        Text("\(stop.label)\u{00A0}\(tick)")
                            .font(.system(size: 9.5))
                            .monospacedDigit()
                            .foregroundStyle(mutedTint)
                            .lineLimit(1)
                            .minimumScaleFactor(0.85)
                        Spacer(minLength: 4)
                    }

                    Button {
                        showDbz.toggle()
                    } label: {
                        Text(showDbz ? "dBZ" : rateSymbol)
                            .font(.system(size: 9.5, weight: .medium))
                            .monospacedDigit()
                            .foregroundStyle(isUnitHovered ? .primary : (effectiveContrast == .increased ? Color.primary.opacity(0.84) : .secondary))
                            .lineLimit(1)
                            .fixedSize(horizontal: true, vertical: false)
                            .padding(.horizontal, 4)
                            .padding(.vertical, 1)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .keyboardFocusRing(cornerRadius: 4)
                    .onHover { isUnitHovered = $0 }
                    .help("Click to toggle calibrated radar intensity scale between \(rateSymbol) and dBZ")
                    .accessibilityLabel("Switch radar intensity unit to \(showDbz ? rateSpoken : "decibels")")
                }
            }
            .frame(maxWidth: .infinity)
            .accessibilityElement(children: .contain)

            if isTimelineStale || hasMissingTiles {
                HStack {
                    if isTimelineStale {
                        HStack(spacing: 6) {
                            Label("Radar frames expired", systemImage: "clock.arrow.circlepath")
                                .foregroundStyle(Theme.warning(scheme))
                            if let onRetry {
                                Button("Refresh", action: onRetry)
                                    .buttonStyle(.link)
                                    .font(.system(size: 9.5, weight: .semibold))
                                    .keyboardFocusRing(cornerRadius: 4)
                                    .accessibilityLabel("Refresh expired radar frames")
                            }
                        }
                    } else if hasMissingTiles {
                        HStack(spacing: 6) {
                            Label("Some tiles unavailable", systemImage: "exclamationmark.triangle")
                                .foregroundStyle(Theme.warning(scheme))
                            if let onRetry {
                                Button("Retry", action: onRetry)
                                    .buttonStyle(.link)
                                    .font(.system(size: 9.5, weight: .semibold))
                                    .keyboardFocusRing(cornerRadius: 4)
                                    .accessibilityLabel("Retry loading missing radar tiles")
                            }
                        }
                    }
                    Spacer(minLength: 8)
                }
                .font(.system(size: 9.5))
                .monospacedDigit()
                .foregroundStyle(effectiveContrast == .increased ? Color.primary.opacity(0.80) : .secondary)
                .lineLimit(1)
            }
        }
        .help("\(RadarIntensityScale.helpText(for: precipitationUnit)) · 15–55+ dBZ Universal Blue")
    }
}
