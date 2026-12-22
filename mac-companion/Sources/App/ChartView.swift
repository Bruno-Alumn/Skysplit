// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Metric switcher, chart and its legend.
struct ChartSection: View {
    @ObservedObject var store: WeatherStore
    let comparison: Comparison

    @Environment(\.colorScheme) private var scheme

    var body: some View {
        VStack(spacing: 8) {
            Picker("Metric", selection: $store.metric) {
                ForEach(Metric.allCases, id: \.self) { metric in
                    Text(metric.title).tag(metric)
                }
            }
            .pickerStyle(.segmented)
            .labelsHidden()

            VStack(spacing: 4) {
                let data = ChartData(
                    comparison: comparison,
                    models: store.comparedModels,
                    metric: store.metric,
                    formatter: store.formatter,
                    daylight: store.daylight,
                    labels: store.timeLabels,
                    scheme: scheme
                )
                ZStack {
                    ChartCanvas(data: data).equatable()
                    ChartScrubLayer(scrubber: store.scrubber, data: data)
                }
                .frame(height: 178)
                legend
            }
            .padding(.top, 6)
            .padding(.bottom, 8)
            .padding(.horizontal, 6)
            .card()
        }
    }

    private var legend: some View {
        HStack(spacing: 12) {
            HStack(spacing: 5) {
                Line()
                    .stroke(Color.primary.opacity(0.85), style: StrokeStyle(lineWidth: 1.75, dash: [4, 3]))
                    .frame(width: 18, height: 2)
                Text("Consensus")
            }
            HStack(spacing: 5) {
                RoundedRectangle(cornerRadius: 2)
                    .fill(ChartCanvas.bandColor(scheme))
                    .frame(width: 14, height: 8)
                Text("Spread")
            }
            Spacer()
            Text("\(store.metric.name), \(store.formatter.unitLabel(for: store.metric)) · next 48 h")
        }
        .font(.system(size: 10))
        .foregroundStyle(.secondary)
        .padding(.horizontal, 6)
    }

    private struct Line: Shape {
        func path(in rect: CGRect) -> Path {
            var path = Path()
            path.move(to: CGPoint(x: rect.minX, y: rect.midY))
            path.addLine(to: CGPoint(x: rect.maxX, y: rect.midY))
            return path
        }
    }
}

/// Everything the chart draws, in the displayed unit.
struct ChartData: Equatable {
    let comparison: Comparison
    let models: [WeatherModel]
    let metric: Metric
    let formatter: UnitFormatter
    let daylight: [Bool]
    let labels: TimeLabels
    let scheme: ColorScheme

    var hours: Int { comparison.grid.size }

    func value(of model: WeatherModel, at hour: Int) -> Double? {
        comparison.sample(model.id, at: hour)?[metric].map { formatter.convert($0, metric: metric) }
    }

    func envelope(at hour: Int) -> (median: Double, min: Double, max: Double, count: Int)? {
        guard let envelope = comparison.consensus[hour][metric] else { return nil }
        return (
            formatter.convert(envelope.median, metric: metric),
            formatter.convert(envelope.min, metric: metric),
            formatter.convert(envelope.max, metric: metric),
            envelope.count
        )
    }

    var scale: ChartScale {
        let values = models.flatMap { model in
            comparison.grid.indices.compactMap { value(of: model, at: $0) }
        }
        return ChartScale(values: values, metric: metric)
    }
}

/// Maps hours and values to points.
struct ChartGeometry {
    let plot: CGRect
    let hours: Int
    let scale: ChartScale

    init(size: CGSize, hours: Int, scale: ChartScale) {
        plot = CGRect(x: 30, y: 8, width: max(size.width - 38, 1), height: max(size.height - 28, 1))
        self.hours = hours
        self.scale = scale
    }

    func x(_ hour: Double) -> CGFloat {
        plot.minX + plot.width * hour / Double(max(hours - 1, 1))
    }

    func y(_ value: Double) -> CGFloat {
        plot.maxY - plot.height * (value - scale.lower) / (scale.upper - scale.lower)
    }

    func hour(at x: CGFloat) -> Int {
        let position = (x - plot.minX) / plot.width * Double(max(hours - 1, 1))
        return min(max(Int(position.rounded()), 0), max(hours - 1, 0))
    }
}

/// Lines of the models, their spread and their consensus. Drawn once per change of data: the pointer has its own
/// layer above.
struct ChartCanvas: View, Equatable {
    let data: ChartData

    static func bandColor(_ scheme: ColorScheme) -> Color {
        Theme.brandMiddle.opacity(scheme == .dark ? 0.26 : 0.16)
    }

    var body: some View {
        Canvas { context, size in
            let geometry = ChartGeometry(size: size, hours: data.hours, scale: data.scale)
            drawNights(&context, geometry)
            drawAxes(&context, geometry)
            drawBand(&context, geometry)
            for model in data.models {
                let values = (0..<data.hours).map { data.value(of: model, at: $0) }
                stroke(
                    values, &context, geometry,
                    color: model.color(data.scheme),
                    style: StrokeStyle(lineWidth: 1.5, lineCap: .round, lineJoin: .round)
                )
            }
            stroke(
                (0..<data.hours).map { data.envelope(at: $0)?.median }, &context, geometry,
                color: .primary.opacity(0.85),
                style: StrokeStyle(lineWidth: 1.75, lineCap: .round, lineJoin: .round, dash: [4, 3])
            )
        }
        .accessibilityLabel("Forecast of each model hour by hour. The table below has the same data.")
    }

    /// One band per night rather than one per hour, which would leave seams.
    private func drawNights(_ context: inout GraphicsContext, _ geometry: ChartGeometry) {
        var nightStart: Int?
        for hour in 0..<data.hours {
            let isNight = hour < data.hours - 1 && data.daylight.indices.contains(hour) && !data.daylight[hour]
            if isNight {
                if nightStart == nil { nightStart = hour }
            } else if let start = nightStart {
                let rect = CGRect(
                    x: geometry.x(Double(start)),
                    y: geometry.plot.minY,
                    width: geometry.x(Double(hour)) - geometry.x(Double(start)),
                    height: geometry.plot.height
                )
                context.fill(Path(rect), with: .color(.primary.opacity(0.05)))
                nightStart = nil
            }
        }
    }

    private func drawAxes(_ context: inout GraphicsContext, _ geometry: ChartGeometry) {
        let plot = geometry.plot
        let scale = geometry.scale
        for tick in scale.ticks {
            let y = geometry.y(tick)
            var line = Path()
            line.move(to: CGPoint(x: plot.minX, y: y))
            line.addLine(to: CGPoint(x: plot.maxX, y: y))
            context.stroke(line, with: .color(.primary.opacity(0.09)), lineWidth: 0.5)
            context.draw(
                axisText(UnitFormatter.fixed(tick, scale.decimals)),
                at: CGPoint(x: plot.minX - 5, y: y),
                anchor: .trailing
            )
        }

        // Labels along the bottom never overlap: days come first, then "Now", then the hours that still fit.
        let labelY = plot.maxY + 10
        var occupied: [ClosedRange<CGFloat>] = []
        func place(_ text: Text, centeredAt x: CGFloat) {
            let resolved = context.resolve(text)
            let width = resolved.measure(in: CGSize(width: 200, height: 40)).width
            let minX = min(max(x - width / 2, plot.minX), plot.maxX + 8 - width)
            let range = (minX - 4)...(minX + width + 4)
            if occupied.contains(where: { $0.overlaps(range) }) { return }
            occupied.append(range)
            context.draw(resolved, at: CGPoint(x: minX, y: labelY), anchor: .leading)
        }

        let hours = (1..<max(data.hours, 1)).map { hour in
            (x: geometry.x(Double(hour)), time: data.comparison.grid.time(at: hour))
        }
        for hour in hours where data.labels.hourOfDay(hour.time) == 0 {
            var line = Path()
            line.move(to: CGPoint(x: hour.x, y: plot.minY))
            line.addLine(to: CGPoint(x: hour.x, y: plot.maxY + 3))
            context.stroke(line, with: .color(.primary.opacity(0.22)), lineWidth: 0.5)
            let day = Text(data.labels.weekday(hour.time))
                .font(.system(size: 9.5, weight: .semibold))
                .foregroundColor(.primary)
            place(day, centeredAt: hour.x)
        }
        place(axisText("Now"), centeredAt: plot.minX)
        for hour in hours where data.labels.hourOfDay(hour.time) % 6 == 0 {
            place(axisText(data.labels.hour(hour.time)), centeredAt: hour.x)
        }
    }

    private func axisText(_ text: String) -> Text {
        Text(text)
            .font(.system(size: 9.5))
            .monospacedDigit()
            .foregroundColor(.secondary)
    }

    /// Area between the lowest and the highest model, where at least two of them have data.
    private func drawBand(_ context: inout GraphicsContext, _ geometry: ChartGeometry) {
        var run: [(hour: Int, min: Double, max: Double)] = []
        func flush() {
            defer { run = [] }
            guard run.count >= 2 else { return }
            var path = Path()
            path.move(to: CGPoint(x: geometry.x(Double(run[0].hour)), y: geometry.y(run[0].max)))
            for point in run.dropFirst() {
                path.addLine(to: CGPoint(x: geometry.x(Double(point.hour)), y: geometry.y(point.max)))
            }
            for point in run.reversed() {
                path.addLine(to: CGPoint(x: geometry.x(Double(point.hour)), y: geometry.y(point.min)))
            }
            path.closeSubpath()
            context.fill(path, with: .color(Self.bandColor(data.scheme)))
        }

        for hour in 0..<data.hours {
            if let envelope = data.envelope(at: hour), envelope.count >= 2 {
                run.append((hour, envelope.min, envelope.max))
            } else {
                flush()
            }
        }
        flush()
    }

    /// A line that is interrupted where values are missing.
    private func stroke(
        _ values: [Double?],
        _ context: inout GraphicsContext,
        _ geometry: ChartGeometry,
        color: Color,
        style: StrokeStyle
    ) {
        var path = Path()
        var isDrawing = false
        for (hour, value) in values.enumerated() {
            guard let value else {
                isDrawing = false
                continue
            }
            let point = CGPoint(x: geometry.x(Double(hour)), y: geometry.y(value))
            if isDrawing {
                path.addLine(to: point)
            } else {
                path.move(to: point)
                // A lonely hour would be invisible otherwise.
                path.addLine(to: point)
                isDrawing = true
            }
        }
        context.stroke(path, with: .color(color), style: style)
    }
}

/// Follows the pointer: a rule, a dot on each line and the values of that hour.
struct ChartScrubLayer: View {
    @ObservedObject var scrubber: Scrubber
    let data: ChartData

    private static let tooltipWidth: CGFloat = 156

    var body: some View {
        GeometryReader { proxy in
            let geometry = ChartGeometry(size: proxy.size, hours: data.hours, scale: data.scale)
            ZStack(alignment: .topLeading) {
                Color.clear
                if let hour = scrubber.hour, hour < data.hours {
                    Canvas { context, _ in
                        drawMarkers(&context, geometry, hour: hour)
                    }
                    ChartTooltip(data: data, hour: hour)
                        .frame(width: Self.tooltipWidth)
                        .offset(x: tooltipX(geometry, hour: hour, width: proxy.size.width), y: 2)
                }
            }
            .contentShape(Rectangle())
            .onContinuousHover { phase in
                switch phase {
                case let .active(location): hover(geometry.hour(at: location.x))
                case .ended: hover(nil)
                }
            }
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { hover(geometry.hour(at: $0.location.x)) }
                    // A click keeps the hour selected after the pointer has left. A second click releases it.
                    .onEnded { scrubber.togglePin(geometry.hour(at: $0.location.x)) }
            )
        }
    }

    private func hover(_ hour: Int?) {
        if scrubber.hovered != hour { scrubber.hovered = hour }
    }

    /// On the side of the rule that has more room.
    private func tooltipX(_ geometry: ChartGeometry, hour: Int, width: CGFloat) -> CGFloat {
        let x = geometry.x(Double(hour))
        let gap: CGFloat = 10
        return x < geometry.plot.midX
            ? min(x + gap, width - Self.tooltipWidth)
            : max(x - gap - Self.tooltipWidth, 0)
    }

    private func drawMarkers(_ context: inout GraphicsContext, _ geometry: ChartGeometry, hour: Int) {
        let x = geometry.x(Double(hour))
        var rule = Path()
        rule.move(to: CGPoint(x: x, y: geometry.plot.minY))
        rule.addLine(to: CGPoint(x: x, y: geometry.plot.maxY))
        context.stroke(rule, with: .color(.primary.opacity(0.55)), lineWidth: 1)

        let halo = Color(nsColor: .windowBackgroundColor)
        for model in data.models {
            guard let value = data.value(of: model, at: hour) else { continue }
            let dot = Path(ellipseIn: CGRect(x: x - 3.5, y: geometry.y(value) - 3.5, width: 7, height: 7))
            context.fill(dot, with: .color(model.color(data.scheme)))
            context.stroke(dot, with: .color(halo), lineWidth: 1)
        }
        if let envelope = data.envelope(at: hour) {
            let dot = Path(ellipseIn: CGRect(x: x - 4, y: geometry.y(envelope.median) - 4, width: 8, height: 8))
            context.fill(dot, with: .color(halo))
            context.stroke(dot, with: .color(.primary), lineWidth: 1.75)
        }
    }
}

/// Value of every model and their consensus for one hour.
private struct ChartTooltip: View {
    let data: ChartData
    let hour: Int

    var body: some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(data.labels.dayTime(data.comparison.grid.time(at: hour)))
                .font(.system(size: 11, weight: .semibold))
                .padding(.bottom, 1)
            ForEach(data.models) { model in
                row(model.shortName, value(of: model)) {
                    Circle().fill(model.color(data.scheme))
                }
            }
            Divider()
            let consensus = data.comparison.consensus[hour]
            row("Consensus", consensus[data.metric].map { detailed($0.median) }, isStrong: true) {
                Circle().strokeBorder(Color.primary, lineWidth: 1.5)
            }
            if let envelope = consensus[data.metric], envelope.count >= 2 {
                row("Spread", data.formatter.delta(envelope.spread, metric: data.metric)) {
                    RoundedRectangle(cornerRadius: 1.5).fill(ChartCanvas.bandColor(data.scheme))
                }
            }
            if data.metric == .rain, let rain = consensus.rainAgreement {
                row("See rain", "\(rain.rainyModels)/\(rain.totalModels)") {
                    Image(systemName: "drop.fill").resizable().scaledToFit().foregroundStyle(.secondary)
                }
            }
        }
        .font(.system(size: 11))
        .monospacedDigit()
        .padding(8)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .strokeBorder(Color.primary.opacity(0.12), lineWidth: 0.5)
        )
        .shadow(color: .black.opacity(0.18), radius: 8, y: 2)
        .allowsHitTesting(false)
    }

    private func value(of model: WeatherModel) -> String? {
        data.comparison.sample(model.id, at: hour)?[data.metric].map(detailed)
    }

    private func detailed(_ value: Double) -> String {
        data.formatter.detailed(value, metric: data.metric)
    }

    private func row<Marker: View>(
        _ name: String,
        _ value: String?,
        isStrong: Bool = false,
        @ViewBuilder marker: () -> Marker
    ) -> some View {
        HStack(spacing: 6) {
            marker().frame(width: 8, height: 8)
            Text(name).foregroundStyle(isStrong ? .primary : .secondary)
            Spacer(minLength: 4)
            Text(value ?? "–").fontWeight(isStrong ? .semibold : .regular)
        }
        .lineLimit(1)
    }
}
