// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Precomputed chart scale & geometry inputs so finger scrubbing never rescans all models × hours.
private struct IOSChartPlotModel: Equatable {
    let comparison: Comparison
    let metric: Metric
    let formatter: UnitFormatter
    let labels: TimeLabels
    let scheme: ColorScheme
    let contrast: ColorSchemeContrast
    let focusedModelID: String?
    let hourCount: Int
    let scale: ChartScale
    let leftAxisWidth: CGFloat

    init(
        comparison: Comparison,
        metric: Metric,
        formatter: UnitFormatter,
        labels: TimeLabels,
        scheme: ColorScheme,
        contrast: ColorSchemeContrast,
        focusedModelID: String?
    ) {
        self.comparison = comparison
        self.metric = metric
        self.formatter = formatter
        self.labels = labels
        self.scheme = scheme
        self.contrast = contrast
        self.focusedModelID = focusedModelID

        let count = min(comparison.grid.size, comparison.consensus.count)
        self.hourCount = count

        var values: [Double] = []
        values.reserveCapacity(count * max(comparison.modelIDs.count, 1) + count)
        for h in 0..<count {
            if let env = comparison.consensus[h].envelopes[metric] {
                let lo = formatter.convert(env.min, metric: metric)
                let hi = formatter.convert(env.max, metric: metric)
                if lo.isFinite { values.append(lo) }
                if hi.isFinite { values.append(hi) }
            }
            if metric == .wind, let gust = comparison.consensus[h].windGusts?.median, gust.isFinite {
                let conv = formatter.convert(gust, metric: .wind)
                if conv.isFinite { values.append(conv) }
            }
            for id in comparison.modelIDs {
                if let raw = comparison.sample(id, at: h)?[metric], raw.isFinite {
                    let conv = formatter.convert(raw, metric: metric)
                    if conv.isFinite { values.append(conv) }
                }
            }
        }
        let minSpan: Double? = (metric == .rain && formatter.precipitation == .inches) ? 0.1 : nil
        let computedScale = ChartScale(values: values, metric: metric, minSpan: minSpan)
        self.scale = computedScale

        let maxChars = computedScale.ticks
            .map { UnitFormatter.fixed($0, computedScale.decimals).count }
            .max() ?? 2
        self.leftAxisWidth = max(38, ceil(CGFloat(maxChars) * 6.8 + 14))
    }

    func plotRect(for size: CGSize) -> CGRect {
        let clampedLeft = min(leftAxisWidth, max(size.width * 0.30, 32))
        return CGRect(
            x: clampedLeft,
            y: 10,
            width: max(size.width - clampedLeft - 8, 1),
            height: max(size.height - 10 - 22, 1)
        )
    }
}

/// Custom SwiftUI Canvas multi-model comparison chart with a fixed readout ABOVE the plot
/// so fingers dragging across the chart never cover scrubbed values.
struct MultiModelChartView: View {
    private enum ScrubAxis {
        case horizontal
        case vertical
    }

    let comparison: Comparison
    let metric: Metric
    let formatter: UnitFormatter
    let labels: TimeLabels
    @ObservedObject var scrubber: IOSScrubber

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    @State private var chartWidth: CGFloat = 340
    @State private var scrubAxis: ScrubAxis?

    private var hourCount: Int {
        min(comparison.grid.size, comparison.consensus.count)
    }

    private var activeHour: Int? {
        guard hourCount > 0 else { return nil }
        if let h = scrubber.scrubbedHour, (0..<hourCount).contains(h) { return h }
        return 0
    }

    var body: some View {
        let model = IOSChartPlotModel(
            comparison: comparison,
            metric: metric,
            formatter: formatter,
            labels: labels,
            scheme: scheme,
            contrast: contrast,
            focusedModelID: scrubber.focusedModelID
        )
        if let hour = activeHour {
            VStack(alignment: .leading, spacing: 10) {
                readoutHeader(hour: hour)
                ZStack {
                    MultiModelStaticCanvas(model: model)
                        .equatable()
                    MultiModelScrubCanvas(
                        model: model,
                        scrubbedHour: scrubber.scrubbedHour.flatMap { (0..<model.hourCount).contains($0) ? $0 : nil }
                    )
                }
                .environment(\.layoutDirection, .leftToRight)
                .frame(height: 215)
                .contentShape(Rectangle())
                .simultaneousGesture(
                    DragGesture(minimumDistance: 10)
                        .onChanged { value in
                            let dx = abs(value.translation.width)
                            let dy = abs(value.translation.height)
                            if scrubAxis == nil, max(dx, dy) >= 8 {
                                scrubAxis = dx > dy * 1.15 ? .horizontal : .vertical
                            }
                            if scrubAxis == .horizontal {
                                updateScrub(x: value.location.x, width: chartWidth, model: model)
                            }
                        }
                        .onEnded { _ in
                            scrubAxis = nil
                        }
                )
                .simultaneousGesture(
                    SpatialTapGesture(count: 1)
                        .onEnded { value in
                            updateScrub(x: value.location.x, width: chartWidth, model: model)
                        }
                )
                .simultaneousGesture(
                    TapGesture(count: 2).onEnded {
                        scrubber.scrubbedHour = nil
                    }
                )
                .measureWidth($chartWidth)
                .onDisappear {
                    scrubAxis = nil
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(accessibilitySummary(for: hour))
                .accessibilityHint("Swipe up or down to move through forecast hours.")
                .accessibilityAdjustableAction { direction in
                    guard hourCount > 1 else { return }
                    let current = scrubber.scrubbedHour ?? 0
                    switch direction {
                    case .increment:
                        scrubber.scrubbedHour = min(current + 1, hourCount - 1)
                    case .decrement:
                        let next = max(current - 1, 0)
                        scrubber.scrubbedHour = next == 0 ? nil : next
                    @unknown default:
                        break
                    }
                }
            }
        } else {
            Text("No hourly comparison data available.")
                .font(.footnote)
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity, minHeight: 120, alignment: .center)
        }
    }

    // MARK: - Fixed Readout ABOVE Chart

    private func readoutHeader(hour: Int) -> some View {
        let time = comparison.grid.time(at: hour)
        let consensus = comparison.consensus[hour]
        let env = consensus.envelopes[metric]
        let isScrubbing = scrubber.scrubbedHour != nil

        let trailingBadge: AnyView = {
            if let focusedID = scrubber.focusedModelID,
               let model = WeatherModel.named(focusedID),
               let delta = ConsensusEngine.modelDelta(in: comparison, modelID: focusedID, metric: metric, at: hour) {
                return AnyView(
                    HStack(spacing: 4) {
                        Circle()
                            .fill(model.color(scheme))
                            .frame(width: 7, height: 7)
                            .accessibilityHidden(true)
                        Text("\(model.shortName) \(formatter.signedDelta(delta, metric: metric))")
                            .font(.caption.weight(.medium))
                            .monospacedDigit()
                            .foregroundStyle(.primary)
                    }
                )
            } else if isScrubbing {
                return AnyView(
                    Button {
                        scrubber.scrubbedHour = nil
                    } label: {
                        Text("Reset")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(IOSTheme.accent(scheme))
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Reset chart scrubber to now")
                )
            }
            return AnyView(EmptyView())
        }()

        return VStack(alignment: .leading, spacing: 6) {
            if dynamicTypeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 4) {
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        Text(isScrubbing ? labels.dayTime(time) : "Now · \(labels.time(time))")
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(isScrubbing ? IOSTheme.accent(scheme) : .secondary)
                            .monospacedDigit()
                        Spacer(minLength: 4)
                        trailingBadge
                    }
                    if let env, env.median.isFinite {
                        HStack(alignment: .firstTextBaseline, spacing: 8) {
                            Text(formatter.detailed(env.median, metric: metric))
                                .font(.headline.weight(.semibold))
                                .monospacedDigit()
                            if env.count >= 2 && env.spread.isFinite && env.spread > 0.05 {
                                Text("\(formatter.compact(env.min, metric: metric))–\(formatter.compact(env.max, metric: metric))")
                                    .font(.footnote)
                                    .foregroundStyle(.secondary)
                                    .monospacedDigit()
                            }
                        }
                    }
                }
            } else {
                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    Text(isScrubbing ? labels.dayTime(time) : "Now · \(labels.time(time))")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(isScrubbing ? IOSTheme.accent(scheme) : .secondary)
                        .monospacedDigit()

                    if let env, env.median.isFinite {
                        Text(formatter.detailed(env.median, metric: metric))
                            .font(.headline.weight(.semibold))
                            .monospacedDigit()
                        if env.count >= 2 && env.spread.isFinite && env.spread > 0.05 {
                            Text("\(formatter.compact(env.min, metric: metric))–\(formatter.compact(env.max, metric: metric))")
                                .font(.footnote)
                                .foregroundStyle(.secondary)
                                .monospacedDigit()
                        }
                    }

                    Spacer(minLength: 4)

                    trailingBadge
                }
            }

            // Compact per-model value strip fixed above chart (never obscured by thumb)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 10) {
                    ForEach(comparison.modelIDs, id: \.self) { id in
                        if let model = WeatherModel.named(id),
                           let raw = comparison.sample(id, at: hour)?[metric],
                           raw.isFinite {
                            let isFocused = scrubber.focusedModelID == id
                            let dimmed = scrubber.focusedModelID != nil && !isFocused
                            HStack(spacing: 4) {
                                Circle()
                                    .fill(model.color(scheme))
                                    .frame(width: 6, height: 6)
                                    .accessibilityHidden(true)
                                Text(model.shortName)
                                    .font(.caption2.weight(isFocused ? .semibold : .regular))
                                    .foregroundStyle(.secondary)
                                    .fixedSize(horizontal: true, vertical: false)
                                Text(formatter.compact(raw, metric: metric))
                                    .font(.caption.weight(isFocused ? .semibold : .medium))
                                    .monospacedDigit()
                                    .foregroundStyle(.primary)
                                    .fixedSize(horizontal: true, vertical: false)
                            }
                            .opacity(dimmed ? 0.38 : 1.0)
                            .accessibilityElement(children: .combine)
                        }
                    }
                }
            }
        }
    }

    private func updateScrub(x: CGFloat, width: CGFloat, model: IOSChartPlotModel) {
        guard model.hourCount > 0 else { return }
        if model.hourCount == 1 {
            scrubber.scrubbedHour = 0
            return
        }
        let plot = model.plotRect(for: CGSize(width: max(width, 40), height: 215))
        let frac = min(max((x - plot.minX) / max(plot.width, 1), 0), 1)
        let idx = min(max(Int((frac * CGFloat(model.hourCount - 1)).rounded()), 0), model.hourCount - 1)
        if scrubber.scrubbedHour != idx {
            scrubber.scrubbedHour = idx
        }
    }

    private func accessibilitySummary(for hour: Int) -> String {
        let horizonLabel = hourCount <= 26 ? "selected day" : "next \(hourCount) hours"
        let overview = ChartLayout.chartSummary(
            comparison: comparison,
            metric: metric,
            formatter: formatter,
            labels: labels,
            horizonLabel: horizonLabel,
            modelCount: comparison.modelIDs.count
        )
        let env = comparison.consensus[hour].envelopes[metric]
        let timeLabel = hour == 0 ? "now, \(labels.time(comparison.grid.time(at: hour)))" : labels.dayTime(comparison.grid.time(at: hour))
        var parts: [String] = []
        if scrubber.scrubbedHour == nil {
            parts.append(overview)
        } else {
            parts.append("\(metric.name) multi-model chart")
        }
        if let env, env.median.isFinite {
            parts.append("At \(timeLabel), consensus is \(formatter.detailed(env.median, metric: metric))")
            if env.count >= 2 && env.spread.isFinite && env.spread > 0.05 {
                parts.append("spread \(formatter.compact(env.min, metric: metric)) to \(formatter.compact(env.max, metric: metric)) across \(env.count) models")
            }
        } else {
            parts.append("At \(timeLabel), consensus is unavailable")
        }
        if let focusedID = scrubber.focusedModelID,
           let model = WeatherModel.named(focusedID),
           let delta = ConsensusEngine.modelDelta(in: comparison, modelID: focusedID, metric: metric, at: hour) {
            parts.append("\(model.name) \(formatter.signedDelta(delta, metric: metric)) versus consensus")
        }
        return parts.joined(separator: ". ")
    }
}

// MARK: - Equatable Static Plot Canvas (Cached Across Scrubber Drags)

private struct MultiModelStaticCanvas: View, Equatable {
    let model: IOSChartPlotModel

    var body: some View {
        let comparison = model.comparison
        let metric = model.metric
        let formatter = model.formatter
        let labels = model.labels
        let scheme = model.scheme
        let contrast = model.contrast
        let focused = model.focusedModelID
        let hourCount = model.hourCount
        let currentScale = model.scale

        let halo = IOSTheme.canvasHalo(scheme)
        let ruleColor = IOSTheme.hairline(scheme, contrast: contrast)
        let rainColor = IOSTheme.rain(scheme)

        Canvas { context, size in
            let plotRect = model.plotRect(for: size)
            guard hourCount > 0, plotRect.width > 12, plotRect.height > 20 else { return }

            let range = max(currentScale.upper - currentScale.lower, 1e-6)

            func xPos(_ hour: Int) -> CGFloat {
                guard hourCount > 1 else { return plotRect.midX }
                let clampedHour = min(max(hour, 0), hourCount - 1)
                return plotRect.minX + CGFloat(Double(clampedHour) / Double(hourCount - 1)) * plotRect.width
            }
            func yPos(_ displayValue: Double) -> CGFloat {
                guard displayValue.isFinite else { return plotRect.maxY }
                let norm = (displayValue - currentScale.lower) / range
                let clamped = min(max(norm, 0), 1)
                return plotRect.maxY - CGFloat(clamped) * plotRect.height
            }

            // 1. Horizontal gridlines & Y-axis ticks
            for tick in currentScale.ticks where tick.isFinite {
                let y = yPos(tick)
                var line = Path()
                line.move(to: CGPoint(x: plotRect.minX, y: y))
                line.addLine(to: CGPoint(x: plotRect.maxX, y: y))
                context.stroke(line, with: .color(ruleColor), style: StrokeStyle(lineWidth: contrast == .increased ? 0.75 : 0.5, dash: [2, 3]))

                let labelText = UnitFormatter.fixed(tick, currentScale.decimals)
                let resolved = context.resolve(
                    Text(labelText)
                        .font(.system(size: 10, weight: .regular).monospacedDigit())
                        .foregroundStyle(.secondary)
                )
                context.draw(resolved, at: CGPoint(x: plotRect.minX - 6, y: y), anchor: .trailing)
            }

            // 2. Rain bars (full plot when metric == .rain, subtle bottom capsules when viewing temperature)
            if metric == .rain {
                let barWidth = min(max(2.5, (plotRect.width / CGFloat(max(hourCount, 1))) * 0.58), 16)
                for h in 0..<hourCount {
                    guard let median = comparison.consensus[h].envelopes[.rain]?.median,
                          median.isFinite, median > 0.02 else { continue }
                    let display = formatter.convert(median, metric: .rain)
                    guard display.isFinite else { continue }
                    let topY = min(max(yPos(display), plotRect.minY), plotRect.maxY)
                    let barH = max(plotRect.maxY - topY, 2)
                    let clampedY = max(plotRect.minY, plotRect.maxY - barH)
                    let rect = CGRect(x: xPos(h) - barWidth / 2, y: clampedY, width: barWidth, height: min(barH, plotRect.height))
                    context.fill(Path(roundedRect: rect, cornerRadius: 2), with: .color(rainColor.opacity(0.65)))
                }
            } else if metric == .temperature {
                let barWidth = min(max(2, (plotRect.width / CGFloat(max(hourCount, 1))) * 0.45), 12)
                let maxCapsuleHeight = min(CGFloat(22), plotRect.height * 0.3)
                for h in 0..<hourCount {
                    guard let rain = comparison.consensus[h].envelopes[.rain]?.median,
                          rain.isFinite, rain >= 0.1 else { continue }
                    let hFrac = min(max(rain / 5.0, 0), 1.0)
                    let barH = max(3, CGFloat(hFrac) * maxCapsuleHeight)
                    let rect = CGRect(x: xPos(h) - barWidth / 2, y: plotRect.maxY - barH, width: barWidth, height: barH)
                    context.fill(Path(roundedRect: rect, cornerRadius: 1.5), with: .color(rainColor.opacity(0.30)))
                }
            }

            // 3. Spread envelope ribbon (segmented into contiguous runs so interior gaps are never bridged!)
            let bandColor = scheme == .dark
                ? Color.white.opacity(contrast == .increased ? 0.14 : 0.09)
                : Color.black.opacity(contrast == .increased ? 0.11 : 0.065)
            var upperRun: [CGPoint] = []
            var lowerRun: [CGPoint] = []

            func flushSpreadBand() {
                defer {
                    upperRun.removeAll(keepingCapacity: true)
                    lowerRun.removeAll(keepingCapacity: true)
                }
                guard !upperRun.isEmpty else { return }
                if upperRun.count == 1 {
                    let top = upperRun[0]
                    let bot = lowerRun[0]
                    let h = abs(bot.y - top.y)
                    guard h >= 1 else { return }
                    let rect = CGRect(x: top.x - 3, y: min(top.y, bot.y), width: 6, height: max(h, 2))
                    context.fill(Path(roundedRect: rect, cornerRadius: 3), with: .color(bandColor))
                    return
                }
                var band = Path()
                band.move(to: upperRun[0])
                for pt in upperRun.dropFirst() { band.addLine(to: pt) }
                for pt in lowerRun.reversed() { band.addLine(to: pt) }
                band.closeSubpath()
                context.fill(band, with: .color(bandColor))
            }

            for h in 0..<hourCount {
                if let env = comparison.consensus[h].envelopes[metric],
                   env.count >= 2, env.min.isFinite, env.max.isFinite {
                    let hi = formatter.convert(env.max, metric: metric)
                    let lo = formatter.convert(env.min, metric: metric)
                    if hi.isFinite && lo.isFinite {
                        upperRun.append(CGPoint(x: xPos(h), y: yPos(hi)))
                        lowerRun.append(CGPoint(x: xPos(h), y: yPos(lo)))
                        continue
                    }
                }
                flushSpreadBand()
            }
            flushSpreadBand()

            // 4. Individual model curves (segmented across missing interior hours, dots for isolated points)
            for id in comparison.modelIDs {
                guard let weatherModel = WeatherModel.named(id) else { continue }
                let isFocused = focused == id
                let isDimmed = focused != nil && !isFocused
                let baseAlpha: Double = isFocused ? 0.96 : (isDimmed ? 0.18 : 0.65)
                let lineWidth: CGFloat = isFocused ? 2.25 : 1.3

                let segments = Self.buildSegments(count: hourCount, xPos: xPos, yPos: yPos) { h in
                    guard let raw = comparison.sample(id, at: h)?[metric], raw.isFinite else { return nil }
                    let conv = formatter.convert(raw, metric: metric)
                    return conv.isFinite ? conv : nil
                }
                let color = weatherModel.color(scheme).opacity(baseAlpha)
                for seg in segments {
                    if seg.count == 1, let pt = seg.first {
                        let r: CGFloat = isFocused ? 3.5 : 2.5
                        context.fill(
                            Path(ellipseIn: CGRect(x: pt.x - r, y: pt.y - r, width: r * 2, height: r * 2)),
                            with: .color(color)
                        )
                    } else if seg.count >= 2 {
                        context.stroke(
                            Self.smoothPath(seg),
                            with: .color(color),
                            style: StrokeStyle(lineWidth: lineWidth, lineCap: .round, lineJoin: .round)
                        )
                    }
                }
            }

            // 5. Wind gusts dashed median overlay (segmented across gaps)
            if metric == .wind {
                let gustSegments = Self.buildSegments(count: hourCount, xPos: xPos, yPos: yPos) { h in
                    guard let g = comparison.consensus[h].windGusts?.median, g.isFinite else { return nil }
                    let conv = formatter.convert(g, metric: .wind)
                    return conv.isFinite ? conv : nil
                }
                let gustColor = Color.secondary.opacity(contrast == .increased ? 0.78 : 0.58)
                for seg in gustSegments {
                    if seg.count == 1, let pt = seg.first {
                        context.fill(
                            Path(ellipseIn: CGRect(x: pt.x - 2.2, y: pt.y - 2.2, width: 4.4, height: 4.4)),
                            with: .color(gustColor)
                        )
                    } else if seg.count >= 2 {
                        context.stroke(
                            Self.smoothPath(seg),
                            with: .color(gustColor),
                            style: StrokeStyle(lineWidth: 1.25, lineCap: .round, dash: [4, 4])
                        )
                    }
                }
            }

            // 6. Consensus median bold ink curve (segmented across missing interior hours, haloed dot for 1-pt runs)
            let consensusSegments = Self.buildSegments(count: hourCount, xPos: xPos, yPos: yPos) { h in
                guard let median = comparison.consensus[h].envelopes[metric]?.median, median.isFinite else { return nil }
                let conv = formatter.convert(median, metric: metric)
                return conv.isFinite ? conv : nil
            }
            let ink = scheme == .dark ? Color.white : Color.black
            for seg in consensusSegments {
                if seg.count >= 2 {
                    let path = Self.smoothPath(seg)
                    context.stroke(path, with: .color(halo.opacity(0.85)), style: StrokeStyle(lineWidth: 4.5, lineCap: .round, lineJoin: .round))
                    context.stroke(path, with: .color(ink), style: StrokeStyle(lineWidth: 2.3, lineCap: .round, lineJoin: .round))
                } else if let pt = seg.first {
                    context.fill(Path(ellipseIn: CGRect(x: pt.x - 5.5, y: pt.y - 5.5, width: 11, height: 11)), with: .color(halo))
                    context.fill(Path(ellipseIn: CGRect(x: pt.x - 3.5, y: pt.y - 3.5, width: 7, height: 7)), with: .color(ink))
                }
            }

            // 7. X-axis time labels (clamped & collision-free)
            let labelY = plotRect.maxY + 12
            if hourCount == 1 {
                let resolved = context.resolve(
                    Text("Now")
                        .font(.system(size: 10, weight: .semibold).monospacedDigit())
                        .foregroundStyle(.secondary)
                )
                context.draw(resolved, at: CGPoint(x: plotRect.midX, y: labelY), anchor: .center)
            } else {
                var occupied: [ClosedRange<CGFloat>] = []
                func drawTimeLabel(_ str: String, at centerX: CGFloat, bold: Bool) {
                    let resolved = context.resolve(
                        Text(str)
                            .font(.system(size: 10, weight: bold ? .semibold : .regular).monospacedDigit())
                            .foregroundStyle(.secondary)
                    )
                    let width = resolved.measure(in: CGSize(width: 120, height: 24)).width
                    let minX = CGFloat(ChartLayout.clampedLabelX(
                        centerX: Double(centerX),
                        labelWidth: Double(width),
                        minX: Double(plotRect.minX),
                        maxX: Double(plotRect.maxX)
                    ))
                    let range = (minX - 4)...(minX + width + 4)
                    if occupied.contains(where: { $0.overlaps(range) }) { return }
                    occupied.append(range)
                    context.draw(resolved, at: CGPoint(x: minX, y: labelY), anchor: .leading)
                }

                let tickStride = hourCount <= 25 ? 6 : 12
                var h = 0
                while h < hourCount {
                    let str = h == 0 ? "Now" : labels.hour(comparison.grid.time(at: h))
                    drawTimeLabel(str, at: xPos(h), bold: h == 0)
                    h += tickStride
                }
            }
        }
    }

    private static func buildSegments(
        count: Int,
        xPos: (Int) -> CGFloat,
        yPos: (Double) -> CGFloat,
        valueAt: (Int) -> Double?
    ) -> [[CGPoint]] {
        var segments: [[CGPoint]] = []
        var current: [CGPoint] = []
        for h in 0..<count {
            if let v = valueAt(h), v.isFinite {
                current.append(CGPoint(x: xPos(h), y: yPos(v)))
            } else if !current.isEmpty {
                segments.append(current)
                current = []
            }
        }
        if !current.isEmpty { segments.append(current) }
        return segments
    }

    private static func smoothPath(_ points: [CGPoint]) -> Path {
        var path = Path()
        guard let first = points.first else { return path }
        path.move(to: first)
        guard points.count > 2 else {
            for pt in points.dropFirst() { path.addLine(to: pt) }
            return path
        }
        for i in 1..<points.count {
            let prev = points[i - 1]
            let curr = points[i]
            let mid = CGPoint(x: (prev.x + curr.x) / 2, y: (prev.y + curr.y) / 2)
            if i == 1 {
                path.addLine(to: mid)
            } else {
                path.addQuadCurve(to: mid, control: prev)
            }
        }
        if let last = points.last {
            path.addLine(to: last)
        }
        return path
    }
}

// MARK: - Lightweight Scrub Guide Overlay (Only Redraws Guide + Marker on Drag)

private struct MultiModelScrubCanvas: View {
    let model: IOSChartPlotModel
    let scrubbedHour: Int?

    var body: some View {
        Canvas { context, size in
            guard let scrub = scrubbedHour, (0..<model.hourCount).contains(scrub) else { return }
            let plotRect = model.plotRect(for: size)
            guard plotRect.width > 12, plotRect.height > 20 else { return }

            let sx: CGFloat = model.hourCount > 1
                ? plotRect.minX + CGFloat(Double(scrub) / Double(model.hourCount - 1)) * plotRect.width
                : plotRect.midX

            var guide = Path()
            guide.move(to: CGPoint(x: sx, y: plotRect.minY))
            guide.addLine(to: CGPoint(x: sx, y: plotRect.maxY))
            context.stroke(guide, with: .color(IOSTheme.accent(model.scheme).opacity(0.75)), lineWidth: 1.1)

            if let median = model.comparison.consensus[scrub].envelopes[model.metric]?.median, median.isFinite {
                let display = model.formatter.convert(median, metric: model.metric)
                if display.isFinite {
                    let range = max(model.scale.upper - model.scale.lower, 1e-6)
                    let norm = min(max((display - model.scale.lower) / range, 0), 1)
                    let sy = plotRect.maxY - CGFloat(norm) * plotRect.height
                    let halo = IOSTheme.canvasHalo(model.scheme)
                    let ink = model.scheme == .dark ? Color.white : Color.black
                    context.fill(Path(ellipseIn: CGRect(x: sx - 5.5, y: sy - 5.5, width: 11, height: 11)), with: .color(halo))
                    context.fill(Path(ellipseIn: CGRect(x: sx - 3.5, y: sy - 3.5, width: 7, height: 7)), with: .color(ink))
                }
            }
        }
        .allowsHitTesting(false)
    }
}
