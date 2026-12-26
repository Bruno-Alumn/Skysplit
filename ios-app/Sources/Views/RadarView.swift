// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Interactive Radar canvas with pinch-to-zoom, drag-to-pan, OSM + RainViewer tiles,
/// 50/100 km range rings, storm track vector, saved-city pins, nowcast banner, and timeline playback.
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

                // Background base
                let baseBg = scheme == .dark ? Color(hex: 0x0D1117) : Color(hex: 0xECEFF3)
                context.fill(Path(CGRect(origin: .zero, size: canvasSize)), with: .color(baseBg))

                if radar.isDemoMode {
                    drawDemoMapAndRadar(in: &context, size: canvasSize)
                } else {
                    drawLiveTiles(in: &context, size: canvasSize)
                }

                // 50 / 100 km (or 30 / 60 mi) range rings around active city
                let cityOffset = radar.camera.offset(of: radar.cityPoint, tileSize: Double(RadarTimeline.tileSize))
                let cx = canvasSize.width / 2 + CGFloat(cityOffset.x)
                let cy = canvasSize.height / 2 + CGFloat(cityOffset.y)

                if let rings = radar.camera.rangeRings(
                    for: radar.cityPoint,
                    tileSize: Double(RadarTimeline.tileSize),
                    useImperial: useImperial
                ) {
                    let ringColor = (scheme == .dark ? Color.white : Color.black).opacity(contrast == .increased ? 0.42 : 0.24)
                    for (radius, label) in [(rings.innerRadiusPt, rings.innerLabel), (rings.outerRadiusPt, rings.outerLabel)] {
                        let r = CGFloat(radius)
                        guard r > 12, r < max(canvasSize.width, canvasSize.height) * 1.4 else { continue }
                        let rect = CGRect(x: cx - r, y: cy - r, width: r * 2, height: r * 2)
                        context.stroke(Path(ellipseIn: rect), with: .color(ringColor), style: StrokeStyle(lineWidth: 0.9, dash: [4, 4]))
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
                    let arrowColor = IOSTheme.accent(scheme)
                    context.stroke(shaft, with: .color(arrowColor), style: StrokeStyle(lineWidth: 2.2, lineCap: .round))
                    let headLen: CGFloat = 9
                    for side in [-1.0, 1.0] {
                        let a = rad + .pi - side * 0.45
                        var wing = Path()
                        wing.move(to: endPt)
                        wing.addLine(to: CGPoint(x: endPt.x + CGFloat(cos(a)) * headLen, y: endPt.y + CGFloat(sin(a)) * headLen))
                        context.stroke(wing, with: .color(arrowColor), style: StrokeStyle(lineWidth: 2.2, lineCap: .round))
                    }
                }

                // Active city marker
                context.fill(Path(ellipseIn: CGRect(x: cx - 7, y: cy - 7, width: 14, height: 14)), with: .color(IOSTheme.canvasHalo(scheme)))
                context.fill(Path(ellipseIn: CGRect(x: cx - 4.5, y: cy - 4.5, width: 9, height: 9)), with: .color(IOSTheme.accent(scheme)))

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
        for tile in radar.visibleMapTiles(in: size) {
            let url = MapTiles.url(for: tile.id)
            if let cg = radar.cachedImage(for: url) {
                let rect = CGRect(x: tile.left, y: tile.top, width: tile.size, height: tile.size)
                context.draw(Image(decorative: cg, scale: 1), in: rect)
            }
        }
        if scheme == .dark {
            context.fill(Path(CGRect(origin: .zero, size: size)), with: .color(Color.black.opacity(0.45)))
        }
        if radar.timeline != nil {
            context.opacity = 0.76
            for tile in radar.visibleRadarTiles(in: size) {
                if let cg = radar.displayedRadarImage(for: tile.id) {
                    let rect = CGRect(x: tile.left, y: tile.top, width: tile.size, height: tile.size)
                    context.draw(Image(decorative: cg, scale: 1), in: rect)
                }
            }
            context.opacity = 1.0
        }
    }

    private func drawDemoMapAndRadar(in context: inout GraphicsContext, size: CGSize) {
        // Subtle cartographic graticule for deterministic offline demo visualization
        let gridColor = (scheme == .dark ? Color.white : Color.black).opacity(0.06)
        let step: CGFloat = 44
        var gridPath = Path()
        var x: CGFloat = 0
        while x <= size.width {
            gridPath.move(to: CGPoint(x: x, y: 0))
            gridPath.addLine(to: CGPoint(x: x, y: size.height))
            x += step
        }
        var y: CGFloat = 0
        while y <= size.height {
            gridPath.move(to: CGPoint(x: 0, y: y))
            gridPath.addLine(to: CGPoint(x: size.width, y: y))
            y += step
        }
        context.stroke(gridPath, with: .color(gridColor), lineWidth: 0.6)

        // Procedural moving precipitation band synced to frameIndex
        let progress = CGFloat(radar.frameIndex - 5) * 14
        let center = CGPoint(x: size.width * 0.44 + progress, y: size.height * 0.56 - progress * 0.55)
        let bands: [(radiusX: CGFloat, radiusY: CGFloat, color: Color)] = [
            (150, 95, Color(hex: 0x38BDF8, opacity: 0.24)),
            (105, 66, Color(hex: 0x1D7AF2, opacity: 0.36)),
            (60, 38, Color(hex: 0xF5BE41, opacity: 0.45)),
            (26, 18, Color(hex: 0xEF4444, opacity: 0.45)),
        ]
        for (rx, ry, col) in bands {
            let rect = CGRect(x: center.x - rx, y: center.y - ry, width: rx * 2, height: ry * 2)
            context.fill(Path(ellipseIn: rect), with: .color(col))
        }
    }

    // MARK: - Map Floating Controls & Legend

    private var overlayControls: some View {
        VStack {
            HStack(alignment: .top) {
                // Intensity legend
                HStack(spacing: 4) {
                    Text("Light")
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(.primary.opacity(0.82))
                    HStack(spacing: 1) {
                        Color(hex: 0x38BDF8)
                        Color(hex: 0x1D7AF2)
                        Color(hex: 0xF5BE41)
                        Color(hex: 0xEF4444)
                    }
                    .frame(width: 56, height: 6)
                    .clipShape(Capsule())
                    Text("Heavy")
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(.primary.opacity(0.82))
                }
                .padding(.horizontal, 10)
                .padding(.vertical, 6)
                .background(.ultraThinMaterial, in: Capsule())
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("Rain intensity legend, light blue to heavy red")

                Spacer()

                // Zoom & recenter controls (44pt minimum HIG hit targets)
                VStack(spacing: 8) {
                    Button { radar.recenter() } label: {
                        Image(systemName: "location.fill")
                            .font(.footnote.weight(.semibold))
                            .frame(width: 44, height: 44)
                            .background(.ultraThinMaterial, in: Circle())
                            .contentShape(Circle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Recenter radar on \(store.city?.name ?? "city")")

                    VStack(spacing: 0) {
                        Button { radar.zoomStep(1) } label: {
                            Image(systemName: "plus")
                                .font(.footnote.weight(.semibold))
                                .frame(width: 44, height: 44)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Zoom in radar")
                        Divider().frame(width: 26)
                        Button { radar.zoomStep(-1) } label: {
                            Image(systemName: "minus")
                                .font(.footnote.weight(.semibold))
                                .frame(width: 44, height: 44)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Zoom out radar")
                    }
                    .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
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
                .background(.ultraThinMaterial, in: Capsule())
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
                .background(.ultraThinMaterial, in: Capsule())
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
                .background(.ultraThinMaterial, in: Capsule())
                .padding(.bottom, 12)
            }
        }
    }

    // MARK: - Playback Controls Footer

    private var playbackFooter: some View {
        let frames = radar.timeline?.frames ?? []
        let frame = radar.currentFrame

        let playButton = Button {
            radar.togglePlayback()
        } label: {
            Image(systemName: radar.isPlaying ? "pause.fill" : "play.fill")
                .font(.body.weight(.semibold))
                .frame(width: 44, height: 44)
                .background(Circle().fill(IOSTheme.subtleFill(scheme)))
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
                .frame(minWidth: 44, minHeight: 44)
                .background(RoundedRectangle(cornerRadius: 8, style: .continuous).fill(IOSTheme.subtleFill(scheme)))
                .contentShape(Rectangle())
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
                .accessibilityLabel("Radar timeline frame")
                .accessibilityValue(frame.map { "\(store.timeLabels.time($0.time)), \($0.isForecast ? "Forecast" : "Observed")" } ?? "Unavailable")
            }
        }

        return VStack(spacing: 10) {
            HairlineDivider()
            if dynamicTypeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 8) {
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
                .padding(.bottom, 12)
            } else {
                HStack(spacing: 14) {
                    playButton
                    VStack(alignment: .leading, spacing: 4) {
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
                .padding(.bottom, 12)
            }
        }
        .background(IOSTheme.background(scheme))
    }
}
