// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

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

    private var scale: ChartScale {
        var values: [Double] = []
        values.reserveCapacity(hourCount * max(comparison.modelIDs.count, 1))
        for h in 0..<hourCount {
            if let env = comparison.consensus[h].envelopes[metric] {
                let lo = formatter.convert(env.min, metric: metric)
                let hi = formatter.convert(env.max, metric: metric)
                if lo.isFinite { values.append(lo) }
                if hi.isFinite { values.append(hi) }
            }
            if metric == .wind, let gust = comparison.consensus[h].windGusts?.median {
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
        return ChartScale(values: values, metric: metric, minSpan: minSpan)
    }

    var body: some View {
        if let hour = activeHour {
            VStack(alignment: .leading, spacing: 10) {
                readoutHeader(hour: hour)
                chartCanvas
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
                                    updateScrub(x: value.location.x, width: chartWidth)
                                }
                            }
                            .onEnded { _ in
                                scrubAxis = nil
                            }
                    )
                    .simultaneousGesture(
                        SpatialTapGesture(count: 1)
                            .onEnded { value in
                                updateScrub(x: value.location.x, width: chartWidth)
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

    private let leftAxisWidth: CGFloat = 38
    private let rightPadding: CGFloat = 8
    private let topPadding: CGFloat = 10
    private let bottomAxisHeight: CGFloat = 22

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
                    if let env {
                        HStack(alignment: .firstTextBaseline, spacing: 8) {
                            Text(formatter.detailed(env.median, metric: metric))
                                .font(.headline.weight(.semibold))
                                .monospacedDigit()
                            if env.count >= 2 && env.spread > 0.05 {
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

                    if let env {
                        Text(formatter.detailed(env.median, metric: metric))
                            .font(.headline.weight(.semibold))
                            .monospacedDigit()
                        if env.count >= 2 && env.spread > 0.05 {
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

    // MARK: - Custom SwiftUI Canvas

    private var chartCanvas: some View {
        let currentScale = scale
        let scrubbed = scrubber.scrubbedHour.flatMap { (0..<hourCount).contains($0) ? $0 : nil }
        let focused = scrubber.focusedModelID
        let halo = IOSTheme.canvasHalo(scheme)
        let ruleColor = IOSTheme.hairline(scheme, contrast: contrast)
        let rainColor = IOSTheme.rain(scheme)

        return Canvas { context, size in
            guard hourCount > 0,
                  size.width > leftAxisWidth + rightPadding + 12,
                  size.height > topPadding + bottomAxisHeight + 20 else {
                return
            }

            let plotRect = CGRect(
                x: leftAxisWidth,
                y: topPadding,
                width: size.width - leftAxisWidth - rightPadding,
                height: size.height - topPadding - bottomAxisHeight
            )
            let range = max(currentScale.upper - currentScale.lower, 0.001)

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
                context.stroke(line, with: .color(ruleColor), style: StrokeStyle(lineWidth: 0.5, dash: [2, 3]))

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
                    let topY = min(max(yPos(display), plotRect.minY), plotRect.maxY)
                    let barH = max(plotRect.maxY - topY, 2)
                    let clampedY = max(plotRect.minY, plotRect.maxY - barH)
                    let rect = CGRect(x: xPos(h) - barWidth / 2, y: clampedY, width: barWidth, height: min(barH, plotRect.height))
                    let opacity: Double = (scrubbed != nil && h > scrubbed!) ? 0.25 : 0.65
                    context.fill(Path(roundedRect: rect, cornerRadius: 2), with: .color(rainColor.opacity(opacity)))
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

            // 3. Spread envelope ribbon (min -> max)
            var upperPts: [CGPoint] = []
            var lowerPts: [CGPoint] = []
            for h in 0..<hourCount {
                guard let env = comparison.consensus[h].envelopes[metric],
                      env.count >= 2, env.min.isFinite, env.max.isFinite else { continue }
                upperPts.append(CGPoint(x: xPos(h), y: yPos(formatter.convert(env.max, metric: metric))))
                lowerPts.append(CGPoint(x: xPos(h), y: yPos(formatter.convert(env.min, metric: metric))))
            }
            if upperPts.count >= 2 {
                var band = Path()
                band.move(to: upperPts[0])
                for pt in upperPts.dropFirst() { band.addLine(to: pt) }
                for pt in lowerPts.reversed() { band.addLine(to: pt) }
                band.closeSubpath()
                let bandColor = scheme == .dark ? Color.white.opacity(0.08) : Color.black.opacity(0.06)
                context.fill(band, with: .color(bandColor))
            }

            // 4. Individual model curves (and isolated single-point markers)
            for id in comparison.modelIDs {
                guard let model = WeatherModel.named(id) else { continue }
                let isFocused = focused == id
                let isDimmed = focused != nil && !isFocused
                let baseAlpha: Double = isFocused ? 0.96 : (isDimmed ? 0.16 : 0.62)
                let lineWidth: CGFloat = isFocused ? 2.2 : 1.25

                let segments = buildSegments(for: id, xPos: xPos, yPos: yPos)
                for seg in segments {
                    if seg.count == 1, let pt = seg.first {
                        let r: CGFloat = isFocused ? 3.5 : 2.5
                        context.fill(
                            Path(ellipseIn: CGRect(x: pt.x - r, y: pt.y - r, width: r * 2, height: r * 2)),
                            with: .color(model.color(scheme).opacity(baseAlpha))
                        )
                    } else if seg.count >= 2 {
                        if let scrub = scrubbed {
                            let splitX = xPos(scrub)
                            let before = seg.filter { $0.x <= splitX + 0.5 }
                            let after = seg.filter { $0.x >= splitX - 0.5 }
                            if before.count >= 2 {
                                context.stroke(smoothPath(before), with: .color(model.color(scheme).opacity(baseAlpha)), style: StrokeStyle(lineWidth: lineWidth, lineCap: .round, lineJoin: .round))
                            }
                            if after.count >= 2 {
                                context.stroke(smoothPath(after), with: .color(model.color(scheme).opacity(baseAlpha * 0.38)), style: StrokeStyle(lineWidth: lineWidth, lineCap: .round, lineJoin: .round))
                            }
                        } else {
                            context.stroke(smoothPath(seg), with: .color(model.color(scheme).opacity(baseAlpha)), style: StrokeStyle(lineWidth: lineWidth, lineCap: .round, lineJoin: .round))
                        }
                    }
                }
            }

            // 5. Wind gusts dashed median overlay
            if metric == .wind {
                var gustPts: [CGPoint] = []
                for h in 0..<hourCount {
                    if let g = comparison.consensus[h].windGusts?.median, g.isFinite {
                        gustPts.append(CGPoint(x: xPos(h), y: yPos(formatter.convert(g, metric: .wind))))
                    }
                }
                if gustPts.count >= 2 {
                    context.stroke(
                        smoothPath(gustPts),
                        with: .color(Color.secondary.opacity(0.55)),
                        style: StrokeStyle(lineWidth: 1.2, lineCap: .round, dash: [4, 4])
                    )
                }
            }

            // 6. Consensus median bold ink curve (or single-point dot)
            var consensusPts: [CGPoint] = []
            for h in 0..<hourCount {
                if let median = comparison.consensus[h].envelopes[metric]?.median, median.isFinite {
                    consensusPts.append(CGPoint(x: xPos(h), y: yPos(formatter.convert(median, metric: metric))))
                }
            }
            let ink = scheme == .dark ? Color.white : Color.black
            if consensusPts.count >= 2 {
                let path = smoothPath(consensusPts)
                context.stroke(path, with: .color(halo.opacity(0.85)), style: StrokeStyle(lineWidth: 4.5, lineCap: .round, lineJoin: .round))
                context.stroke(path, with: .color(ink), style: StrokeStyle(lineWidth: 2.3, lineCap: .round, lineJoin: .round))
            } else if let pt = consensusPts.first {
                context.fill(Path(ellipseIn: CGRect(x: pt.x - 5.5, y: pt.y - 5.5, width: 11, height: 11)), with: .color(halo))
                context.fill(Path(ellipseIn: CGRect(x: pt.x - 3.5, y: pt.y - 3.5, width: 7, height: 7)), with: .color(ink))
            }

            // 7. Scrub guide & markers
            if let scrub = scrubbed, (0..<hourCount).contains(scrub) {
                let sx = xPos(scrub)
                var guide = Path()
                guide.move(to: CGPoint(x: sx, y: plotRect.minY))
                guide.addLine(to: CGPoint(x: sx, y: plotRect.maxY))
                context.stroke(guide, with: .color(IOSTheme.accent(scheme).opacity(0.65)), lineWidth: 1)

                if let median = comparison.consensus[scrub].envelopes[metric]?.median, median.isFinite {
                    let sy = yPos(formatter.convert(median, metric: metric))
                    let outer = CGRect(x: sx - 5.5, y: sy - 5.5, width: 11, height: 11)
                    let inner = CGRect(x: sx - 3.5, y: sy - 3.5, width: 7, height: 7)
                    context.fill(Path(ellipseIn: outer), with: .color(halo))
                    context.fill(Path(ellipseIn: inner), with: .color(ink))
                }
            }

            // 8. X-axis time labels
            if hourCount == 1 {
                let resolved = context.resolve(
                    Text("Now")
                        .font(.system(size: 10, weight: .semibold).monospacedDigit())
                        .foregroundStyle(.secondary)
                )
                context.draw(resolved, at: CGPoint(x: plotRect.midX, y: plotRect.maxY + 12), anchor: .center)
            } else {
                let tickStride = hourCount <= 25 ? 6 : 12
                var h = 0
                while h < hourCount {
                    let x = xPos(h)
                    let labelStr = h == 0 ? "Now" : labels.hour(comparison.grid.time(at: h))
                    let resolved = context.resolve(
                        Text(labelStr)
                            .font(.system(size: 10, weight: h == 0 ? .semibold : .regular).monospacedDigit())
                            .foregroundStyle(.secondary)
                    )
                    let anchor: UnitPoint = h == 0 ? .leading : (h >= hourCount - tickStride / 2 ? .trailing : .center)
                    context.draw(resolved, at: CGPoint(x: x, y: plotRect.maxY + 12), anchor: anchor)
                    h += tickStride
                }
            }
        }
    }

    private func buildSegments(
        for modelID: String,
        xPos: (Int) -> CGFloat,
        yPos: (Double) -> CGFloat
    ) -> [[CGPoint]] {
        var segments: [[CGPoint]] = []
        var current: [CGPoint] = []
        for h in 0..<hourCount {
            if let raw = comparison.sample(modelID, at: h)?[metric], raw.isFinite {
                let converted = formatter.convert(raw, metric: metric)
                if converted.isFinite {
                    current.append(CGPoint(x: xPos(h), y: yPos(converted)))
                    continue
                }
            }
            if !current.isEmpty {
                segments.append(current)
                current = []
            }
        }
        if !current.isEmpty { segments.append(current) }
        return segments
    }

    private func smoothPath(_ points: [CGPoint]) -> Path {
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

    private func updateScrub(x: CGFloat, width: CGFloat) {
        guard hourCount > 0 else { return }
        if hourCount == 1 {
            scrubber.scrubbedHour = 0
            return
        }
        let plotW = max(width - leftAxisWidth - rightPadding, 1)
        let frac = min(max((x - leftAxisWidth) / plotW, 0), 1)
        let idx = min(max(Int((frac * CGFloat(hourCount - 1)).rounded()), 0), hourCount - 1)
        if scrubber.scrubbedHour != idx {
            scrubber.scrubbedHour = idx
        }
    }

    private func accessibilitySummary(for hour: Int) -> String {
        let env = comparison.consensus[hour].envelopes[metric]
        let timeLabel = hour == 0 ? "now, \(labels.time(comparison.grid.time(at: hour)))" : labels.dayTime(comparison.grid.time(at: hour))
        var parts = ["\(metric.name) multi-model chart"]
        if let env {
            parts.append("At \(timeLabel), consensus is \(formatter.detailed(env.median, metric: metric))")
            if env.count >= 2 && env.spread > 0.05 {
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
