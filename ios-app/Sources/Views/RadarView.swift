// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Interactive Radar canvas with pinch-to-zoom, drag-to-pan, OSM + RainViewer tiles,
/// balanced Light & Dark cartographic basemap styling, soft radial precipitation cells in demo mode,
/// haloed range rings & regional labels, storm track vector, unified frosted HUD chrome,
/// saved-city pins, and precision instrument timeline scrubber.
struct RadarView: View {
    @ObservedObject var store: IOSWeatherStore
    @ObservedObject var radar: IOSRadarStore
    let isRegularWidth: Bool

    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ScaledMetric(relativeTo: .caption2) private var scaledTickFontSize: CGFloat = 10

    @State private var lastDragTranslation: CGSize = .zero
    @State private var lastPinchScale: CGFloat = 1.0
    @GestureState private var isPanning = false
    @GestureState private var isPinching = false

    private static let darkMapMatrix = buildMapMatrix(.dark)
    private static let lightMapMatrix = buildMapMatrix(.light)

    private var useImperial: Bool {
        store.windUnit == .mph || store.precipitationUnit == .inches || store.temperatureUnit == .fahrenheit
    }

    var body: some View {
        VStack(spacing: 0) {
            if let nowcast = store.rainNowcast {
                nowcastBanner(nowcast)
            }

            ZStack {
                radarCanvas
                    .ignoresSafeArea(edges: .bottom)
                overlayControls
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .background(IOSTheme.background(scheme))
        .onAppear {
            if let city = store.city {
                radar.activate(for: city, isDemo: store.isDemoMode, demoOffline: store.isDemoOffline)
            }
        }
        .onDisappear {
            lastDragTranslation = .zero
            lastPinchScale = 1.0
            radar.pauseForInactive()
        }
        .onChange(of: isPanning) { _, active in
            if !active { lastDragTranslation = .zero }
        }
        .onChange(of: isPinching) { _, active in
            if !active { lastPinchScale = 1.0 }
        }
    }

    // MARK: - Frosted Instrument Chrome Tokens

    private var hudTintFill: Color {
        if scheme == .dark {
            return Color(hex: 0x101620, opacity: reduceTransparency ? 0.96 : 0.64)
        }
        return Color.white.opacity(reduceTransparency ? 0.96 : 0.78)
    }

    private var hudStroke: Color {
        if contrast == .increased {
            return scheme == .dark ? Color.white.opacity(0.50) : Color(hex: 0x0D1014).opacity(0.42)
        }
        return scheme == .dark ? Color.white.opacity(0.18) : Color(hex: 0x0D1014).opacity(0.14)
    }

    private var hudDivider: Color {
        if contrast == .increased {
            return scheme == .dark ? Color.white.opacity(0.38) : Color(hex: 0x0D1014).opacity(0.32)
        }
        return scheme == .dark ? Color.white.opacity(0.14) : Color(hex: 0x0D1014).opacity(0.11)
    }

    private var hudShadow: Color {
        Color.black.opacity(scheme == .dark ? 0.46 : 0.13)
    }

    // MARK: - Nowcast Banner

    private func nowcastBanner(_ nowcast: RainNowcast) -> some View {
        let countdown = ConsensusEngine.formatNowcastCountdown(
            minutes: nowcast.minutesUntilStart,
            approximate: nowcast.source == .models
        )
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let leadText = Text("\(nowcast.intensityTier.label) rain \(countdown)".nonBreakingWeatherUnits)
            .font(.footnote.weight(.semibold))
            .monospacedDigit()
            .foregroundStyle(.primary)
        let modelsText = Text("\(nowcast.rainyModels)/\(nowcast.totalModels) models")
            .font(.caption)
            .monospacedDigit()
            .foregroundStyle(secondaryInk)

        return HStack(alignment: .firstTextBaseline, spacing: 6) {
            Image(systemName: "cloud.rain.fill")
                .font(.footnote)
                .foregroundStyle(IOSTheme.rain(scheme, contrast: contrast))
                .accessibilityHidden(true)

            ViewThatFits(in: .horizontal) {
                HStack(alignment: .firstTextBaseline, spacing: 5) {
                    leadText
                        .lineLimit(1)
                        .fixedSize(horizontal: true, vertical: false)
                    Text("·")
                        .font(.caption)
                        .foregroundStyle(secondaryInk)
                        .accessibilityHidden(true)
                    modelsText
                        .lineLimit(1)
                        .fixedSize(horizontal: true, vertical: false)
                }

                VStack(alignment: .leading, spacing: 2) {
                    leadText
                        .fixedSize(horizontal: false, vertical: true)
                    modelsText
                        .fixedSize(horizontal: false, vertical: true)
                }
            }

            Spacer(minLength: 0)
        }
        .padding(.horizontal, isRegularWidth ? 24 : 16)
        .padding(.vertical, 9)
        .background(IOSTheme.elevated(scheme, contrast: contrast))
        .overlay(alignment: .bottom) { HairlineDivider() }
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .accessibilityElement(children: .combine)
    }

    // MARK: - Interactive Map & Radar Canvas

    private var activeSurfaceWind: (stream: WindStream, speedMs: Double, directionDegrees: Double)? {
        guard let wind = store.surfaceWind else { return nil }
        let stream = WindStream(direction: wind.directionDegrees, speed: wind.speedMs)
        return stream.isCalm ? nil : (stream, wind.speedMs, wind.directionDegrees)
    }

    private var radarCanvas: some View {
        GeometryReader { geo in
            let size = geo.size
            let _ = radar.tileRevision
            let hasLoadedMapTiles = radar.hasLoadedMapTiles
            let hideCenterOverlays = RadarOverlayVisibility.hidesCenterOverlays(
                hasTimeline: radar.timeline != nil,
                hasFailed: radar.hasFailed,
                hasLoadedMapTiles: hasLoadedMapTiles
            )
            let activeWind = activeSurfaceWind

            ZStack {
                Canvas { context, canvasSize in
                    guard canvasSize.width > 10, canvasSize.height > 10 else { return }

                    // Clean cartographic base tone
                    let baseBg = scheme == .dark ? Color(hex: 0x0B111A) : Color(hex: 0xE7EDF4)
                    context.fill(Path(CGRect(origin: .zero, size: canvasSize)), with: .color(baseBg))

                    let cityOffset = radar.camera.offset(of: radar.cityPoint, tileSize: Double(RadarTimeline.tileSize))
                    let cx = canvasSize.width / 2 + CGFloat(cityOffset.x)
                    let cy = canvasSize.height / 2 + CGFloat(cityOffset.y)

                    if radar.isDemoMode {
                        if hasLoadedMapTiles {
                            drawDemoMapAndRadar(in: &context, size: canvasSize, cityCenter: CGPoint(x: cx, y: cy))
                        }
                    } else {
                        drawLiveTiles(in: &context, size: canvasSize)
                    }

                    if !hideCenterOverlays {
                        // 25 / 50 km (or 15 / 30 mi) haloed range rings around active city,
                        // de-collided simultaneously against both storm-motion and surface-wind vectors via Shared Core.
                        if let rings = radar.camera.rangeRings(
                            for: radar.cityPoint,
                            tileSize: Double(RadarTimeline.tileSize),
                            useImperial: useImperial
                        ) {
                            let labelAzimuth = RadarRangeRings.labelAzimuthDegrees(
                                stormBearingDegrees: radar.stormTrack?.bearingToDegrees,
                                windArrowBearingDegrees: activeWind?.stream.arrowBearingDegrees
                            )
                            drawRangeRings(
                                in: &context,
                                rings: rings,
                                center: CGPoint(x: cx, y: cy),
                                canvasSize: canvasSize,
                                labelAzimuthDegrees: labelAzimuth
                            )
                        }

                        // Storm track vector arrow (starts cleanly outside city marker dot)
                        if let track = radar.stormTrack {
                            drawStormTrackVector(in: &context, track: track, center: CGPoint(x: cx, y: cy))
                        }

                        // Surface-wind vector arrow (pointing where wind blows toward, distinct monochrome ink/halo)
                        if let activeWind {
                            drawWindVector(
                                in: &context,
                                wind: activeWind.stream,
                                speedMs: activeWind.speedMs,
                                center: CGPoint(x: cx, y: cy),
                                canvasSize: canvasSize
                            )
                        }

                        // Active city marker + high-contrast city pill label
                        drawActiveCityMarker(in: &context, at: CGPoint(x: cx, y: cy))
                    }
                }
                .onAppear { radar.updateViewport(size) }
                .onChange(of: size) { _, newSize in radar.updateViewport(newSize) }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(radarAccessibilitySummary)
                .gesture(
                    DragGesture()
                        .updating($isPanning) { _, state, _ in
                            state = true
                        }
                        .onChanged { value in
                            let delta = CGSize(
                                width: value.translation.width - lastDragTranslation.width,
                                height: value.translation.height - lastDragTranslation.height
                            )
                            lastDragTranslation = value.translation
                            radar.pan(by: delta)
                        }
                        .onEnded { _ in
                            lastDragTranslation = .zero
                        }
                )
                .simultaneousGesture(
                    MagnificationGesture()
                        .updating($isPinching) { _, state, _ in
                            state = true
                        }
                        .onChanged { scale in
                            let delta = Double(scale / max(lastPinchScale, 0.01))
                            lastPinchScale = scale
                            radar.zoom(by: delta)
                        }
                        .onEnded { _ in
                            lastPinchScale = 1.0
                        }
                )

                // Interactive saved-city pins (tappable + VoiceOver-accessible)
                if !hideCenterOverlays && radar.showCityPins {
                    savedCityPinsOverlay(in: size)
                }
            }
        }
    }

    private func drawRangeRings(
        in context: inout GraphicsContext,
        rings: RadarRangeRings,
        center: CGPoint,
        canvasSize: CGSize,
        labelAzimuthDegrees: Double
    ) {
        let isDark = scheme == .dark
        let ringColor = isDark
            ? Color.white.opacity(contrast == .increased ? 0.68 : 0.48)
            : Color(hex: 0x0D1014).opacity(contrast == .increased ? 0.56 : 0.38)
        let ringHalo = isDark
            ? Color.black.opacity(0.42)
            : Color.white.opacity(0.72)
        let labelInk = isDark
            ? Color(hex: 0xEEF3F9).opacity(contrast == .increased ? 1.0 : 0.94)
            : Color(hex: 0x0D1014).opacity(contrast == .increased ? 1.0 : 0.86)
        let labelHalo = isDark
            ? Color(hex: 0x0B111A).opacity(0.90)
            : Color.white.opacity(0.95)
        let haloOffsets: [CGPoint] = [
            CGPoint(x: -1.4, y: 0), CGPoint(x: 1.4, y: 0),
            CGPoint(x: 0, y: -1.4), CGPoint(x: 0, y: 1.4),
            CGPoint(x: -1.0, y: -1.0), CGPoint(x: 1.0, y: -1.0),
            CGPoint(x: -1.0, y: 1.0), CGPoint(x: 1.0, y: 1.0),
            CGPoint(x: -0.65, y: 0), CGPoint(x: 0.65, y: 0),
            CGPoint(x: 0, y: -0.65), CGPoint(x: 0, y: 0.65),
        ]

        let safeMinX: CGFloat = 10
        let safeMaxX: CGFloat = canvasSize.width - 10
        let safeMinY: CGFloat = 56
        let safeMaxY: CGFloat = canvasSize.height - 96

        let ringPairs: [(Double, String)] = [
            (rings.outerRadiusPt, rings.outerLabel.replacingOccurrences(of: " ", with: "\u{00A0}")),
            (rings.innerRadiusPt, rings.innerLabel.replacingOccurrences(of: " ", with: "\u{00A0}")),
        ]
        for (radius, label) in ringPairs {
            let r = CGFloat(radius)
            guard r > 14, r < max(canvasSize.width, canvasSize.height) * 1.4 else { continue }
            let circle = Path(ellipseIn: CGRect(x: center.x - r, y: center.y - r, width: r * 2, height: r * 2))
            context.stroke(circle, with: .color(ringHalo), lineWidth: contrast == .increased ? 2.1 : 1.8)
            context.stroke(
                circle,
                with: .color(ringColor),
                style: StrokeStyle(lineWidth: contrast == .increased ? 1.3 : 1.0, dash: [5, 4])
            )

            let resolvedText = context.resolve(
                Text(label)
                    .font(.system(size: 10, weight: .semibold).monospacedDigit())
                    .foregroundStyle(labelInk)
            )
            let textSize = resolvedText.measure(in: CGSize(width: 90, height: 20))
            let offset = RadarRangeRings.labelOffset(radius: radius, azimuthDegrees: labelAzimuthDegrees)
            let labelCenter = CGPoint(
                x: center.x + CGFloat(offset.dx),
                y: center.y + CGFloat(offset.dy)
            )
            let bounds = CGRect(
                x: labelCenter.x - textSize.width / 2 - 2,
                y: labelCenter.y - textSize.height / 2 - 2,
                width: textSize.width + 4,
                height: textSize.height + 4
            )
            if bounds.minX >= safeMinX && bounds.maxX <= safeMaxX
                && bounds.minY >= safeMinY && bounds.maxY <= safeMaxY
            {
                // Borderless cartographic text halo matching macOS & Android radar parity.
                let resolvedHalo = context.resolve(
                    Text(label)
                        .font(.system(size: 10, weight: .semibold).monospacedDigit())
                        .foregroundStyle(labelHalo)
                )
                for delta in haloOffsets {
                    context.draw(
                        resolvedHalo,
                        at: CGPoint(x: labelCenter.x + delta.x, y: labelCenter.y + delta.y),
                        anchor: .center
                    )
                }
                context.draw(resolvedText, at: labelCenter, anchor: .center)
            }
        }
    }

    /// Crisp monochrome surface-wind vector emanating from the city marker toward the wind's travel bearing,
    /// keeping a distinct visual voice from the accent-colored storm-motion vector.
    private func drawWindVector(
        in context: inout GraphicsContext,
        wind: WindStream,
        speedMs: Double,
        center: CGPoint,
        canvasSize: CGSize
    ) {
        guard !wind.isCalm, wind.x.isFinite, wind.y.isFinite else { return }
        let safeSpeed = speedMs.isFinite ? min(max(speedMs, 0), 55.0) : 0
        let t = (safeSpeed / 55.0).squareRoot()
        let maxLen = max(min(canvasSize.width, canvasSize.height) * 0.18, 28)
        let reach = min(24 + 18 * t, maxLen)
        let startOffset: Double = 11.5
        let start = CGPoint(x: center.x + CGFloat(wind.x * startOffset), y: center.y + CGFloat(wind.y * startOffset))
        let end = CGPoint(x: center.x + CGFloat(wind.x * (startOffset + reach)), y: center.y + CGFloat(wind.y * (startOffset + reach)))

        func barb(_ side: Double) -> CGPoint {
            let angle = atan2(wind.y, wind.x) + .pi + side * 0.48
            return CGPoint(x: end.x + CGFloat(cos(angle) * 7.5), y: end.y + CGFloat(sin(angle) * 7.5))
        }

        var arrow = Path()
        arrow.move(to: start)
        arrow.addLine(to: end)
        arrow.move(to: barb(1))
        arrow.addLine(to: end)
        arrow.move(to: barb(-1))
        arrow.addLine(to: end)

        let isDark = scheme == .dark
        let halo = isDark ? Color.black.opacity(0.78) : Color.white.opacity(0.94)
        let ink = isDark
            ? Color.white.opacity(contrast == .increased ? 1.0 : 0.94)
            : Color(hex: 0x151B24, opacity: contrast == .increased ? 1.0 : 0.92)
        context.stroke(
            arrow,
            with: .color(halo),
            style: StrokeStyle(lineWidth: contrast == .increased ? 4.3 : 3.9, lineCap: .round, lineJoin: .round)
        )
        context.stroke(
            arrow,
            with: .color(ink),
            style: StrokeStyle(lineWidth: contrast == .increased ? 2.1 : 1.85, lineCap: .round, lineJoin: .round)
        )
    }

    private func drawStormTrackVector(in context: inout GraphicsContext, track: StormTrack, center: CGPoint) {
        guard track.bearingToDegrees.isFinite else { return }
        let rad = (track.bearingToDegrees - 90.0) * .pi / 180.0
        let startOffset: CGFloat = 11
        let length: CGFloat = 44
        let startPt = CGPoint(x: center.x + CGFloat(cos(rad)) * startOffset, y: center.y + CGFloat(sin(rad)) * startOffset)
        let endPt = CGPoint(x: center.x + CGFloat(cos(rad)) * (startOffset + length), y: center.y + CGFloat(sin(rad)) * (startOffset + length))

        var shaft = Path()
        shaft.move(to: startPt)
        shaft.addLine(to: endPt)

        let halo = scheme == .dark ? Color.black.opacity(0.76) : Color.white.opacity(0.92)
        let arrowColor = IOSTheme.accent(scheme, contrast: contrast)
        context.stroke(shaft, with: .color(halo), style: StrokeStyle(lineWidth: 4.5, lineCap: .round))
        context.stroke(shaft, with: .color(arrowColor), style: StrokeStyle(lineWidth: 2.2, lineCap: .round))

        let headLen: CGFloat = 9
        for side in [-1.0, 1.0] {
            let a = rad + .pi - side * 0.48
            var wing = Path()
            wing.move(to: endPt)
            wing.addLine(to: CGPoint(x: endPt.x + CGFloat(cos(a)) * headLen, y: endPt.y + CGFloat(sin(a)) * headLen))
            context.stroke(wing, with: .color(halo), style: StrokeStyle(lineWidth: 4.3, lineCap: .round))
            context.stroke(wing, with: .color(arrowColor), style: StrokeStyle(lineWidth: 2.2, lineCap: .round))
        }
    }

    private func drawActiveCityMarker(in context: inout GraphicsContext, at center: CGPoint) {
        let isDark = scheme == .dark
        // Crisp 3-layer pin dot (drop shadow + luminous ring + accent core)
        context.fill(
            Path(ellipseIn: CGRect(x: center.x - 9, y: center.y - 8.5, width: 18, height: 18)),
            with: .color(Color.black.opacity(isDark ? 0.45 : 0.24))
        )
        context.fill(
            Path(ellipseIn: CGRect(x: center.x - 7, y: center.y - 7, width: 14, height: 14)),
            with: .color(Color.white)
        )
        context.fill(
            Path(ellipseIn: CGRect(x: center.x - 4.5, y: center.y - 4.5, width: 9, height: 9)),
            with: .color(IOSTheme.accent(scheme, contrast: contrast))
        )

        guard let cityName = store.city?.name else { return }
        let tempSuffix = store.summary?.temperature.map { " " + store.formatter.temperature($0.median) } ?? ""
        let textInk = isDark ? Color(hex: 0xF5F7FA) : Color(hex: 0x0D1014)
        let resolvedCity = context.resolve(
            Text(cityName + tempSuffix)
                .font(.system(size: 11.5, weight: .semibold).monospacedDigit())
                .foregroundStyle(textInk)
        )
        let citySize = resolvedCity.measure(in: CGSize(width: 200, height: 24))
        let pillCenter = CGPoint(x: center.x, y: center.y + 22)
        let pillRect = CGRect(
            x: pillCenter.x - citySize.width / 2 - 9,
            y: pillCenter.y - citySize.height / 2 - 4,
            width: citySize.width + 18,
            height: citySize.height + 8
        )
        let pillPath = Path(roundedRect: pillRect, cornerRadius: 9)
        let shadowRect = pillRect.offsetBy(dx: 0, dy: 1.5)
        context.fill(
            Path(roundedRect: shadowRect, cornerRadius: 9),
            with: .color(Color.black.opacity(isDark ? 0.42 : 0.16))
        )
        context.fill(
            pillPath,
            with: .color(isDark ? Color(hex: 0x0F151F, opacity: 0.94) : Color.white.opacity(0.96))
        )
        context.stroke(
            pillPath,
            with: .color(
                contrast == .increased
                    ? (isDark ? Color.white.opacity(0.52) : Color(hex: 0x0D1014).opacity(0.46))
                    : (isDark ? Color.white.opacity(0.28) : Color(hex: 0x0D1014).opacity(0.22))
            ),
            lineWidth: contrast == .increased ? 1.2 : 0.85
        )
        context.draw(resolvedCity, at: pillCenter, anchor: .center)
    }

    @ViewBuilder
    private func savedCityPinsOverlay(in canvasSize: CGSize) -> some View {
        let isDark = scheme == .dark
        let textInk = isDark ? Color(hex: 0xF1F4F8) : Color(hex: 0x0D1014)
        let pillBg = isDark ? Color(hex: 0x101620, opacity: 0.90) : Color.white.opacity(0.94)
        let pillStroke = contrast == .increased
            ? (isDark ? Color.white.opacity(0.46) : Color(hex: 0x0D1014).opacity(0.40))
            : (isDark ? Color.white.opacity(0.22) : Color(hex: 0x0D1014).opacity(0.18))
        let candidates = radar.cityPins.filter { !$0.isSelected }.map { pin in
            RadarCityPinCandidate(
                id: pin.id,
                point: WorldPoint(latitude: pin.latitude, longitude: pin.longitude),
                payload: pin
            )
        }
        let bottomClearance: Double = dynamicTypeSize.isAccessibilitySize ? 196 : 158
        let placed = radar.camera.placeCityPins(
            candidates,
            activeLocation: radar.cityPoint,
            viewportWidth: Double(canvasSize.width),
            viewportHeight: Double(canvasSize.height),
            tileSize: Double(RadarTimeline.tileSize),
            edgeInsetX: 74,
            topInset: 112,
            bottomInset: bottomClearance
        )

        ZStack(alignment: .topLeading) {
            ForEach(placed, id: \.id) { pin in
                let pillText = "\(pin.payload.name) \(pin.payload.temperatureText)"
                Button {
                    store.selectCity(id: pin.payload.id)
                } label: {
                    Text(pillText)
                        .font(.system(size: 11, weight: .semibold).monospacedDigit())
                        .foregroundStyle(textInk)
                        .lineLimit(1)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 4)
                        .background(
                            RoundedRectangle(cornerRadius: 8.5, style: .continuous)
                                .fill(pillBg)
                                .shadow(color: Color.black.opacity(isDark ? 0.36 : 0.14), radius: 2, y: 1)
                        )
                        .overlay(
                            RoundedRectangle(cornerRadius: 8.5, style: .continuous)
                                .strokeBorder(pillStroke, lineWidth: contrast == .increased ? 1.1 : 0.8)
                        )
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .position(x: CGFloat(pin.x), y: CGFloat(pin.y))
                .accessibilityLabel("Switch radar to \(pin.payload.name), \(pin.payload.temperatureText)")
            }
        }
        .environment(\.layoutDirection, .leftToRight)
        .frame(width: canvasSize.width, height: canvasSize.height)
    }

    private var radarAccessibilitySummary: String {
        var parts = ["Precipitation radar map centered on \(store.city?.name ?? "selected city")"]
        if let frame = radar.currentFrame {
            parts.append("\(frame.isForecast ? "forecast" : "observed") frame at \(store.timeLabels.time(frame.time))")
        }
        if let track = radar.stormTrack {
            parts.append("storm moving \(track.compassDirection) at \(store.formatter.detailed(track.speedMs, metric: .wind))")
        }
        if let wind = store.surfaceWind {
            let speed = store.formatter.detailed(wind.speedMs, metric: .wind)
            let compass = WindStream.compassPoint(wind.directionDegrees)
            parts.append("surface wind \(speed) from \(compass)")
        }
        if radar.hasFailed {
            parts.append(radar.isServerBusy && !store.isOffline ? "radar server busy" : "radar temporarily unavailable")
        }
        return parts.joined(separator: ", ")
    }

    private func drawLiveTiles(in context: inout GraphicsContext, size: CGSize) {
        let mapTiles = radar.visibleMapTiles(in: size)
        let matrix = scheme == .dark ? Self.darkMapMatrix : Self.lightMapMatrix
        context.drawLayer { layer in
            layer.addFilter(.colorMatrix(matrix))
            for tile in mapTiles {
                let url = MapTiles.url(for: tile.id)
                if let cg = radar.cachedImage(for: url) {
                    let rect = CGRect(x: tile.left, y: tile.top, width: tile.size, height: tile.size)
                    layer.draw(Image(decorative: cg, scale: 1).interpolation(.high), in: rect)
                }
            }
        }
        if scheme == .dark {
            // Subtle cool slate veil harmonizing OSM tiles with OLED chrome
            context.fill(Path(CGRect(origin: .zero, size: size)), with: .color(Color(hex: 0x0A1424, opacity: 0.14)))
        }

        if radar.timeline != nil {
            context.opacity = 0.78
            for tile in radar.visibleRadarTiles(in: size) {
                if let cg = radar.displayedRadarImage(for: tile.id) {
                    let rect = CGRect(x: tile.left, y: tile.top, width: tile.size, height: tile.size)
                    context.draw(Image(decorative: cg, scale: 1), in: rect)
                }
            }
            context.opacity = 1.0
        }
    }

    /// Crisp desaturated Light-mode & deep cool-slate Dark-mode basemap matrix matching Skysplit cross-platform radar.
    private static func buildMapMatrix(_ scheme: ColorScheme) -> ColorMatrix {
        let isDark = scheme == .dark
        let saturation: Float = isDark ? 0 : 0.30
        let scale: Float = isDark ? -0.80 : 0.85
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
        (matrix.b1, matrix.b2, matrix.b3, matrix.b4, matrix.b5) = (blue[0], blue[1], blue[2], 0, offset + (isDark ? 8 / 255 : 0))
        (matrix.a1, matrix.a2, matrix.a3, matrix.a4, matrix.a5) = (0, 0, 0, 1, 0)
        return matrix
    }

    private func drawDemoMapAndRadar(in context: inout GraphicsContext, size: CGSize, cityCenter: CGPoint) {
        let zoomScale = CGFloat(pow(2.0, radar.camera.zoom - RadarCamera.defaultZoom))
        let isDark = scheme == .dark

        // 1. Stylized subtle land/terrain contours & river basin
        let landTone = isDark ? Color(hex: 0x111A28) : Color(hex: 0xF4F7FB)
        let waterTone = isDark ? Color(hex: 0x0E233B, opacity: 0.90) : Color(hex: 0xC4DCF2, opacity: 0.90)
        let terrainStroke = isDark ? Color.white.opacity(0.065) : Color(hex: 0x162233).opacity(0.075)

        var plateau = Path()
        plateau.move(to: CGPoint(x: -40, y: size.height * 0.12))
        plateau.addCurve(
            to: CGPoint(x: size.width + 40, y: size.height * 0.24),
            control1: CGPoint(x: size.width * 0.32, y: size.height * 0.04),
            control2: CGPoint(x: size.width * 0.72, y: size.height * 0.30)
        )
        plateau.addLine(to: CGPoint(x: size.width + 40, y: size.height + 40))
        plateau.addLine(to: CGPoint(x: -40, y: size.height + 40))
        plateau.closeSubpath()
        context.fill(plateau, with: .color(landTone))

        var river = Path()
        river.move(to: CGPoint(x: cityCenter.x - 280 * zoomScale, y: cityCenter.y + 130 * zoomScale))
        river.addCurve(
            to: CGPoint(x: cityCenter.x + 310 * zoomScale, y: cityCenter.y - 60 * zoomScale),
            control1: CGPoint(x: cityCenter.x - 60 * zoomScale, y: cityCenter.y + 145 * zoomScale),
            control2: CGPoint(x: cityCenter.x + 120 * zoomScale, y: cityCenter.y + 40 * zoomScale)
        )
        context.stroke(river, with: .color(waterTone), style: StrokeStyle(lineWidth: max(5 * zoomScale, 3), lineCap: .round))

        for i in 1...3 {
            let offset = CGFloat(i) * 34 * zoomScale
            var ridge = Path()
            ridge.move(to: CGPoint(x: cityCenter.x - 260 * zoomScale, y: cityCenter.y - 65 * zoomScale - offset * 0.5))
            ridge.addQuadCurve(
                to: CGPoint(x: cityCenter.x + 190 * zoomScale, y: cityCenter.y - 210 * zoomScale + offset * 0.4),
                control: CGPoint(x: cityCenter.x - 40 * zoomScale, y: cityCenter.y - 165 * zoomScale - offset * 0.3)
            )
            context.stroke(ridge, with: .color(terrainStroke), lineWidth: 0.9)
        }

        // 2. Stylized orbital ring road + radial arterial roads anchored on the city
        let majorRoadColor = isDark ? Color.white.opacity(0.115) : Color(hex: 0x162233).opacity(0.145)
        let minorRoadColor = isDark ? Color.white.opacity(0.055) : Color(hex: 0x162233).opacity(0.075)

        let ringRadius = 32 * zoomScale
        if ringRadius > 8 && ringRadius < max(size.width, size.height) {
            let ringRect = CGRect(x: cityCenter.x - ringRadius, y: cityCenter.y - ringRadius, width: ringRadius * 2, height: ringRadius * 2)
            context.stroke(Path(ellipseIn: ringRect), with: .color(majorRoadColor), lineWidth: 1.25)
        }

        let roadBearings: [(angleDeg: Double, curve: CGFloat)] = [
            (-82, 18), (-28, -22), (16, 15), (72, -16), (138, 20), (198, -14),
        ]
        for bearing in roadBearings {
            let rad = bearing.angleDeg * .pi / 180.0
            let dist = max(size.width, size.height) * 0.72
            let midX = cityCenter.x + CGFloat(cos(rad)) * dist * 0.48 + bearing.curve * zoomScale
            let midY = cityCenter.y + CGFloat(sin(rad)) * dist * 0.48 - bearing.curve * 0.6 * zoomScale
            let endX = cityCenter.x + CGFloat(cos(rad)) * dist
            let endY = cityCenter.y + CGFloat(sin(rad)) * dist
            var road = Path()
            road.move(to: cityCenter)
            road.addQuadCurve(to: CGPoint(x: endX, y: endY), control: CGPoint(x: midX, y: midY))
            context.stroke(road, with: .color(majorRoadColor), style: StrokeStyle(lineWidth: 1.15, lineCap: .round))
        }

        var crossLink = Path()
        crossLink.move(to: CGPoint(x: cityCenter.x - 190 * zoomScale, y: cityCenter.y - 95 * zoomScale))
        crossLink.addQuadCurve(
            to: CGPoint(x: cityCenter.x + 210 * zoomScale, y: cityCenter.y + 115 * zoomScale),
            control: CGPoint(x: cityCenter.x + 25 * zoomScale, y: cityCenter.y + 60 * zoomScale)
        )
        context.stroke(crossLink, with: .color(minorRoadColor), lineWidth: 0.9)

        // 3. Soft layered radial precipitation cells moving SW → NE (omitted when radar timeline is unavailable/offline)
        if radar.timeline != nil {
            let progress = CGFloat(radar.frameIndex - 6) * 14 * zoomScale
            let bandOrigin = CGPoint(
                x: cityCenter.x - 24 * zoomScale + progress * 0.92,
                y: cityCenter.y + 18 * zoomScale - progress * 0.48
            )

            struct RainCell {
                let dx: CGFloat
                let dy: CGFloat
                let radius: CGFloat
                let inner: Color
                let mid: Color
            }

            let lightStratiform = Color(hex: 0x88DDEE)
            let moderateBlue = Color(hex: 0x0077AA)
            let convectiveAmber = Color(hex: 0xFFAA00)
            let heavyRed = Color(hex: 0xC10000)

            let cells: [RainCell] = [
                RainCell(dx: -72, dy: 44, radius: 138, inner: lightStratiform.opacity(0.36), mid: lightStratiform.opacity(0.16)),
                RainCell(dx: -10, dy: 8, radius: 156, inner: lightStratiform.opacity(0.38), mid: lightStratiform.opacity(0.18)),
                RainCell(dx: 68, dy: -36, radius: 128, inner: lightStratiform.opacity(0.34), mid: lightStratiform.opacity(0.14)),
                RainCell(dx: 122, dy: -68, radius: 96, inner: lightStratiform.opacity(0.28), mid: lightStratiform.opacity(0.10)),
                RainCell(dx: -44, dy: 26, radius: 82, inner: moderateBlue.opacity(0.46), mid: moderateBlue.opacity(0.20)),
                RainCell(dx: 14, dy: -6, radius: 92, inner: moderateBlue.opacity(0.50), mid: moderateBlue.opacity(0.22)),
                RainCell(dx: 76, dy: -42, radius: 68, inner: moderateBlue.opacity(0.42), mid: moderateBlue.opacity(0.16)),
                RainCell(dx: -24, dy: 14, radius: 42, inner: convectiveAmber.opacity(0.68), mid: convectiveAmber.opacity(0.24)),
                RainCell(dx: 26, dy: -14, radius: 36, inner: convectiveAmber.opacity(0.62), mid: convectiveAmber.opacity(0.20)),
                RainCell(dx: -18, dy: 11, radius: 19, inner: heavyRed.opacity(0.76), mid: heavyRed.opacity(0.22)),
            ]

            context.drawLayer { radarLayer in
                for cell in cells {
                    let c = CGPoint(x: bandOrigin.x + cell.dx * zoomScale, y: bandOrigin.y + cell.dy * zoomScale)
                    let r = max(cell.radius * zoomScale, 8)
                    let rect = CGRect(x: c.x - r, y: c.y - r, width: r * 2, height: r * 2)
                    let gradient = Gradient(stops: [
                        .init(color: cell.inner, location: 0.0),
                        .init(color: cell.mid, location: 0.55),
                        .init(color: cell.mid.opacity(0.0), location: 1.0),
                    ])
                    radarLayer.fill(
                        Path(ellipseIn: rect),
                        with: .radialGradient(gradient, center: c, startRadius: 0, endRadius: r)
                    )
                }
            }
        }

        // 4. Haloed regional town reference labels (legible over both basemap and rain bands in Light & Dark modes)
        let regionalLabels: [(name: String, dx: CGFloat, dy: CGFloat)] = store.city?.id == 3117735
            ? [
                ("Segovia", -96, -118),
                ("Guadalajara", 142, -52),
                ("Toledo", -68, 134),
                ("Ávila", -158, -32),
                ("Aranjuez", 34, 128),
            ]
            : [
                ("N Sector", -16, -124),
                ("E Ridge", 128, -28),
                ("S Valley", -38, 122),
                ("W Basin", -144, 18),
            ]

        let townInk = isDark ? Color(hex: 0xE7EDF6).opacity(0.92) : Color(hex: 0x16202E).opacity(0.90)
        let townHalo = isDark ? Color(hex: 0x0B111A).opacity(0.88) : Color.white.opacity(0.90)
        let haloOffsets: [CGPoint] = [
            CGPoint(x: -1.0, y: 0), CGPoint(x: 1.0, y: 0),
            CGPoint(x: 0, y: -1.0), CGPoint(x: 0, y: 1.0),
            CGPoint(x: -0.75, y: -0.75), CGPoint(x: 0.75, y: 0.75),
        ]

        for ref in regionalLabels {
            let pt = CGPoint(x: cityCenter.x + ref.dx * zoomScale, y: cityCenter.y + ref.dy * zoomScale)
            guard pt.x > 34 && pt.x < size.width - 34 && pt.y > 76 && pt.y < size.height - 108 else { continue }

            context.fill(
                Path(ellipseIn: CGRect(x: pt.x - 3.2, y: pt.y - 3.2, width: 6.4, height: 6.4)),
                with: .color(townHalo)
            )
            context.fill(
                Path(ellipseIn: CGRect(x: pt.x - 2.0, y: pt.y - 2.0, width: 4.0, height: 4.0)),
                with: .color(townInk)
            )

            let labelPos = CGPoint(x: pt.x, y: pt.y - 10)
            let haloText = context.resolve(
                Text(ref.name)
                    .font(.system(size: 10.5, weight: .semibold))
                    .foregroundStyle(townHalo)
            )
            for delta in haloOffsets {
                context.draw(haloText, at: CGPoint(x: labelPos.x + delta.x, y: labelPos.y + delta.y), anchor: .center)
            }
            let mainText = context.resolve(
                Text(ref.name)
                    .font(.system(size: 10.5, weight: .semibold))
                    .foregroundStyle(townInk)
            )
            context.draw(mainText, at: labelPos, anchor: .center)
        }
    }

    // MARK: - Unified Frosted Map HUD & Floating Controls

    private var overlayControls: some View {
        let _ = radar.tileRevision
        let strokeWidth: CGFloat = contrast == .increased ? 1.25 : 0.75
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

        return Group {
            if !showMapControls && hasFailed {
                VStack {
                    Spacer(minLength: 0)
                    emptyErrorRadarCard(strokeWidth: strokeWidth)
                        .padding(.horizontal, isRegularWidth ? 24 : 20)
                    Spacer(minLength: 0)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                VStack(spacing: 0) {
                    if showMapControls {
                        HStack(alignment: .top, spacing: 10) {
                            unifiedTopLeftHUD(strokeWidth: strokeWidth)

                            Spacer(minLength: 0)

                            // Zoom & recenter controls (44pt minimum HIG hit targets with matched frosted hairline chrome)
                            VStack(spacing: 8) {
                                Button { radar.recenter() } label: {
                                    Image(systemName: "location.fill")
                                        .font(.footnote.weight(.semibold))
                                        .foregroundStyle(.primary)
                                        .frame(width: 44, height: 44)
                                        .background(.regularMaterial, in: Circle())
                                        .background(hudTintFill, in: Circle())
                                        .overlay(Circle().strokeBorder(hudStroke, lineWidth: strokeWidth))
                                        .shadow(color: hudShadow, radius: 5, y: 1.5)
                                        .contentShape(Circle())
                                }
                                .buttonStyle(.plain)
                                .accessibilityLabel("Recenter radar on \(store.city?.name ?? "city")")

                                VStack(spacing: 0) {
                                    Button { radar.zoomStep(1) } label: {
                                        Image(systemName: "plus")
                                            .font(.footnote.weight(.semibold))
                                            .foregroundStyle(radar.canZoomIn ? Color.primary : Color.secondary.opacity(0.45))
                                            .frame(width: 44, height: 44)
                                            .contentShape(Rectangle())
                                    }
                                    .buttonStyle(.plain)
                                    .disabled(!radar.canZoomIn)
                                    .accessibilityLabel("Zoom in radar")

                                    Rectangle()
                                        .fill(hudDivider)
                                        .frame(width: 26, height: IOSTheme.hairlineWidth(contrast))

                                    Button { radar.zoomStep(-1) } label: {
                                        Image(systemName: "minus")
                                            .font(.footnote.weight(.semibold))
                                            .foregroundStyle(radar.canZoomOut ? Color.primary : Color.secondary.opacity(0.45))
                                            .frame(width: 44, height: 44)
                                            .contentShape(Rectangle())
                                    }
                                    .buttonStyle(.plain)
                                    .disabled(!radar.canZoomOut)
                                    .accessibilityLabel("Zoom out radar")
                                }
                                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                                .background(hudTintFill, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                                        .strokeBorder(hudStroke, lineWidth: strokeWidth)
                                )
                                .shadow(color: hudShadow, radius: 5, y: 1.5)
                            }
                            .dynamicTypeSize(...DynamicTypeSize.xxLarge)
                            .layoutPriority(1)
                        }
                        .padding(.horizontal, isRegularWidth ? 18 : 14)
                        .padding(.top, 12)
                    }

                    Spacer(minLength: 8)

                    VStack(spacing: 8) {
                        statusBannerIfNeeded(strokeWidth: strokeWidth)
                            .padding(.horizontal, isRegularWidth ? 18 : 14)

                        if (showWindBadge && store.surfaceWind != nil) || showAttribution {
                            ViewThatFits(in: .horizontal) {
                                HStack(alignment: .bottom, spacing: 8) {
                                    if showWindBadge, let wind = store.surfaceWind {
                                        surfaceWindPill(wind: wind, strokeWidth: strokeWidth)
                                    }
                                    Spacer(minLength: 8)
                                    if showAttribution {
                                        radarAttributionVeil
                                    }
                                }

                                VStack(alignment: .trailing, spacing: 6) {
                                    if showWindBadge, let wind = store.surfaceWind {
                                        HStack {
                                            surfaceWindPill(wind: wind, strokeWidth: strokeWidth)
                                            Spacer(minLength: 0)
                                        }
                                    }
                                    if showAttribution {
                                        radarAttributionVeil
                                    }
                                }
                            }
                            .padding(.horizontal, isRegularWidth ? 18 : 14)
                        }
                    }
                    .padding(.bottom, 8)

                    if hasTimeline {
                        playbackHUD(strokeWidth: strokeWidth)
                            .frame(maxWidth: isRegularWidth ? 620 : .infinity)
                            .padding(.horizontal, isRegularWidth ? 20 : 12)
                            .padding(.bottom, isRegularWidth ? 16 : 10)
                    }
                }
            }
        }
        // Keep floating cartographic HUDs scaled for legibility without crowding map rings,
        // city pins, zoom controls, or playback numerals at AX3–AX5.
        .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
    }

    /// Calm, borderless map-matched frosted attribution veil matching macOS & Android parity
    /// (zero hard pill border or drop shadow; suppressed whenever zero basemap tiles are rendered).
    private var radarAttributionVeil: some View {
        let isDark = scheme == .dark
        let increased = contrast == .increased
        let shape = RoundedRectangle(cornerRadius: 6, style: .continuous)

        let textTint: Color = if increased {
            isDark ? Color.white.opacity(0.94) : Color(hex: 0x11151C, opacity: 0.94)
        } else {
            isDark ? Color(hex: 0xE6EBF2, opacity: 0.84) : Color(hex: 0x1B2028, opacity: 0.78)
        }

        let veilTint: Color = if reduceTransparency {
            isDark ? Color(hex: 0x0D141F, opacity: 0.88) : Color(hex: 0xEBF0F6, opacity: 0.90)
        } else {
            isDark ? Color(hex: 0x0E1521, opacity: 0.62) : Color(hex: 0xEDF1F6, opacity: 0.68)
        }

        return Text("© OpenStreetMap · RainViewer")
            .font(.system(size: 10, weight: increased ? .medium : .regular))
            .foregroundStyle(textTint)
            .lineLimit(1)
            .fixedSize(horizontal: true, vertical: false)
            .padding(.horizontal, 7)
            .padding(.vertical, 3.5)
            .background {
                if reduceTransparency {
                    shape.fill(veilTint)
                } else {
                    ZStack {
                        shape.fill(.ultraThinMaterial)
                        shape.fill(veilTint)
                    }
                }
            }
            .accessibilityLabel("Map data OpenStreetMap, radar data RainViewer")
    }

    private func failureTitle(otherwise other: String) -> String {
        store.isOffline ? "Radar unavailable offline" : radar.isServerBusy ? "Radar server busy" : other
    }

    /// Serene centered offline/error state rendered when zero basemap tiles and no radar timeline are available.
    private func emptyErrorRadarCard(strokeWidth: CGFloat) -> some View {
        let shape = RoundedRectangle(cornerRadius: 16, style: .continuous)
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        return VStack(spacing: 10) {
            Image(systemName: store.isOffline ? "wifi.slash" : "icloud.slash")
                .font(.system(size: 24, weight: .light))
                .foregroundStyle(IOSTheme.warning(scheme, contrast: contrast))
                .accessibilityHidden(true)

            VStack(spacing: 4) {
                Text(failureTitle(otherwise: "Couldn't load radar"))
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.primary)
                    .multilineTextAlignment(.center)
                Text(radar.isServerBusy && !store.isOffline ? "Try again later." : "Check your connection and try again.")
                    .font(.footnote)
                    .foregroundStyle(secondaryInk)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .accessibilityElement(children: .combine)

            Button {
                radar.reload()
            } label: {
                Label("Try Again", systemImage: "arrow.clockwise")
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(IOSTheme.accent(scheme, contrast: contrast))
                    .padding(.horizontal, 14)
                    .frame(minHeight: 44)
                    .background(
                        Capsule().fill(IOSTheme.subtleFill(scheme, contrast: contrast))
                    )
                    .overlay(
                        Capsule().strokeBorder(
                            contrast == .increased ? hudStroke : hudDivider,
                            lineWidth: contrast == .increased ? 1.1 : 0.75
                        )
                    )
                    .contentShape(Capsule())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Retry loading radar")
        }
        .padding(.horizontal, 22)
        .padding(.vertical, 18)
        .frame(maxWidth: 300)
        .background(.regularMaterial, in: shape)
        .background(hudTintFill, in: shape)
        .overlay(shape.strokeBorder(hudStroke, lineWidth: strokeWidth))
        .shadow(color: hudShadow, radius: 10, y: 3)
    }

    /// ONE calm frosted hairline-divided HUD capsule combining the calibrated intensity scale and storm track readout.
    private func unifiedTopLeftHUD(strokeWidth: CGFloat) -> some View {
        let shape = RoundedRectangle(cornerRadius: 12, style: .continuous)
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let rateUnit = store.precipitationUnit.rateSymbol
        let scaleTicks = RadarIntensityScale.stops
            .map { $0.rateLabel(for: store.precipitationUnit) }
            .joined(separator: " · ")
        let tickSize = min(max(scaledTickFontSize, 10), 12.0)
        let barWidth: CGFloat = dynamicTypeSize.isAccessibilitySize ? 64 : 76

        return Grid(alignment: .leading, horizontalSpacing: 0, verticalSpacing: 0) {
            GridRow {
                VStack(alignment: .leading, spacing: 3.5) {
                    HStack(spacing: 6) {
                        Text("Light")
                            .font(.caption2.weight(.semibold))
                            .foregroundStyle(.primary.opacity(contrast == .increased ? 1.0 : 0.90))
                            .lineLimit(1)
                            .fixedSize(horizontal: true, vertical: false)
                        HStack(spacing: 0) {
                            ForEach(RadarIntensityScale.bands, id: \.self) { band in
                                Rectangle().fill(Color(hex: band))
                            }
                        }
                        .frame(width: barWidth, height: 5.5)
                        .clipShape(Capsule())
                        .overlay(
                            Capsule().strokeBorder(
                                contrast == .increased ? hudStroke : Color.primary.opacity(0.12),
                                lineWidth: contrast == .increased ? 0.75 : 0.5
                            )
                        )
                        Text("Storm")
                            .font(.caption2.weight(.semibold))
                            .foregroundStyle(.primary.opacity(contrast == .increased ? 1.0 : 0.90))
                            .lineLimit(1)
                            .fixedSize(horizontal: true, vertical: false)
                    }

                    HStack(spacing: 3) {
                        ForEach(Array(RadarIntensityScale.stops.enumerated()), id: \.offset) { idx, stop in
                            if idx > 0 {
                                Text("·")
                                    .font(.system(size: tickSize, weight: .medium))
                                    .foregroundStyle(secondaryInk)
                                    .accessibilityHidden(true)
                            }
                            Text(stop.rateLabel(for: store.precipitationUnit))
                                .font(.system(size: tickSize, weight: .medium).monospacedDigit())
                                .foregroundStyle(secondaryInk)
                        }
                        Text(rateUnit)
                            .font(.system(size: tickSize, weight: .semibold).monospacedDigit())
                            .foregroundStyle(contrast == .increased ? Color.primary : secondaryInk)
                            .padding(.leading, 1)
                    }
                    .lineLimit(1)
                    .minimumScaleFactor(0.78)
                    .fixedSize(horizontal: true, vertical: false)
                }
                .padding(.horizontal, 11)
                .padding(.vertical, 7)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("Rain intensity legend, light to storm, \(scaleTicks) \(store.precipitationUnit.spokenRateName)")
            }

            if let track = radar.stormTrack {
                let speed = store.formatter.detailed(track.speedMs, metric: .wind).nonBreakingWeatherUnits
                GridRow {
                    Rectangle()
                        .fill(hudDivider)
                        .frame(height: IOSTheme.hairlineWidth(contrast))
                        .gridCellUnsizedAxes(.horizontal)
                }

                GridRow {
                    HStack(alignment: .center, spacing: 5) {
                        Image(systemName: "arrow.up")
                            .font(.system(size: 10.5, weight: .bold))
                            .foregroundStyle(IOSTheme.accent(scheme, contrast: contrast))
                            .rotationEffect(.degrees(track.bearingToDegrees.isFinite ? track.bearingToDegrees : 45))
                            .environment(\.layoutDirection, .leftToRight) // North-east is to the right in every language.
                            .accessibilityHidden(true)
                        Text("Moving \(track.compassDirection) · \(speed)")
                            .font(.caption2.weight(.semibold))
                            .monospacedDigit()
                            .foregroundStyle(.primary.opacity(contrast == .increased ? 1.0 : 0.92))
                            .lineLimit(1)
                            .minimumScaleFactor(0.84)
                    }
                    .padding(.horizontal, 11)
                    .padding(.vertical, 7)
                    .accessibilityElement(children: .combine)
                    .accessibilityLabel("Storm moving \(track.compassDirection) at \(speed)")
                }
            }
        }
        .fixedSize(horizontal: false, vertical: true)
        .background(.regularMaterial, in: shape)
        .background(hudTintFill, in: shape)
        .overlay(shape.strokeBorder(hudStroke, lineWidth: strokeWidth))
        .shadow(color: hudShadow, radius: 6, y: 2)
    }

    /// Calm frosted surface-wind readout matching macOS & Android parity without cluttering the top-left HUD or right controls.
    private func surfaceWindPill(
        wind: (speedMs: Double, directionDegrees: Double),
        strokeWidth: CGFloat
    ) -> some View {
        let speed = store.formatter.detailed(wind.speedMs, metric: .wind).nonBreakingWeatherUnits
        let compass = WindStream.compassPoint(wind.directionDegrees)
        return HStack(spacing: 5.5) {
            // Meteorological convention: direction is where wind comes from, arrow points where wind goes.
            Image(systemName: "location.north.fill")
                .font(.system(size: 10, weight: .bold))
                .foregroundStyle(contrast == .increased ? Color.primary : Color.primary.opacity(0.78))
                .rotationEffect(.degrees(wind.directionDegrees.isFinite ? wind.directionDegrees + 180 : 0))
                .environment(\.layoutDirection, .leftToRight) // North-east is to the right in every language.
                .accessibilityHidden(true)
            Text("\(speed) \(compass)")
                .font(.caption2.weight(.semibold))
                .monospacedDigit()
                .foregroundStyle(.primary.opacity(contrast == .increased ? 1.0 : 0.92))
                .lineLimit(1)
                .fixedSize(horizontal: true, vertical: false)
        }
        .padding(.horizontal, 11)
        .padding(.vertical, 6.5)
        .background(.regularMaterial, in: Capsule())
        .background(hudTintFill, in: Capsule())
        .overlay(Capsule().strokeBorder(hudStroke, lineWidth: strokeWidth))
        .shadow(color: hudShadow, radius: 5, y: 1.5)
        .accessibilityElement(children: .combine)
        .accessibilityLabel("Surface wind \(speed) from \(compass)")
    }

    @ViewBuilder
    private func statusBannerIfNeeded(strokeWidth: CGFloat) -> some View {
        let bannerShape = RoundedRectangle(cornerRadius: 14, style: .continuous)
        if radar.isLoading && radar.timeline == nil {
            HStack(spacing: 8) {
                ProgressView().controlSize(.small)
                Text("Loading radar…")
                    .font(.caption.weight(.medium))
                    .lineLimit(1)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 9)
            .background(.regularMaterial, in: Capsule())
            .background(hudTintFill, in: Capsule())
            .overlay(Capsule().strokeBorder(hudStroke, lineWidth: strokeWidth))
            .shadow(color: hudShadow, radius: 4, y: 1.5)
        } else if radar.hasFailed {
            HStack(spacing: 10) {
                Image(systemName: store.isOffline ? "wifi.slash" : "exclamationmark.triangle.fill")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(IOSTheme.warning(scheme, contrast: contrast))
                    .accessibilityHidden(true)
                Text(failureTitle(otherwise: "Radar temporarily unavailable"))
                    .font(.caption.weight(.medium))
                    .foregroundStyle(.primary)
                    .fixedSize(horizontal: false, vertical: true)
                Rectangle()
                    .fill(hudDivider)
                    .frame(width: 0.5, height: 18)
                    .accessibilityHidden(true)
                Button {
                    radar.reload()
                } label: {
                    Text("Retry")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(IOSTheme.accent(scheme, contrast: contrast))
                        .lineLimit(1)
                        .fixedSize(horizontal: true, vertical: false)
                        .padding(.horizontal, 4)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Retry loading radar")
            }
            .padding(.leading, 14)
            .padding(.trailing, 8)
            .background(.regularMaterial, in: bannerShape)
            .background(hudTintFill, in: bannerShape)
            .overlay(bannerShape.strokeBorder(hudStroke, lineWidth: strokeWidth))
            .shadow(color: hudShadow, radius: 4, y: 1.5)
        } else if radar.isTimelineStale && !radar.isLoading {
            HStack(spacing: 10) {
                Image(systemName: "clock.arrow.circlepath")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(IOSTheme.warning(scheme, contrast: contrast))
                    .accessibilityHidden(true)
                Text("Radar frames outdated")
                    .font(.caption.weight(.medium))
                    .foregroundStyle(.primary)
                    .fixedSize(horizontal: false, vertical: true)
                Rectangle()
                    .fill(hudDivider)
                    .frame(width: 0.5, height: 18)
                    .accessibilityHidden(true)
                Button {
                    radar.reload()
                } label: {
                    Text("Refresh")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(IOSTheme.accent(scheme, contrast: contrast))
                        .lineLimit(1)
                        .fixedSize(horizontal: true, vertical: false)
                        .padding(.horizontal, 4)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Refresh radar frames")
            }
            .padding(.leading, 14)
            .padding(.trailing, 8)
            .background(.regularMaterial, in: bannerShape)
            .background(hudTintFill, in: bannerShape)
            .overlay(bannerShape.strokeBorder(hudStroke, lineWidth: strokeWidth))
            .shadow(color: hudShadow, radius: 4, y: 1.5)
        }
    }

    // MARK: - Bottom Precision Instrument Timeline HUD

    private func playbackHUD(strokeWidth: CGFloat) -> some View {
        let frames = radar.timeline?.frames ?? []
        let frame = radar.currentFrame
        let isLatestObserved = radar.timeline.map {
            frame?.isForecast == false && radar.frameIndex == $0.latestPastIndex
        } ?? false
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let buttonFill = scheme == .dark ? Color.white.opacity(0.10) : Color.black.opacity(0.055)
        let shape = RoundedRectangle(cornerRadius: 16, style: .continuous)

        let playButton = Button {
            radar.togglePlayback()
        } label: {
            Image(systemName: radar.isPlaying ? "pause.fill" : "play.fill")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(.primary)
                .frame(width: 44, height: 44)
                .background(Circle().fill(buttonFill))
                .overlay(Circle().strokeBorder(hudDivider, lineWidth: contrast == .increased ? 1.0 : 0.75))
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .disabled(frames.count < 2)
        .opacity(frames.count < 2 ? 0.45 : 1.0)
        .accessibilityLabel(radar.isPlaying ? "Pause radar animation" : "Play radar animation")

        let speedButton = Button {
            radar.cycleSpeed()
        } label: {
            Text("\(radar.speed)×")
                .font(.footnote.weight(.semibold))
                .monospacedDigit()
                .lineLimit(1)
                .minimumScaleFactor(0.8)
                .fixedSize(horizontal: true, vertical: false)
                .foregroundStyle(.primary)
                .padding(.horizontal, 6)
                .frame(minWidth: 44, minHeight: 44)
                .background(Capsule().fill(buttonFill))
                .overlay(Capsule().strokeBorder(hudDivider, lineWidth: contrast == .increased ? 1.0 : 0.75))
                .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .disabled(frames.count < 2)
        .opacity(frames.count < 2 ? 0.45 : 1.0)
        .accessibilityLabel("Playback speed \(radar.speed)x")
        .accessibilityHint("Double-tap to toggle 1x or 2x playback speed.")

        let timelineMeta = Group {
            if let frame {
                let statusColor: Color = if frame.isForecast {
                    IOSTheme.warning(scheme, contrast: contrast)
                } else if isLatestObserved {
                    IOSTheme.color(for: .high, scheme: scheme)
                } else {
                    secondaryInk
                }
                let timeText = store.timeLabels.time(frame.time).nonBreakingWeatherUnits
                let timePart = HStack(spacing: 6) {
                    Circle()
                        .fill(statusColor)
                        .frame(width: 6, height: 6)
                        .accessibilityHidden(true)
                    Text(timeText)
                        .font(.footnote.weight(.semibold))
                        .monospacedDigit()
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                        .fixedSize(horizontal: true, vertical: false)
                }
                let stateLabel = Text(frame.isForecast ? "Forecast" : "Observed")
                    .font(.caption.weight(.medium))
                    .foregroundStyle(frame.isForecast ? IOSTheme.warning(scheme, contrast: contrast) : secondaryInk)
                    .lineLimit(1)
                    .fixedSize(horizontal: true, vertical: false)

                ViewThatFits(in: .horizontal) {
                    HStack(alignment: .firstTextBaseline, spacing: 6) {
                        timePart
                        stateLabel
                    }

                    VStack(alignment: .leading, spacing: 1) {
                        timePart
                        stateLabel
                            .padding(.leading, 12)
                    }
                }
            } else {
                Text(radar.isLoading ? "Loading…" : (radar.hasFailed ? (store.isOffline ? "Offline" : "Unavailable") : "Radar"))
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(secondaryInk)
                    .lineLimit(1)
            }
        }

        let scrubber = RadarInstrumentScrubber(
            timeline: radar.timeline,
            frameIndex: radar.frameIndex,
            timeLabels: store.timeLabels,
            onSelectFrame: { radar.selectFrame($0) }
        )

        return Group {
            if dynamicTypeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 5) {
                    HStack(alignment: .center, spacing: 10) {
                        playButton
                        timelineMeta
                        Spacer(minLength: 4)
                        speedButton
                    }
                    if frames.count > 1 {
                        scrubber
                    }
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 10)
            } else {
                VStack(alignment: .leading, spacing: 4) {
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        timelineMeta
                        Spacer(minLength: 0)
                    }

                    HStack(alignment: .center, spacing: 10) {
                        playButton
                        if frames.count > 1 {
                            scrubber
                        } else {
                            Spacer(minLength: 0)
                        }
                        speedButton
                    }
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 10)
            }
        }
        .background(.regularMaterial, in: shape)
        .background(hudTintFill, in: shape)
        .overlay(shape.strokeBorder(hudStroke, lineWidth: strokeWidth))
        .shadow(color: hudShadow, radius: 10, y: 3)
    }
}

// MARK: - Custom Precision Instrument Scrubber (>= 44pt Vertical Hit Area + Now-Aligned Axis Labels)

private struct RadarInstrumentScrubber: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let timeline: RadarTimeline?
    let frameIndex: Int
    let timeLabels: TimeLabels
    let onSelectFrame: (Int) -> Void

    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast
    @State private var isDragging = false

    private static let thumbDiameter: CGFloat = 14
    private static let activeThumbDiameter: CGFloat = 17

    var body: some View {
        let count = timeline?.frames.count ?? 0
        let latestPast = timeline?.latestPastIndex ?? max(count - 1, 0)
        let hasForecast = timeline?.hasForecast == true
        let safeIndex = timeline?.clampedIndex(frameIndex) ?? 0
        let isInForecast = timeline?.frame(at: safeIndex)?.isForecast ?? false

        let accent = IOSTheme.accent(scheme, contrast: contrast)
        let forecastTint = IOSTheme.warning(scheme, contrast: contrast)
        let liveTint = IOSTheme.color(for: .high, scheme: scheme)
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let trackBg = Color.primary.opacity(scheme == .dark ? (contrast == .increased ? 0.30 : 0.18) : (contrast == .increased ? 0.26 : 0.14))

        let firstTimeLabel: String = {
            guard let timeline, let first = timeline.frame(at: 0) else { return "–" }
            return timeLabels.time(first.time).nonBreakingWeatherUnits
        }()
        let lastTimeLabel: String = {
            guard let timeline, let last = timeline.frame(at: timeline.latestIndex) else { return "–" }
            return timeLabels.time(last.time).nonBreakingWeatherUnits
        }()
        let firstDetailedLabel: String = {
            guard let timeline, let first = timeline.frame(at: 0) else { return "–" }
            return "\(timeline.compactOffsetLabel(at: 0)) · \(timeLabels.time(first.time))".nonBreakingWeatherUnits
        }()
        let lastDetailedLabel: String = {
            guard let timeline, let last = timeline.frame(at: timeline.latestIndex) else { return "–" }
            let idx = timeline.latestIndex
            return "\(timeline.compactOffsetLabel(at: idx)) · \(timeLabels.time(last.time))".nonBreakingWeatherUnits
        }()

        GeometryReader { proxy in
            let inset = Self.activeThumbDiameter / 2
            let trackWidth = max(proxy.size.width - inset * 2, 1)
            let xFor: (Int) -> CGFloat = { index in
                let frac = RadarScrubberLayout.fraction(
                    for: index,
                    count: count,
                    latestPast: latestPast,
                    hasForecast: hasForecast
                )
                return inset + trackWidth * CGFloat(frac)
            }

            let thumbSize = isDragging ? Self.activeThumbDiameter : Self.thumbDiameter
            let thumbX = xFor(safeIndex)
            let trackCenterY: CGFloat = 17

            ZStack(alignment: .topLeading) {
                Canvas { context, size in
                    let cy = trackCenterY
                    let startX = inset
                    let endX = size.width - inset
                    let pastEndX = hasForecast ? xFor(latestPast) : endX
                    let activeX = count > 0 ? xFor(safeIndex) : startX

                    // 1. Observed track base
                    var pastTrack = Path()
                    pastTrack.move(to: CGPoint(x: startX, y: cy))
                    pastTrack.addLine(to: CGPoint(x: pastEndX, y: cy))
                    context.stroke(
                        pastTrack,
                        with: .color(trackBg),
                        style: StrokeStyle(lineWidth: 3.5, lineCap: .round)
                    )

                    // 2. Observed active fill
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

                    // 3. Forecast track (dashed amber) + active forecast fill + crisp "Now" boundary tick
                    if hasForecast && pastEndX < endX - 1 {
                        var forecastTrack = Path()
                        forecastTrack.move(to: CGPoint(x: pastEndX + 4, y: cy))
                        forecastTrack.addLine(to: CGPoint(x: endX, y: cy))
                        context.stroke(
                            forecastTrack,
                            with: .color(
                                forecastTint.opacity(
                                    contrast == .increased
                                        ? (scheme == .dark ? 0.68 : 0.60)
                                        : (scheme == .dark ? 0.44 : 0.34)
                                )
                            ),
                            style: StrokeStyle(lineWidth: 3.5, lineCap: .round, dash: [4.5, 3.5])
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
                        nowTick.move(to: CGPoint(x: pastEndX, y: cy - 8.5))
                        nowTick.addLine(to: CGPoint(x: pastEndX, y: cy + 8.5))
                        let tickHalo = scheme == .dark ? Color.black.opacity(0.65) : Color.white.opacity(0.85)
                        context.stroke(
                            nowTick,
                            with: .color(tickHalo),
                            style: StrokeStyle(lineWidth: 3.5, lineCap: .round)
                        )
                        context.stroke(
                            nowTick,
                            with: .color(liveTint),
                            style: StrokeStyle(lineWidth: contrast == .increased ? 2.1 : 1.75, lineCap: .round)
                        )
                    }

                    // 4. Subtle per-frame instrument tick marks
                    if let timeline, count > 1 {
                        for index in 0..<count {
                            if hasForecast && index == latestPast { continue }
                            if index == safeIndex { continue }
                            let tx = xFor(index)
                            let isForecastFrame = timeline.frames[index].isForecast
                            if isForecastFrame {
                                let ring = Path(ellipseIn: CGRect(x: tx - 2.0, y: cy - 2.0, width: 4.0, height: 4.0))
                                context.stroke(
                                    ring,
                                    with: .color(index <= safeIndex ? Color.white.opacity(0.92) : forecastTint.opacity(0.85)),
                                    lineWidth: 1.05
                                )
                            } else {
                                let dot = Path(ellipseIn: CGRect(x: tx - 1.5, y: cy - 1.5, width: 3.0, height: 3.0))
                                let dotColor = index <= safeIndex
                                    ? Color.white.opacity(0.80)
                                    : Color.primary.opacity(scheme == .dark ? (contrast == .increased ? 0.48 : 0.34) : (contrast == .increased ? 0.44 : 0.28))
                                context.fill(dot, with: .color(dotColor))
                            }
                        }
                    }

                    // 5. Tabular 12h/24h endpoint labels + collision-safe "Now" anchor aligned with pastEndX
                    guard size.width > 60 else { return }
                    let labelY = size.height - 6.5
                    let useDetailed = size.width >= 250
                    let leadingStr = useDetailed ? firstDetailedLabel : firstTimeLabel
                    let trailingStr = useDetailed ? lastDetailedLabel : lastTimeLabel

                    let firstResolved = context.resolve(
                        Text(leadingStr)
                            .font(.system(size: 10, weight: .regular).monospacedDigit())
                            .foregroundStyle(secondaryInk)
                    )
                    let lastResolved = context.resolve(
                        Text(trailingStr)
                            .font(.system(size: 10, weight: hasForecast ? .medium : .regular).monospacedDigit())
                            .foregroundStyle(hasForecast ? forecastTint : secondaryInk)
                    )
                    let firstW = firstResolved.measure(in: CGSize(width: 150, height: 18)).width
                    let lastW = lastResolved.measure(in: CGSize(width: 150, height: 18)).width

                    let leftEdge: CGFloat = 2
                    let rightEdge: CGFloat = size.width - 2
                    context.draw(firstResolved, at: CGPoint(x: leftEdge, y: labelY), anchor: .leading)
                    context.draw(lastResolved, at: CGPoint(x: rightEdge, y: labelY), anchor: .trailing)

                    if hasForecast, count > 1 {
                        let nowResolved = context.resolve(
                            Text("Now")
                                .font(.system(size: 10, weight: .semibold))
                                .foregroundStyle(liveTint)
                        )
                        let nowW = nowResolved.measure(in: CGSize(width: 60, height: 18)).width
                        let minCenter = leftEdge + firstW + 8 + nowW / 2
                        let maxCenter = rightEdge - lastW - 8 - nowW / 2
                        if minCenter <= maxCenter {
                            let clampedCenter = min(max(pastEndX, minCenter), maxCenter)
                            context.draw(nowResolved, at: CGPoint(x: clampedCenter, y: labelY), anchor: .center)
                        }
                    }
                }

                // 6. Crisp precision thumb
                if count > 0 {
                    Circle()
                        .fill(Color.white)
                        .overlay(
                            Circle()
                                .strokeBorder(isInForecast ? forecastTint : accent, lineWidth: contrast == .increased ? 2.6 : 2.25)
                        )
                        .shadow(color: Color.black.opacity(scheme == .dark ? 0.45 : 0.24), radius: 2.5, y: 1)
                        .frame(width: thumbSize, height: thumbSize)
                        .position(x: thumbX, y: trackCenterY)
                        .animation(reduceMotion ? nil : .easeOut(duration: 0.12), value: isDragging)
                }
            }
            .environment(\.layoutDirection, .leftToRight)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { value in
                        guard count > 1 else { return }
                        if !isDragging { isDragging = true }
                        let frac = Double(min(max((value.location.x - inset) / trackWidth, 0), 1))
                        let idx = RadarScrubberLayout.frameIndex(
                            for: frac,
                            count: count,
                            latestPast: latestPast,
                            hasForecast: hasForecast
                        )
                        if idx != frameIndex {
                            onSelectFrame(idx)
                        }
                    }
                    .onEnded { _ in
                        isDragging = false
                    }
            )
        }
        .frame(height: 44)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Radar timeline frame")
        .accessibilityValue(accessibilityValue)
        .accessibilityAdjustableAction { direction in
            guard count > 1 else { return }
            switch direction {
            case .increment:
                onSelectFrame(min(safeIndex + 1, count - 1))
            case .decrement:
                onSelectFrame(max(safeIndex - 1, 0))
            @unknown default:
                break
            }
        }
    }

    private var accessibilityValue: String {
        guard let timeline, let frame = timeline.frame(at: frameIndex) else { return "Unavailable" }
        return "\(timeLabels.time(frame.time)), \(frame.isForecast ? "Forecast" : "Observed")"
    }
}
