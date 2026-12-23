// SPDX-License-Identifier: LGPL-3.0-only
import AppKit
import SwiftUI

/// Rain radar of the last two hours around the city, over a map.
struct RadarSection: View {
    @ObservedObject var store: WeatherStore
    @ObservedObject var radar: RadarStore

    /// The radar only works while it can be seen.
    private struct Session: Equatable {
        let cityID: Int?
        let isOpen: Bool
    }

    var body: some View {
        VStack(spacing: 10) {
            RadarMap(store: store, radar: radar)
            PlaybackPanel(radar: radar, labels: store.timeLabels)
            RadarLegend(hasMissingTiles: radar.hasMissingTiles)
        }
        .padding(Theme.margin)
        .task(id: Session(cityID: store.city?.id, isOpen: store.isPopoverOpen)) {
            guard store.isPopoverOpen, let city = store.city else { return }
            await radar.run(latitude: city.latitude, longitude: city.longitude)
        }
    }
}

// MARK: - Map

private struct RadarMap: View {
    @ObservedObject var store: WeatherStore
    @ObservedObject var radar: RadarStore

    @Environment(\.colorScheme) private var scheme
    @Environment(\.displayScale) private var displayScale
    @State private var lastTranslation = CGSize.zero
    @State private var lastMagnification: CGFloat = 1

    var body: some View {
        GeometryReader { proxy in
            ZStack {
                RadarCanvas(radar: radar, scheme: scheme, displayScale: displayScale, wind: wind?.stream)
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
                overlays
                if radar.timeline == nil {
                    status
                }
            }
            .onAppear { radar.setViewport(proxy.size, scale: displayScale) }
            .onChange(of: proxy.size) { radar.setViewport($0, scale: displayScale) }
            .onChange(of: displayScale) { radar.setViewport(proxy.size, scale: $0) }
        }
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .strokeBorder(Color.primary.opacity(0.12), lineWidth: 0.5)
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
        guard
            let now = store.comparison?.consensus.first,
            let speed = now[.wind]?.median,
            let direction = now.windDirection
        else { return nil }
        let stream = WindStream(direction: direction, speed: speed)
        return stream.isCalm ? nil : (stream, speed, direction)
    }

    private var overlays: some View {
        ZStack {
            VStack(alignment: .leading, spacing: 0) {
                HStack(alignment: .top) {
                    if let timeline = radar.timeline {
                        FrameBadge(timeline: timeline, index: radar.frameIndex, labels: store.timeLabels)
                    }
                    Spacer(minLength: 8)
                    if let wind {
                        WindBadge(
                            speed: store.formatter.detailed(wind.speed, metric: .wind),
                            direction: wind.direction
                        )
                    }
                }
                Spacer(minLength: 0)
                HStack(alignment: .bottom) {
                    Attribution()
                    Spacer(minLength: 8)
                    MapButtons(store: store, radar: radar)
                }
            }
            .padding(8)
        }
    }

    private var status: some View {
        VStack(spacing: 8) {
            if radar.hasFailed {
                Image(systemName: "icloud.slash")
                    .font(.system(size: 22, weight: .light))
                    .foregroundStyle(.secondary)
                Text("Couldn't load the radar.\nCheck your connection.")
                    .font(.callout)
                    .multilineTextAlignment(.center)
                Button("Try Again") { radar.retry() }
            } else {
                ProgressView().controlSize(.small)
                Text("Loading the radar…")
                    .font(.callout)
                    .foregroundStyle(.secondary)
            }
        }
        .padding(14)
        .background(MapGlass.fill, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
    }
}

/// The map, the rain, the wind and the city. Everything that moves with the map is drawn in one pass.
private struct RadarCanvas: View {
    @ObservedObject var radar: RadarStore
    let scheme: ColorScheme
    let displayScale: CGFloat
    let wind: WindStream?

    private static let radarOpacity = 0.8

    var body: some View {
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

            context.drawLayer { layer in
                layer.opacity = Self.radarOpacity
                for tile in radar.radarTiles {
                    guard let image = radar.displayedRadarImage(tile.id) else { continue }
                    layer.draw(Image(decorative: image, scale: 1).interpolation(.medium), in: rect(of: tile))
                }
            }

            if let location = radar.location {
                let offset = radar.camera.offset(of: location, tileSize: radar.tileSize)
                let pin = CGPoint(x: size.width / 2 + offset.x, y: size.height / 2 + offset.y)
                if let wind {
                    drawWind(&context, wind, from: pin)
                }
                drawPin(&context, at: pin)
            }
        }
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
        func circle(_ radius: CGFloat) -> Path {
            Path(ellipseIn: CGRect(x: point.x - radius, y: point.y - radius, width: radius * 2, height: radius * 2))
        }
        context.fill(circle(9), with: .color(.black.opacity(0.22)))
        context.fill(circle(6.5), with: .color(.white))
        context.fill(circle(4.5), with: .color(Theme.brandStart))
    }

    /// An arrow that leaves the city the way the wind goes.
    private func drawWind(_ context: inout GraphicsContext, _ wind: WindStream, from pin: CGPoint) {
        let start = CGPoint(x: pin.x + wind.x * 12, y: pin.y + wind.y * 12)
        let end = CGPoint(x: pin.x + wind.x * 50, y: pin.y + wind.y * 50)
        // Two short lines on each side of the direction, at the end.
        func barb(_ side: Double) -> CGPoint {
            let angle = atan2(wind.y, wind.x) + .pi + side * 0.45
            return CGPoint(x: end.x + cos(angle) * 11, y: end.y + sin(angle) * 11)
        }
        var arrow = Path()
        arrow.move(to: start)
        arrow.addLine(to: end)
        arrow.move(to: barb(1))
        arrow.addLine(to: end)
        arrow.addLine(to: barb(-1))

        let isDark = scheme == .dark
        // An outline keeps it readable over both the map and the rain.
        context.stroke(
            arrow,
            with: .color(isDark ? .black.opacity(0.55) : .white.opacity(0.85)),
            style: StrokeStyle(lineWidth: 5.5, lineCap: .round, lineJoin: .round)
        )
        context.stroke(
            arrow,
            with: .color(isDark ? .white : Color(hex: 0x14202B)),
            style: StrokeStyle(lineWidth: 2.25, lineCap: .round, lineJoin: .round)
        )
    }

    /// Colors of the map must be discreet, otherwise the rain is hard to see. In the dark theme, light becomes dark
    /// and the other way round. Same recipe as Skysplit for Android.
    static func mapMatrix(_ scheme: ColorScheme) -> ColorMatrix {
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

        override func hitTest(_ point: NSPoint) -> NSView? { nil }
    }
}

// MARK: - Badges and buttons

/// Surfaces that sit on the map. Plain colors rather than a material: the map must stay readable under them.
private enum MapGlass {
    static let fill = Color(nsColor: .windowBackgroundColor).opacity(0.88)
    static let edge = Color.primary.opacity(0.1)
}

private struct MapBadge<Content: View>: View {
    @ViewBuilder var content: Content

    var body: some View {
        content
            .font(.system(size: 11, weight: .medium))
            .monospacedDigit()
            .lineLimit(1)
            .padding(.horizontal, 8)
            .frame(height: 24)
            .background(MapGlass.fill, in: Capsule())
            .overlay(Capsule().strokeBorder(MapGlass.edge, lineWidth: 0.5))
    }
}

/// "Now · 14:20", or "40 min ago · 13:40".
private struct FrameBadge: View {
    let timeline: RadarTimeline
    let index: Int
    let labels: TimeLabels

    var body: some View {
        let frame = min(index, timeline.latestIndex)
        let isLatest = frame == timeline.latestIndex
        MapBadge {
            HStack(spacing: 5) {
                Circle()
                    .fill(isLatest ? Color.accentColor : Color.secondary.opacity(0.6))
                    .frame(width: 6, height: 6)
                Text(Self.name(timeline, frame))
                Text(labels.time(timeline.frames[frame].time)).foregroundStyle(.secondary)
            }
        }
        .accessibilityElement(children: .combine)
    }

    static func name(_ timeline: RadarTimeline, _ frame: Int, now: Date = Date()) -> String {
        if frame == timeline.latestIndex {
            return timeline.isLive(now: now) ? "Now" : "Latest image"
        }
        return "\(-timeline.offsetInMinutes(frame)) min ago"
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
                    .rotationEffect(.degrees(direction + 180))
                Text("\(speed) \(WindStream.compassPoint(direction))")
            }
        }
        .help("Wind models agree on for this hour, and where it comes from")
        .accessibilityLabel("Wind: \(speed) from \(WindStream.compassPoint(direction))")
    }
}

private struct MapButtons: View {
    @ObservedObject var store: WeatherStore
    @ObservedObject var radar: RadarStore

    var body: some View {
        VStack(spacing: 6) {
            MapButton(symbol: "plus", help: "Zoom in", isEnabled: radar.canZoomIn) { radar.zoomStep(1) }
            MapButton(symbol: "minus", help: "Zoom out", isEnabled: radar.canZoomOut) { radar.zoomStep(-1) }
            if store.city?.isCurrentLocation == true {
                MapButton(
                    symbol: radar.isCenteredOnLocation ? "location.fill" : "location",
                    help: "Center on your location",
                    tint: radar.isCenteredOnLocation ? Theme.brandMiddle : nil
                ) {
                    radar.centerOnLocation()
                }
            } else {
                MapButton(
                    symbol: "scope",
                    help: "Center on \(store.city?.name ?? "the city")",
                    tint: radar.isCenteredOnLocation ? Theme.brandMiddle : nil
                ) {
                    radar.centerOnLocation()
                }
                MapButton(symbol: "location", help: "Show the radar where you are") { store.useCurrentLocation() }
            }
        }
    }
}

private struct MapButton: View {
    let symbol: String
    let help: String
    var isEnabled = true
    /// Tells that the button is on.
    var tint: Color?
    let action: () -> Void

    @State private var isHovered = false

    var body: some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: 12, weight: .semibold))
                .foregroundStyle(tint ?? .primary)
                .frame(width: 28, height: 28)
                .background(MapGlass.fill, in: Circle())
                .overlay(Circle().strokeBorder(Color.primary.opacity(isHovered ? 0.3 : 0.1), lineWidth: 0.5))
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .disabled(!isEnabled)
        .opacity(isEnabled ? 1 : 0.55)
        .onHover { isHovered = $0 && isEnabled }
        .help(help)
        .accessibilityLabel(help)
    }
}

/// Both ask for their name to be shown on the map.
private struct Attribution: View {
    var body: some View {
        HStack(spacing: 3) {
            Link("© OpenStreetMap", destination: URL(string: "https://www.openstreetmap.org/copyright")!)
            Text("·")
            Link("RainViewer", destination: URL(string: "https://www.rainviewer.com/")!)
        }
        .font(.system(size: 9.5))
        .foregroundStyle(.secondary)
        .tint(.secondary)
        .padding(.horizontal, 6)
        .frame(height: 18)
        .background(MapGlass.fill, in: Capsule())
    }
}

// MARK: - Playback

/// Everything to choose the image of the radar.
private struct PlaybackPanel: View {
    @ObservedObject var radar: RadarStore
    let labels: TimeLabels

    var body: some View {
        HStack(spacing: 10) {
            Button {
                radar.togglePlayback()
            } label: {
                Image(systemName: radar.isPlaying ? "pause.fill" : "play.fill")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(.white)
                    .frame(width: 30, height: 30)
                    .background(Circle().fill(Theme.brandMiddle))
                    .contentShape(Circle())
            }
            .buttonStyle(.plain)
            .disabled(!isAvailable)
            .help(radar.isPlaying ? "Pause (Space)" : "Play the last two hours (Space)")
            .accessibilityLabel(radar.isPlaying ? "Pause" : "Play")

            VStack(spacing: 2) {
                FrameScrubber(radar: radar)
                    .frame(height: 20)
                HStack {
                    Text(firstLabel)
                    Spacer()
                    Text("← → to step")
                    Spacer()
                    Text(lastLabel)
                }
                .font(.system(size: 9.5))
                .monospacedDigit()
                .foregroundStyle(.secondary)
            }

            Button {
                radar.cycleSpeed()
            } label: {
                Text("\(radar.speed)x")
                    .font(.system(size: 11.5, weight: .semibold))
                    .monospacedDigit()
                    .frame(width: 34, height: 26)
                    .background(
                        RoundedRectangle(cornerRadius: 8, style: .continuous).fill(Color.primary.opacity(0.08))
                    )
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(!isAvailable)
            .help("Speed of the animation")
            .accessibilityLabel("Speed: \(radar.speed) times")
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 8)
        .opacity(isAvailable ? 1 : 0.5)
        .card()
    }

    private var isAvailable: Bool {
        (radar.timeline?.frames.count ?? 0) > 1
    }

    private var firstLabel: String {
        guard let timeline = radar.timeline else { return "–" }
        return labels.time(timeline.frames[0].time)
    }

    private var lastLabel: String {
        guard let timeline = radar.timeline else { return "–" }
        return labels.time(timeline.frames[timeline.latestIndex].time)
    }
}

/// One mark per image. Those that are not loaded yet are dimmed.
private struct FrameScrubber: View {
    @ObservedObject var radar: RadarStore

    private static let thumbSize: CGFloat = 14

    var body: some View {
        GeometryReader { proxy in
            let count = radar.timeline?.frames.count ?? 0
            let inset = Self.thumbSize / 2
            let width = max(proxy.size.width - Self.thumbSize, 1)
            let x: (Int) -> CGFloat = { index in
                inset + width * CGFloat(index) / CGFloat(max(count - 1, 1))
            }
            ZStack(alignment: .leading) {
                Capsule()
                    .fill(Color.primary.opacity(0.12))
                    .frame(height: 4)
                    // As far as the edge of the first and last marks.
                    .padding(.horizontal, inset - 2)
                if count > 0 {
                    Capsule()
                        .fill(Theme.brandMiddle)
                        .frame(width: max(x(radar.frameIndex) - inset + 2, 0), height: 4)
                        .offset(x: inset - 2)
                    ForEach(0..<count, id: \.self) { index in
                        Circle()
                            .fill(markColor(index))
                            .frame(width: 4, height: 4)
                            .offset(x: x(index) - 2)
                    }
                    Circle()
                        .fill(Color.white)
                        .overlay(Circle().strokeBorder(Theme.brandMiddle, lineWidth: 2.5))
                        .shadow(color: .black.opacity(0.2), radius: 1.5, y: 0.5)
                        .frame(width: Self.thumbSize, height: Self.thumbSize)
                        .offset(x: x(radar.frameIndex) - inset)
                }
            }
            .frame(maxHeight: .infinity)
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0).onChanged { value in
                    guard count > 1 else { return }
                    let share = (value.location.x - inset) / width
                    let frame = Int((share * CGFloat(count - 1)).rounded())
                    if frame != radar.frameIndex || radar.isPlaying { radar.select(frame: frame) }
                }
            )
        }
        .accessibilityElement()
        .accessibilityLabel("Time of the radar image")
        .accessibilityValue(accessibilityValue)
        .accessibilityAdjustableAction { direction in
            radar.step(direction == .increment ? 1 : -1)
        }
    }

    private func markColor(_ index: Int) -> Color {
        if index <= radar.frameIndex { return .white.opacity(0.75) }
        return Color.primary.opacity(radar.isFrameLoaded(index) ? 0.55 : 0.2)
    }

    private var accessibilityValue: String {
        guard let timeline = radar.timeline else { return "" }
        return FrameBadge.name(timeline, min(radar.frameIndex, timeline.latestIndex))
    }
}

// MARK: - Legend

/// What colors of the radar mean: the more it gets back, the more it rains.
private struct RadarLegend: View {
    let hasMissingTiles: Bool

    /// Colors RainViewer uses for each range of 5 dBZ, from 10 dBZ.
    private static let bands: [UInt32] = [
        0xDED097, 0x88DDEE, 0x00A3E0, 0x0077AA, 0x005588, 0xFFEE00, 0xFFAA00, 0xFF4400, 0xC10000, 0xFFAAFF, 0xFF77FF,
    ]

    var body: some View {
        HStack(spacing: 6) {
            Text("Light")
            HStack(spacing: 0) {
                ForEach(Self.bands, id: \.self) { band in
                    Rectangle().fill(Color(hex: band))
                }
            }
            .frame(width: 110, height: 6)
            .clipShape(Capsule())
            Text("Heavy")
            Spacer(minLength: 8)
            if hasMissingTiles {
                Label("Some images are missing", systemImage: "exclamationmark.triangle")
            } else {
                Text("Radar of the last 2 hours")
            }
        }
        .font(.system(size: 10))
        .foregroundStyle(.secondary)
        .lineLimit(1)
        .accessibilityElement(children: .combine)
    }
}
