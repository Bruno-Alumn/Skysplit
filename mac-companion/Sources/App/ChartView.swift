// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Metric switcher, chart and its legend.
struct ChartSection: View {
    @ObservedObject var store: WeatherStore
    let comparison: Comparison

    @State private var focusedModelID: String?
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    init(store: WeatherStore, comparison: Comparison) {
        self.store = store
        self.comparison = comparison
        _focusedModelID = State(initialValue: store.scrubber.focusedModelID)
    }

    var body: some View {
        let focusedID = focusedModelID.flatMap { id in
            store.comparedModels.contains(where: { $0.id == id }) ? id : nil
        }
        VStack(spacing: 8) {
            SegmentedBar(
                items: Metric.allCases,
                selection: $store.metric,
                focusTarget: { $0 == .temperature ? .metricSegment : nil },
                title: \.title
            )

            ChartPlotCard(
                comparison: comparison,
                models: store.comparedModels,
                metric: store.metric,
                formatter: store.formatter,
                daylight: store.activeDaylight,
                labels: store.timeLabels,
                selectedDay: store.selectedDay,
                scheme: scheme,
                contrast: effectiveContrast,
                focusedModelID: focusedID,
                scrubber: store.scrubber,
                onClearDay: { store.clearDaySelection() }
            )
            .equatable()
        }
        .onReceive(
            store.scrubber.$hoveredModelID
                .combineLatest(store.scrubber.$pinnedModelID)
                .map { $0 ?? $1 }
                .removeDuplicates()
        ) { next in
            if focusedModelID != next { focusedModelID = next }
        }
    }
}

/// Equatable plot card isolating `ChartData` construction from unrelated `WeatherStore` mutations
/// (`cityGlances`, `isRefreshing`, `exportNotice`, `cacheDiagnostics`, etc.).
private struct ChartPlotCard: View, Equatable {
    let comparison: Comparison
    let models: [WeatherModel]
    let metric: Metric
    let formatter: UnitFormatter
    let daylight: [Bool]
    let labels: TimeLabels
    let selectedDay: DailyOutlook?
    let scheme: ColorScheme
    let contrast: ColorSchemeContrast
    let focusedModelID: String?
    let scrubber: Scrubber
    let onClearDay: () -> Void

    static func == (lhs: ChartPlotCard, rhs: ChartPlotCard) -> Bool {
        lhs.comparison == rhs.comparison
            && lhs.models == rhs.models
            && lhs.metric == rhs.metric
            && lhs.formatter == rhs.formatter
            && lhs.daylight == rhs.daylight
            && lhs.labels == rhs.labels
            && lhs.selectedDay == rhs.selectedDay
            && lhs.scheme == rhs.scheme
            && lhs.contrast == rhs.contrast
            && lhs.focusedModelID == rhs.focusedModelID
    }

    var body: some View {
        let data = ChartData(
            comparison: comparison,
            models: models,
            metric: metric,
            formatter: formatter,
            daylight: daylight,
            labels: labels,
            horizonLabel: horizonLabel,
            scheme: scheme,
            contrast: contrast,
            focusedModelID: focusedModelID
        )
        VStack(spacing: 4) {
            if let selectedDay {
                dayBanner(selectedDay)
            }
            if let focusedModelID, let model = models.first(where: { $0.id == focusedModelID }) {
                FocusedModelBanner(
                    model: model,
                    comparison: comparison,
                    metric: metric,
                    formatter: formatter,
                    scrubber: scrubber
                )
            }
            ZStack {
                ChartCanvas(data: data).equatable()
                    .accessibilityHidden(true)
                ChartScrubLayer(scrubber: scrubber, data: data)
            }
            .environment(\.layoutDirection, .leftToRight)
            .frame(height: CGFloat(ChartLayout.recommendedChartHeight(modelCount: data.models.count)))
            legend(hasGusts: data.hasGusts)
        }
        .padding(.top, 6)
        .padding(.bottom, 8)
        .padding(.horizontal, 6)
        .card()
    }

    private func dayBanner(_ day: DailyOutlook) -> some View {
        let dayLabel = day.hours.lowerBound == 0 ? "Today (next 24\u{00A0}h)" : labels.weekday(day.start)
        return HStack(spacing: 6) {
            Circle()
                .fill(Theme.accent(scheme))
                .frame(width: 6, height: 6)
                .accessibilityHidden(true)
            Text("Inspecting \(dayLabel)")
                .font(.system(size: 11, weight: .semibold))
                .foregroundStyle(.primary)
                .accessibilityAddTraits(.isHeader)
            Spacer(minLength: 4)
            Button(action: onClearDay) {
                HStack(spacing: 3) {
                    Text("Back to 48\u{00A0}h")
                    Image(systemName: "xmark")
                        .font(.system(size: 8.5, weight: .bold))
                }
                .font(.system(size: 10.5, weight: .medium))
                .foregroundStyle(Theme.accent(scheme))
                .padding(.horizontal, 7)
                .padding(.vertical, 2.5)
                .background(Capsule().fill(Theme.accent(scheme).opacity(scheme == .dark ? 0.18 : 0.11)))
                .contentShape(Capsule())
            }
            .buttonStyle(.plain)
            .keyboardFocusRing(isCapsule: true)
            .help("Return the chart and hourly table to the next 48 hours")
            .accessibilityLabel("Back to 48 hour view")
        }
        .padding(.horizontal, 6)
        .padding(.top, 2)
    }

    private var horizonLabel: String {
        if let day = selectedDay {
            return day.hours.lowerBound == 0 ? "next 24 h" : labels.weekday(day.start)
        }
        return "next 48 h"
    }

    private func legend(hasGusts: Bool) -> some View {
        HStack(spacing: 10) {
            HStack(spacing: 5) {
                Line()
                    .stroke(Color.primary.opacity(0.92), style: StrokeStyle(lineWidth: 2, lineCap: .round))
                    .frame(width: 14, height: 2)
                Text("Consensus")
            }
            HStack(spacing: 5) {
                RoundedRectangle(cornerRadius: 2)
                    .fill(ChartCanvas.bandColor(scheme, contrast: contrast))
                    .overlay(
                        RoundedRectangle(cornerRadius: 2)
                            .strokeBorder(
                                contrast == .increased ? Theme.accent(scheme).opacity(0.55) : Color.clear,
                                lineWidth: 0.75
                            )
                    )
                    .frame(width: 12, height: 8)
                Text("Spread")
            }
            if metric == .wind && hasGusts {
                HStack(spacing: 4) {
                    Diamond()
                        .stroke(Color.secondary, lineWidth: 1.2)
                        .frame(width: 6.5, height: 6.5)
                    Text("Gusts")
                }
            }
            Spacer()
            Text("\(metric.name), \(formatter.unitLabel(for: metric)) · \(horizonLabel)")
        }
        .font(.system(size: 10))
        .foregroundStyle(.secondary)
        .lineLimit(1)
        .padding(.horizontal, 6)
    }

    private struct Diamond: Shape {
        func path(in rect: CGRect) -> Path {
            var path = Path()
            path.move(to: CGPoint(x: rect.midX, y: rect.minY))
            path.addLine(to: CGPoint(x: rect.maxX, y: rect.midY))
            path.addLine(to: CGPoint(x: rect.midX, y: rect.maxY))
            path.addLine(to: CGPoint(x: rect.minX, y: rect.midY))
            path.closeSubpath()
            return path
        }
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

/// Isolated subview so pointer scrubbing updates only the banner when a model is focused,
/// without rebuilding `ChartData` on every mouse move.
private struct FocusedModelBanner: View {
    let model: WeatherModel
    let comparison: Comparison
    let metric: Metric
    let formatter: UnitFormatter
    @ObservedObject var scrubber: Scrubber

    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let hour = min(scrubber.hour ?? 0, max(comparison.grid.size - 1, 0))
        let modelVal = comparison.sample(model.id, at: hour).flatMap {
            ConsensusEngine.sanitizedMetricValue($0, metric: metric)
        }
        let consensusVal = comparison.consensus.indices.contains(hour) ? comparison.consensus[hour][metric]?.median : nil
        let delta = ConsensusEngine.modelDelta(in: comparison, modelID: model.id, metric: metric, at: hour)
        let color = model.color(scheme)
        let isPinned = scrubber.pinnedModelID == model.id

        let summaryText: String = {
            if let modelVal, let consensusVal, let delta {
                let m = formatter.detailed(modelVal, metric: metric)
                let c = formatter.detailed(consensusVal, metric: metric)
                let d = formatter.signedDelta(delta, metric: metric)
                return "\(model.shortName) \(m) · \(d) vs consensus (\(c))"
            }
            return "\(model.shortName) · No data at this hour"
        }()

        HStack(spacing: 6) {
            Circle()
                .fill(color)
                .frame(width: 6.5, height: 6.5)
                .accessibilityHidden(true)
            Text(summaryText)
                .font(.system(size: 10.5, weight: .semibold))
                .monospacedDigit()
                .foregroundStyle(.primary)
                .lineLimit(1)
            Spacer(minLength: 4)
            if isPinned {
                Button {
                    scrubber.pinnedModelID = nil
                } label: {
                    Image(systemName: "xmark")
                        .font(.system(size: 8.5, weight: .bold))
                        .foregroundStyle(.secondary)
                        .frame(width: 16, height: 16)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .keyboardFocusRing(isCapsule: true)
                .help("Clear model comparison")
                .accessibilityLabel("Clear model comparison")
            }
        }
        .padding(.horizontal, 8)
        .padding(.vertical, 3.5)
        .background(Capsule().fill(color.opacity(scheme == .dark ? 0.18 : 0.11)))
        .overlay(Capsule().strokeBorder(color.opacity(scheme == .dark ? 0.42 : 0.28), lineWidth: 0.5))
        .padding(.horizontal, 4)
        .padding(.top, 1)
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
    let horizonLabel: String
    let scheme: ColorScheme
    let contrast: ColorSchemeContrast
    let focusedModelID: String?
    /// Precomputed once per data update so pointer hovering never rescans all models × hours.
    let scale: ChartScale
    /// Precomputed concise VoiceOver chart summary.
    let accessibilitySummary: String
    /// Wind gust consensus medians (displayed unit) when `metric == .wind`.
    let gustMedians: [Double?]
    /// Wind gust consensus medians in raw m/s for severity tinting.
    let gustMediansMs: [Double?]
    let hasGusts: Bool

    init(
        comparison: Comparison,
        models: [WeatherModel],
        metric: Metric,
        formatter: UnitFormatter,
        daylight: [Bool],
        labels: TimeLabels,
        horizonLabel: String = "next 48 h",
        scheme: ColorScheme,
        contrast: ColorSchemeContrast = .standard,
        focusedModelID: String?
    ) {
        self.comparison = comparison
        self.models = models
        self.metric = metric
        self.formatter = formatter
        self.daylight = daylight
        self.labels = labels
        self.horizonLabel = horizonLabel
        self.scheme = scheme
        self.contrast = contrast
        self.focusedModelID = focusedModelID

        var values: [Double] = []
        values.reserveCapacity(models.count * comparison.grid.size + comparison.grid.size)
        for model in models {
            for hour in comparison.grid.indices {
                if let sample = comparison.sample(model.id, at: hour),
                   let raw = ConsensusEngine.sanitizedMetricValue(sample, metric: metric) {
                    let converted = formatter.convert(raw, metric: metric)
                    if converted.isFinite { values.append(converted) }
                }
            }
        }
        var gusts: [Double?] = []
        var gustsMs: [Double?] = []
        var foundGusts = false
        if metric == .wind {
            gusts.reserveCapacity(comparison.grid.size)
            gustsMs.reserveCapacity(comparison.grid.size)
            for hour in comparison.grid.indices {
                let c = comparison.consensus[hour]
                if let gEnv = c.windGusts, gEnv.median.isFinite {
                    let gVal = formatter.convert(gEnv.median, metric: .wind)
                    let gMax = gEnv.max.isFinite ? formatter.convert(gEnv.max, metric: .wind) : gVal
                    if gVal.isFinite {
                        gusts.append(gVal)
                        gustsMs.append(gEnv.median)
                        values.append(gVal)
                        if gMax.isFinite, gMax <= gVal * 1.35 {
                            values.append(gMax)
                        }
                        let sustainedMs = c[.wind]?.median ?? 0
                        if gEnv.median > sustainedMs + 0.5 {
                            foundGusts = true
                        }
                    } else {
                        gusts.append(nil)
                        gustsMs.append(nil)
                    }
                } else {
                    gusts.append(nil)
                    gustsMs.append(nil)
                }
            }
        }
        self.gustMedians = gusts
        self.gustMediansMs = gustsMs
        self.hasGusts = foundGusts
        let rainMinSpan: Double? = (metric == .rain && formatter.precipitation == .inches) ? 0.1 : nil
        self.scale = ChartScale(values: values, metric: metric, minSpan: rainMinSpan)
        self.accessibilitySummary = ChartLayout.chartSummary(
            comparison: comparison,
            metric: metric,
            formatter: formatter,
            labels: labels,
            horizonLabel: horizonLabel,
            modelCount: models.count
        )
    }

    var hours: Int { comparison.grid.size }

    func value(of model: WeatherModel, at hour: Int) -> Double? {
        guard let sample = comparison.sample(model.id, at: hour),
              let raw = ConsensusEngine.sanitizedMetricValue(sample, metric: metric) else { return nil }
        let converted = formatter.convert(raw, metric: metric)
        return converted.isFinite ? converted : nil
    }

    func envelope(at hour: Int) -> (median: Double, min: Double, max: Double, count: Int)? {
        guard comparison.consensus.indices.contains(hour),
              let envelope = comparison.consensus[hour][metric],
              envelope.median.isFinite, envelope.min.isFinite, envelope.max.isFinite else { return nil }
        let med = formatter.convert(envelope.median, metric: metric)
        let lo = formatter.convert(envelope.min, metric: metric)
        let hi = formatter.convert(envelope.max, metric: metric)
        guard med.isFinite, lo.isFinite, hi.isFinite else { return nil }
        return (med, lo, hi, envelope.count)
    }
}

/// Maps hours and values to points.
struct ChartGeometry {
    let plot: CGRect
    let hours: Int
    let scale: ChartScale

    /// Computes left axis inset from the widest formatted tick label so extreme labels
    /// (`−40`, `122`, `200`, `8.00`, `0.05`) never clip on the left edge.
    static func leftInset(for scale: ChartScale) -> CGFloat {
        let maxChars = scale.ticks
            .map { UnitFormatter.fixed($0, scale.decimals).count }
            .max() ?? 2
        return max(34, ceil(CGFloat(maxChars) * 6.5 + 12))
    }

    init(size: CGSize, hours: Int, scale: ChartScale) {
        let left = min(Self.leftInset(for: scale), max(size.width * 0.32, 28))
        plot = CGRect(x: left, y: 10, width: max(size.width - left - 8, 1), height: max(size.height - 30, 1))
        self.hours = hours
        self.scale = scale
    }

    func x(_ hour: Double) -> CGFloat {
        guard hours > 1 else { return plot.midX }
        return plot.minX + plot.width * hour / Double(hours - 1)
    }

    func y(_ value: Double) -> CGFloat {
        let span = max(scale.upper - scale.lower, 1e-6)
        let safeValue = value.isFinite ? value : scale.lower
        let raw = plot.maxY - plot.height * (safeValue - scale.lower) / span
        guard raw.isFinite else { return plot.maxY }
        return min(max(raw, plot.minY), plot.maxY)
    }

    func hour(at x: CGFloat) -> Int {
        guard hours > 1 else { return 0 }
        let position = (x - plot.minX) / plot.width * Double(hours - 1)
        guard position.isFinite else { return 0 }
        return min(max(Int(position.rounded()), 0), hours - 1)
    }
}

/// Lines of the models, their spread and their consensus. Drawn once per change of data: the pointer has its own
/// layer above.
struct ChartCanvas: View, Equatable {
    let data: ChartData

    static func bandColor(_ scheme: ColorScheme, contrast: ColorSchemeContrast = .standard) -> Color {
        if contrast == .increased {
            return Theme.accent(scheme).opacity(scheme == .dark ? 0.30 : 0.22)
        }
        return Theme.accent(scheme).opacity(scheme == .dark ? 0.22 : 0.14)
    }

    var body: some View {
        Canvas { context, size in
            guard size.width > 24, size.height > 24 else { return }
            let geometry = ChartGeometry(size: size, hours: data.hours, scale: data.scale)
            drawNights(&context, geometry)
            drawAxes(&context, geometry)
            drawBand(&context, geometry)
            if data.metric == .wind && data.hasGusts {
                drawWindGustEnvelope(&context, geometry)
            }
            if let focusedModel = data.focusedModelID.flatMap({ id in data.models.first(where: { $0.id == id }) }) {
                drawDeltaRibbon(for: focusedModel, &context, geometry)
            }
            for model in data.models where model.id != data.focusedModelID {
                let values = (0..<data.hours).map { data.value(of: model, at: $0) }
                let normalAlpha = data.contrast == .increased ? 0.88 : 0.70
                let alpha = data.focusedModelID == nil ? normalAlpha : 0.22
                let strokeWidth: CGFloat = data.contrast == .increased ? 1.5 : 1.25
                stroke(
                    values, &context, geometry,
                    color: model.color(data.scheme).opacity(alpha),
                    style: StrokeStyle(lineWidth: strokeWidth, lineCap: .round, lineJoin: .round)
                )
            }
            stroke(
                (0..<data.hours).map { data.envelope(at: $0)?.median }, &context, geometry,
                color: .primary.opacity(0.92),
                style: StrokeStyle(lineWidth: 2.0, lineCap: .round, lineJoin: .round)
            )
            if let focusedModel = data.focusedModelID.flatMap({ id in data.models.first(where: { $0.id == id }) }) {
                let values = (0..<data.hours).map { data.value(of: focusedModel, at: $0) }
                stroke(
                    values, &context, geometry,
                    color: focusedModel.color(data.scheme),
                    style: StrokeStyle(lineWidth: 2.25, lineCap: .round, lineJoin: .round)
                )
            }
        }
        .accessibilityLabel("Forecast of each model hour by hour. The table below has the same data.")
    }

    /// Dashed wind gust ceiling, subtle whiskers, and geometric diamond markers on the Wind chart.
    private func drawWindGustEnvelope(_ context: inout GraphicsContext, _ geometry: ChartGeometry) {
        stroke(
            data.gustMedians, &context, geometry,
            color: .secondary.opacity(data.scheme == .dark ? 0.60 : 0.50),
            style: StrokeStyle(lineWidth: 1.15, lineCap: .round, lineJoin: .round, dash: [3, 3])
        )

        let halo = Theme.canvasHalo(data.scheme)
        let markerStep = data.hours <= 26 ? 2 : 3
        let r: CGFloat = 2.6
        for hour in 0..<data.hours {
            guard let g = data.gustMedians[hour],
                  let s = data.envelope(at: hour)?.median,
                  let gMs = data.gustMediansMs[hour],
                  g > s + 0.4 else { continue }
            let prevG = hour > 0 ? data.gustMedians[hour - 1] : nil
            let nextG = hour + 1 < data.hours ? data.gustMedians[hour + 1] : nil
            let isPeak = prevG.map { g >= $0 } == true && nextG.map { g > $0 } == true
            guard isPeak || hour % markerStep == 0 else { continue }

            let x = geometry.x(Double(hour))
            let gy = min(max(geometry.y(g), geometry.plot.minY), geometry.plot.maxY)
            let sy = min(max(geometry.y(s), geometry.plot.minY), geometry.plot.maxY)
            let tint = Self.gustTint(forMs: gMs, scheme: data.scheme)

            var whisker = Path()
            whisker.move(to: CGPoint(x: x, y: sy))
            whisker.addLine(to: CGPoint(x: x, y: gy))
            context.stroke(whisker, with: .color(tint.opacity(data.scheme == .dark ? 0.34 : 0.26)), lineWidth: 0.9)

            let diamond = Self.diamondPath(center: CGPoint(x: x, y: gy), radius: r)
            context.fill(diamond, with: .color(halo))
            context.stroke(diamond, with: .color(tint.opacity(0.88)), lineWidth: 1.15)
        }
    }

    static func gustTint(forMs ms: Double, scheme: ColorScheme) -> Color {
        if ms >= 20.8 { return Theme.color(for: .low, scheme: scheme) }
        if ms >= 13.9 { return Theme.color(for: .medium, scheme: scheme) }
        return .secondary
    }

    static func diamondPath(center: CGPoint, radius: CGFloat) -> Path {
        var p = Path()
        p.move(to: CGPoint(x: center.x, y: center.y - radius))
        p.addLine(to: CGPoint(x: center.x + radius, y: center.y))
        p.addLine(to: CGPoint(x: center.x, y: center.y + radius))
        p.addLine(to: CGPoint(x: center.x - radius, y: center.y))
        p.closeSubpath()
        return p
    }

    /// Translucent shaded area between the focused model curve and consensus median.
    private func drawDeltaRibbon(for model: WeatherModel, _ context: inout GraphicsContext, _ geometry: ChartGeometry) {
        var run: [(hour: Int, model: Double, consensus: Double)] = []
        let fillColor = model.color(data.scheme).opacity(data.scheme == .dark ? 0.20 : 0.14)
        func flush() {
            defer { run = [] }
            guard run.count >= 2 else { return }
            var path = Path()
            path.move(to: CGPoint(x: geometry.x(Double(run[0].hour)), y: geometry.y(run[0].model)))
            for pt in run.dropFirst() {
                path.addLine(to: CGPoint(x: geometry.x(Double(pt.hour)), y: geometry.y(pt.model)))
            }
            for pt in run.reversed() {
                path.addLine(to: CGPoint(x: geometry.x(Double(pt.hour)), y: geometry.y(pt.consensus)))
            }
            path.closeSubpath()
            context.fill(path, with: .color(fillColor))
        }
        for hour in 0..<data.hours {
            if let m = data.value(of: model, at: hour), let c = data.envelope(at: hour)?.median {
                run.append((hour, m, c))
            } else {
                flush()
            }
        }
        flush()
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
                context.fill(Path(rect), with: .color(.primary.opacity(data.scheme == .dark ? 0.06 : 0.045)))
                nightStart = nil
            }
        }
    }

    private func drawAxes(_ context: inout GraphicsContext, _ geometry: ChartGeometry) {
        let plot = geometry.plot
        let scale = geometry.scale
        let gridOpacity = data.contrast == .increased ? 0.18 : 0.09
        let midnightOpacity = data.contrast == .increased ? 0.38 : 0.22
        for tick in scale.ticks {
            let y = geometry.y(tick)
            var line = Path()
            line.move(to: CGPoint(x: plot.minX, y: y))
            line.addLine(to: CGPoint(x: plot.maxX, y: y))
            context.stroke(line, with: .color(.primary.opacity(gridOpacity)), lineWidth: data.contrast == .increased ? 0.75 : 0.5)
            context.draw(
                axisText(UnitFormatter.fixed(tick, scale.decimals)),
                at: CGPoint(x: plot.minX - 6, y: y),
                anchor: .trailing
            )
        }

        // Labels along the bottom never overlap: days come first, then the start label, then the hours that still fit.
        let labelY = plot.maxY + 10
        var occupied: [ClosedRange<CGFloat>] = []
        func place(_ text: Text, centeredAt x: CGFloat) {
            let resolved = context.resolve(text)
            let width = resolved.measure(in: CGSize(width: 200, height: 40)).width
            let minX = CGFloat(ChartLayout.clampedLabelX(
                centerX: Double(x),
                labelWidth: Double(width),
                minX: Double(plot.minX),
                maxX: Double(plot.maxX + 6)
            ))
            let range = (minX - 4)...(minX + width + 4)
            if occupied.contains(where: { $0.overlaps(range) }) { return }
            occupied.append(range)
            context.draw(resolved, at: CGPoint(x: minX, y: labelY), anchor: .leading)
        }

        let hours = (0..<data.hours).map { hour in
            (index: hour, x: geometry.x(Double(hour)), time: data.comparison.grid.time(at: hour))
        }
        let step = data.hours <= 26 ? 3 : 6
        for hour in hours where hour.index > 0 && data.labels.hourOfDay(hour.time) == 0 {
            var line = Path()
            line.move(to: CGPoint(x: hour.x, y: plot.minY))
            line.addLine(to: CGPoint(x: hour.x, y: plot.maxY + 3))
            context.stroke(line, with: .color(.primary.opacity(midnightOpacity)), lineWidth: data.contrast == .increased ? 0.85 : 0.5)
            let day = Text(data.labels.weekday(hour.time))
                .font(.system(size: 9.5, weight: .semibold))
                .styled(.primary)
            place(day, centeredAt: hour.x)
        }
        if let first = hours.first {
            let firstLabel = data.labels.hourOfDay(first.time) == 0
                ? Text(data.labels.weekday(first.time)).font(.system(size: 9.5, weight: .semibold)).styled(.primary)
                : axisText(data.hours > 26 ? "Now" : data.labels.hour(first.time))
            place(firstLabel, centeredAt: plot.minX)
        }
        for hour in hours where hour.index > 0 && data.labels.hourOfDay(hour.time) % step == 0 {
            place(axisText(data.labels.hour(hour.time)), centeredAt: hour.x)
        }
    }

    private func axisText(_ text: String) -> Text {
        Text(text)
            .font(.system(size: 9.5))
            .monospacedDigit()
            .styled(.secondary)
    }

    /// Area between the lowest and the highest model, where at least two of them have data.
    private func drawBand(_ context: inout GraphicsContext, _ geometry: ChartGeometry) {
        var run: [(hour: Int, min: Double, max: Double)] = []
        func flush() {
            defer { run = [] }
            guard !run.isEmpty else { return }
            if run.count == 1 {
                let single = run[0]
                guard single.max > single.min + 1e-6 else { return }
                let x = geometry.x(Double(single.hour))
                let top = geometry.y(single.max)
                let bottom = geometry.y(single.min)
                let rect = CGRect(x: x - 3, y: min(top, bottom), width: 6, height: max(abs(bottom - top), 2))
                context.fill(Path(roundedRect: rect, cornerRadius: 3), with: .color(Self.bandColor(data.scheme, contrast: data.contrast)))
                return
            }
            var path = Path()
            path.move(to: CGPoint(x: geometry.x(Double(run[0].hour)), y: geometry.y(run[0].max)))
            for point in run.dropFirst() {
                path.addLine(to: CGPoint(x: geometry.x(Double(point.hour)), y: geometry.y(point.max)))
            }
            for point in run.reversed() {
                path.addLine(to: CGPoint(x: geometry.x(Double(point.hour)), y: geometry.y(point.min)))
            }
            path.closeSubpath()
            context.fill(path, with: .color(Self.bandColor(data.scheme, contrast: data.contrast)))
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

    /// A line that is interrupted where values are missing or non-finite.
    private func stroke(
        _ values: [Double?],
        _ context: inout GraphicsContext,
        _ geometry: ChartGeometry,
        color: Color,
        style: StrokeStyle
    ) {
        var path = Path()
        var isDrawing = false
        var runLength = 0
        var runStartPoint: CGPoint?

        func flushLonelyDot() {
            if runLength == 1, let pt = runStartPoint {
                let r = max(style.lineWidth * 0.85, 1.8)
                context.fill(
                    Path(ellipseIn: CGRect(x: pt.x - r, y: pt.y - r, width: r * 2, height: r * 2)),
                    with: .color(color)
                )
            }
            runLength = 0
            runStartPoint = nil
        }

        for (hour, value) in values.enumerated() {
            guard let value, value.isFinite else {
                flushLonelyDot()
                isDrawing = false
                continue
            }
            let point = CGPoint(x: geometry.x(Double(hour)), y: geometry.y(value))
            if isDrawing {
                path.addLine(to: point)
                runLength += 1
            } else {
                path.move(to: point)
                path.addLine(to: point)
                isDrawing = true
                runLength = 1
                runStartPoint = point
            }
        }
        flushLonelyDot()
        context.stroke(path, with: .color(color), style: style)
    }
}

/// Follows the pointer: a rule, a dot on each line and the values of that hour.
struct ChartScrubLayer: View {
    @ObservedObject var scrubber: Scrubber
    let data: ChartData

    private static let tooltipWidth: CGFloat = 208

    var body: some View {
        GeometryReader { proxy in
            let geometry = ChartGeometry(size: proxy.size, hours: data.hours, scale: data.scale)
            let clampedTooltipWidth = CGFloat(ChartLayout.tooltipWidth(
                preferred: Double(Self.tooltipWidth),
                containerWidth: Double(proxy.size.width)
            ))
            ZStack(alignment: .topLeading) {
                Color.clear
                if let hour = scrubber.hour, hour >= 0, hour < data.hours {
                    let consensus = data.comparison.consensus[hour]
                    let hasSpreadRow = (consensus[data.metric]?.count ?? 0) >= 2
                    let hasGustRow = data.metric == .wind && consensus.windGusts != nil
                    let verticalLayout = ChartLayout.tooltipVerticalLayout(
                        plotMinY: Double(geometry.plot.minY),
                        plotMaxY: Double(geometry.plot.maxY),
                        modelCount: data.models.count,
                        hasSpreadRow: hasSpreadRow,
                        hasGustRow: hasGustRow
                    )
                    Canvas { context, _ in
                        drawMarkers(&context, geometry, hour: hour)
                    }
                    ChartTooltip(data: data, hour: hour, verticalLayout: verticalLayout)
                        .frame(width: clampedTooltipWidth)
                        .offset(
                            x: tooltipX(geometry, hour: hour, width: proxy.size.width, tooltipWidth: clampedTooltipWidth),
                            y: CGFloat(verticalLayout.y)
                        )
                }
            }
            .contentShape(Rectangle())
            .onContinuousHover { phase in
                guard data.hours > 0 else {
                    hover(nil)
                    return
                }
                switch phase {
                case let .active(location): hover(geometry.hour(at: location.x))
                case .ended: hover(nil)
                }
            }
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { value in
                        guard data.hours > 0 else { return }
                        hover(geometry.hour(at: value.location.x))
                    }
                    // A click keeps the hour selected after the pointer has left. A second click releases it.
                    .onEnded { value in
                        guard data.hours > 0 else { return }
                        scrubber.togglePin(geometry.hour(at: value.location.x))
                    }
            )
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(data.accessibilitySummary)
        .accessibilityValue(selectedHourAccessibilityValue)
        .accessibilityHint("Use left and right arrow keys or adjust value to inspect hour by hour")
        .accessibilityAdjustableAction { direction in
            guard data.hours > 0 else { return }
            let maxHour = max(data.hours - 1, 0)
            let current = scrubber.hour ?? (direction == .increment ? -1 : maxHour + 1)
            let next = min(max(current + (direction == .increment ? 1 : -1), 0), maxHour)
            scrubber.pinned = next
        }
    }

    private var selectedHourAccessibilityValue: String {
        guard data.hours > 0 else { return "" }
        let idx = min(max(scrubber.hour ?? 0, 0), data.hours - 1)
        let when = data.labels.dayTime(data.comparison.grid.time(at: idx))
        guard let env = data.comparison.consensus[idx][data.metric] else { return "\(when), no data" }
        let median = data.formatter.detailed(env.median, metric: data.metric)
        if env.count >= 2 {
            let spread = data.formatter.delta(env.spread, metric: data.metric)
            return "\(when), consensus \(median), spread \(spread)"
        }
        return "\(when), \(median)"
    }

    private func hover(_ hour: Int?) {
        if scrubber.hovered != hour { scrubber.hovered = hour }
    }

    /// On the side of the rule that has more room, clamped cleanly inside `[0, width - tooltipWidth]`.
    private func tooltipX(_ geometry: ChartGeometry, hour: Int, width: CGFloat, tooltipWidth: CGFloat) -> CGFloat {
        CGFloat(ChartLayout.tooltipX(
            anchorX: Double(geometry.x(Double(hour))),
            plotMidX: Double(geometry.plot.midX),
            containerWidth: Double(width),
            tooltipWidth: Double(tooltipWidth)
        ))
    }

    private func drawMarkers(_ context: inout GraphicsContext, _ geometry: ChartGeometry, hour: Int) {
        let x = geometry.x(Double(hour))
        var rule = Path()
        rule.move(to: CGPoint(x: x, y: geometry.plot.minY))
        rule.addLine(to: CGPoint(x: x, y: geometry.plot.maxY))
        context.stroke(
            rule,
            with: .color(.primary.opacity(data.contrast == .increased ? 0.72 : 0.50)),
            lineWidth: data.contrast == .increased ? 1.25 : 1.0
        )

        let halo = Theme.canvasHalo(data.scheme)
        if let focusedID = data.focusedModelID,
           let focusedModel = data.models.first(where: { $0.id == focusedID }),
           let mVal = data.value(of: focusedModel, at: hour),
           let cVal = data.envelope(at: hour)?.median
        {
            var connector = Path()
            connector.move(to: CGPoint(x: x, y: geometry.y(cVal)))
            connector.addLine(to: CGPoint(x: x, y: geometry.y(mVal)))
            context.stroke(
                connector,
                with: .color(focusedModel.color(data.scheme)),
                style: StrokeStyle(lineWidth: 2.25, lineCap: .round)
            )
        }
        for model in data.models {
            guard let value = data.value(of: model, at: hour) else { continue }
            let isFocused = model.id == data.focusedModelID
            let alpha = data.focusedModelID == nil || isFocused ? 1.0 : 0.28
            let radius: CGFloat = isFocused ? 4.2 : 3.5
            let dot = Path(ellipseIn: CGRect(x: x - radius, y: geometry.y(value) - radius, width: radius * 2, height: radius * 2))
            context.fill(dot, with: .color(model.color(data.scheme).opacity(alpha)))
            context.stroke(dot, with: .color(halo), lineWidth: 1)
        }
        if let envelope = data.envelope(at: hour) {
            let dot = Path(ellipseIn: CGRect(x: x - 4, y: geometry.y(envelope.median) - 4, width: 8, height: 8))
            context.fill(dot, with: .color(halo))
            context.stroke(dot, with: .color(.primary), lineWidth: 1.75)

            if data.metric == .wind && data.hasGusts,
               hour < data.gustMedians.count,
               let gVal = data.gustMedians[hour],
               let gMs = data.gustMediansMs[hour],
               gVal > envelope.median + 0.2
            {
                let gy = min(max(geometry.y(gVal), geometry.plot.minY), geometry.plot.maxY)
                let sy = min(max(geometry.y(envelope.median), geometry.plot.minY), geometry.plot.maxY)
                let tint = gMs >= 13.9 ? ChartCanvas.gustTint(forMs: gMs, scheme: data.scheme) : Color.primary
                var stem = Path()
                stem.move(to: CGPoint(x: x, y: sy))
                stem.addLine(to: CGPoint(x: x, y: gy))
                context.stroke(stem, with: .color(tint.opacity(0.65)), style: StrokeStyle(lineWidth: 1.4, lineCap: .round))
                let diamond = ChartCanvas.diamondPath(center: CGPoint(x: x, y: gy), radius: 3.8)
                context.fill(diamond, with: .color(halo))
                context.stroke(diamond, with: .color(tint), lineWidth: 1.6)
            }
        }
    }
}

/// Value of every model and their consensus for one hour. Compact enough to never overflow past the chart area.
private struct ChartTooltip: View {
    let data: ChartData
    let hour: Int
    let verticalLayout: ChartTooltipVerticalLayout

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.displayAccessibility) private var displayAccessibility

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    private var effectiveReduceTransparency: Bool {
        displayAccessibility?.reduceTransparency ?? reduceTransparency
    }

    var body: some View {
        let consensus = data.comparison.consensus[hour]
        let markerSize: CGFloat = verticalLayout.rowFontSize <= 9.0 ? 6.0 : 7.0
        VStack(alignment: .leading, spacing: CGFloat(verticalLayout.rowSpacing)) {
            HStack(spacing: 4) {
                Text(data.labels.dayTime(data.comparison.grid.time(at: hour)))
                    .font(.system(size: CGFloat(verticalLayout.headerFontSize), weight: .semibold))
                Spacer(minLength: 2)
                if data.metric == .rain, let rain = consensus.rainAgreement {
                    HStack(spacing: 2) {
                        Image(systemName: "drop.fill")
                            .font(.system(size: CGFloat(max(verticalLayout.headerFontSize - 2.5, 7.5))))
                        Text("\(rain.rainyModels)/\(rain.totalModels)")
                    }
                    .font(.system(size: CGFloat(max(verticalLayout.headerFontSize - 1.0, 8.5)), weight: .medium))
                    .foregroundStyle(Theme.rain(scheme))
                }
            }
            .padding(.bottom, CGFloat(verticalLayout.headerBottomPadding))
            ForEach(data.models) { model in
                let isFocused = data.focusedModelID == model.id
                let deltaText = ConsensusEngine.modelDelta(
                    in: data.comparison, modelID: model.id, metric: data.metric, at: hour
                ).map { data.formatter.signedDelta($0, metric: data.metric) }
                let mutedTint: Color = effectiveContrast == .increased ? Color.primary.opacity(0.80) : .secondary
                row(
                    model.shortName,
                    value(of: model),
                    delta: data.models.count >= 2 ? deltaText : nil,
                    deltaTint: isFocused ? model.color(data.scheme) : mutedTint,
                    isStrong: isFocused,
                    markerSize: markerSize
                ) {
                    Circle().fill(model.color(data.scheme))
                }
            }
            Rectangle()
                .fill(Theme.border(scheme, contrast: effectiveContrast))
                .frame(height: effectiveContrast == .increased ? 1 : 0.5)
                .padding(.vertical, CGFloat(verticalLayout.dividerVerticalPadding))
            let hasDeltaColumn = data.models.count >= 2
            row(
                "Consensus",
                consensus[data.metric].map { detailed($0.median) },
                reserveDeltaColumn: hasDeltaColumn,
                isStrong: true,
                markerSize: markerSize
            ) {
                Circle().strokeBorder(Color.primary, lineWidth: 1.5)
            }
            if let envelope = consensus[data.metric], envelope.count >= 2 {
                row(
                    "Spread",
                    data.formatter.delta(envelope.spread, metric: data.metric),
                    reserveDeltaColumn: hasDeltaColumn,
                    markerSize: markerSize
                ) {
                    RoundedRectangle(cornerRadius: 1.5)
                        .fill(ChartCanvas.bandColor(data.scheme, contrast: effectiveContrast))
                }
            }
            if data.metric == .wind, let gusts = consensus.windGusts {
                let gustValue = detailed(gusts.median)
                let gustRange: String? = (gusts.count >= 2 && gusts.spread >= 2.0)
                    ? "\(UnitFormatter.fixed(data.formatter.wind.convert(gusts.min), 0))–\(UnitFormatter.fixed(data.formatter.wind.convert(gusts.max), 0))"
                    : nil
                row(
                    "Gusts",
                    gustValue,
                    delta: hasDeltaColumn ? gustRange : nil,
                    deltaTint: .secondary,
                    reserveDeltaColumn: hasDeltaColumn && gustRange == nil,
                    markerSize: markerSize
                ) {
                    TooltipDiamond()
                        .stroke(ChartCanvas.gustTint(forMs: gusts.median, scheme: data.scheme), lineWidth: 1.3)
                }
            }
        }
        .font(.system(size: CGFloat(verticalLayout.rowFontSize)))
        .monospacedDigit()
        .padding(.horizontal, 7)
        .padding(.vertical, CGFloat(verticalLayout.verticalPadding))
        .background(tooltipBackground)
        .overlay(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .strokeBorder(
                    Theme.border(scheme, contrast: effectiveContrast),
                    lineWidth: effectiveContrast == .increased ? 1 : 0.5
                )
        )
        .frame(maxHeight: CGFloat(verticalLayout.maxHeight), alignment: .top)
        .shadow(color: .black.opacity(scheme == .dark ? 0.35 : 0.14), radius: 8, y: 2)
        .allowsHitTesting(false)
    }

    @ViewBuilder
    private var tooltipBackground: some View {
        if effectiveReduceTransparency {
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(Theme.cardFill(scheme, reduceTransparency: true))
        } else {
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(.regularMaterial)
        }
    }

    private func value(of model: WeatherModel) -> String? {
        guard let sample = data.comparison.sample(model.id, at: hour),
              let raw = ConsensusEngine.sanitizedMetricValue(sample, metric: data.metric) else { return nil }
        return detailed(raw)
    }

    private func detailed(_ value: Double) -> String {
        data.formatter.detailed(value, metric: data.metric)
    }

    private struct TooltipDiamond: Shape {
        func path(in rect: CGRect) -> Path {
            var path = Path()
            path.move(to: CGPoint(x: rect.midX, y: rect.minY))
            path.addLine(to: CGPoint(x: rect.maxX, y: rect.midY))
            path.addLine(to: CGPoint(x: rect.midX, y: rect.maxY))
            path.addLine(to: CGPoint(x: rect.minX, y: rect.midY))
            path.closeSubpath()
            return path
        }
    }

    /// Consistent delta column width per metric/unit so `Consensus`, `Spread`, and `Gusts` values
    /// stay vertically aligned with model rows above across `°F`, `mph`, `km/h`, `in`, and `mm`.
    private var deltaColumnWidth: CGFloat {
        switch data.metric {
        case .temperature: return 36
        case .clouds, .humidity: return 34
        case .wind: return 44
        case .rain: return data.formatter.precipitation == .inches ? 46 : 44
        }
    }

    private func row<Marker: View>(
        _ name: String,
        _ value: String?,
        delta: String? = nil,
        deltaTint: Color = .secondary,
        reserveDeltaColumn: Bool = false,
        isStrong: Bool = false,
        markerSize: CGFloat = 7,
        @ViewBuilder marker: () -> Marker
    ) -> some View {
        let mutedInk: Color = effectiveContrast == .increased ? Color.primary.opacity(0.80) : .secondary
        let colWidth = deltaColumnWidth
        return HStack(spacing: 4) {
            marker().frame(width: markerSize, height: markerSize)
            Text(name).foregroundStyle(isStrong ? .primary : mutedInk)
            Spacer(minLength: 4)
            Text(value ?? "–")
                .fontWeight(isStrong ? .semibold : .regular)
                .fixedSize(horizontal: true, vertical: false)
            if let delta {
                Text(delta)
                    .font(.system(size: CGFloat(verticalLayout.deltaFontSize), weight: isStrong ? .semibold : .regular))
                    .foregroundStyle(deltaTint)
                    .minimumScaleFactor(0.85)
                    .frame(width: colWidth, alignment: .trailing)
            } else if reserveDeltaColumn {
                Color.clear
                    .frame(width: colWidth, height: 1)
            }
        }
        .lineLimit(1)
    }
}
