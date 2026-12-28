// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Interactive Radar canvas with pinch-to-zoom, drag-to-pan, OSM + RainViewer tiles,
/// dark cartographic basemap filtering, soft radial precipitation cells in demo mode,
/// range rings, storm track vector + explanatory badge, saved-city pins, and unified playback transport.
struct RadarView: View {
    @ObservedObject var store: IOSWeatherStore
    @ObservedObject var radar: IOSRadarStore
    let isRegularWidth: Bool

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    @State private var lastDragTranslation: CGSize = .zero
    @State private var lastPinchScale: CGFloat = 1.0
    @GestureState private var isPanning = false
    @GestureState private var isPinching = false

    private var useImperial: Bool {
        store.windUnit == .mph || store.temperatureUnit == .fahrenheit
    }

    var body: some View {
        VStack(spacing: 0) {
            if let nowcast = store.rainNowcast {
                nowcastBanner(nowcast)
            }

            ZStack {
                radarCanvas
                overlayControls
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .clipped()

            playbackFooter
        }
        .background(IOSTheme.background(scheme))
        .onAppear {
            if let city = store.city {
                radar.activate(for: city, isDemo: store.isDemoMode)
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

    // MARK: - Nowcast Banner

    private func nowcastBanner(_ nowcast: RainNowcast) -> some View {
        let countdown = ConsensusEngine.formatNowcastCountdown(minutes: nowcast.minutesUntilStart)
        let primaryInfo = HStack(spacing: 6) {
            Image(systemName: "cloud.rain.fill")
                .font(.footnote)
                .foregroundStyle(IOSTheme.rain(scheme))
                .accessibilityHidden(true)
            Text("\(nowcast.intensityTier.label) rain \(countdown)")
                .font(.footnote.weight(.semibold))
                .foregroundStyle(.primary)
            Text("· \(nowcast.rainyModels)/\(nowcast.totalModels) models")
                .font(.caption)
                .foregroundStyle(.secondary)
        }

        let trackInfo = Group {
            if let track = radar.stormTrack {
                let speed = store.formatter.detailed(track.speedMs, metric: .wind)
                Text("Moving \(track.compassDirection) · \(speed)")
                    .font(.caption.weight(.medium))
                    .monospacedDigit()
                    .foregroundStyle(.secondary)
            }
        }

        return ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) {
                primaryInfo.fixedSize(horizontal: true, vertical: false)
                Spacer(minLength: 6)
                trackInfo.fixedSize(horizontal: true, vertical: false)
            }

            VStack(alignment: .leading, spacing: 3) {
                primaryInfo
                trackInfo
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, isRegularWidth ? 24 : 16)
        .padding(.vertical, 10)
        .background(IOSTheme.elevated(scheme))
        .overlay(alignment: .bottom) { HairlineDivider() }
        .accessibilityElement(children: .combine)
    }

    // MARK: - Interactive Map & Radar Canvas

    private var radarCanvas: some View {
        GeometryReader { geo in
            let size = geo.size
            let _ = radar.tileRevision

            Canvas { context, canvasSize in
                guard canvasSize.width > 10, canvasSize.height > 10 else { return }

                // Clean cartographic base tone
                let baseBg = scheme == .dark ? Color(hex: 0x0B111A) : Color(hex: 0xE8EEF4)
                context.fill(Path(CGRect(origin: .zero, size: canvasSize)), with: .color(baseBg))

                let cityOffset = radar.camera.offset(of: radar.cityPoint, tileSize: Double(RadarTimeline.tileSize))
                let cx = canvasSize.width / 2 + CGFloat(cityOffset.x)
                let cy = canvasSize.height / 2 + CGFloat(cityOffset.y)

                if radar.isDemoMode {
                    drawDemoMapAndRadar(in: &context, size: canvasSize, cityCenter: CGPoint(x: cx, y: cy))
                } else {
                    drawLiveTiles(in: &context, size: canvasSize)
                }

                // 25 / 50 km (or 15 / 30 mi) range rings around active city
                if let rings = radar.camera.rangeRings(
                    for: radar.cityPoint,
                    tileSize: Double(RadarTimeline.tileSize),
                    useImperial: useImperial
                ) {
                    let ringColor = (scheme == .dark ? Color.white : Color.black).opacity(contrast == .increased ? 0.38 : 0.22)
                    for (radius, label) in [(rings.innerRadiusPt, rings.innerLabel), (rings.outerRadiusPt, rings.outerLabel)] {
                        let r = CGFloat(radius)
                        guard r > 12, r < max(canvasSize.width, canvasSize.height) * 1.4 else { continue }
                        let rect = CGRect(x: cx - r, y: cy - r, width: r * 2, height: r * 2)
                        context.stroke(Path(ellipseIn: rect), with: .color(ringColor), style: StrokeStyle(lineWidth: 0.85, dash: [4, 4]))
                        let txt = context.resolve(
                            Text(label)
                                .font(.system(size: 10, weight: .medium).monospacedDigit())
                                .foregroundStyle(.secondary)
                        )
                        context.draw(txt, at: CGPoint(x: cx, y: cy - r + 10), anchor: .center)
                    }
                }

                // Storm track vector arrow
                if let track = radar.stormTrack {
                    let rad = (track.bearingToDegrees - 90.0) * .pi / 180.0
                    let length: CGFloat = 46
                    let endPt = CGPoint(x: cx + CGFloat(cos(rad)) * length, y: cy + CGFloat(sin(rad)) * length)
                    var shaft = Path()
                    shaft.move(to: CGPoint(x: cx, y: cy))
                    shaft.addLine(to: endPt)
                    let halo = IOSTheme.canvasHalo(scheme).opacity(0.65)
                    let arrowColor = IOSTheme.accent(scheme)
                    context.stroke(shaft, with: .color(halo), style: StrokeStyle(lineWidth: 4.2, lineCap: .round))
                    context.stroke(shaft, with: .color(arrowColor), style: StrokeStyle(lineWidth: 2.2, lineCap: .round))
                    let headLen: CGFloat = 9
                    for side in [-1.0, 1.0] {
                        let a = rad + .pi - side * 0.45
                        var wing = Path()
                        wing.move(to: endPt)
                        wing.addLine(to: CGPoint(x: endPt.x + CGFloat(cos(a)) * headLen, y: endPt.y + CGFloat(sin(a)) * headLen))
                        context.stroke(wing, with: .color(halo), style: StrokeStyle(lineWidth: 4.0, lineCap: .round))
                        context.stroke(wing, with: .color(arrowColor), style: StrokeStyle(lineWidth: 2.2, lineCap: .round))
                    }
                }

                // Active city marker + crisp city pill label
                context.fill(Path(ellipseIn: CGRect(x: cx - 7, y: cy - 7, width: 14, height: 14)), with: .color(IOSTheme.canvasHalo(scheme)))
                context.fill(Path(ellipseIn: CGRect(x: cx - 4.5, y: cy - 4.5, width: 9, height: 9)), with: .color(IOSTheme.accent(scheme)))

                if let cityName = store.city?.name {
                    let tempSuffix = store.summary?.temperature.map { " " + store.formatter.temperature($0.median) } ?? ""
                    let resolvedCity = context.resolve(
                        Text(cityName + tempSuffix)
                            .font(.system(size: 11, weight: .semibold).monospacedDigit())
                            .foregroundStyle(.primary)
                    )
                    let citySize = resolvedCity.measure(in: CGSize(width: 180, height: 24))
                    let pillCenter = CGPoint(x: cx, y: cy + 20)
                    let pillRect = CGRect(
                        x: pillCenter.x - citySize.width / 2 - 8,
                        y: pillCenter.y - citySize.height / 2 - 3.5,
                        width: citySize.width + 16,
                        height: citySize.height + 7
                    )
                    context.fill(
                        Path(roundedRect: pillRect, cornerRadius: 8),
                        with: .color(IOSTheme.background(scheme).opacity(scheme == .dark ? 0.86 : 0.92))
                    )
                    context.stroke(
                        Path(roundedRect: pillRect, cornerRadius: 8),
                        with: .color(IOSTheme.hairline(scheme, contrast: contrast)),
                        lineWidth: 0.75
                    )
                    context.draw(resolvedCity, at: pillCenter, anchor: .center)
                }

                // Saved-city temperature pins
                if radar.showCityPins {
                    let candidates = radar.cityPins.filter { !$0.isSelected }.map { pin in
                        RadarCityPinCandidate(
                            id: pin.id,
                            point: WorldPoint(latitude: pin.latitude, longitude: pin.longitude),
                            payload: pin
                        )
                    }
                    let placed = radar.camera.placeCityPins(
                        candidates,
                        activeLocation: radar.cityPoint,
                        viewportWidth: Double(canvasSize.width),
                        viewportHeight: Double(canvasSize.height),
                        tileSize: Double(RadarTimeline.tileSize)
                    )
                    for pin in placed {
                        let pt = CGPoint(x: pin.x, y: pin.y)
                        let pillText = "\(pin.payload.name) \(pin.payload.temperatureText)"
                        let resolved = context.resolve(
                            Text(pillText)
                                .font(.system(size: 11, weight: .semibold).monospacedDigit())
                                .foregroundStyle(.primary)
                        )
                        let textSize = resolved.measure(in: CGSize(width: 180, height: 24))
                        let pillRect = CGRect(
                            x: pt.x - textSize.width / 2 - 7,
                            y: pt.y - textSize.height / 2 - 4,
                            width: textSize.width + 14,
                            height: textSize.height + 8
                        )
                        context.fill(
                            Path(roundedRect: pillRect, cornerRadius: 8),
                            with: .color(IOSTheme.background(scheme).opacity(0.88))
                        )
                        context.stroke(
                            Path(roundedRect: pillRect, cornerRadius: 8),
                            with: .color(IOSTheme.hairline(scheme, contrast: contrast)),
                            lineWidth: 0.75
                        )
                        context.draw(resolved, at: pt, anchor: .center)
                    }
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
        }
    }

    private var radarAccessibilitySummary: String {
        var parts = ["Precipitation radar map centered on \(store.city?.name ?? "selected city")"]
        if let frame = radar.currentFrame {
            parts.append("\(frame.isForecast ? "forecast" : "observed") frame at \(store.timeLabels.time(frame.time))")
        }
        if let track = radar.stormTrack {
            parts.append("storm moving \(track.compassDirection) at \(store.formatter.detailed(track.speedMs, metric: .wind))")
        }
        if radar.hasFailed {
            parts.append("radar temporarily unavailable")
        }
        return parts.joined(separator: ", ")
    }

    private func drawLiveTiles(in context: inout GraphicsContext, size: CGSize) {
        let mapTiles = radar.visibleMapTiles(in: size)
        if scheme == .dark {
            // Clean dark cartographic transform for OSM base tiles (preserves roads & labels without muddy black curtain)
            context.drawLayer { layer in
                layer.addFilter(.colorInvert())
                layer.addFilter(.hueRotation(.degrees(180)))
                layer.addFilter(.saturation(0.42))
                layer.addFilter(.contrast(0.90))
                layer.addFilter(.brightness(-0.08))
                for tile in mapTiles {
                    let url = MapTiles.url(for: tile.id)
                    if let cg = radar.cachedImage(for: url) {
                        let rect = CGRect(x: tile.left, y: tile.top, width: tile.size, height: tile.size)
                        layer.draw(Image(decorative: cg, scale: 1), in: rect)
                    }
                }
            }
            // Delicate cool slate atmospheric veil to harmonize tile edges with OLED chrome
            context.fill(Path(CGRect(origin: .zero, size: size)), with: .color(Color(hex: 0x0A1424, opacity: 0.16)))
        } else {
            for tile in mapTiles {
                let url = MapTiles.url(for: tile.id)
                if let cg = radar.cachedImage(for: url) {
                    let rect = CGRect(x: tile.left, y: tile.top, width: tile.size, height: tile.size)
                    context.draw(Image(decorative: cg, scale: 1), in: rect)
                }
            }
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

    private func drawDemoMapAndRadar(in context: inout GraphicsContext, size: CGSize, cityCenter: CGPoint) {
        let zoomScale = CGFloat(pow(2.0, radar.camera.zoom - RadarCamera.defaultZoom))

        // 1. Stylized subtle land/terrain contours & river basin
        let landTone = scheme == .dark ? Color(hex: 0x111926) : Color(hex: 0xF3F6FA)
        let waterTone = scheme == .dark ? Color(hex: 0x0C1C30, opacity: 0.85) : Color(hex: 0xD2E3F4, opacity: 0.85)
        let terrainStroke = (scheme == .dark ? Color.white : Color.black).opacity(scheme == .dark ? 0.045 : 0.05)

        // Broad subtle plateau polygon filling land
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

        // Winding river valley south-east of city center
        var river = Path()
        river.move(to: CGPoint(x: cityCenter.x - 280 * zoomScale, y: cityCenter.y + 130 * zoomScale))
        river.addCurve(
            to: CGPoint(x: cityCenter.x + 310 * zoomScale, y: cityCenter.y - 60 * zoomScale),
            control1: CGPoint(x: cityCenter.x - 60 * zoomScale, y: cityCenter.y + 145 * zoomScale),
            control2: CGPoint(x: cityCenter.x + 120 * zoomScale, y: cityCenter.y + 40 * zoomScale)
        )
        context.stroke(river, with: .color(waterTone), style: StrokeStyle(lineWidth: max(5 * zoomScale, 3), lineCap: .round))

        // Subtle topographic contour lines NW (mountain ridge feel)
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
        let majorRoadColor = scheme == .dark ? Color.white.opacity(0.09) : Color.black.opacity(0.095)
        let minorRoadColor = scheme == .dark ? Color.white.opacity(0.045) : Color.black.opacity(0.05)

        let ringRadius = 32 * zoomScale
        if ringRadius > 8 && ringRadius < max(size.width, size.height) {
            let ringRect = CGRect(x: cityCenter.x - ringRadius, y: cityCenter.y - ringRadius, width: ringRadius * 2, height: ringRadius * 2)
            context.stroke(Path(ellipseIn: ringRect), with: .color(majorRoadColor), lineWidth: 1.2)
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
            context.stroke(road, with: .color(majorRoadColor), style: StrokeStyle(lineWidth: 1.1, lineCap: .round))
        }

        // Secondary regional cross-link
        var crossLink = Path()
        crossLink.move(to: CGPoint(x: cityCenter.x - 190 * zoomScale, y: cityCenter.y - 95 * zoomScale))
        crossLink.addQuadCurve(
            to: CGPoint(x: cityCenter.x + 210 * zoomScale, y: cityCenter.y + 115 * zoomScale),
            control: CGPoint(x: cityCenter.x + 25 * zoomScale, y: cityCenter.y + 60 * zoomScale)
        )
        context.stroke(crossLink, with: .color(minorRoadColor), lineWidth: 0.85)

        // Subtle regional town reference labels (keeps iPad 13" cartographically grounded)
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
        for ref in regionalLabels {
            let pt = CGPoint(x: cityCenter.x + ref.dx * zoomScale, y: cityCenter.y + ref.dy * zoomScale)
            guard pt.x > 24 && pt.x < size.width - 24 && pt.y > 54 && pt.y < size.height - 24 else { continue }
            context.fill(
                Path(ellipseIn: CGRect(x: pt.x - 2, y: pt.y - 2, width: 4, height: 4)),
                with: .color(Color.secondary.opacity(0.45))
            )
            let resolved = context.resolve(
                Text(ref.name)
                    .font(.system(size: 10, weight: .medium))
                    .foregroundStyle(.secondary.opacity(0.72))
            )
            context.draw(resolved, at: CGPoint(x: pt.x, y: pt.y - 9), anchor: .center)
        }

        // 3. Soft layered radial precipitation cells moving SW → NE (no hard concentric bullseye!)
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

        let lightStratiform = Color(hex: 0x38BDF8)
        let moderateBlue = Color(hex: 0x1D7AF2)
        let convectiveAmber = Color(hex: 0xF5BE41)
        let heavyRed = Color(hex: 0xEF4444)

        let cells: [RainCell] = [
            // Broad feathered light-rain stratiform shield along SW→NE frontal band
            RainCell(dx: -72, dy: 44, radius: 138, inner: lightStratiform.opacity(0.36), mid: lightStratiform.opacity(0.16)),
            RainCell(dx: -10, dy: 8, radius: 156, inner: lightStratiform.opacity(0.38), mid: lightStratiform.opacity(0.18)),
            RainCell(dx: 68, dy: -36, radius: 128, inner: lightStratiform.opacity(0.34), mid: lightStratiform.opacity(0.14)),
            RainCell(dx: 122, dy: -68, radius: 96, inner: lightStratiform.opacity(0.28), mid: lightStratiform.opacity(0.10)),
            // Moderate cobalt embedded rain corridors
            RainCell(dx: -44, dy: 26, radius: 82, inner: moderateBlue.opacity(0.46), mid: moderateBlue.opacity(0.20)),
            RainCell(dx: 14, dy: -6, radius: 92, inner: moderateBlue.opacity(0.50), mid: moderateBlue.opacity(0.22)),
            RainCell(dx: 76, dy: -42, radius: 68, inner: moderateBlue.opacity(0.42), mid: moderateBlue.opacity(0.16)),
            // Embedded convective cores (placed cleanly inside moderate zones without muddy overlap)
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

    // MARK: - Map Floating Controls & Legend (Crisp Hairlines + Elevation)

    private var overlayControls: some View {
        let controlBorder = IOSTheme.hairline(scheme, contrast: contrast)
        let controlShadow = Color.black.opacity(scheme == .dark ? 0.40 : 0.11)

        return VStack {
            HStack(alignment: .top) {
                VStack(alignment: .leading, spacing: 8) {
                    // Intensity legend pill
                    HStack(spacing: 5) {
                        Text("Light")
                            .font(.caption2.weight(.semibold))
                            .foregroundStyle(.primary.opacity(0.88))
                        LinearGradient(
                            colors: [Color(hex: 0x38BDF8), Color(hex: 0x1D7AF2), Color(hex: 0xF5BE41), Color(hex: 0xEF4444)],
                            startPoint: .leading,
                            endPoint: .trailing
                        )
                        .frame(width: 58, height: 6)
                        .clipShape(Capsule())
                        Text("Heavy")
                            .font(.caption2.weight(.semibold))
                            .foregroundStyle(.primary.opacity(0.88))
                    }
                    .padding(.horizontal, 11)
                    .padding(.vertical, 7)
                    .background(.regularMaterial, in: Capsule())
                    .overlay(Capsule().strokeBorder(controlBorder, lineWidth: 0.75))
                    .shadow(color: controlShadow, radius: 4, y: 1.5)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel("Rain intensity legend, light blue to heavy red")

                    // Storm-track explanatory badge (always explains the storm arrow on map!)
                    if let track = radar.stormTrack {
                        let speed = store.formatter.detailed(track.speedMs, metric: .wind)
                        HStack(spacing: 5) {
                            Image(systemName: "arrow.up.right")
                                .font(.caption2.weight(.bold))
                                .foregroundStyle(IOSTheme.accent(scheme))
                                .accessibilityHidden(true)
                            Text("Moving \(track.compassDirection) · \(speed)")
                                .font(.caption2.weight(.semibold))
                                .monospacedDigit()
                                .foregroundStyle(.primary.opacity(0.9))
                        }
                        .padding(.horizontal, 10)
                        .padding(.vertical, 6)
                        .background(.regularMaterial, in: Capsule())
                        .overlay(Capsule().strokeBorder(controlBorder, lineWidth: 0.75))
                        .shadow(color: controlShadow, radius: 4, y: 1.5)
                        .accessibilityElement(children: .combine)
                    }
                }

                Spacer()

                // Zoom & recenter controls (44pt minimum HIG hit targets with crisp borders)
                VStack(spacing: 8) {
                    Button { radar.recenter() } label: {
                        Image(systemName: "location.fill")
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(.primary)
                            .frame(width: 44, height: 44)
                            .background(.regularMaterial, in: Circle())
                            .overlay(Circle().strokeBorder(controlBorder, lineWidth: 0.75))
                            .shadow(color: controlShadow, radius: 4, y: 1.5)
                            .contentShape(Circle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Recenter radar on \(store.city?.name ?? "city")")

                    VStack(spacing: 0) {
                        Button { radar.zoomStep(1) } label: {
                            Image(systemName: "plus")
                                .font(.footnote.weight(.semibold))
                                .foregroundStyle(.primary)
                                .frame(width: 44, height: 44)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Zoom in radar")
                        Divider().frame(width: 26)
                        Button { radar.zoomStep(-1) } label: {
                            Image(systemName: "minus")
                                .font(.footnote.weight(.semibold))
                                .foregroundStyle(.primary)
                                .frame(width: 44, height: 44)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Zoom out radar")
                    }
                    .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                            .strokeBorder(controlBorder, lineWidth: 0.75)
                    )
                    .shadow(color: controlShadow, radius: 4, y: 1.5)
                }
            }
            .padding(14)

            Spacer()

            if radar.isLoading && radar.timeline == nil {
                HStack(spacing: 8) {
                    ProgressView().controlSize(.small)
                    Text("Loading radar…")
                        .font(.caption.weight(.medium))
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 8)
                .background(.regularMaterial, in: Capsule())
                .overlay(Capsule().strokeBorder(controlBorder, lineWidth: 0.75))
                .padding(.bottom, 12)
            } else if radar.hasFailed {
                HStack(spacing: 10) {
                    Image(systemName: "exclamationmark.triangle.fill")
                        .font(.caption)
                        .foregroundStyle(IOSTheme.warning(scheme))
                        .accessibilityHidden(true)
                    Text("Radar temporarily unavailable")
                        .font(.caption.weight(.medium))
                    Button("Retry") { radar.reload() }
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(IOSTheme.accent(scheme))
                        .buttonStyle(.plain)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .background(.regularMaterial, in: Capsule())
                .overlay(Capsule().strokeBorder(controlBorder, lineWidth: 0.75))
                .padding(.bottom, 12)
            } else if radar.isTimelineStale && !radar.isLoading {
                HStack(spacing: 10) {
                    Image(systemName: "clock.arrow.circlepath")
                        .font(.caption)
                        .foregroundStyle(IOSTheme.warning(scheme))
                        .accessibilityHidden(true)
                    Text("Radar frames outdated")
                        .font(.caption.weight(.medium))
                    Button("Refresh") { radar.reload() }
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(IOSTheme.accent(scheme))
                        .buttonStyle(.plain)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .background(.regularMaterial, in: Capsule())
                .overlay(Capsule().strokeBorder(controlBorder, lineWidth: 0.75))
                .padding(.bottom, 12)
            }
        }
    }

    // MARK: - Playback Controls Footer (Unified Circular Buttons + Breathing Room)

    private var playbackFooter: some View {
        let frames = radar.timeline?.frames ?? []
        let frame = radar.currentFrame
        let border = IOSTheme.hairline(scheme, contrast: contrast)

        let playButton = Button {
            radar.togglePlayback()
        } label: {
            Image(systemName: radar.isPlaying ? "pause.fill" : "play.fill")
                .font(.body.weight(.semibold))
                .foregroundStyle(.primary)
                .frame(width: 44, height: 44)
                .background(Circle().fill(IOSTheme.subtleFill(scheme)))
                .overlay(Circle().strokeBorder(border, lineWidth: 0.5))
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
                .foregroundStyle(.primary)
                .frame(width: 44, height: 44)
                .background(Circle().fill(IOSTheme.subtleFill(scheme)))
                .overlay(Circle().strokeBorder(border, lineWidth: 0.5))
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Playback speed \(radar.speed)x")
        .accessibilityHint("Double-tap to toggle 1x or 2x playback speed.")

        let timelineMeta = Group {
            if let frame {
                HStack(spacing: 6) {
                    Text(store.timeLabels.time(frame.time))
                        .font(.footnote.weight(.semibold))
                        .monospacedDigit()
                    Text(frame.isForecast ? "Forecast" : "Observed")
                        .font(.caption.weight(.medium))
                        .foregroundStyle(frame.isForecast ? IOSTheme.accent(scheme) : .secondary)
                }
            } else {
                Text(radar.isLoading ? "Loading radar…" : "Radar")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }
        }

        let sliderView = Group {
            if frames.count > 1 {
                Slider(
                    value: Binding(
                        get: { Double(radar.frameIndex) },
                        set: { radar.selectFrame(Int($0.rounded())) }
                    ),
                    in: 0...Double(frames.count - 1),
                    step: 1
                )
                .tint(IOSTheme.accent(scheme))
                .padding(.vertical, 2)
                .accessibilityLabel("Radar timeline frame")
                .accessibilityValue(frame.map { "\(store.timeLabels.time($0.time)), \($0.isForecast ? "Forecast" : "Observed")" } ?? "Unavailable")
            }
        }

        return VStack(spacing: 0) {
            HairlineDivider()
            if dynamicTypeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 12) {
                        playButton
                        timelineMeta
                        Spacer()
                        speedButton
                    }
                    sliderView
                    Text("RainViewer · OSM")
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                }
                .padding(.horizontal, isRegularWidth ? 24 : 16)
                .padding(.top, 12)
                .padding(.bottom, 14)
            } else {
                HStack(alignment: .center, spacing: 14) {
                    playButton
                    VStack(alignment: .leading, spacing: 8) {
                        HStack {
                            timelineMeta
                            Spacer()
                            Text("RainViewer · OSM")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        }
                        sliderView
                    }
                    speedButton
                }
                .padding(.horizontal, isRegularWidth ? 24 : 16)
                .padding(.top, 12)
                .padding(.bottom, 14)
            }
        }
        .background(IOSTheme.background(scheme))
    }
}
